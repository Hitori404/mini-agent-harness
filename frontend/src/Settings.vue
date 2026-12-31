<script setup lang="ts">
import { onMounted, onUnmounted, ref } from 'vue'
import { X, Moon, Sun, Plus, KeyRound, Unplug, SlidersHorizontal, Pencil, Cpu } from '@lucide/vue'
import { type Client, explain } from './api'
import Connectors from './Connectors.vue'
import type { Workspace, Settings, Profile, Session } from './protocol'
const props = defineProps<{ api?: Client; info?: Workspace; dark: boolean; sessions: Session[] }>()
const emit = defineEmits<{ close: []; clear: []; theme: []; key: []; open: [string] }>()
const settings = ref<Settings>(),
  error = ref(''),
  saving = ref(false)
const data = ref<Profile>(),
  secret = ref('')
const root = 'workbench/models'
let revision = 0,
  timer: number
async function load() {
  if (!props.info?.manageModels || !props.api) return
  const version = ++revision
  try {
    const result = await props.api.request<Settings>(root)
    if (revision === version) {
      settings.value = result
      if (result.busy) secret.value = ''
    }
  } catch (e) {
    error.value = explain(e)
  }
}
function cancelEdit() {
  data.value = undefined
  secret.value = ''
}
function edit(profile?: Profile) {
  error.value = secret.value = ''
  data.value = profile
    ? { ...profile }
    : {
        id: '',
        name: '',
        url: '',
        model: '',
        contextTokens: 8192,
        configured: false,
        streaming: true,
        tools: true,
        images: false,
        files: false,
      }
}
async function save(activate?: string) {
  if (saving.value || !props.api || settings.value?.busy) return
  saving.value = true
  error.value = ''
  try {
    if (activate) await props.api.request(root + '/' + activate + '/activate', {})
    else if (data.value) {
      const { id, name, url, model, contextTokens } = data.value
      await props.api.request(root + (id ? '/' + id : ''), {
        name,
        url,
        model,
        contextTokens,
        streaming: data.value.streaming,
        tools: data.value.tools,
        images: data.value.images,
        files: data.value.files,
        apiKey: secret.value,
      })
    }
    data.value = undefined
  } catch (e) {
    error.value = explain(e)
  } finally {
    secret.value = ''
    await load()
    saving.value = false
  }
}
onMounted(() => {
  void load()
  timer = window.setInterval(load, 2800)
})
onUnmounted(() => {
  clearInterval(timer)
  secret.value = ''
  revision++
})
</script>

<template>
  <div class="veil" @click.self="emit('close')">
    <section role="dialog" aria-label="设置" class="modal">
      <header>
        <SlidersHorizontal />设置<button class="icon ml-auto" aria-label="关闭设置" @click="emit('close')">
          <X />
        </button>
      </header>
      <div class="between">
        <span>界面主题</span
        ><button @click="emit('theme')">
          <component :is="dark ? Sun : Moon" />切换{{ dark ? '浅' : '深' }}色
        </button>
      </div>
      <div class="between">
        <span>个人密钥 · {{ info?.caller || '未设置' }}</span>
        <button v-if="api" @click="emit('clear')"><Unplug />清除密钥并退出</button>
        <button v-else @click="emit('key')"><KeyRound />填写个人密钥</button>
      </div>
      <Connectors v-if="api && info?.manageModels" :api="api" />
      <template v-if="settings">
        <header>
          <Cpu />模型配置<button
            v-if="!data"
            class="ml-auto"
            :disabled="saving || settings.busy"
            @click="edit()"
          >
            <Plus />新增配置
          </button>
        </header>
        <div class="warn-box" v-if="settings.busy">
          仍有未结束的任务，所有会话空闲后才可修改。
          <button
            v-for="s in sessions.filter((s) => s.pending)"
            :key="s.sessionId"
            @click="emit('open', s.sessionId)"
          >
            {{ s.title }} · {{ s.attention === 'UNKNOWN' ? '待核实' : s.attention ? '待审批' : '未结束' }}
          </button>
        </div>
        <template v-if="!data">
          <p class="muted" v-if="!settings.profiles.length">请新增并启用一套配置。</p>
          <div class="profile" v-for="p in settings.profiles" :key="p.id">
            <div class="between">
              <strong>{{ p.name }}</strong><span v-if="p.id === settings.activeId" class="badge"
                >当前使用</span
              >
              <div class="row ml-auto">
                <button v-if="p.id !== 'startup'" :disabled="saving || settings.busy" @click="edit(p)">
                  <Pencil />编辑
                </button>
                <button
                  v-if="p.id !== settings.activeId"
                  :disabled="saving || settings.busy || !p.configured"
                  @click="save(p.id)"
                >
                  切换
                </button>
              </div>
            </div>
            <div class="mono">{{ p.url }}</div>
            <small
              >{{ p.model }} · {{ p.contextTokens }} Token · 密钥{{
                p.configured ? '已配置' : '未配置'
              }}</small
            >
          </div>
        </template>
        <div v-else class="form">
          <label
            >显示名称<input
              v-model.trim="data.name"
              placeholder="日常对话"
              maxlength="80"
              :disabled="settings.busy"
          /></label>
          <label
            >模型服务 API 地址<input
              v-model.trim="data.url"
              placeholder="完整 Chat Completions 地址"
              :disabled="settings.busy"
          /></label>
          <label>模型标识<input v-model.trim="data.model" :disabled="settings.busy" /></label>
          <label
            >上下文容量（Token）<input
              v-model.number="data.contextTokens"
              type="number"
              min="1024"
              :disabled="settings.busy"
          /></label>
          <label
            >模型密钥<input
              v-model="secret"
              :disabled="settings.busy"
              autocomplete="off"
              type="password"
              :placeholder="data.id ? '服务地址未变时留空保留原密钥' : '请填写此地址的独立密钥'"
          /></label>
          <div class="row">
            <label
              ><input type="checkbox" v-model="data.streaming" :disabled="settings.busy" />流式答复</label
            >
            <label><input type="checkbox" v-model="data.tools" :disabled="settings.busy" />工具调用</label>
            <label><input type="checkbox" v-model="data.images" :disabled="settings.busy" />图片</label>
            <label><input type="checkbox" v-model="data.files" :disabled="settings.busy" />文件</label>
          </div>
          <footer>
            <button @click="cancelEdit">返回</button>
            <button
              class="primary"
              :disabled="
                saving ||
                settings.busy ||
                !data.name ||
                !data.url ||
                !data.model ||
                data.contextTokens < 1024 ||
                (!data.id && !secret)
              "
              @click="save()"
            >
              保存配置
            </button>
          </footer>
        </div>
      </template>
      <p v-if="error" role="alert" class="warning">{{ error }}</p>
    </section>
  </div>
</template>
