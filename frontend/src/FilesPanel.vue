<script setup lang="ts">
import { ref, onMounted, nextTick } from 'vue'
import { Download, RefreshCw } from '@lucide/vue'
import { type Client, explain } from './api'

const props = defineProps<{ api: Client; session: string }>()
type Hit = { path: string; line: number; excerpt: string }
const root = 'workbench/sessions/' + props.session + '/files'
const hits = ref<Hit[]>([]),
  query = ref(''),
  selected = ref<Hit>(),
  body = ref(''),
  error = ref('')
const marked = ref<HTMLElement>()
let revision = 0
async function load(hit?: Hit) {
  const token = ++revision
  error.value = ''
  selected.value = undefined
  try {
    if (!hit) {
      const result = await props.api.request<Hit[]>(root, { query: query.value })
      if (revision === token) hits.value = result
      return
    }
    const text = await props.api.request<string>(root + '/preview', { path: hit.path })
    if (token !== revision) return
    selected.value = hit
    body.value = text
    await nextTick()
    marked.value?.querySelector('mark')?.scrollIntoView({ block: 'center' })
  } catch (e) {
    if (revision === token) error.value = explain(e)
  }
}
async function save(path: string) {
  try {
    await props.api.download(root + '/download', path.split('/').at(-1)!, { path })
  } catch (e) {
    error.value = explain(e)
  }
}
onMounted(() => load())
</script>
<template>
  <section class="details">
    <form class="row" @submit.prevent="load()">
      <input v-model="query" placeholder="搜索会话文本" maxlength="256" />
      <button aria-label="查找或刷新文件"><RefreshCw /></button>
    </form>
    <p v-if="error" class="warning">{{ error }}</p>
    <p v-else-if="!hits.length" class="muted">没有匹配的会话文本</p>
    <button v-for="hit in hits" :key="hit.path + ':' + hit.line" class="hit" @click="load(hit)">
      {{ hit.path }} <small v-if="hit.line">第 {{ hit.line }} 行 · {{ hit.excerpt }}</small>
    </button>
    <div v-if="selected">
      <button @click="save(selected.path)"><Download />下载 {{ selected.path }}</button>
      <pre
        ref="marked"
        class="memory"
      ><template v-for="(line, i) of body.split(/\r\n?|\n/)" :key="i"><mark v-if="selected.line===i+1">{{ line }}</mark><template v-else>{{ line }}</template>{{ '\n' }}</template></pre>
    </div>
  </section>
</template>
