<script setup lang="ts">
import { computed, ref } from 'vue'
import { renderAnswer } from './markdown'

const props = defineProps<{ text: string }>()
const status = ref('')
const html = computed(() => {
  const template = document.createElement('template')
  template.innerHTML = renderAnswer(props.text)
  for (const block of template.content.querySelectorAll('pre')) {
    const copy = document.createElement('button')
    copy.type = 'button'
    copy.textContent = '复制代码'
    block.prepend(copy)
  }
  return template.innerHTML
})
async function copy(event: MouseEvent) {
  const target = event.target
  if (!(target instanceof HTMLButtonElement)) return
  const code = target.parentElement?.querySelector('code')
  if (!code) return
  try {
    await navigator.clipboard.writeText(code.textContent || '')
    target.textContent = '已复制'
    setTimeout(() => (target.textContent = '复制代码'), 1500)
  } catch {
    status.value = '请选中代码手动复制。'
  }
}
</script>

<template>
  <div class="answer" v-html="html" @click="copy"></div>
  <small v-if="status">{{ status }}</small>
</template>
