import { test, expect, type Page, type APIRequestContext } from '@playwright/test'
import { randomUUID } from 'node:crypto'
import {
  start,
  stop,
  url,
  personal,
  admin,
  alternate,
  other,
  original,
  calls,
  remote,
  allKeys,
  ports,
  unblock,
  sessionFile,
  writeText,
} from './application'

test.beforeAll(start)
test.afterAll(stop)
test.describe.configure({ mode: 'serial' })
const button = (page: Page, name: string) => page.getByRole('button', { name, exact: true })
async function connect(page: Page, key = personal) {
  await page.goto(url)
  await button(page, '个人密钥').click()
  await page.getByPlaceholder('输入个人密钥').fill(key)
  await button(page, '应用密钥').click()
  await expect(button(page, '个人密钥')).toContainText(key === other ? 'bob' : 'alice')
}
async function send(page: Page, text: string) {
  await page.locator('.composer textarea').fill(text)
  await button(page, '发送消息').click()
  await expect(page.locator('.bubble').last()).toContainText(text)
}
async function api(
  request: APIRequestContext,
  path: string,
  body?: unknown,
  key = personal,
  expected = 200,
  idempotency?: string,
) {
  const response = await request.fetch(url + '/agent/' + path, {
    method: body === undefined ? 'GET' : 'POST',
    data: body,
    headers: { 'X-API-Key': key, ...(idempotency ? { 'Idempotency-Key': idempotency } : {}) },
  })
  expect(response.status(), path).toBe(expected)
  const json = await response.json()
  return path.startsWith('workbench') ? json.data : json
}
const models = 'workbench/models'
async function busy(request: APIRequestContext, page: Page) {
  const settings = await api(request, models)
  expect(settings.busy).toBe(true)
  const profile = {
    url: ports[1] + '/chat',
    name: '被拒绝',
    model: 'model-b',
    contextTokens: 4096,
    apiKey: alternate,
  }
  await api(request, models, profile, personal, 409)
  await api(request, models + '/startup', profile, personal, 409)
  await api(request, models + '/startup/activate', {}, personal, 409)
  await button(page, '设置').click()
  await expect(button(page, '新增配置')).toBeDisabled()
  await expect(page.locator('.warn-box')).toContainText('所有会话空闲后才可修改')
  await button(page, '关闭设置').click()
}
async function screenshot(page: Page, name: string) {
  if (process.env.WORKBENCH_SCREENSHOTS)
    await page.screenshot({ path: test.info().outputPath(name + '.png') })
}
test('AC1、2、6、9、14 · 同址工作台与临时密钥，格式安全和失效清除', async ({ page }) => {
  const urls: string[] = []
  page.on('request', (req) => urls.push(req.url()))
  await page.goto(url)
  await expect(page.getByRole('heading', { name: '今天想做点什么？' })).toBeVisible()
  await screenshot(page, 'workspace')
  await button(page, '个人密钥').click()
  await page.getByPlaceholder('输入个人密钥').fill('invalid')
  await button(page, '应用密钥').click()
  await expect(page.getByRole('alert')).toContainText('无效')
  await connect(page)
  await button(page, '技能').click()
  await button(page, 'study').click()
  await send(page, '记住：周二复习')
  await expect(page.locator('.answer')).toContainText('处理完毕')
  expect(calls.at(-1)?.body).toContain('test-skill-body')
  await button(page, '会话记忆').click()
  await expect(page.locator('.memory').last()).toContainText('周二复习')
  await expect(button(page, '技能')).toBeVisible()
  await page.locator('.composer textarea').fill('/stu')
  await button(page, 'study').click()
  await send(page, '格式示例 <script>window.intruded=true</script>')
  await expect(page.locator('article:last-child td').last()).toHaveText('周二')
  await expect(page.locator('.katex')).toBeVisible()
  await expect(page.locator('.hljs-keyword')).toHaveText('const')
  await button(page, '复制代码').click()
  expect(await page.evaluate(() => navigator.clipboard.readText())).toContain('const x = 1')
  await button(page, '复制回答').last().click()
  expect(await page.evaluate(() => navigator.clipboard.readText())).toContain('|标题|')
  await button(page, '执行详情').click()
  await page.locator('article').first().click()
  await expect(page.locator('.details')).toContainText('任务 #1')
  await button(page, '切换主题').click()
  await expect(page.locator('.app')).toHaveClass(/dark/)
  await button(page, '折叠会话栏').click()
  await expect(page.locator('.sidebar')).toBeHidden()
  await button(page, '折叠详情栏').click()
  await expect(page.locator('.inspector')).toBeHidden()
  await button(page, '展开会话栏').click()
  await button(page, '展开详情栏').click()
  await screenshot(page, 'memory')
  await page.getByRole('button', { name: /新建会话/ }).click()
  await button(page, '会话记忆').click()
  await expect(page.locator('.inspector')).not.toContainText('周二复习')
  await page.locator('.session .switch').first().click()
  await expect(page.locator('article')).toHaveCount(2)
  expect(await page.evaluate(() => Reflect.has(window, 'intruded'))).toBe(false)
  await page.route('**/workbench/sessions', (route) => route.fulfill({ status: 401, json: {} }))
  await expect(page.getByRole('alert')).toContainText('失效')
  await expect(page.locator('article')).toHaveCount(0)
  expect(urls.some((link) => allKeys.some((k) => link.includes(k)))).toBe(false)
})

