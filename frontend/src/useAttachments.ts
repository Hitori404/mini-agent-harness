import { ref, watch, onUnmounted, type Ref } from 'vue'
import { explain, type Client } from './api'
import type { Attachment, MessageOptions } from './protocol'

type Target = { name: string; revision: number; images: boolean; files: boolean; python: boolean }
type Pending = { key: string; name: string; progress: number; stop: AbortController }

export function useAttachments(
  api: Client | undefined,
  session: Ref<string>,
  options: Ref<MessageOptions>,
  error: Ref<string>,
) {
  const pending = ref<Pending[]>([])
  const items = ref<Attachment[]>([])
  const bound = ref<Attachment[]>([])
  const target = ref<Target>()
  const picker = ref<HTMLInputElement>()
  const path = 'workbench/attachments'
  let generation = 0
  function clear() {
    generation++
    for (const item of pending.value) item.stop.abort()
    items.value = []
    bound.value = []
    pending.value = []
    target.value = undefined
  }
  async function model() {
    if (!api) return
    const gen = generation
    try {
      const response = await api.request<Target>(path + '/model')
      if (gen === generation) target.value = response
    } catch (e) {
      error.value = explain(e)
    }
  }
  async function refreshFiles() {
    if (!api || !session.value) return
    const gen = generation
    try {
      const files = await api.request<Attachment[]>(path + '/' + session.value + '/versions')
      if (generation === gen) {
        bound.value = files
        items.value = files.concat(
          items.value.filter(
            (item) => options.value.files.includes(item.id) && !files.some((file) => file.id === item.id),
          ),
        )
      }
    } catch (e) {
      if (gen === generation) error.value = explain(e)
    }
  }
  function pick(files?: FileList | null) {
    if (!api || !files?.length) return
    error.value = ''
    if (!options.value.files.length) void model()
    for (const file of Array.from(files)) {
      if (pending.value.length + options.value.files.length >= 5) {
        error.value = '每条消息最多选择 5 个文件。'
        break
      }
      if (file.size > 10_000_000) {
        error.value = '每个文件最多 10,000,000 字节。'
        continue
      }
      const stop = new AbortController()
      const key = crypto.randomUUID()
      pending.value.push({ key, name: file.name, progress: 0, stop })
      api
        .upload(file, stop.signal, (progress) => {
          const item = pending.value.find((row) => row.key === key)
          if (item) item.progress = progress
        })
        .then((item) => {
          if (stop.signal.aborted) return
          items.value.push(item)
          options.value.files.push(item.id)
        })
        .catch((e) => {
          if (!stop.signal.aborted) error.value = explain(e)
        })
        .finally(() => {
          pending.value = pending.value.filter((row) => row.key !== key)
        })
    }
    if (picker.value) picker.value.value = ''
  }
  function attach(id: string) {
    if (options.value.files.includes(id)) return
    if (options.value.files.length + pending.value.length >= 5) {
      error.value = '每条消息最多选择 5 个文件。'
      return
    }
    options.value.files.push(id)
    void model()
  }
  async function download(item: Attachment) {
    try {
      await api?.download(path + '/' + session.value + '/versions/' + item.id, item.name)
    } catch (e) {
      error.value = explain(e)
    }
  }
  watch(
    session,
    () => {
      clear()
      void refreshFiles()
    },
    { immediate: true },
  )
  watch(options, (choice) => {
    if (choice.files.length) void model()
  })
  watch([() => target.value?.revision, () => options.value.files.length, options], ([revision, count]) => {
    options.value.modelRevision = count ? revision : undefined
  })
  onUnmounted(clear)
  return { pending, items, bound, target, picker, pick, attach, download, refreshFiles, model }
}
