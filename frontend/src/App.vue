<script setup lang="ts">
import { onUnmounted, ref, shallowRef } from 'vue'
import { KeyRound, X } from '@lucide/vue'
import { client, type Client, explain } from './api'
import type { Workspace } from './protocol'
import Desk from './Desk.vue'

const api = shallowRef<Client>()
const info = ref<Workspace>()
const version = ref(0),
  dark = ref(false),
  keyOpen = ref(false),
  draft = ref(''),
  error = ref(''),
  busy = ref(false)
let pending: Client | undefined

function closeKey() {
  pending?.close()
  pending = undefined
  draft.value = ''
  busy.value = false
  keyOpen.value = false
  error.value = ''
}
function reset(message = '') {
  closeKey()
  api.value?.close()
  api.value = undefined
  info.value = undefined
  version.value++
  error.value = message
  keyOpen.value = !!message
}
async function connect() {
  if (!draft.value.trim() || busy.value) return
  const value = draft.value.trim()
  if (!/^[!-~]+$/.test(value)) {
    error.value = '个人密钥格式无效。'
    return
  }
  reset()
  busy.value = true
  keyOpen.value = true
  const next = client(value, () => {
    if (next === api.value || next === pending) reset('个人密钥无效或已失效，请重新填写。')
  })
  pending = next
  try {
    const workspace = await next.request<Workspace>('workbench')
    if (next !== pending) return
    pending = undefined
    api.value = next
    info.value = workspace
    closeKey()
    version.value++
  } catch (e) {
    if (pending === next) {
      closeKey()
      keyOpen.value = true
      error.value = explain(e)
    }
  }
}
function leave() {
  reset()
}
window.addEventListener('pagehide', leave)
onUnmounted(() => {
  window.removeEventListener('pagehide', leave)
  leave()
})
</script>

<template>
  <div :class="{ dark }" class="app" @keydown.esc="closeKey">
    <Desk
      :key="version"
      :api="api"
      :info="info"
      :dark="dark"
      @key="keyOpen = true"
      @clear="leave"
      @theme="dark = !dark"
    />
    <div v-if="keyOpen" class="veil" @click.self="closeKey">
      <section class="modal compact" role="dialog" aria-label="个人密钥">
        <header>
          <KeyRound />个人密钥<button class="icon ml-auto" aria-label="关闭" @click="closeKey">
            <X />
          </button>
        </header>
        <p class="muted">通过 X-API-Key 访问本人的会话。密钥仅在当前页面有效，刷新后清除。</p>
        <input
          v-model="draft"
          type="password"
          placeholder="输入个人密钥"
          aria-label="个人密钥"
          autocomplete="off"
          :disabled="busy"
          @keydown.enter="connect"
          :ref="(el) => (el as HTMLInputElement)?.focus()"
        />
        <p v-if="error" role="alert" class="warning">{{ error }}</p>
        <footer>
          <button @click="closeKey">取消</button
          ><button class="primary" :disabled="busy || !draft.trim()" @click="connect">应用密钥</button>
        </footer>
      </section>
    </div>
  </div>
</template>
