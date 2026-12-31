// @vitest-environment jsdom
import { describe, expect, it } from 'vitest'
import { frames, submission, statusText } from './protocol'
import { renderAnswer } from './markdown'

describe('单任务事件和消息', () => {
  function stream(...chunks: string[]) {
    return new ReadableStream<Uint8Array>({
      start(controller) {
        for (const chunk of chunks) controller.enqueue(new TextEncoder().encode(chunk))
        controller.close()
      },
    })
  }
  const one = 'id: 1\ndata: {"taskId":"a","eventId":1,"message":"开始"}\n\n'
  const two = 'id: 2\ndata: {"taskId":"a","eventId":2,"message":"完成"}\n\n'
  it('处理分片、心跳、重叠回放和尾部未完成帧', async () => {
    const ids: number[] = []
    const parts = stream(': beat\n\n', one.slice(0, 14), one.slice(14), one, two, 'id: 3\n')
    for await (const event of frames(parts, 'a', 0)) ids.push(event.eventId)
    expect(ids).toEqual([1, 2])
    for await (const event of frames(stream(one, two), 'a', 1)) ids.push(event.eventId)
    expect(ids).toEqual([1, 2, 2])
  })
  it('拒绝跳号或混入其他任务的帧', async () => {
    await expect(frames(stream(two), 'a', 0).next()).rejects.toThrow()
    await expect(frames(stream(one), 'b', 0).next()).rejects.toThrow()
  })
  it('主动发送使用新键，恢复对象保留原文、技能和会话', () => {
    const first = submission('a', ' 好 ', 'study')
    expect(first.body).toEqual({ sessionId: 'a', message: ' 好 ', skill: 'study' })
    expect(first.key).not.toBe(submission('a', ' 好 ', 'study').key)
    expect(statusText({ status: 'PENDING', retryCount: 1 })).toBe('等待重试')
  })
})

describe('不可信回答', () => {
  it('显示表格、公式与高亮代码，禁止脚本、外链图片和危险协议', () => {
    const html = renderAnswer(
      '<script>alert(1)</script> [x](javascript:alert(1)) ![x](https://example.org/x)\n\n|列|\n|---|\n|值|\n\n$x^2$\n\n```js\nconst x=1\n```',
    )
    const doc = new DOMParser().parseFromString(html, 'text/html')
    expect(doc.querySelector('script,img,[onclick],[onerror],a[href^="javascript:"]')).toBeNull()
    expect(doc.querySelector('td')?.textContent).toBe('值')
    expect(doc.querySelector('.katex')).toBeTruthy()
    expect(doc.querySelector('pre code .hljs-keyword')).toBeTruthy()
  })
})

describe('独立答复流', () => {
  const stream = (items: [string, number, string][]) =>
    new ReadableStream<Uint8Array>({
      start(controller) {
        for (const [type, seq, text] of items) {
          const wire =
            'event: ' +
            type +
            '\ndata: ' +
            JSON.stringify({ taskId: 'id', step: 1, attempt: 1, seq, text }) +
            '\n\n'
          for (const b of new TextEncoder().encode(wire)) controller.enqueue(Uint8Array.of(b))
        }
        controller.close()
      },
    })
  it('按完整字符替换并追加，重复序号丢弃，跳号触发重新订阅', async () => {
    const { answers } = await import('./preview')
    const result: string[] = []
    const run = async () => {
      for await (const frame of answers(
        stream([
          ['snapshot', 0, '首段'],
          ['delta', 1, '😊'],
          ['delta', 1, '重复'],
          ['delta', 3, '跳号'],
        ]),
        'id',
      ))
        result.push(frame.text)
    }
    await expect(run()).rejects.toThrow()
    expect(result).toEqual(['首段', '首段😊'])
  })
})