test('AC3、4、5、7、11、14 · 覆盖、排队、重新打开、批准、拒绝、归档和重发', async ({ page, request }) => {
  await connect(page)
  await send(page, '写计划原文')
  await button(page, '批准本次').click()
  await expect(page.locator('.answer')).toHaveText('处理完毕 · A')
  await send(page, '把学习计划里的周一改成周二')
  await expect(page.locator('.diff')).toContainText('周一')
  await busy(request, page)
  await send(page, '再总结一下本周计划')
  await expect(page.locator('article').last()).toContainText('排队中')
  const count = calls.length
  const cursors: string[] = []
  await page.route('**/tasks/*/events', async (route) => {
    const req = route.request()
    cursors.push(req.headers()['last-event-id'] || '')
    if (cursors.length !== 1) {
      await route.continue()
      return
    }
    // 只交付首个真实事件，随后主动断开，用原请求头核验应用发起的重连。
    const response = await fetch(req.url(), { headers: { 'X-API-Key': personal } })
    const source = response.body!.getReader()
    let text = ''
    const decoder = new TextDecoder()
    while (!text.includes('\n\n')) {
      const chunk = await source.read()
      if (chunk.done) break
      text += decoder.decode(chunk.value, { stream: true })
    }
    await source.cancel()
    await route.fulfill({ contentType: 'text/event-stream', body: text.split('\n\n')[0] + '\n\n' })
  })
  await connect(page)
  await page.locator('.switch').filter({ hasText: '写计划原文' }).click()
  await expect(page.locator('.diff')).toContainText('周二')
  await expect(page.locator('.review img')).toHaveCount(0)
  await expect(page.locator('article')).toHaveCount(3)
  expect(calls.length).toBe(count)
  await expect(page.locator('[data-event-id]').last()).toContainText('等待')
  expect(cursors).toContain('1')
  await screenshot(page, 'approval')
  const session = (await api(request, 'workbench/sessions')).find(
    (s: { title: string }) => s.title === '写计划原文',
  )
  const sessionId = session.sessionId
  const path = 'workbench/sessions/' + sessionId
  await api(request, path, { archived: true }, personal, 409)
  const before = await api(request, path)
  const taskId = before.messages[1].task.taskId
  const approval = 'tasks/' + taskId + '/approvals/' + before.messages[1].task.approvalId + '/decision'
  await button(page, '批准本次').click()
  await expect(page.locator('.answer')).toHaveCount(3)
  await api(request, approval, { decision: 'APPROVE' }, personal, 409)
  const ids = await page
    .locator('[data-event-id]')
    .evaluateAll((nodes) => nodes.map((n) => Number(n.getAttribute('data-event-id'))))
  expect(ids).toEqual(ids.map((_, i) => i + 1))
  await button(page, '审批历史').nth(1).click()
  await expect(page.locator('.history')).toContainText('已批准')
  page.once('dialog', (dialog) => dialog.dismiss())
  await button(page, '重新发送').nth(1).click()
  await expect(button(page, '发送消息')).toBeDisabled()
  await send(page, '写计划拒绝')
  await button(page, '拒绝并取消').click()
  await expect(page.locator('article').last()).toContainText('已取消')
  expect(await sessionFile(sessionId)).toBe(writeText)
  await send(page, '写计划取消')
  await expect(button(page, '批准本次')).toBeVisible()
  await button(page, '取消任务').click()
  await expect(page.locator('article').last()).toContainText('已取消')
  expect(await sessionFile(sessionId)).toBe(writeText)
  await send(page, '请求失败')
  await expect(page.locator('article').last()).toContainText('失败')
  await page.locator('.session.active .extra').click()
  page.once('dialog', (dialog) => dialog.accept('学习计划'))
  await button(page, '重命名').click()
  await expect(page.locator('.session.active')).toContainText('学习计划')
  await page.locator('.session.active .extra').click()
  await button(page, '置顶').click()
  await expect(page.locator('nav h4').first()).toContainText('已置顶')
  for (const term of ['学习计划', '再总结一下', '处理完毕']) {
    await page.getByPlaceholder('搜索会话和消息').fill(term)
    await page.locator('.hit').first().click()
    await expect(page.locator('.thread')).toBeVisible()
  }
  await page.locator('.switch').filter({ hasText: '学习计划' }).click()
  await page.locator('.session.active .extra').click()
  await button(page, '归档').click()
  await page.locator('.sidebar-footer button').first().click()
  await page.locator('.switch').filter({ hasText: '学习计划' }).click()
  await expect(page.locator('article')).toHaveCount(6)
  expect(await sessionFile(sessionId)).toBe(writeText)
  await button(page, '恢复会话').click()
  await page.locator('.switch').filter({ hasText: '学习计划' }).click()
  await send(page, '恢复后继续')
  await expect(page.locator('.answer')).toHaveCount(4)
  const history = await api(request, path)
  expect(await sessionFile(sessionId)).toBe(writeText)
  expect((await api(request, 'tasks/' + taskId + '/steps')).steps.length).toBeGreaterThan(1)
  expect(history.messages.map((m: { task: { status: string } }) => m.task.status)).toEqual([
    'SUCCEEDED',
    'SUCCEEDED',
    'SUCCEEDED',
    'CANCELLED',
    'CANCELLED',
    'FAILED',
    'SUCCEEDED',
  ])
  expect(JSON.stringify(history)).not.toMatch(/checkpoint|test-skill-body|private-placeholder/)
  for (const p of [
    path,
    path + '/destination',
    'tasks/' + taskId,
    'tasks/' + taskId + '/steps',
    'tasks/' + taskId + '/approvals',
  ])
    await api(request, p, undefined, other, 404)
  expect(await api(request, 'workbench/search', { query: '再总结一下' }, other)).toEqual([])
  await button(page, '设置').click()
  await button(page, '清除密钥并退出').click()
  await expect(page.locator('.thread')).toHaveCount(0)
})

