<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { History, RotateCcw, ShieldCheck, FileDiff, CircleStop, Copy, Check } from '@lucide/vue'
import { type Client, explain } from './api'
import { statusText, terminal, type Message, type Approval, type Step, type Task } from './protocol'

const props = defineProps<{ api: Client; row: Message; resolutionEnabled: boolean; archived: boolean }>()
const emit = defineEmits<{ refresh: []; repeat: [] }>()
const task = computed(() => props.row.task),
  path = 'tasks/' + task.value.taskId
const approval = ref<Approval>(),
  history = ref<Approval[]>(),
  error = ref(''),
  busy = ref(false),
  copied = ref(false)
const reason = ref(''),
  decision = ref('CONFIRM'),
  result = ref(''),
  key = ref(''),
  step = ref<Step>()
const checks = ref([false, false, false])
const statements = ['原操作未执行', '原执行已停止', '重试是安全的']
const ready = computed(
  () =>
    key.value.trim() && reason.value.trim() && (decision.value !== 'RETRY' || checks.value.every(Boolean)),
)
function close() {
  key.value = reason.value = result.value = ''
  step.value = undefined
  decision.value = 'CONFIRM'
  checks.value = [false, false, false]
}
watch(
  () => task.value.approvalId,
  async (id) => {
    approval.value = undefined
    if (!id) return
    try {
      const data = await props.api.request<Approval>(path + '/approvals/' + id)
      if (task.value.approvalId === id && data.approvalId === id) approval.value = data
    } catch (e) {
      error.value = explain(e)
    }
  },
  { immediate: true },
)
watch(
  () => task.value.status,
  () => {
    close()
    history.value = undefined
  },
)
async function showHistory() {
  if (history.value) {
    history.value = undefined
    return
  }
  try {
    history.value = await props.api.request<Approval[]>(path + '/approvals')
  } catch (e) {
    error.value = explain(e)
  }
}
async function act(action: 'APPROVE' | 'REJECT' | 'cancel' | 'stop' | 'resolve') {
  if (busy.value) return
  busy.value = true
  error.value = ''
  history.value = undefined
  try {
    if (action === 'stop') {
      await props.api.request(path + '/stop', {})
    } else if (action === 'cancel') {
      await props.api.request(path + '/cancel', {})
    } else if (action === 'resolve') {
      const attempt = step.value
      if (!ready.value || !attempt || task.value.status !== 'UNKNOWN') return
      const body = {
        operationId: attempt.operationId,
        attemptNo: attempt.attemptNo,
        reason: reason.value,
        decision: decision.value,
        ...(decision.value === 'CONFIRM' ? { result: result.value } : {}),
        ...(decision.value === 'RETRY'
          ? {
              notExecuted: checks.value[0],
              executionStopped: checks.value[1],
              safeToRetry: checks.value[2],
            }
          : {}),
      }
      const resolutionKey = key.value
      close()
      await props.api.request(path + '/resolve', body, { resolutionKey })
    } else {
      const id = approval.value?.approvalId
      if (!id || id !== task.value.approvalId) return
      await props.api.request(path + '/approvals/' + id + '/decision', { decision: action })
    }
  } catch (e) {
    error.value = explain(e)
  } finally {
    busy.value = false
    emit('refresh')
  }
}
async function resolve() {
  close()
  error.value = ''
  try {
    const [detail, attempts] = await Promise.all([
      props.api.request<Task>(path),
      props.api.request<{ taskId: string; steps: Step[] }>(path + '/steps'),
    ])
    const latest = attempts.steps.at(-1)
    if (
      detail.status === 'UNKNOWN' &&
      task.value.status === 'UNKNOWN' &&
      detail.taskId === task.value.taskId &&
      attempts.taskId === detail.taskId &&
      latest?.status === 'UNKNOWN' &&
      latest.operationId &&
      latest.attemptNo > 0
    )
      step.value = latest
    else {
      error.value = '操作已改变，请重新核对。'
      emit('refresh')
    }
  } catch (e) {
    error.value = explain(e)
  }
}
async function copy() {
  try {
    await navigator.clipboard.writeText(task.value.reply || task.value.partialReply || '')
    copied.value = true
    setTimeout(() => (copied.value = false), 1400)
  } catch {
    error.value = '无法访问剪贴板，请手动复制。'
  }
}
</script>

