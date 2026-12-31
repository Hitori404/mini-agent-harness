// 正文序号只在当前连接、步骤、尝试内连续。跳号直接丢弃连接，重新取得完整快照。
export async function* answers(stream: ReadableStream<Uint8Array>, taskId: string) {
  const reader = stream.getReader()
  const decoder = new TextDecoder('utf-8', { fatal: true })
  let pending = '',
    text = '',
    identity = '',
    seq = -1
  try {
    while (true) {
      const { value, done } = await reader.read()
      if (done) return
      pending = (pending + decoder.decode(value, { stream: true })).replaceAll('\r\n', '\n')
      let split: number
      while ((split = pending.indexOf('\n\n')) >= 0) {
        const frame = pending.slice(0, split)
        pending = pending.slice(split + 2)
        const kind = frame.match(/^event: ?(.*)$/m)?.[1]
        const data = frame.match(/^data: ?(.*)$/m)?.[1]
        if (!data) continue
        const part = JSON.parse(data)
        if (part.taskId !== taskId || typeof part.text !== 'string' || !Number.isSafeInteger(part.seq))
          throw Error('答复标识无效')
        const key = part.step + '/' + part.attempt
        if (kind === 'snapshot' && part.seq === 0) {
          identity = key
          text = part.text
        } else {
          if (identity !== key || (kind !== 'delta' && kind !== 'limit')) throw Error('尝试已改变')
          if (part.seq <= seq) continue
          if (part.seq !== seq + 1) throw Error('答复不连续')
          text += part.text
        }
        seq = part.seq
        yield { text, limited: kind === 'limit', identity }
      }
    }
  } finally {
    await reader.cancel().catch(() => undefined)
    reader.releaseLock()
  }
}