test('AC3、4、11、12 · 丢弃受理响应，同键恢复，主动重发和忙时切换', async ({ page, request }) => {
  await connect(page)
  const keys: string[] = []
  await page.route('**/agent/tasks', async (route) => {
    keys.push(route.request().headers()['idempotency-key'])
    if (keys.length === 1) {
      await route.fetch()
      await route.abort()
    } else await route.continue()
  })
  await page.locator('.composer textarea').fill('丢弃响应')
  await button(page, '发送消息').click()
  await button(page, '同键重提').click()
  await expect(page.locator('.answer')).toHaveCount(1)
  await button(page, '重新发送').click()
  await expect(page.locator('.answer')).toHaveCount(2)
  expect(keys[0]).toBe(keys[1])
  expect(keys[2]).not.toBe(keys[0])
  await send(page, '等待释放')
  try {
    await expect.poll(() => calls.at(-1)?.body.includes('等待释放')).toBe(true)
    await busy(request, page)
    await send(page, '排队取消')
    await busy(request, page)
    await button(page, '取消任务').click()
    await expect(page.locator('article').last()).toContainText('已取消')
  } finally {
    unblock()
  }
  await expect(page.locator('.answer')).toHaveCount(3)
  await send(page, '短暂限流')
  await expect(page.locator('article').last()).toContainText('等待重试')
  await busy(request, page)
  await expect(page.locator('.answer')).toHaveCount(4)
  await expect(page.locator('.attempt')).toHaveCount(2)
})

