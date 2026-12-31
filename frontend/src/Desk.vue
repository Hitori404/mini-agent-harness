<script setup lang="ts">
import { computed, defineAsyncComponent, nextTick, onMounted, onUnmounted, ref, watch } from 'vue'
import {
  Paperclip,
  PanelLeft,
  PanelRight,
  SquarePen,
  Search,
  Archive,
  ArchiveRestore,
  Pin,
  SlidersHorizontal,
  KeyRound,
  MessageSquare,
  Ellipsis,
  ArrowUp,
  Terminal,
  BrainCircuit,
  Activity,
  Clock3,
  ChevronDown,
  ChevronRight,
  Check,
  Files,
  BookOpen,
  CodeXml,
  PencilLine,
  Sun,
  Moon,
  X,
  Command,
  PinOff,
  ChevronUp,
  CircleAlert,
} from '@lucide/vue'
import type { Client } from './api'
import { statusText, type Session, type Task, type Workspace } from './protocol'
import Mark from './Mark.vue'
import LiveAnswer from './LiveAnswer.vue'
import Notebook from './Notebook.vue'
import FilesPanel from './FilesPanel.vue'
import TaskActions from './TaskActions.vue'
import Details from './Details.vue'
import Settings from './Settings.vue'
import { useAttachments } from './useAttachments'
import type { Message } from './protocol'
import { useDesk } from './useDesk'
const Answer = defineAsyncComponent(() => import('./Answer.vue'))
const props = defineProps<{ api?: Client; info?: Workspace; dark: boolean }>()
const emit = defineEmits<{ key: []; clear: []; theme: [] }>()
const {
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
} = useDesk(props.api)
const { pending, items, bound, target, picker, pick, attach, download, refreshFiles, model } =
  useAttachments(props.api, current, choices, error)
// 队首受理后即可订阅，避免首片等到下一次会话轮询。后续排队项不提前占用连接。
const head = computed(() =>
  messages.value.find((m) => ['RUNNING', 'PENDING', 'WAITING_APPROVAL', 'UNKNOWN'].includes(m.task.status)),
)
const blocked = computed(
  () =>
    sending.value ||
    !!lost.value ||
    !!pending.value.length ||
    (choices.value.files.length > 0 && choices.value.modelRevision === undefined),
)
function repeat(m: Message) {
  if (!m.options?.files.length && !m.options?.services.length && !m.options?.python) {
    void send(m)
    return
  }
  if (blocked.value || m.task.status === 'UNKNOWN') return
  if (!confirm('将原消息与附件放回输入框。请重新核对工具范围，重复执行可能产生外部影响。')) return
  draft.value = m.message
  skill.value = m.skill || ''
  choices.value = {
    budget: m.options.budget,
    services: [],
    files: [...m.options.files],
    memory: false,
    python: false,
  }
  void model()
  void refreshFiles()
}
let following = true
function onScroll() {
  const box = feed.value
  if (box) following = box.scrollHeight - box.clientHeight - box.scrollTop < 48
}
async function follow() {
  if (!following) return
  await nextTick()
  if (following && feed.value) feed.value.scrollTop = feed.value.scrollHeight
}
watch(current, () => {
  following = true
})
const left = ref(true),
  right = ref(true),
  tab = ref('执行详情'),
  settings = ref(false),
  menu = ref(''),
  skills = ref(false)
const choosing = ref(false)
watch([current, sending], () => {
  choosing.value = false
})
const input = ref<HTMLTextAreaElement>(),
  searchInput = ref<HTMLInputElement>()
