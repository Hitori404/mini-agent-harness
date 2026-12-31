import { computed, nextTick, onMounted, onUnmounted, ref, watch } from 'vue'
import { ApiError, type Client, explain } from './api'
import {
  submission,
  defaults,
  type Connector,
  type Conversation,
  type Destination,
  type Hit,
  type Message,
  type Send,
  type Session,
  type Task,
} from './protocol'

export function useDesk(api?: Client) {
  const sessions = ref<Session[]>([]),
    current = ref(''),
    selected = ref(''),
    messages = ref<Message[]>([])
  const summary = ref(''),
    memory = ref(''),
    query = ref(''),
    results = ref<Hit[]>([]),
    archive = ref(false)
  const choices = ref(defaults())
  const services = ref<Connector[]>([])
  async function loadServices() {
    if (!api) return
    try {
      services.value = await api.request<Connector[]>('workbench/connectors')
      if (choices.value.services.some((id) => !services.value.some((item) => item.revision === id))) {
        choices.value.services = []
        error.value = '服务配置已变更，请重新选择。'
      }
    } catch (e) {
      error.value = explain(e)
    }
  }
  const draft = ref(''),
    skill = ref(''),
    sending = ref(false),
    lost = ref<Send>(),
    error = ref(''),
    loading = ref(false)
  const active = computed(() => sessions.value.find((s) => s.sessionId === current.value))
  const focus = computed(() => messages.value.find((m) => m.task.taskId === selected.value))
  const feed = ref<HTMLElement>()
  let revision = 0,
    listVersion = 0,
    searchVersion = 0,
    timer: number,
    searchTimer: number
  const root = 'workbench/sessions'
  async function list() {
    if (!api) return
    const version = ++listVersion
    const rows = await api.request<Session[]>(root)
    if (version === listVersion) sessions.value = rows
  }
  let sentWithFiles = ''
  async function refresh(id = current.value, locate?: string, scroll = false) {
    if (!api || !id) return
    const version = ++revision
    const rows: Message[] = []
    let page: Conversation
    try {
      do {
        const after = rows.at(-1)?.task.sequenceNo || 0
        page = await api.request<Conversation>(root + '/' + id + '?after=' + after)
        if (version !== revision || id !== current.value) return
        rows.push(...page.messages)
      } while (page.hasMore)
      messages.value = rows
      const sent = sentWithFiles && rows.find((row) => row.task.taskId === sentWithFiles)
      if (sent && ['SUCCEEDED', 'FAILED', 'CANCELLED'].includes(sent.task.status)) {
        sentWithFiles = ''
        if (
          sent.task.status === 'FAILED' &&
          sent.options?.files.length &&
          /模型服务拒收附件|模型输入容量不足/.test(sent.task.error || '') &&
          !draft.value &&
          !choices.value.files.length
        ) {
          draft.value = sent.message
          skill.value = sent.skill || ''
          choices.value = { ...defaults(), files: [...sent.options.files], budget: sent.options.budget }
        }
      }
      memory.value = page.longMemory
      summary.value = page.summary
      selected.value =
        locate ||
        selected.value ||
        rows.find((m) => ['UNKNOWN', 'WAITING_APPROVAL'].includes(m.task.status))?.task.taskId ||
        rows.at(-1)?.task.taskId ||
        ''
      if (scroll) {
        await nextTick()
        document.getElementById('task-' + selected.value)?.scrollIntoView({ block: 'center' })
      }
    } catch (e) {
      if (version === revision) {
        if (e instanceof ApiError && e.status === 404) reset()
        error.value = explain(e)
      }
    } finally {
      if (version === revision) loading.value = false
    }
  }
  function reset(id = '') {
    sentWithFiles = ''
    choices.value = defaults()
    revision++
    current.value = id
    selected.value = ''
    messages.value = []
    summary.value = memory.value = draft.value = skill.value = query.value = error.value = ''
    loading.value = false
    if (!id) archive.value = false
  }
  function open(id: string, taskId?: string) {
    if (sending.value) return
    reset(id)
    if (!id) return
    archive.value = !!active.value?.archived
    loading.value = true
    void refresh(id, taskId, true)
  }
  async function sync() {
    try {
      await list()
      await refresh()
    } catch (e) {
      error.value = explain(e)
    }
  }
  async function edit(id: string, fields: Partial<Pick<Session, 'pinned' | 'archived' | 'title'>>) {
    if (!api) return
    try {
      await api.request(root + '/' + id, fields)
      if (fields.archived !== undefined && id === current.value) reset()
      await list()
    } catch (e) {
      error.value = explain(e)
    }
  }

  watch(query, (value) => {
    const version = ++searchVersion
    clearTimeout(searchTimer)
    results.value = []
    if (!api || !value.trim()) return
    searchTimer = window.setTimeout(async () => {
      try {
        const hits = await api.request<Hit[]>('workbench/search', { query: value.trim() })
        if (version === searchVersion) results.value = hits
      } catch (e) {
        if (version === searchVersion) error.value = explain(e)
      }
    }, 220)
  })

  // 仅显式点击发送或找回时提交。丢失响应后连同确认值保存原请求，避免新键造成二次执行。
  async function send(repeat?: Message, recover = false) {
    if (!api || sending.value || (lost.value && !recover) || (recover && !lost.value)) return
    const text = repeat?.message ?? draft.value
    if (!recover && !text.trim()) return
    sending.value = true
    error.value = ''
    let posted = false
    const attempt = recover
      ? lost.value!
      : submission(
          current.value || crypto.randomUUID(),
          text,
          repeat ? repeat.skill : skill.value || undefined,
        )
    if (!recover) {
      const selected = repeat ? defaults() : choices.value
      attempt.body.options = { ...selected, services: [...selected.services], files: [...selected.files] }
    }
    try {
      if (!recover && current.value) {
        if (repeat) {
          await refresh()
          const latest = messages.value.find((m) => m.task.taskId === repeat.task.taskId)
          if (!latest || error.value) return
          if (latest.task.status === 'UNKNOWN') {
            error.value = '请先核实原操作结果。'
            return
          }
          if (latest.risky && !confirm('这条消息涉及文件写入或远端工具，重新发送可能重复执行。确认继续？'))
            return
        }
        const target = await api.request<Destination>(root + '/' + current.value + '/destination')
        if (target.required) {
          if (
            !confirm(
              '确认向以下模型服务续聊？\n' +
                target.url +
                '\n近期问答、历史摘要和长期记忆可能随本次请求发送。',
            )
          )
            return
          attempt.body.modelConfirmation = target.confirmation
        }
      }
      posted = true
      const task = await api.request<Task>('tasks', attempt.body, { idempotency: attempt.key })
      posted = false
      lost.value = undefined
      if (task.sessionId !== current.value) reset(task.sessionId)
      if (!repeat && draft.value === text) {
        draft.value = ''
        skill.value = ''
        choices.value = defaults()
      }
      sentWithFiles = attempt.body.options?.files.length ? task.taskId : ''
      selected.value = task.taskId
      await Promise.all([list(), refresh(task.sessionId, task.taskId, true)])
    } catch (e) {
      if (posted && (!(e instanceof ApiError) || e.status >= 500)) {
        lost.value = attempt
      } else if (posted) {
        lost.value = undefined
      }
      error.value = explain(e)
      if (e instanceof ApiError && e.status === 409) await sync()
    } finally {
      sending.value = false
    }
  }

  async function poll() {
    try {
      const last = active.value
      await list()
      if (
        last &&
        last.sessionId === current.value &&
        !sending.value &&
        !loading.value &&
        (last.activeAt !== active.value?.activeAt ||
          last.pending ||
          last.archived !== active.value?.archived)
      )
        await refresh()
    } catch (e) {
      error.value = explain(e)
    } finally {
      if (api && !api.signal.aborted) timer = window.setTimeout(poll, 3500)
    }
  }
  onMounted(() => {
    if (api) {
      void poll()
      void loadServices()
    }
  })
  onUnmounted(() => {
    clearTimeout(timer)
    clearTimeout(searchTimer)
    revision++
  })
  return {
    sessions,
    current,
    selected,
    messages,
    summary,
    memory,
    query,
    results,
    archive,
    draft,
    skill,
    services,
    choices,
    loadServices,
    sending,
    lost,
    error,
    active,
    focus,
    feed,
    loading,
    open,
    edit,
    send,
    sync,
  }
}
