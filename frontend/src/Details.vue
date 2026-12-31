<script setup lang="ts">
import { onMounted, onUnmounted, ref, watch } from 'vue'
import { ListTree, Clock3, Check, CircleAlert, Wrench, Sparkles } from '@lucide/vue'
import { ApiError, type Client } from './api'
import { frames, statusText, terminal, type Task, type TaskEvent, type Step } from './protocol'

const props = defineProps<{ api: Client; task: Task }>()
const emit = defineEmits<{ refresh: []; complete: [Task] }>()
const events = ref<TaskEvent[]>([]),
  steps = ref<Step[]>([]),
  retry = ref(false),
  stepError = ref(false)
const stop = new AbortController()
const id = props.task.taskId
let timer: number,
  stepVersion = 0
async function attempts() {
  const version = ++stepVersion
  try {
    const data = await props.api.request<{ taskId: string; steps: Step[] }>('tasks/' + id + '/steps')
    if (data.taskId === id && version === stepVersion) {
      steps.value = data.steps
      stepError.value = false
    }
  } catch {
    if (version === stepVersion) stepError.value = true
  }
}
const finished = (e: TaskEvent) => ['TASK_SUCCEEDED', 'TASK_CANCELLED', 'TASK_FAILED'].includes(e.eventType)
async function observe() {
  const cursor = events.value.at(-1)?.eventId ?? 0
  try {
    const stream = await props.api.stream(id, cursor, stop.signal)
    retry.value = false
    for await (const event of frames(stream, id, cursor)) {
      if (stop.signal.aborted) return
      events.value.push(event)
      if (finished(event)) {
        // 终态用量是总计，完整回答仍以任务详情为准。
        const detail = await props.api.request<Task>('tasks/' + id)
        if (!stop.signal.aborted && detail.taskId === id) emit('complete', detail)
        void attempts()
        return
      }
      if (
        [
          'APPROVAL_REQUIRED',
          'APPROVAL_DECIDED',
          'RESOLUTION_REQUIRED',
          'RESOLUTION_COMPLETED',
          'RETRY_SCHEDULED',
        ].includes(event.eventType)
      )
        emit('refresh')
      if (/^(MODEL|TOOL)_/.test(event.eventType)) void attempts()
    }
    if (terminal(props.task.status)) return
  } catch (e) {
    if (e instanceof ApiError && e.status === 404) {
      emit('refresh')
      return
    }
  }
  if (stop.signal.aborted || props.api.signal.aborted) return
  retry.value = true
  timer = window.setTimeout(observe, 1100)
}
watch(() => props.task.status, attempts)
onMounted(() => {
  void attempts()
  void observe()
})
onUnmounted(() => {
  stop.abort()
  clearTimeout(timer)
})
</script>

<template>
  <section class="details">
    <div class="between">
      <strong>任务 #{{ task.sequenceNo }}</strong
      ><span class="badge" :data-state="task.status">{{ statusText(task) }}</span>
    </div>
    <div class="task-id mono" :title="id">{{ id }}</div>
    <div class="metrics">
      <div>
        <small>输入 Token</small><b>{{ task.inputTokens ?? '—' }}</b>
      </div>
      <div>
        <small>输出 Token</small><b>{{ task.outputTokens ?? '—' }}</b>
      </div>
      <div>
        <small>费用</small><b>{{ task.cost ?? '—' }}</b>
      </div>
    </div>
    <p class="muted" v-if="task.estimated">用量包含估算</p>
    <p class="warning" v-if="task.unconfirmedCost">可能产生未确认费用</p>
    <h3>
      <Clock3 />执行时间线 <small>{{ events.length }}</small>
    </h3>
    <p class="warning" v-if="retry">连接中断，正在接续进度…</p>
    <p class="muted" v-if="terminal(task.status) && !events.length">暂无已保存的事件</p>
    <ol class="timeline">
      <li v-for="e in events" :key="e.eventId" :data-event-id="e.eventId">
        <span class="node"
          ><component
            :is="
              e.eventType.includes('TOOL')
                ? Wrench
                : e.eventType.includes('MODEL')
                  ? Sparkles
                  : e.eventType.includes('FAILED')
                    ? CircleAlert
                    : Check
            "
        /></span>
        <div class="between">
          <span>{{ e.message }}</span><time>{{ e.timestamp.slice(11, 19) }}</time>
        </div>
        <small v-if="e.toolName || e.roundNo || e.durationMs != null"
          >{{ e.toolName }} {{ e.roundNo ? '第 ' + e.roundNo + ' 轮' : '' }}
          {{ e.attemptNo ? '· 尝试 ' + e.attemptNo : '' }}
          {{ e.durationMs != null ? '· ' + e.durationMs + ' ms' : '' }}</small
        >
        <small v-if="e.usage && !finished(e)"
          >输入 {{ e.usage.inputTokens ?? '—' }} · 输出 {{ e.usage.outputTokens ?? '—' }}</small
        >
      </li>
    </ol>
    <h3>
      <ListTree />调用与尝试 <small>{{ steps.length }}</small>
    </h3>
    <button v-if="stepError" @click="attempts">重新加载步骤</button>
    <div class="attempt" v-for="s in steps" :key="s.stepNo + '-' + s.attemptNo">
      <div class="between">
        <span>{{ s.stepType === 'MODEL' ? '模型' : '工具' }} · 第 {{ s.roundNo }} 轮</span
        ><small>{{ statusText(s) }}</small>
      </div>
      <small
        >步骤 {{ s.stepNo }} · 尝试 {{ s.attemptNo }}
        {{ s.decision ? ' · ' + statusText({ status: s.decision }) : '' }}</small
      >
      <small v-if="s.stepType === 'MODEL'"
        >输入 {{ s.inputTokens ?? '—' }} · 输出 {{ s.outputTokens ?? '—' }}
        {{ s.estimated ? '估算' : '' }}</small
      >
      <small v-if="s.operationId" class="mono">{{ s.operationId }}</small>
    </div>
  </section>
</template>
