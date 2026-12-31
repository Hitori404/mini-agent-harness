<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { type Client, explain } from './api'
const props = defineProps<{ api: Client; task?: string }>()
type Preference = { id?: string; keyword: string; content: string; enabled: boolean }
type Item = { label: string; checked: boolean }
const entries = ref<Preference[]>([])
const plan = ref<Item[]>([])
const status = ref('')
const busy = ref(false)
const root = props.task ? 'workbench/plans/' + props.task : 'workbench/memory'
async function reload() {
  if (props.task) plan.value = (await props.api.request<{ items: Item[] }>(root)).items
  else entries.value = await props.api.request<Preference[]>(root)
}
async function save(entry?: Preference, remove = false) {
  if (busy.value) return
  if (entry && remove && !confirm('删除这条个人记忆？')) return
  busy.value = true
  status.value = ''
  try {
    if (!entry) await props.api.request(root, { items: plan.value })
    else if (remove) {
      if (entry.id) await props.api.request(root + '/' + entry.id + '/remove', {})
    } else {
      const { keyword, content, enabled } = entry
      await props.api.request(root + (entry.id ? '/' + entry.id : ''), { keyword, content, enabled })
    }
    await reload()
    status.value = '已保存'
  } catch (e) {
    status.value = explain(e)
  } finally {
    busy.value = false
  }
}
function move(index: number) {
  const item = plan.value.splice(index, 1)[0]
  plan.value.splice(index - 1, 0, item)
}
onMounted(() => {
  reload().catch((e) => {
    status.value = explain(e)
  })
})
</script>
<template>
  <details class="notebook">
    <summary>{{ task ? '执行计划' : '个人记忆' }}</summary>
    <template v-if="task">
      <p class="muted">手动记录进展，勾选不会调用工具。</p>
      <div class="row" v-for="(item, index) in plan" :key="index">
        <input type="checkbox" aria-label="标记进展" v-model="item.checked" />
        <input v-model="item.label" maxlength="240" aria-label="计划内容" />
        <button v-if="index" @click="move(index)">上移</button>
        <button @click="plan.splice(index, 1)">移除</button>
      </div>
      <button :disabled="plan.length >= 32" @click="plan.push({ label: '', checked: false })">
        添加步骤
      </button>
      <button :disabled="busy" @click="save()">保存计划</button>
    </template>
    <template v-else>
      <p class="muted">发送前选择召回。关键词留空的已启用条目可用于任意会话。</p>
      <form v-for="(entry, i) in entries" :key="entry.id || i" @submit.prevent="save(entry)">
        <input v-model="entry.keyword" placeholder="匹配关键词（可选）" maxlength="80" />
        <textarea required v-model="entry.content" maxlength="500" placeholder="个人偏好" />
        <label><input type="checkbox" v-model="entry.enabled" />启用</label>
        <button :disabled="busy">保存</button>
        <button type="button" :disabled="busy" @click="save(entry, true)">删除</button>
      </form>
      <button
        :disabled="entries.some((row) => !row.id)"
        @click="entries.push({ keyword: '', content: '', enabled: true })"
      >
        新增个人记忆
      </button>
    </template>
    <small role="status">{{ status }}</small>
  </details>
</template>
