export class ApiError extends Error {
  constructor(
    readonly status: number,
    message: string,
  ) {
    super(message)
  }
}

// 每次设置个人密钥生成一个独立客户端。切换凭据时取消旧请求，陈旧响应不得更新页面。
export function client(credential: string, expired: () => void) {
  const lifetime = new AbortController()
  const signal = lifetime.signal
  const alive = () => signal.throwIfAborted()
  async function request<T>(
    path: string,
    body?: unknown,
    options: { idempotency?: string; resolutionKey?: string } = {},
  ): Promise<T> {
    const personal = options.resolutionKey === undefined
    const headers = new Headers({ 'X-API-Key': personal ? credential : options.resolutionKey! })
    if (body !== undefined) headers.set('Content-Type', 'application/json')
    if (options.idempotency) headers.set('Idempotency-Key', options.idempotency)
    const response = await fetch('/agent/' + path, {
      headers,
      method: body === undefined ? 'GET' : 'POST',
      body: JSON.stringify(body),
      cache: 'no-store',
      redirect: 'error',
      signal: AbortSignal.any([signal, AbortSignal.timeout(20000)]),
    })
    alive()
    if (response.status === 401 && personal) expired()
    const payload = await response.json()
    alive()
    if (!response.ok)
      throw new ApiError(
        response.status,
        !personal && response.status === 401
          ? '核实密钥无效或核实未启用。'
          : payload.message || payload.error || '请求失败',
      )
    return path.startsWith('workbench') ? payload.data : payload
  }
  async function stream(
    id: string,
    after: number,
    stop: AbortSignal,
    channel: 'stream' | 'events' = 'events',
  ) {
    const headers = new Headers({ 'X-API-Key': credential, Accept: 'text/event-stream' })
    if (after) headers.set('Last-Event-ID', String(after))
    const response = await fetch('/agent/tasks/' + encodeURIComponent(id) + '/' + channel, {
      headers,
      signal: AbortSignal.any([stop, signal]),
      cache: 'no-store',
      redirect: 'error',
    })
    alive()
    if (response.status === 401) expired()
    if (!response.ok || !response.body) throw new ApiError(response.status, '进度连接中断')
    return response.body
  }
  async function download(path: string, name: string, body?: object) {
    const response = await fetch('/agent/' + path, {
      method: body ? 'POST' : 'GET',
      headers: { 'X-API-Key': credential, 'Content-Type': 'application/json' },
      body: JSON.stringify(body),
      redirect: 'error',
      cache: 'no-store',
      signal,
    })
    if (response.status === 401) expired()
    if (!response.ok) throw new ApiError(response.status, '下载失败')
    const blob = await response.blob()
    alive()
    const link = document.createElement('a')
    link.href = URL.createObjectURL(blob)
    link.download = name
    link.click()
    setTimeout(() => URL.revokeObjectURL(link.href), 1000)
  }
  function upload(file: File, stop: AbortSignal, progress: (value: number) => void) {
    const cancel = AbortSignal.any([signal, stop])
    return new Promise<import('./protocol').Attachment>((resolve, reject) => {
      cancel.throwIfAborted()
      const xhr = new XMLHttpRequest()
      xhr.open('POST', '/agent/workbench/attachments')
      xhr.setRequestHeader('X-API-Key', credential)
      xhr.setRequestHeader('X-File-Name', encodeURIComponent(file.name))
      xhr.setRequestHeader('Content-Type', 'application/octet-stream')
      xhr.responseType = 'json'
      xhr.timeout = 120000
      const abort = () => xhr.abort()
      cancel.addEventListener('abort', abort, { once: true })
      xhr.onloadend = () => cancel.removeEventListener('abort', abort)
      xhr.upload.onprogress = (e) => progress(e.total ? Math.round((100 * e.loaded) / e.total) : 0)
      xhr.onerror = xhr.ontimeout = xhr.onabort = () => reject(new Error('上传中断'))
      xhr.onload = () => {
        if (xhr.status === 401) expired()
        if (xhr.status === 201 && xhr.response?.data && !cancel.aborted) resolve(xhr.response.data)
        else reject(new ApiError(xhr.status, xhr.response?.message || '上传失败'))
      }
      xhr.send(file)
    })
  }
  return { request, stream, download, upload, signal, close: () => lifetime.abort() }
}
export type Client = ReturnType<typeof client>
export function explain(error: unknown) {
  return error instanceof ApiError ? error.message : '连接中断，请检查服务后重试。'
}