test('AC7、8、11 · MCP 脱敏、独立核实凭据、三种决定和新尝试重新审批', async ({ page, request }) => {
  await connect(page)
  for (const mode of ['CONFIRM', 'RETRY', 'TERMINATE']) {
    const op = '丢失' + mode
    await send(page, op)
    const row = page.locator('article').last()
    await expect(row).toContainText('读取测试笔记')
    await expect(row).toContainText('[已隐藏]')
    await expect(row).not.toContainText('private-placeholder')
    await button(page, '批准本次').click()
    await button(page, '核实结果').click()
    await expect(row).toContainText('尝试 1')
    await expect(row.getByText('重新发送')).toHaveCount(0)
    await busy(request, page)
    await row.getByLabel('核实决定').selectOption(mode)
    if (mode === 'CONFIRM') {
      await page.getByPlaceholder('已核实的结果').fill('已核实外部记录')
      await page.getByPlaceholder('核实理由').fill('测试查证')
      await page.getByPlaceholder('独立核实密钥').fill(personal)
      await button(page, '提交决定').click()
      await expect(row).toContainText('核实密钥无效')
      await button(page, '核实结果').click()
      await expect(page.getByPlaceholder('独立核实密钥')).toHaveValue('')
      await page.getByPlaceholder('已核实的结果').fill('远端已执行')
    }
    await page.getByPlaceholder('核实理由').fill('模拟环境已查证')
    await page.getByPlaceholder('独立核实密钥').fill(admin)
    if (mode === 'RETRY') {
      for (const box of await row.getByRole('checkbox').all()) {
        await expect(button(page, '提交决定')).toBeDisabled()
        await box.check()
      }
    }
    await button(page, '提交决定').click()
    if (mode === 'RETRY') {
      await expect(button(page, '批准本次')).toBeVisible()
      expect(remote.filter((x) => x === op)).toHaveLength(1)
      await button(page, '批准本次').click()
    }
    await expect(row).toContainText(mode === 'TERMINATE' ? '失败' : '处理完毕')
    expect(remote.filter((x) => x === op)).toHaveLength(mode === 'RETRY' ? 2 : 1)
  }
})

