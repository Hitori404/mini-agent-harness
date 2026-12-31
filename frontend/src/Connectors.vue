<script setup lang="ts">
import { ref } from 'vue'
import type { Connector } from './protocol'
import { explain, type Client } from './api'
const props = defineProps<{ api: Client }>()
const rows = ref<Connector[]>([])
const form = ref<Connector>()
const secret = ref(''),
  allowed = ref(''),
  result = ref(''),
  pending = ref(false)
const root = 'workbench/connectors'
function discard() {
  secret.value = ''
  form.value = undefined
}
function edit(item?: Connector) {
  result.value = secret.value = ''
  form.value = item ? { ...item } : { revision: '', kind: 'MCP', name: '', enabled: true, timeoutMs: 15000 }
  allowed.value = (item?.allowed || []).join(', ')
}
async function run(action: 'load' | 'test' | 'save', item?: Connector) {
  if (pending.value) return
  pending.value = true
  result.value = ''
  try {
    if (action === 'test' && item) {
      const names = await props.api.request<string[]>(root + '/' + item.revision + '/test', {})
      result.value = '仅发现工具 · ' + (names.join('、') || '无')
    } else if (action === 'save' && form.value) {
      const { id, kind, name, timeoutMs, enabled, endpoint } = form.value
      await props.api.request(root + (id ? '/' + id : ''), {
        name,
        kind,
        timeoutMs,
        enabled,
        endpoint,
        apiKey: secret.value,
        allowed: allowed.value
          .split(/[,，\n]/)
          .map((s) => s.trim())
          .filter(Boolean),
      })
      form.value = undefined
    }
    rows.value = await props.api.request<Connector[]>(root + '?manage=true')
  } catch (e) {
    result.value = explain(e)
  } finally {
    pending.value = false
    secret.value = ''
  }
}
</script>
<template>
  <details
    class="connector-settings"
    @toggle="
      (event) => {
        if ((event.target as HTMLDetailsElement).open) run('load')
      }
    "
  >
    <summary>外部工具服务 · 逐次审批</summary>
    <template v-if="!form">
      <div class="between" v-for="item in rows" :key="item.id">
        <span>{{ item.name }} · {{ item.enabled ? '启用' : '停用' }}</span>
        <button @click="edit(item)">编辑服务</button>
        <button :disabled="pending || !item.enabled" @click="run('test', item)">测试连接</button>
      </div>
      <button @click="edit()">新增服务</button>
    </template>
    <form v-else @submit.prevent="run('save')">
      <label>服务名称<input required maxlength="80" v-model="form.name" /></label>
      <label
        >类型<select v-model="form.kind">
          <option>MCP</option>
          <option>EXA</option>
          <option>BROWSER</option>
        </select></label
      >
      <label
        >服务地址<input required type="url" v-model="form.endpoint" placeholder="https://…/mcp"
      /></label>
      <label
        >服务密钥<input
          type="password"
          autocomplete="off"
          v-model="secret"
          :placeholder="form.configured ? '同一地址留空保留密钥' : '可选'"
      /></label>
      <label
        >超时（毫秒）<input type="number" min="500" max="60000" required v-model.number="form.timeoutMs"
      /></label>
      <label>获准工具原名<input v-model="allowed" placeholder="逗号分隔，留空禁用所有工具" /></label>
      <label><input type="checkbox" v-model="form.enabled" />启用服务</label>
      <div class="between">
        <button type="button" @click="discard">放弃</button>
        <button :disabled="pending">保存服务</button>
      </div>
    </form>
    <p v-if="result" role="status">{{ result }}</p>
  </details>
</template>
