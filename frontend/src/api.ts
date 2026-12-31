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
  async function stream(id: string, after: number, stop: AbortSignal) {
    const headers = new Headers({ 'X-API-Key': credential, Accept: 'text/event-stream' })
    if (after) headers.set('Last-Event-ID', String(after))
    const response = await fetch('/agent/tasks/' + encodeURIComponent(id) + '/events', {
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
  return { request, stream, signal, close: () => lifetime.abort() }
}
export type Client = ReturnType<typeof client>
export function explain(error: unknown) {
  return error instanceof ApiError ? error.message : '连接中断，请检查服务后重试。'
}