test('AC10–14 · 双窗口切换、逐会话授权、旧确认失效、凭据隔离和防回显', async ({
  page,
  context,
  request,
}) => {
  const sessionId = randomUUID()
  await api(request, 'run', { sessionId, message: '记住：恢复后继续' }, personal, 200, randomUUID())
  await api(request, 'run', { sessionId: randomUUID(), message: '另一条历史' }, personal, 200, randomUUID())
  await connect(page)
  const links: string[] = []
  context.on('request', (req) => links.push(req.url()))
  const config = {
    url: ports[1] + '/chat',
    name: '第二套',
    model: 'model-b',
    contextTokens: 4096,
    apiKey: alternate,
  }
  await api(request, models, undefined, other, 403)
  await api(request, models, config, other, 403)
  await api(request, models, { ...config, apiKey: original }, personal, 400)
  await api(request, models, { ...config, name: original }, personal, 400)
  await api(request, models, { ...config, url: ports[1] + '/chat?key=invalid' }, personal, 400)
  await button(page, '设置').click()
  await button(page, '新增配置').click()
  const settings = page.getByRole('dialog')
  await settings.getByLabel('显示名称').fill(config.name)
  await settings.getByLabel('模型服务 API 地址').fill(config.url)
  await settings.getByLabel('模型标识').fill(config.model)
  await settings.getByLabel('上下文容量（Token）').fill('4096')
  await settings.getByLabel('模型密钥').fill(alternate)
  await button(page, '保存配置').click()
  await expect(page.locator('.profile').filter({ hasText: '第二套' })).toHaveCount(1)
  await page.locator('.profile').filter({ hasText: '第二套' }).getByText('编辑').click()
  await expect(settings.getByLabel('模型密钥')).toHaveValue('')
  await settings.getByLabel('显示名称').fill('备用模型')
  await button(page, '保存配置').click()
  const backup = page.locator('.profile').filter({ hasText: '备用模型' })
  await expect(backup).toHaveCount(1)
  const all = await api(request, models)
  expect(JSON.stringify(all).includes(alternate)).toBe(false)
  const id = all.profiles.find((p: { name: string }) => p.name === '备用模型').id
  await api(request, models + '/' + id, config, other, 403)
  await api(request, models + '/' + id + '/activate', {}, other, 403)
  await api(request, models + '/' + id, { ...config, url: ports[0] + '/chat', apiKey: '' }, personal, 400)
  await backup.getByText('切换').click()
  await expect(backup).toContainText('当前使用')
  await button(page, '关闭设置').click()
  const count = calls.length
  const path = 'workbench/sessions/' + sessionId
  const history = await api(request, path)
  expect(history.longMemory).toContain('恢复后继续')
  await api(request, path, { archived: true })
  await api(request, path, { archived: false })
  expect((await api(request, path)).longMemory).toEqual(history.longMemory)
  const second = await context.newPage()
  await connect(second)
  await second.locator('.switch').filter({ hasText: '记住：恢复后继续' }).click()
  await expect(second.locator('article')).toHaveCount(history.messages.length)
  const old = await api(request, path + '/destination')
  expect(old.url).toBe(config.url)
  await api(request, 'tasks', { sessionId, message: '未授权' }, personal, 409, randomUUID())
  await api(request, 'run', { sessionId, message: '未授权' }, personal, 409)
  const box = second.locator('.composer textarea')
  await box.fill('取消续聊')
  const dialog = second.waitForEvent('dialog')
  const click = button(second, '发送消息').click()
  const confirmation = await dialog
  expect(confirmation.message()).toContain(config.url)
  await confirmation.dismiss()
  await click
  expect((await api(request, path)).messages).toHaveLength(history.messages.length)
  expect(calls).toHaveLength(count)
  await button(page, '设置').click()
  await page.locator('.profile').first().getByText('切换').click()
  await expect(page.locator('.profile').first()).toContainText('当前使用')
  await api(
    request,
    'tasks',
    { sessionId, message: '旧确认', modelConfirmation: old.confirmation },
    personal,
    409,
    randomUUID(),
  )
  await backup.getByText('切换').click()
  await expect(backup).toContainText('当前使用')
  await api(
    request,
    'tasks',
    { sessionId, message: '旧确认', modelConfirmation: old.confirmation },
    personal,
    409,
    randomUUID(),
  )
  second.once('dialog', (d) => d.accept())
  await send(second, '确认续聊')
  await expect(second.locator('article').last()).toContainText('处理完毕 · B')
  expect(calls.at(-1)?.body).toContain('恢复后继续')
  expect(calls.at(-1)?.body).toContain('model-b')
  expect(calls.every((c) => c.valid)).toBe(true)
  expect((await api(request, path + '/destination')).required).toBe(false)
  const others = (await api(request, 'workbench/sessions')).filter(
    (s: SessionRow) => s.sessionId !== sessionId,
  )
  expect((await api(request, 'workbench/sessions/' + others[0].sessionId + '/destination')).required).toBe(
    true,
  )
  await send(second, '回显测试')
  await expect(second.locator('article').last()).toContainText('失败')
  for (const tab of [page, second]) {
    const storage = await tab.evaluate(() =>
      JSON.stringify([localStorage, sessionStorage, document.cookie]),
    )
    expect(allKeys.some((k) => storage.includes(k))).toBe(false)
    expect(allKeys.some((k) => links.some((link) => link.includes(k)))).toBe(false)
  }
  await second.close()
  await api(request, models + '/startup/activate', {}, personal, 200)
})
type SessionRow = { sessionId: string }

test('AC12 · 同时受理和切换只能有一方先成功', async ({ request }) => {
  const profile = await api(
    request,
    models,
    { url: ports[1] + '/chat', name: '并发验证', model: 'model-b', contextTokens: 4096, apiKey: alternate },
    personal,
    201,
  )
  await api(request, models + '/' + profile.id + '/activate', {}, personal, 200)
  const sessionId = randomUUID()
  await api(request, 'run', { sessionId, message: '并发测试原会话' }, personal, 200, randomUUID())
  const before = calls.length
  const headers = { 'X-API-Key': personal }
  const [submitted, switched] = await Promise.all([
    request.post(url + '/agent/tasks', {
      headers: { ...headers, 'Idempotency-Key': randomUUID() },
      data: { sessionId, message: '等待释放' },
    }),
    request.post(url + '/agent/workbench/models/startup/activate', { headers, data: {} }),
  ])
  try {
    if (submitted.status() === 202) {
      expect(switched.status()).toBe(409)
      await expect.poll(() => calls.length).toBe(before + 1)
      expect(calls.at(-1)?.service).toBe('B')
      expect(calls.at(-1)?.valid).toBe(true)
    } else {
      expect(submitted.status()).toBe(409)
      expect(switched.status()).toBe(200)
      expect(calls.length).toBe(before)
    }
  } finally {
    unblock()
  }
  await expect.poll(async () => (await api(request, models)).busy).toBe(false)
  await api(request, models + '/startup/activate', {}, personal, 200)
})