<template>
  <div v-if="task.status === 'WAITING_APPROVAL'" class="review">
    <h3><ShieldCheck />等待你的审批</h3>
    <small>截止 {{ task.approvalDeadline?.replace('T', ' ').slice(0, 19) }} · 仅限本次尝试</small>
    <template v-if="approval?.preview">
      <div class="row">
        <FileDiff />{{ approval.preview.path || approval.preview.originalName }} · {{ approval.toolName }}
      </div>
      <template v-if="approval.preview.path">
        <div class="diff" v-if="approval.preview.diff">
          <div
            v-for="(line, i) in approval.preview.diff.split('\n')"
            :key="i"
            :class="line[0] === '+' ? 'added' : line[0] === '-' ? 'removed' : ''"
          >
            {{ line }}
          </div>
        </div>
        <details v-if="approval.preview.original != null">
          <summary>原文件</summary>
          <pre>{{ approval.preview.original }}</pre>
        </details>
        <details :open="!approval.preview.diff">
          <summary>拟写内容</summary>
          <pre>{{ approval.preview.content }}</pre>
        </details>
      </template>
      <template v-else
        ><p>{{ approval.preview.description }}</p>
        <pre>{{ JSON.stringify(approval.preview.arguments, null, 2) }}</pre>
      </template>
      <div class="row">
        <button class="primary" :disabled="busy" @click="act('APPROVE')">批准本次</button>
        <button class="danger" :disabled="busy" @click="act('REJECT')">拒绝并取消</button>
      </div>
    </template>
    <p v-else class="muted">正在核对当前申请…</p>
  </div>
  <div v-if="task.status === 'UNKNOWN'" class="review" @keydown.esc="close">
    <h3><ShieldCheck />操作结果待核实</h3>
    <p>操作可能已生效。请先查证本次尝试，避免重复执行。</p>
    <p v-if="!resolutionEnabled" class="muted">服务端未启用核实，可继续使用其他会话。</p>
    <button v-else-if="!step" :disabled="busy" @click="resolve">核实结果</button>
    <template v-if="step">
      <pre>任务 {{task.taskId}}<br/>操作 {{step.operationId}} · 尝试 {{step.attemptNo}}</pre>
      <select v-model="decision" aria-label="核实决定">
        <option value="CONFIRM">补录结果</option>
        <option v-if="!task.stopRequested" value="RETRY">允许安全重试</option>
        <option value="TERMINATE">终止任务</option>
      </select>
      <textarea v-if="decision === 'CONFIRM'" v-model="result" placeholder="已核实的结果" />
      <div v-if="decision === 'RETRY'">
        <label v-for="(s, i) in statements" :key="s" class="row"
          ><input type="checkbox" v-model="checks[i]" />{{ s }}</label
        >
      </div>
      <input v-model="reason" placeholder="核实理由" maxlength="2048" />
      <input type="password" v-model="key" autocomplete="off" placeholder="独立核实密钥" />
      <div class="row">
        <button class="primary" :disabled="busy || !ready" @click="act('resolve')">提交决定</button
        ><button @click="close">关闭核实</button>
      </div>
    </template>
  </div>
  <div class="actions">
    <button v-if="!terminal(task.status) && !task.stopRequested" :disabled="busy" @click="act('stop')">
      <CircleStop />停止生成
    </button>
    <button v-if="task.reply || task.partialReply" @click="copy">
      <component :is="copied ? Check : Copy" />{{ copied ? '已复制' : '复制回答' }}
    </button>
    <button v-if="terminal(task.status) && !archived" @click="emit('repeat')"><RotateCcw />重新发送</button>
    <button @click="showHistory"><History />审批历史</button>
    <button v-if="row.cancellable" :disabled="busy" @click="act('cancel')"><CircleStop />取消任务</button>
  </div>
  <div v-if="history" class="history">
    <small v-if="!history.length">无审批记录</small>
    <div v-for="item in history" :key="item.approvalId">
      {{ item.summary }} · 尝试 {{ item.attemptNo }} · {{ statusText(item) }}
      <small
        >{{ item.requestedAt.replace('T', ' ').slice(0, 19) }} {{ item.reason }}
        {{ item.invalidReason }}</small
      >
    </div>
  </div>
  <p role="alert" class="warning" v-if="error">{{ error }}</p>
</template>
