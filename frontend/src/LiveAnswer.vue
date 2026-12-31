<script setup lang="ts">
import { defineAsyncComponent, onMounted, onUnmounted, ref } from 'vue'
import type { Client } from './api'
import { answers } from './preview'

const Answer = defineAsyncComponent(() => import('./Answer.vue'))
const props = defineProps<{ api: Client; id: string }>()
const emit = defineEmits<{ grow: []; refresh: [] }>()
const connection = new AbortController()
const signal = AbortSignal.any([connection.signal, props.api.signal])
const text = ref(''),
  limited = ref(false)
let timer = 0

async function subscribe() {
  try {
    const body = await props.api.stream(props.id, 0, signal, 'stream')
    for await (const frame of answers(body, props.id)) {
      if (signal.aborted) return
      const first = !text.value && !!frame.text
      text.value = frame.text
      limited.value = frame.limited
      if (first) emit('refresh')
      emit('grow')
    }
    if (!signal.aborted) emit('refresh')
  } catch {
    // 身份切换和组件销毁同样中断读取，不复用旧游标或预览。
    if (signal.aborted) return
  }
  if (!signal.aborted) timer = window.setTimeout(subscribe, 800)
}
const host = ref<HTMLElement>()
const resize = new ResizeObserver(() => emit('grow'))
onMounted(() => {
  if (host.value) resize.observe(host.value)
  void subscribe()
})
onUnmounted(() => {
  resize.disconnect()
  connection.abort()
  clearTimeout(timer)
})
</script>

<template>
  <div ref="host"><Answer v-if="text" :text="text" /></div>
  <p v-if="limited" class="muted">已达到预览上限，任务结束后可查看完整答复。</p>
</template>