const starters = [
  { label: '制定计划', icon: BookOpen, text: '请帮我制定一份本周学习计划，按天列出目标与练习。' },
  { label: '分析代码', icon: CodeXml, text: '请帮我审查下面的代码，并给出改进建议：\n' },
  { label: '整理笔记', icon: Files, text: '请提取下面笔记的要点和待办事项：\n' },
]
const groups = computed(() => {
  const now = new Date()
  now.setHours(0, 0, 0, 0)
  const grouped: Record<string, Session[]> = { 已置顶: [], 今天: [], 昨天: [], '近 7 天': [], 更早: [] }
  for (const s of sessions.value) {
    if (s.archived !== archive.value) continue
    const days = (now.getTime() - new Date(s.activeAt).getTime()) / 86400000
    const label = s.pinned
      ? '已置顶'
      : days <= 0
        ? '今天'
        : days <= 1
          ? '昨天'
          : days <= 6
            ? '近 7 天'
            : '更早'
    grouped[label].push(s)
  }
  return Object.entries(grouped).filter(([, items]) => items.length)
})
const slash = computed(() => /^\/[^\s/]*$/.test(draft.value))
const options = computed(() =>
  (props.info?.skills || []).filter(
    (name) => !slash.value || name.toLowerCase().startsWith(draft.value.slice(1).toLowerCase()),
  ),
)
const rowTitle = computed(() => active.value?.title || '新会话')
function closeMenus() {
  menu.value = ''
  skills.value = false
}
function newSession() {
  open('')
  nextTick(() => input.value?.focus())
}
function toggleArchive() {
  archive.value = !archive.value
  query.value = ''
}
function startDraft(text: string) {
  draft.value = text
  input.value?.focus()
}
function showDetails(id: string) {
  selected.value = id
  right.value = true
  tab.value = '执行详情'
}
function complete(task: Task) {
  if (focus.value?.task.taskId === task.taskId) focus.value.task = task
  void refreshFiles()
  void sync()
}
function requestKey() {
  settings.value = false
  emit('key')
}
function openPending(id: string) {
  settings.value = false
  open(id)
}
function choose(name: string) {
  skill.value = name
  if (slash.value) draft.value = ''
  skills.value = false
  input.value?.focus()
}
function rename(s: Session) {
  const title = prompt('重命名会话', s.title)?.trim()
  if (title && title !== s.title) void edit(s.sessionId, { title })
  menu.value = ''
}
function closeSettings() {
  settings.value = false
  void loadServices()
}
function chooseTools() {
  choosing.value = !choosing.value
  skills.value = false
  if (choosing.value) {
    void loadServices()
    void model()
  }
}
function submit() {
  if (!props.api) {
    emit('key')
    return
  }
  if (skills.value && slash.value && options.value.length) {
    choose(options.value[0])
    return
  }
  skills.value = false
  if (!blocked.value) void send()
}
function shortcut(e: KeyboardEvent) {
  if (e.key === 'Escape') {
    settings.value = skills.value = false
    menu.value = ''
    return
  }
  if (settings.value || document.querySelector('[role=dialog]')) return
  if ((e.ctrlKey || e.metaKey) && e.key.toLowerCase() === 'k') {
    e.preventDefault()
    left.value = true
    nextTick(() => searchInput.value?.focus())
  }
  if ((e.ctrlKey || e.metaKey) && e.shiftKey && e.key.toLowerCase() === 'o') {
    e.preventDefault()
    newSession()
  }
}
watch(draft, () => {
  skills.value = slash.value
})
watch(current, () => {
  skills.value = false
  menu.value = ''
  tab.value = '执行详情'
})
onMounted(() => window.addEventListener('keydown', shortcut))
onUnmounted(() => window.removeEventListener('keydown', shortcut))
</script>

