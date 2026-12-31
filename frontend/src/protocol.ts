export interface Workspace {
  caller: string
  skills: string[]
  manageModels: boolean
  resolutionEnabled: boolean
}
export interface Session {
  sessionId: string
  title: string
  pinned: boolean
  archived: boolean
  activeAt: string
  pending: number
  attention?: string
}
export interface Hit {
  sessionId: string
  taskId?: string
  excerpt: string
}
export interface Usage {
  inputTokens?: number | null
  outputTokens?: number | null
  estimated?: boolean
  cost?: number | null
  unconfirmedCost?: boolean
}
export interface Task extends Usage {
  taskId: string
  sessionId: string
  sequenceNo: number
  status: string
  phase: string
  retryCount: number
  reply?: string
  partialReply?: string
  stopRequested?: boolean
  error?: string
  approvalId?: string
  approvalDeadline?: string
}
export interface Attachment {
  id: string
  name: string
  size: number
  task?: string
}
export interface Message {
  options?: MessageOptions
  message: string
  skill?: string
  task: Task
  activity?: { note?: string; tool?: string; status: string; durationMs?: number }[]
  risky: boolean
  cancellable: boolean
}
export interface Conversation {
  summary: string
  longMemory: string
  messages: Message[]
  hasMore: boolean
}
export interface Step extends Usage {
  roundNo: number
  stepNo: number
  attemptNo: number
  operationId?: string
  stepType: string
  status: string
  decision?: string
  startedAt: string
  finishedAt?: string
}
export interface Approval {
  approvalId: string
  attemptNo: number
  status: string
  requestedAt: string
  deadline: string
  summary: string
  toolName: string
  reason?: string
  invalidReason?: string
  decision?: string
  preview?: {
    path?: string
    original?: string
    content?: string
    diff?: string
    originalName?: string
    description?: string
    arguments?: unknown
  }
}
export interface TaskEvent {
  taskId: string
  eventId: number
  eventType: string
  timestamp: string
  message: string
  toolName?: string
  durationMs?: number
  usage?: Usage
  roundNo?: number
  attemptNo?: number
}
export interface Profile {
  id: string
  name: string
  url: string
  model: string
  contextTokens: number
  configured: boolean
  streaming: boolean
  tools: boolean
  images: boolean
  files: boolean
}
export interface Settings {
  busy: boolean
  activeId: string
  profiles: Profile[]
}
export interface Destination {
  required: boolean
  url?: string
  confirmation?: string
}
export interface Connector {
  id?: string
  revision: string
  name: string
  kind: 'MCP' | 'EXA' | 'BROWSER'
  enabled: boolean
  endpoint?: string
  allowed?: string[]
  timeoutMs?: number
  configured?: boolean
}
export interface MessageOptions {
  modelRevision?: number
  budget: 'QUICK' | 'STANDARD' | 'COMPLEX'
  services: string[]
  files: string[]
  python: boolean
  memory: boolean
}
export function defaults(): MessageOptions {
  return { budget: 'STANDARD', services: [], files: [], python: false, memory: false }
}
export type Send = {
  key: string
  body: {
    sessionId: string
    message: string
    skill?: string
    modelConfirmation?: string
    options?: MessageOptions
  }
}

export function submission(sessionId: string, message: string, skill?: string): Send {
  return { key: crypto.randomUUID(), body: { sessionId, message, skill } }
}
export function terminal(status: string) {
  return ['SUCCEEDED', 'FAILED', 'CANCELLED'].includes(status)
}
export function statusText(task: { status: string; retryCount?: number; stopRequested?: boolean }) {
  if (task.stopRequested && task.status !== 'UNKNOWN')
    return task.status === 'CANCELLED' ? '已停止' : '正在停止'
  if (task.status === 'PENDING' && task.retryCount) return '等待重试'
  const labels: Record<string, string> = {
    PENDING: '排队中',
    RUNNING: '执行中',
    UNKNOWN: '待核实',
    WAITING_APPROVAL: '等待审批',
    SUCCEEDED: '已完成',
    CANCELLED: '已取消',
    FAILED: '失败',
    APPROVED: '已批准',
    REJECTED: '已拒绝',
    INVALIDATED: '已失效',
    EXPIRED: '已超时',
    TOOL_ERROR: '工具失败',
    WAITING: '待审批',
    RETRY: '安全重试',
    CONFIRM: '补录结果',
    TERMINATE: '终止',
  }
  return labels[task.status] ?? task.status
}

// 仅完整帧参与游标推进。发现跳号时终止本次流，从调用方最后接受的位置重连。
export async function* frames(stream: ReadableStream<Uint8Array>, taskId: string, cursor: number) {
  const reader = stream.getReader()
  const decoder = new TextDecoder()
  let pending = ''
  try {
    while (true) {
      const { value, done } = await reader.read()
      if (done) return
      pending = (pending + decoder.decode(value, { stream: true })).replaceAll('\r\n', '\n')
      let split: number
      while ((split = pending.indexOf('\n\n')) >= 0) {
        const frame = pending.slice(0, split)
        pending = pending.slice(split + 2)
        const data = frame.match(/^data: ?(.*)$/m)
        if (!data) continue
        const event: TaskEvent = JSON.parse(data[1])
        if (event.taskId !== taskId || event.eventId !== Number(frame.match(/^id: ?(\d+)$/m)?.[1]))
          throw Error('事件标识无效')
        if (event.eventId <= cursor) continue
        if (event.eventId !== cursor + 1) throw Error('事件不连续')
        yield event
        cursor = event.eventId
      }
    }
  } finally {
    await reader.cancel().catch(() => undefined)
    reader.releaseLock()
  }
}