<template>
  <main @click="closeMenus">
    <aside v-show="left" class="sidebar">
      <header class="brand">
        <Mark />Mini Agent<button class="icon ml-auto" aria-label="折叠会话栏" @click="left = false">
          <PanelLeft />
        </button>
      </header>
      <div class="nav-buttons">
        <button class="new" :disabled="sending" aria-keyshortcuts="Control+Shift+O" @click="newSession">
          <SquarePen />新建会话<kbd class="ml-auto" aria-hidden="true">Ctrl ⇧ O</kbd>
        </button>
        <label class="search"
          ><Search /><input
            ref="searchInput"
            placeholder="搜索会话和消息"
            v-model="query"
            maxlength="256"
          />
          <button v-if="query" class="icon" aria-label="清空搜索" @click="query = ''"><X /></button
          ><kbd v-else>Ctrl K</kbd></label
        >
      </div>
      <nav>
        <template v-if="query.trim()">
          <h4>搜索结果</h4>
          <button v-for="(hit, i) in results" :key="i" class="hit" @click="open(hit.sessionId, hit.taskId)">
            <small
              >{{ hit.taskId ? '消息' : '标题' }} ·
              {{ sessions.find((s) => s.sessionId === hit.sessionId)?.title }}</small
            >
            <span>{{ hit.excerpt }}</span>
          </button>
          <p v-if="!results.length" class="empty-note">未找到匹配的会话或消息</p>
        </template>
        <template v-else>
          <button v-if="archive" @click="archive = false">← 返回会话列表</button>
          <template v-for="[label, items] in groups" :key="label">
            <h4>{{ label }}</h4>
            <div
              v-for="s in items"
              :key="s.sessionId"
              class="session"
              :class="{ active: s.sessionId === current }"
            >
              <button class="switch" :title="s.title" @click="open(s.sessionId)">
                <component :is="s.pinned ? Pin : MessageSquare" /><span class="truncate">{{
                  s.title
                }}</span>
                <i
                  v-if="s.pending"
                  class="dot"
                  :class="{ attention: s.attention }"
                  :title="s.attention ? statusText({ status: s.attention }) : '任务未结束'"
                />
              </button>
              <button
                class="icon extra"
                aria-label="会话操作"
                @click.stop="menu = menu === s.sessionId ? '' : s.sessionId"
              >
                <Ellipsis />
              </button>
              <div class="menu" v-if="menu === s.sessionId">
                <button @click="rename(s)"><PencilLine />重命名</button>
                <button @click="edit(s.sessionId, { pinned: !s.pinned })">
                  <component :is="s.pinned ? PinOff : Pin" />{{ s.pinned ? '取消置顶' : '置顶' }}
                </button>
                <button @click="edit(s.sessionId, { archived: !s.archived })">
                  <component :is="s.archived ? ArchiveRestore : Archive" />{{
                    s.archived ? '恢复' : '归档'
                  }}
                </button>
              </div>
            </div>
          </template>
          <div v-if="!groups.length" class="empty-nav">
            <MessageSquare /><span>{{ archive ? '暂无归档会话' : '暂无会话' }}</span
            ><small>{{ archive ? '归档后可在这里恢复' : '发送第一条消息后显示在这里' }}</small>
          </div>
        </template>
      </nav>
      <div class="sidebar-footer">
        <button @click="toggleArchive" :class="{ active: archive }">
          <Archive />已归档<span class="ml-auto">{{ sessions.filter((s) => s.archived).length }}</span>
        </button>
        <button @click="settings = true"><SlidersHorizontal />设置<ChevronRight class="ml-auto" /></button>
      </div>
    </aside>

    <section class="center">
      <header class="bar">
        <button v-if="!left" class="icon" aria-label="展开会话栏" @click="left = true">
          <PanelLeft />
        </button>
        <button v-if="!left" class="icon" aria-label="设置" @click="settings = true">
          <SlidersHorizontal />
        </button>
        <span class="truncate">{{ rowTitle }}</span>
        <span class="ml-auto"></span>
        <button class="credential" @click="emit('key')" aria-label="个人密钥">
          <i v-if="info" class="dot" /><KeyRound v-else />{{ info?.caller || '个人密钥' }}
        </button>
        <button class="icon" aria-label="切换主题" @click="emit('theme')">
          <component :is="dark ? Sun : Moon" />
        </button>
        <button class="icon" :aria-label="right ? '折叠详情栏' : '展开详情栏'" @click="right = !right">
          <PanelRight />
        </button>
      </header>

      <div class="feed" ref="feed" @scroll="onScroll">
        <div v-if="!current" class="welcome">
          <div class="illustration">
            <svg viewBox="0 0 240 116" fill="none" aria-hidden="true">
              <path
                d="m12 83 96-53q12-7 24 0l96 53M12 54l96 53q12 7 24 0l96-53"
                stroke="currentColor"
                opacity=".27"
                stroke-dasharray="3 5"
              />
              <path d="m120 49 48 26v7l-48 26-48-26v-7z" fill="var(--soft)" stroke="currentColor" />
              <path d="m72 75 48 26 48-26m-48 26v7" stroke="currentColor" />
              <path d="m120 31 48 26v7l-48 26-48-26v-7z" fill="var(--tint)" stroke="currentColor" />
              <path d="m72 57 48 26 48-26m-48 26v7" stroke="currentColor" />
              <path
                d="m120 10 48 26v8l-48 26-48-26v-8z"
                fill="var(--accent-strong)"
                stroke="var(--accent-strong)"
              />
              <path d="m120 10 48 26-48 26-48-26z" fill="var(--accent)" />
              <path
                d="m108 30 10 6-10 6m12 1h13"
                stroke="white"
                stroke-width="3.5"
                stroke-linejoin="round"
                stroke-linecap="round"
              />
              <path
                d="M54 20v16m-8-8h16m125 38v12m-6-6h12"
                stroke="currentColor"
                stroke-width="2"
                stroke-linecap="round"
              />
              <circle cx="185" cy="24" r="3" stroke="currentColor" />
              <circle cx="50" cy="77" r="2.5" fill="currentColor" />
            </svg>
          </div>
          <h1>今天想做点什么？</h1>
          <p>描述一个任务，或输入 <kbd>/</kbd> 选择技能</p>
          <div class="starters">
            <button v-for="item in starters" :key="item.label" @click="startDraft(item.text)">
              <component :is="item.icon" />{{ item.label }}
            </button>
          </div>
        </div>
        <div v-else class="thread">
          <p v-if="loading" class="muted">正在读取对话…</p>
          <article
            v-for="m in messages"
            :id="'task-' + m.task.taskId"
            :key="m.task.taskId"
            :class="{ selected: selected === m.task.taskId }"
            @click="selected = m.task.taskId"
            @keydown.enter.self="selected = m.task.taskId"
            tabindex="0"
          >
            <div class="bubble">
              <small v-if="m.skill">/{{ m.skill }}</small
              >{{ m.message }}
              <button
                v-for="file in items.filter((f) => m.options?.files.includes(f.id))"
                :key="file.id"
                class="attachment"
                @click="download(file)"
              >
                <Paperclip />{{ file.name }} · {{ file.id.slice(0, 6) }}
              </button>
            </div>
            <div class="agent-title">
              <Mark />Mini Agent
              <button class="badge" :data-state="m.task.status" @click="showDetails(m.task.taskId)">
                {{ statusText(m.task) }} · #{{ m.task.sequenceNo }}
              </button>
            </div>
            <template v-for="(item, i) in m.activity" :key="i">
              <details v-if="item.note" class="step-note">
                <summary>中间说明</summary>
                {{ item.note }}
              </details>
              <div v-if="item.tool" class="tool-card">
                <Terminal /> <code>{{ item.tool }}</code> · {{ statusText(item) }}
                <small v-if="item.durationMs != null">{{ item.durationMs }} ms</small>
              </div>
            </template>
            <Answer
              v-if="m.task.reply || m.task.partialReply"
              :text="m.task.reply || m.task.partialReply || ''"
            />
            <LiveAnswer
              v-else-if="
                api && head === m && ['PENDING', 'RUNNING'].includes(m.task.status) && !m.task.stopRequested
              "
              :api="api"
              :id="m.task.taskId"
              @grow="follow"
              @refresh="sync"
            />
            <button
              v-for="item in items.filter((f) => f.task === m.task.taskId)"
              :key="item.id"
              class="attachment"
              @click="download(item)"
            >
              下载 {{ item.name }} · {{ item.id.slice(0, 6) }}
            </button>
            <p v-if="m.task.error" class="warning">{{ m.task.error }}</p>
            <p v-if="m.task.status === 'PENDING'" class="muted">
              {{ m.task.retryCount ? '等待下一次尝试' : '正在等待调度，前序任务结束后继续。' }}
            </p>
            <div v-if="m.task.status === 'RUNNING'" class="working"><i /><i /><i /></div>
            <TaskActions
              v-if="api"
              :api="api"
              :row="m"
              :resolution-enabled="!!info?.resolutionEnabled"
              :archived="!!active?.archived"
              @repeat="repeat(m)"
              @refresh="sync"
            />
          </article>
        </div>
      </div>

      <div class="dock">
        <div v-if="error" class="alert" role="alert">
          <CircleAlert />{{ error
          }}<button class="icon ml-auto" @click="error = ''" aria-label="关闭提示"><X /></button>
        </div>
        <div v-if="lost" class="alert">
          提交响应丢失，可用原请求找回任务。<button :disabled="sending" @click="send(undefined, true)">
            同键重提
          </button>
        </div>
        <div v-if="active?.archived" class="alert">
          此会话已归档。<button @click="edit(current, { archived: false })">恢复会话</button>
        </div>
        <div
          class="composer"
          v-else
          @dragover.prevent
          @drop.prevent="!sending && !lost && pick($event.dataTransfer?.files)"
        >
          <div class="attachments" v-if="pending.length || choices.files.length">
            <button class="attachment" v-for="item in pending" :key="item.key" @click="item.stop.abort()">
              {{ item.name }} · {{ item.progress }}% 取消
            </button>
            <button
              class="attachment"
              v-for="id in choices.files"
              :key="id"
              :disabled="!!lost || sending"
              @click="choices.files = choices.files.filter((f) => f !== id)"
            >
              {{ items.find((f) => f.id === id)?.name }} · {{ id.slice(0, 6) }}<X />
            </button>
            <small v-if="target">发送后将完整原件交给 {{ target.name }}</small>
            <button v-else @click="model">重新读取模型</button>
          </div>
          <textarea
            ref="input"
            rows="2"
            placeholder="输入消息，按 / 选择技能…"
            v-model="draft"
            :disabled="sending || !!lost"
            @keydown.enter.exact="
              (e) => {
                if (!e.isComposing) {
                  e.preventDefault()
                  submit()
                }
              }
            "
          />
          <div class="between">
            <input
              hidden
              type="file"
              multiple
              ref="picker"
              aria-label="上传原件"
              @change="pick(picker?.files)"
            />
            <button
              v-if="api"
              :disabled="!!lost || sending"
              class="icon"
              aria-label="添加附件"
              @click="picker?.click()"
            >
              <Paperclip />
            </button>
            <div class="relative" @click.stop>
              <button class="skill" :class="{ active: skill }" @click="skills = !skills">
                <Command />{{ skill || '技能' }}<component :is="skills ? ChevronUp : ChevronDown" />
              </button>
              <div class="menu skills" v-if="skills">
                <h4>为本条消息选择技能</h4>
                <button @click="choose('')">不使用技能<Check v-if="!skill" class="ml-auto" /></button>
                <button v-for="s in options" :key="s" @click="choose(s)">
                  <Terminal />{{ s }}<Check v-if="skill === s" class="ml-auto" />
                </button>
                <small v-if="!options.length">{{ api ? '暂无匹配的技能' : '填写个人密钥后可用' }}</small>
              </div>
            </div>
            <div v-if="api" class="relative" @click.stop>
              <button class="skill" :disabled="!!lost || sending" @click="chooseTools">
                {{ { QUICK: '快速', STANDARD: '标准', COMPLEX: '复杂' }[choices.budget] }}
                · 工具{{ choices.services.length ? ' (' + choices.services.length + ')' : '' }}
                <component :is="choosing ? ChevronUp : ChevronDown" />
              </button>
              <div class="menu skills scope" v-if="choosing">
                <h4>仅对本条消息生效</h4>
                <label
                  >执行预算
                  <select v-model="choices.budget" aria-label="执行预算">
                    <option value="QUICK">快速 · 8 轮</option>
                    <option value="STANDARD">标准 · 16 轮</option>
                    <option value="COMPLEX">复杂 · 32 轮</option>
                  </select>
                </label>
                <label><input type="checkbox" v-model="choices.memory" />召回个人记忆</label>
                <label v-if="target?.python"
                  ><input type="checkbox" v-model="choices.python" />离线 Python 分析</label
                >
                <label v-for="item in services" :key="item.revision">
                  <input type="checkbox" v-model="choices.services" :value="item.revision" />
                  {{ item.name }} <small>{{ item.kind }}</small>
                </label>
                <small>时间与会话文本可读，写入与外部调用需逐次批准。</small>
                <button @click="choosing = false">完成选择</button>
              </div>
            </div>
            <span class="key-hint ml-auto">Shift + Enter 换行</span>
            <button class="send" aria-label="发送消息" @click="submit" :disabled="!draft.trim() || blocked">
              <ArrowUp />
            </button>
          </div>
        </div>
        <div class="footnote">
          {{
            info ? '请核对重要信息，谨慎批准工具调用。' : '使用前请在工具栏填写个人密钥，密钥仅保留在本页。'
          }}
        </div>
      </div>
    </section>

    <aside class="inspector" v-show="right">
      <header class="tabs">
        <button
          v-for="name in ['执行详情', '会话记忆', '文件']"
          :key="name"
          @click="tab = name"
          :class="{ chosen: tab === name }"
        >
          <component :is="name === '执行详情' ? Activity : name === '文件' ? Files : BrainCircuit" />{{
            name
          }}
        </button>
      </header>
      <div class="inspector-body" v-show="tab === '执行详情'">
        <Notebook
          v-if="api && focus"
          :key="'plan-' + focus.task.taskId"
          :api="api"
          :task="focus.task.taskId"
        />
        <Details
          v-if="focus && api"
          :key="focus.task.taskId"
          :task="focus.task"
          :api="api"
          @refresh="sync"
          @complete="complete"
        />
        <div v-else class="placeholder">
          <div><Activity /></div>
          <strong>暂无执行记录</strong>
          <p>发送消息后，在这里查看执行进度、<br />工具调用和 Token 用量。</p>
        </div>
      </div>
      <div class="inspector-body" v-if="tab === '文件'">
        <FilesPanel v-if="current && api" :key="current" :api="api" :session="current" />
        <div v-if="current && api" class="details">
          <h3>附件与成果</h3>
          <button @click="refreshFiles">刷新版本</button>
          <div v-for="file in bound" :key="file.id">
            <button class="attachment" @click="download(file)">
              {{ file.name }} · {{ file.id.slice(0, 6) }}
            </button>
            <button :disabled="sending || !!lost" @click="attach(file.id)">引用</button>
          </div>
        </div>
        <p v-else class="muted">选择会话后查看文件。</p>
      </div>
      <div class="inspector-body" v-if="tab === '会话记忆'">
        <Notebook v-if="api" :api="api" />
        <div v-if="current" class="details">
          <h3><Clock3 />历史摘要</h3>
          <p class="memory">{{ summary || '暂无摘要' }}</p>
          <h3><BrainCircuit />长期记忆</h3>
          <p class="memory">{{ memory || '暂无长期记忆' }}</p>
          <p class="muted">发送以「记住：」开头的消息，任务成功后会更新这里的内容。</p>
        </div>
        <div v-else class="placeholder">
          <div><BrainCircuit /></div>
          <strong>尚未选择会话</strong>
          <p>选择会话后查看摘要和长期记忆。</p>
        </div>
      </div>
    </aside>
    <Settings
      v-if="settings"
      :api="api"
      :info="info"
      :dark="dark"
      :sessions="sessions"
      @close="closeSettings"
      @clear="emit('clear')"
      @theme="emit('theme')"
      @key="requestKey"
      @open="openPending"
    />
  </main>
</template>
