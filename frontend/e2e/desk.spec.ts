import { test, expect, type Page, type APIRequestContext } from '@playwright/test'
import { randomUUID } from 'node:crypto'
import { readFile } from 'node:fs/promises'
import { answers } from '../src/preview'
import {
  start,
  restart,
  firstFragmentAt,
  stop,
  url,
  personal,
  admin,
  alternate,
  other,
  original,
  calls,
  remote,
  discoveries,
  serviceKeys,
  connections,
  allKeys,
  ports,
  unblock,
  sessionFile,
  addSessionLink,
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
    await button(page, '标准 · 工具').click()
    await page.getByLabel('启动 MCP').check()
    await button(page, '完成选择').click()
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

test('S01、S06、S07、S11 · 首段先于结束，刷新不重发，主动停止单独保存部分正文', async ({
  page,
  request,
}) => {
  const profile = await api(
    request,
    models,
    {
      url: ports[1] + '/chat',
      name: '增量',
      model: 'model-b',
      contextTokens: 8192,
      apiKey: alternate,
    },
    personal,
    201,
  )
  expect(profile.streaming).toBe(true)
  await api(request, models + '/' + profile.id + '/activate', {})
  await connect(page)
  const startCount = calls.length
  const first = '第一段😊' + '文'.repeat(496)
  try {
    const start = Date.now()
    await send(page, '增量测试一')
    const id = (await page.locator('article').last().getAttribute('id'))!.slice(5)
    const firstSafe = async () => {
      const response = await fetch(url + '/agent/tasks/' + id + '/stream', {
        headers: { 'X-API-Key': personal },
        signal: AbortSignal.timeout(15000),
      })
      for await (const frame of answers(response.body!, id)) {
        if (frame.text) {
          expect(frame.text).toBe(first)
          return Date.now()
        }
      }
      throw Error('未收到首帧')
    }
    const [safe, visible] = await Promise.all([
      firstSafe(),
      page
        .locator('.answer')
        .waitFor({ state: 'visible' })
        .then(() => Date.now()),
    ])
    await expect(page.locator('.answer')).toHaveText(first)
    const timings = {
      modelMs: firstFragmentAt - start,
      subscribedMs: safe - start,
      visibleMs: visible - start,
    }
    console.info('S01', JSON.stringify(timings))
    test.info().annotations.push({
      type: '从发送到首片、独立订阅和浏览器可见的毫秒数',
      description: JSON.stringify(timings),
    })
    const task = await api(request, 'tasks/' + id)
    expect(task.status).toBe('RUNNING')
    for (const [key, code] of [
      [other, 404],
      [admin, 401],
      ['invalid', 401],
    ] as const) {
      const reply = await request.get(url + '/agent/tasks/' + id + '/stream', {
        headers: { 'X-API-Key': key },
        timeout: 2500,
      })
      expect(reply.status()).toBe(code)
    }
    await connect(page)
    await page.locator('.switch[title="增量测试一"]').first().click()
    await expect(page.locator('.answer')).toHaveText(first)
    expect(calls.length).toBe(startCount + 1)
    unblock()
    await expect(page.locator('.answer')).toHaveText(first + '完整尾段')
    expect((await api(request, 'tasks/' + id)).reply).toBe(first + '完整尾段')
    await send(page, '增量测试二')
    const last = page.locator('article').last()
    await expect(last.locator('.answer')).toHaveText(first)
    await button(page, '停止生成').click()
    await expect(last.locator('.badge')).toContainText('已停止')
    const stopped = (await last.getAttribute('id'))!.slice(5)
    const again = await api(request, 'tasks/' + stopped + '/stop', {})
    expect(again.data.partialReply).toBe(first)
    expect(again.data.reply).toBeUndefined()
    expect(
      (await api(request, 'workbench/search', { query: '第一段' })).some(
        (hit: { taskId: string }) => hit.taskId === stopped,
      ),
    ).toBe(true)
    await button(page, '复制回答').last().click()
    expect(await page.evaluate(() => navigator.clipboard.readText())).toBe(first)
  } finally {
    unblock()
  }
  await api(request, models + '/startup/activate', {})
})

test('A02、A04、A06、A07 · 原件发送前隔离，版本下载鉴权，普通追问不重传', async ({ page, request }) => {
  const profile = await api(
    request,
    models,
    {
      url: ports[1] + '/chat',
      name: '文件模型',
      model: 'model-b',
      contextTokens: 16384,
      apiKey: alternate,
      files: true,
      images: true,
    },
    personal,
    201,
  )
  await api(request, models + '/' + profile.id + '/activate', {})
  await connect(page)
  const start = calls.length
  const data = Array.from({ length: 6 }, (_, i) => ({
    name: '同名.csv',
    mimeType: 'text/csv',
    buffer: Buffer.from('月份,销量\n五月,' + i),
  }))
  await page.getByLabel('上传原件').setInputFiles(data)
  await expect(page.locator('.attachments')).toContainText('model-b')
  await expect(page.locator('.attachments .attachment')).toHaveCount(5)
  await expect(page.locator('.attachments')).not.toContainText('取消')
  expect(calls).toHaveLength(start)
  await send(page, '文件测试')
  await expect(page.locator('article .answer')).toContainText('处理完毕')
  const parts = JSON.parse(calls.at(-1)!.body).messages.at(-1).content
  const received = parts
    .filter((part: { type: string }) => part.type === 'file')
    .map((part: { file: { file_data: string } }) => part.file.file_data.split(',')[1])
  expect(received.sort()).toEqual(
    data
      .slice(0, 5)
      .map((file) => file.buffer.toString('base64'))
      .sort(),
  )
  const task = await api(
    request,
    'tasks/' + (await page.locator('article').last().getAttribute('id'))!.slice(5),
  )
  const path = 'workbench/attachments/' + task.sessionId + '/versions'
  const files = await api(request, path)
  expect(files).toHaveLength(5)
  for (const file of files) {
    const link = url + '/agent/' + path + '/' + file.id
    const ok = await request.get(link, { headers: { 'X-API-Key': personal } })
    expect(received).toContain((await ok.body()).toString('base64'))
    expect((await request.get(link, { headers: { 'X-API-Key': other } })).status()).toBe(404)
  }
  const suffix = files[0].id.slice(0, 6)
  const save = async (area: string) => {
    const download = page.waitForEvent('download')
    await page
      .locator(area + ' .attachment')
      .filter({ hasText: suffix })
      .click()
    const result = await download
    expect(result.suggestedFilename()).toBe('同名.csv')
    return readFile(await result.path())
  }
  const card = await save('article')
  await button(page, '文件').click()
  const panel = await save('.inspector-body')
  expect(card.equals(panel)).toBe(true)
  expect(received).toContain(card.toString('base64'))
  await send(page, '普通追问')
  await expect(page.locator('article').last().locator('.answer')).toContainText('处理完毕')
  expect(calls.at(-1)!.body).not.toContain('base64,')
  await api(request, models + '/startup/activate', {})
})

test('M01、M02、M04 · 管理鉴权、目录测试与撤权', async ({ request }) => {
  const path = 'workbench/connectors'
  const config = {
    name: '独立测试',
    endpoint: ports[0] + '/mcp',
    kind: 'MCP',
    timeoutMs: 3000,
    apiKey: randomUUID(),
    enabled: true,
    allowed: ['note.read'],
  }
  const count = remote.length
  await api(request, path, config, other, 403)
  const item = await api(request, path, config, personal, 201)
  expect(await api(request, path + '/' + item.revision + '/test', {})).toEqual(['note.read'])
  expect(remote).toHaveLength(count)
  expect(JSON.stringify(await api(request, path + '?manage=true'))).not.toContain(config.apiKey)
  expect(JSON.stringify(await api(request, path, undefined, other))).not.toContain('/mcp')
  await api(
    request,
    path + '/' + item.id,
    { ...config, endpoint: ports[1] + '/mcp', apiKey: '' },
    personal,
    400,
  )
  await api(request, path + '/' + item.id, { ...config, apiKey: '', enabled: false })
  expect(JSON.stringify(await api(request, path))).not.toContain(item.revision)
  await api(
    request,
    'tasks',
    { sessionId: randomUUID(), message: '拒绝旧版本', options: { services: [item.revision] } },
    personal,
    400,
    randomUUID(),
  )
})

test('R01–R03 · 跨会话个人记忆按消息召回，手动计划不派发', async ({ request }) => {
  const path = 'workbench/memory'
  const item = { keyword: '偏好', content: '合成偏好橘子', enabled: true }
  const id = await api(request, path, item, personal, 201)
  await api(request, path + '/' + id, item, other, 404)
  const ask = async (memory: boolean, expected: boolean, user = personal) => {
    const key = randomUUID()
    const body = { sessionId: randomUUID(), message: '偏好测试', options: { memory } }
    const task = await api(request, 'tasks', body, user, 202, key)
    await expect
      .poll(async () => (await api(request, 'tasks/' + task.taskId, undefined, user)).status)
      .toBe('SUCCEEDED')
    expect(calls.at(-1)?.body.includes(item.content)).toBe(expected)
    expect((await api(request, 'tasks', body, user, 200, key)).taskId).toBe(task.taskId)
    await api(request, 'tasks', { ...body, options: { memory, budget: 'QUICK' } }, user, 409, key)
    return task.taskId
  }
  const task = await ask(true, true)
  item.content = '修改后的合成偏好'
  await api(request, path + '/' + id, item)
  await ask(true, true)
  expect(calls.at(-1)?.body).not.toContain('合成偏好橘子')
  await ask(false, false)
  await ask(true, false, other)
  await api(request, path + '/' + id, { ...item, enabled: false })
  await ask(true, false)
  await api(request, path + '/' + id + '/remove', {})
  expect(await api(request, path)).toEqual([])
  const count = calls.length
  const plan = 'workbench/plans/' + task
  const items = [
    { label: '复查原文', checked: true },
    { label: '校对', checked: false },
  ]
  await api(request, plan, { items })
  await api(request, plan, { items: [...items].reverse() })
  expect((await api(request, plan)).items).toEqual([...items].reverse())
  await api(request, plan, undefined, other, 404)
  expect(calls).toHaveLength(count)
})

test('C05 · 真实离线分析审批、成果与停止', async ({ page, request }) => {
  test.skip(process.env.AGENT_TEST_SANDBOX !== 'true', '需要独立 OpenSandbox 及合成工作簿')
  test.setTimeout(240000)
  const input = Buffer.from(process.env.AGENT_TEST_SALES || '', 'base64')
  expect(input.length).toBeGreaterThan(1000)
  const profile = await api(
    request,
    models,
    {
      url: ports[1] + '/chat',
      name: '离线测试',
      model: 'model-b',
      contextTokens: 32768,
      apiKey: alternate,
      files: true,
      tools: true,
      streaming: true,
    },
    personal,
    201,
  )
  await api(request, models + '/' + profile.id + '/activate', {})
  for (const message of ['权限检查-关闭', '权限检查-伪造输入', '权限检查-越界']) {
    const task = await api(
      request,
      'tasks',
      { message, sessionId: randomUUID(), options: { python: message !== '权限检查-关闭' } },
      personal,
      202,
      randomUUID(),
    )
    const path = 'tasks/' + task.taskId
    await waitStatus(request, path, 'FAILED')
    expect(
      (await api(request, path + '/steps')).steps.map((s: { stepType: string }) => s.stepType),
    ).toEqual(['MODEL'])
  }
  await connect(page)
  async function submit() {
    await page
      .getByLabel('上传原件')
      .setInputFiles({ name: 'sales.xlsx', mimeType: 'application/octet-stream', buffer: input })
    await expect(page.locator('.attachments')).not.toContainText('取消')
    await button(page, '标准 · 工具').click()
    await page.getByLabel('离线 Python 分析').check()
    await button(page, '完成选择').click()
    await send(page, '月报分析')
    await expect(page.locator('article').last()).toContainText('pd.read_excel', { timeout: 40000 })
    expect(calls.at(-1)?.body).toContain(input.toString('base64'))
  }
  await submit()
  await button(page, '拒绝并取消').click()
  await expect(page.locator('article').last().locator('.badge')).toContainText('取消')
  const firstId = (await page.locator('article').last().getAttribute('id'))!.slice(5)
  const task = await api(request, 'tasks/' + firstId)
  const path = 'workbench/attachments/' + task.sessionId + '/versions'
  expect(await api(request, path)).toHaveLength(1)
  try {
    await submit()
    const secondId = (await page.locator('article').last().getAttribute('id'))!.slice(5)
    const approval = (await api(request, 'tasks/' + secondId)).approvalId
    await button(page, '批准本次').click()
    const row = page.locator('article').last()
    await expect(row.locator('.answer')).toHaveText('一月 15，二月 17。', { timeout: 85000 })
    await button(page, '停止生成').click()
    await expect(row.locator('.badge')).toContainText('已停止')
    const files: { name: string; id: string; task: string }[] = await api(request, path)
    expect(files).toHaveLength(5)
    await api(
      request,
      'tasks/' + secondId + '/approvals/' + approval + '/decision',
      { decision: 'APPROVE' },
      personal,
      409,
    )
    for (const name of ['月报.csv', '趋势.png', '报告.docx']) {
      const version = files.find((f) => f.name === name)!
      const response = await request.get(url + '/agent/' + path + '/' + version.id, {
        headers: { 'X-API-Key': personal },
      })
      const bytes = await response.body()
      if (name.endsWith('csv')) {
        expect(bytes.toString()).toContain('一月,15')
        expect(bytes.toString()).toContain('二月,17')
      } else expect(bytes.byteLength).toBeGreaterThan(1000)
    }
  } finally {
    unblock()
  }
  await send(page, '分析后续')
  await expect(page.locator('article').last().locator('.answer')).toContainText('处理完毕')
  expect(calls.at(-1)?.body).not.toContain('一月 15')
  expect(calls.at(-1)?.body).not.toContain('base64,')
  const csv = (await api(request, path)).find((item: { name: string }) => item.name === '月报.csv')
  const revision = (await api(request, 'workbench/attachments/model')).revision
  const review = await api(
    request,
    'tasks',
    {
      message: '复查月报',
      sessionId: task.sessionId,
      options: { files: [csv.id], python: true, modelRevision: revision },
    },
    personal,
    202,
    randomUUID(),
  )
  await decide(request, 'tasks/' + review.taskId)
  await expect
    .poll(async () => (await api(request, 'tasks/' + review.taskId)).status, { timeout: 90000 })
    .toBe('SUCCEEDED')
  expect((await api(request, path)).filter((f: { name: string }) => f.name === '复核.txt')).toHaveLength(1)
  await restart()
  expect(await api(request, path)).toHaveLength(6)
  await api(request, models + '/startup/activate', {})
})

async function dispatch(
  request: APIRequestContext,
  message: string,
  sessionId: string = randomUUID(),
  services: string[] = [],
) {
  const task = await api(
    request,
    'tasks',
    { sessionId, message, options: { services } },
    personal,
    202,
    randomUUID(),
  )
  return 'tasks/' + task.taskId
}
async function waitStatus(request: APIRequestContext, path: string, expected: string) {
  await expect.poll(async () => (await api(request, path)).status, { timeout: 30000 }).toBe(expected)
  return api(request, path)
}
async function decide(request: APIRequestContext, path: string, decision = 'APPROVE') {
  const ready = await waitStatus(request, path, 'WAITING_APPROVAL')
  return api(request, path + '/approvals/' + ready.approvalId + '/decision', { decision })
}
test('S05、S12–14 · 整批拒绝、停止队列及重试、在途工具和核实', async ({ request }) => {
  const invalid = await dispatch(request, '无效批次')
  await waitStatus(request, invalid, 'FAILED')
  expect(
    (await api(request, invalid + '/steps')).steps.map((step: { stepType: string }) => step.stepType),
  ).toEqual(['MODEL'])
  const session = randomUUID()
  const first = await dispatch(request, '写计划原文', session)
  const waiting = await waitStatus(request, first, 'WAITING_APPROVAL')
  const second = await dispatch(request, '队中取消', session)
  const third = await dispatch(request, '队尾跟进', session)
  for (const path of [second, first]) {
    const stop = () => api(request, path + '/stop', {})
    const states = await Promise.all([stop(), stop(), stop()])
    expect(states.every((r) => r.data.status === 'CANCELLED')).toBe(true)
    if (path === second) expect((await api(request, third)).status).toBe('PENDING')
  }
  await api(
    request,
    first + '/approvals/' + waiting.approvalId + '/decision',
    { decision: 'APPROVE' },
    personal,
    409,
  )
  await waitStatus(request, third, 'SUCCEEDED')
  const retry = await dispatch(request, '反复限流')
  await expect.poll(async () => (await api(request, retry)).retryCount).toBe(1)
  await api(request, retry + '/cancel', {}, personal, 409)
  await api(request, retry + '/stop', {})
  const connector = (await api(request, 'workbench/connectors')).find(
    (row: { name: string }) => row.name === '启动 MCP',
  )
  const active = await dispatch(request, '工具暂停', randomUUID(), [connector.revision])
  await decide(request, active)
  try {
    await expect.poll(() => remote.includes('工具暂停')).toBe(true)
    expect((await api(request, active + '/stop', {}, personal, 202)).data.stopRequested).toBe(true)
  } finally {
    unblock()
  }
  await waitStatus(request, active, 'CANCELLED')
  const unknown = await dispatch(request, '丢失核实', randomUUID(), [connector.revision])
  await decide(request, unknown)
  await waitStatus(request, unknown, 'UNKNOWN')
  await api(request, unknown + '/stop', {}, personal, 202)
  const step = (await api(request, unknown + '/steps')).steps.at(-1)
  const action = { operationId: step.operationId, attemptNo: step.attemptNo, reason: '已核实本次操作' }
  await api(
    request,
    unknown + '/resolve',
    { ...action, decision: 'RETRY', notExecuted: true, executionStopped: true, safeToRetry: true },
    admin,
    409,
  )
  const count = calls.length
  await api(request, unknown + '/resolve', { ...action, decision: 'CONFIRM', result: '补录完成' }, admin)
  await waitStatus(request, unknown, 'CANCELLED')
  expect(calls).toHaveLength(count)
  expect(remote.filter((v) => v === '丢失核实')).toHaveLength(1)
  expect((await api(request, retry)).status).toBe('CANCELLED')
})

test('F01–04 · 审批局部编辑，按行查找，其他用户和会话无法取回文件', async ({ request }) => {
  const session = randomUUID()
  const first = await dispatch(request, '写计划原文', session)
  await decide(request, first)
  await waitStatus(request, first, 'SUCCEEDED')
  const path = 'workbench/sessions/' + session + '/files'
  const file = { path: 'plan.md' }
  const refused = await dispatch(request, '编辑计划', session)
  await decide(request, refused, 'REJECT')
  expect(await api(request, path + '/preview', file)).toBe('周一')
  const edited = await dispatch(request, '编辑计划', session)
  await decide(request, edited)
  await waitStatus(request, edited, 'SUCCEEDED')
  expect((await api(request, path, { query: '周二' }))[0]).toMatchObject({ line: 1, path: 'plan.md' })
  expect(await api(request, path + '/preview', file)).toBe('周二')
  await api(request, path + '/preview', file, other, 404)
  await api(request, path + '/preview', { path: '../plan.md' }, personal, 400)
  const raw = await request.post(url + '/agent/' + path + '/download', {
    data: file,
    headers: { 'X-API-Key': personal },
  })
  expect(await raw.text()).toBe('周二')
  expect(await sessionFile(session)).toBe('周二')
  await addSessionLink(session)
  for (const name of ['linked/SKILL.md', 'linked', '/plan.md', '../plan.md']) {
    await api(request, path + '/preview', { path: name }, personal, 400)
    await api(request, path + '/download', { path: name }, personal, 400)
  }
  await api(request, path, { query: 'test-skill-body' }, personal, 400)
})

test('S04、W01–03 · 未选零发现，搜索和抓取分别审批，结果不可授予新工具', async ({ request, page }) => {
  const model = await api(
    request,
    models,
    {
      url: ports[1] + '/chat',
      name: '逐片搜索',
      model: 'model-b',
      apiKey: alternate,
      contextTokens: 32768,
    },
    personal,
    201,
  )
  await api(request, models + '/' + model.id + '/activate', {})
  await connect(page)
  const root = 'workbench/connectors'
  const row = await api(
    request,
    root,
    {
      name: '查证',
      endpoint: ports[0] + '/exa',
      kind: 'EXA',
      timeoutMs: 3000,
      enabled: true,
      allowed: ['web_search_exa', 'crawling_exa', 'forbidden'],
    },
    personal,
    201,
  )
  const before = discoveries.length
  await waitStatus(request, await dispatch(request, '未选择服务'), 'SUCCEEDED')
  expect(discoveries).toHaveLength(before)
  const count = remote.length
  const path = await dispatch(request, '网页查证', randomUUID(), [row.revision])
  try {
    const id = path.slice(6)
    const response = await fetch(url + '/agent/' + path + '/stream', {
      headers: { 'X-API-Key': personal },
      signal: AbortSignal.timeout(12000),
    })
    let text = ''
    for await (const frame of answers(response.body!, id)) {
      if (frame.text) {
        text = frame.text
        break
      }
    }
    expect(text).toBe('我查一下')
    expect(remote).toHaveLength(count)
    expect((await api(request, path + '/steps')).steps).toHaveLength(1)
  } finally {
    unblock()
  }
  const first = await waitStatus(request, path, 'WAITING_APPROVAL')
  expect(calls.at(-1)?.body).not.toContain('forbidden')
  expect(remote).toHaveLength(count)
  await decide(request, path)
  await expect
    .poll(async () => {
      const task = await api(request, path)
      return task.status === 'WAITING_APPROVAL' && task.approvalId !== first.approvalId
    })
    .toBe(true)
  expect(remote.slice(count)).toEqual(['web_search_exa'])
  await decide(request, path)
  await waitStatus(request, path, 'SUCCEEDED')
  expect(remote.slice(count)).toEqual(['web_search_exa', 'crawling_exa'])
  expect(calls.at(-1)?.body).toContain('搜索命中，未读取原文')
  expect(calls.at(-1)?.body).toContain('已读取的网页片段')
  expect(calls.at(-1)?.body).toContain('第二篇原文')
  await connect(page)
  await page.locator('.switch[title="网页查证"]').first().click()
  await expect(page.locator('article .step-note')).toContainText('我查一下')
  await expect(page.locator('article .tool-card')).toHaveCount(2)
  await button(page, '复制回答').last().click()
  expect(await page.evaluate(() => navigator.clipboard.readText())).toBe('处理完毕 · B')
  await api(request, models + '/startup/activate', {})
})

test('S08–10 · 断流清空、敏感前缀不外发、拒绝流式不降级和缺失用量估算', async ({ request, page }) => {
  const model = await api(
    request,
    models,
    {
      url: ports[1] + '/chat',
      name: '流式异常',
      model: 'model-b',
      contextTokens: 32768,
      apiKey: alternate,
    },
    personal,
    201,
  )
  await api(request, models + '/' + model.id + '/activate', {})
  await connect(page)
  const before = calls.length
  await send(page, '中途断流')
  const row = page.locator('article').last()
  try {
    await expect(row.locator('.answer')).toHaveText('作废的首段')
  } finally {
    unblock()
  }
  await expect(row.locator('.answer')).toHaveText('重试后的新文字', { timeout: 20000 })
  const path = 'tasks/' + (await row.getAttribute('id'))!.slice(5)
  expect(await waitStatus(request, path, 'SUCCEEDED')).toMatchObject({
    unconfirmedCost: true,
    estimated: true,
    retryCount: 1,
  })
  expect((await api(request, path + '/steps')).steps).toHaveLength(2)
  expect(calls.length - before).toBe(2)
  await send(page, '保护敏感片段')
  try {
    await expect(row.locator('.answer')).toHaveText('公开内容')
    expect(await row.innerText()).not.toContain(alternate.slice(0, 10))
    expect(await row.innerText()).not.toContain('禁止显示的思考')
  } finally {
    unblock()
  }
  const failed = 'tasks/' + (await row.getAttribute('id'))!.slice(5)
  const record = await waitStatus(request, failed, 'FAILED')
  expect(record.partialReply).toBeUndefined()
  expect(JSON.stringify([record, await api(request, failed + '/steps')])).not.toContain(
    alternate.slice(0, 10),
  )
  expect(await api(request, 'workbench/search', { query: '公开内容' })).toEqual([])
  const start = calls.length
  expect((await waitStatus(request, await dispatch(request, '拒绝流式'), 'FAILED')).error).toContain('流式')
  expect(calls).toHaveLength(start + 1)
  expect(await waitStatus(request, await dispatch(request, '未报用量'), 'SUCCEEDED')).toMatchObject({
    estimated: true,
    reply: '整包成功',
  })
  await api(request, models + '/startup/activate', {})
})

test('R05 · 每档达到最后一轮后不下发工具，模型强行调用也不执行', async ({ request }) => {
  test.setTimeout(180000)
  const model = await api(
    request,
    models,
    { url: ports[1] + '/chat', name: '轮次', model: 'model-b', contextTokens: 131072, apiKey: alternate },
    personal,
    201,
  )
  await api(request, models + '/' + model.id + '/activate', {})
  for (const [budget, rounds] of [
    ['QUICK', 8],
    ['STANDARD', 16],
    ['COMPLEX', 32],
  ] as const) {
    const count = calls.length
    const task = await api(
      request,
      'tasks',
      { message: '轮次上限-' + budget, sessionId: randomUUID(), options: { budget } },
      personal,
      202,
      randomUUID(),
    )
    const path = 'tasks/' + task.taskId
    const result = await waitStatus(request, path, 'FAILED')
    expect(result.error).toContain('轮次上限')
    expect(calls.length - count).toBe(rounds)
    expect(JSON.parse(calls.at(-1)!.body).tools ?? []).toEqual([])
    expect(
      (await api(request, path + '/steps')).steps.filter(
        (s: { stepType: string }) => s.stepType === 'TOOL',
      ),
    ).toHaveLength(rounds - 1)
  }
  await api(request, models + '/startup/activate', {})
})

test('A01、A05–08、C02 · 按实测字节限额，容量不足回滚，大原件同键恢复与归档', async ({ request }) => {
  test.setTimeout(120000)
  const files = 'workbench/attachments'
  const headers = {
    'X-API-Key': personal,
    'X-File-Name': encodeURIComponent('销售.txt'),
    'Content-Type': 'application/octet-stream',
  }
  const upload = async (size: number, status: number) => {
    const response = await request.post(url + '/agent/' + files, { headers, data: Buffer.alloc(size, 65) })
    expect(response.status()).toBe(status)
    return (await response.json()).data
  }
  const selected = await upload(9999999, 201)
  const second = await upload(10000000, 201)
  await upload(10000001, 413)
  const key = randomUUID(),
    sessionId = randomUUID()
  const body = {
    message: '传输合成大文件',
    sessionId,
    options: { budget: 'COMPLEX', files: [selected.id, second.id], modelRevision: 0 },
  }
  const start = calls.length
  body.options.modelRevision = (await api(request, files + '/model')).revision
  await api(request, 'tasks', body, personal, 400, key)
  const profile = {
    url: ports[1] + '/chat',
    name: '容量较小',
    model: 'model-b',
    contextTokens: 16384,
    apiKey: alternate,
    files: true,
  }
  for (const config of [profile, { ...profile, name: '允许大附件', contextTokens: 8000000 }]) {
    const model = await api(request, models, config, personal, 201)
    await api(request, models + '/' + model.id + '/activate', {})
    body.options.modelRevision = (await api(request, files + '/model')).revision
    if (config === profile) await api(request, 'tasks', body, personal, 400, key)
  }
  expect(calls.length).toBe(start)
  const task = await api(request, 'tasks', body, personal, 202, key)
  await waitStatus(request, 'tasks/' + task.taskId, 'SUCCEEDED')
  const again = await api(request, 'tasks', body, personal, 200, key)
  expect(again.taskId).toBe(task.taskId)
  expect(calls.length - start).toBe(1)
  expect(JSON.parse(calls.at(-1)!.body).messages.at(-1).content[2].file.file_data.length).toBeGreaterThan(
    10000000,
  )
  for (const change of [{ files: [second.id] }, { budget: 'QUICK' }, { python: true }]) {
    await api(request, 'tasks', { ...body, options: { ...body.options, ...change } }, personal, 409, key)
  }
  for (const caller of [personal, other]) {
    await api(request, 'tasks', { ...body, sessionId: randomUUID() }, caller, 404, randomUUID())
  }
  const path = 'workbench/sessions/' + sessionId
  await api(request, path, { archived: true })
  await api(request, path, { archived: false })
  const download = await request.get(url + '/agent/' + files + '/' + sessionId + '/versions/' + second.id, {
    headers,
  })
  expect((await download.body()).equals(Buffer.alloc(10000000, 65))).toBe(true)
  await api(request, models + '/startup/activate', {})
})

test('S06、C03 · 长答复连接超限，晚订阅收到同一快照，进度中无正文', async ({ request }) => {
  const model = await api(
    request,
    models,
    {
      url: ports[1] + '/chat',
      name: '长答复',
      model: 'model-b',
      apiKey: alternate,
      contextTokens: 1000000,
    },
    personal,
    201,
  )
  await api(request, models + '/' + model.id + '/activate', {})
  const path = await dispatch(request, '超长答复')
  const read = async () => {
    const reply = await fetch(url + '/agent/' + path + '/stream', {
      headers: { 'X-API-Key': personal },
      signal: AbortSignal.timeout(15000),
    })
    for await (const part of answers(reply.body!, path.slice(6))) {
      if (part.limited) return part.text
    }
    throw Error('未收到预览上限事件')
  }
  try {
    const stalled = await Promise.all(
      Array.from({ length: 4 }, () =>
        fetch(url + '/agent/' + path + '/stream', {
          headers: { 'X-API-Key': personal },
          signal: AbortSignal.timeout(15000),
        }),
      ),
    )
    const preview = await read()
    expect(preview).toHaveLength(262144)
    expect(await read()).toBe(preview)
    await Promise.all(stalled.map((response) => response.body?.cancel()))
  } finally {
    unblock()
  }
  const done = await waitStatus(request, path, 'SUCCEEDED')
  expect(done.reply).toHaveLength(33 * 8192 + 2)
  const events = await request.get(url + '/agent/' + path + '/events', {
    headers: { 'X-API-Key': personal },
  })
  expect(await events.text()).not.toContain('长长')
  await api(request, models + '/startup/activate', {})
})

test('W04、M02–05、R04 · 服务同名和撤权，故障隔离，明确错误、断连和超时不重发', async ({ request }) => {
  test.setTimeout(120000)
  const path = 'workbench/connectors'
  const setup = (i: number) => ({
    name: '独立工具' + i,
    endpoint: ports[i] + '/independent',
    kind: 'MCP',
    timeoutMs: 800,
    apiKey: i ? serviceKeys.B : serviceKeys.A,
    enabled: true,
    allowed: ['note.read'],
  })
  const a = await api(request, path, setup(0), personal, 201)
  const b = await api(request, path, setup(1), personal, 201)
  const broken = await api(
    request,
    path,
    { ...setup(0), name: '服务不可用', endpoint: ports[0] + '/broken', apiKey: '' },
    personal,
    201,
  )
  const session = randomUUID()
  const active = await dispatch(request, '独立服务-大结果', session, [
    broken.revision,
    b.revision,
    a.revision,
  ])
  await waitStatus(request, active, 'WAITING_APPROVAL')
  const model = JSON.parse(calls.at(-1)!.body)
  const names = model.tools
    .map((t: { function: { name: string } }) => t.function.name)
    .filter((n: string) => n.endsWith('_note_read'))
  expect(new Set(names).size).toBe(2)
  expect(calls.at(-1)?.body).toContain('外部服务不可用')
  await decide(request, active)
  await waitStatus(request, active, 'SUCCEEDED')
  expect(remote.at(-1)).toBe('B-大结果')
  expect(calls.at(-1)?.body).toContain('工具结果.txt')
  expect(calls.at(-1)!.body.length).toBeLessThan(20000)
  const artifact = (await api(request, 'workbench/attachments/' + session + '/versions'))[0]
  expect(artifact.size).toBe(60000)
  const withdraw = await dispatch(request, '独立服务-已撤销', randomUUID(), [a.revision])
  const waiting = await waitStatus(request, withdraw, 'WAITING_APPROVAL')
  await api(request, path + '/' + a.id, { ...setup(0), apiKey: '', enabled: false })
  await api(
    request,
    withdraw + '/approvals/' + waiting.approvalId + '/decision',
    { decision: 'APPROVE' },
    personal,
    409,
  )
  await waitStatus(request, withdraw, 'FAILED')
  expect(remote).not.toContain('A-已撤销')
  for (const mode of ['拒绝', '限流', '断连', '超时']) {
    const operation = await dispatch(request, '独立服务-' + mode, randomUUID(), [b.revision])
    await decide(request, operation)
    await waitStatus(request, operation, 'UNKNOWN')
    const attempt = (await api(request, operation + '/steps')).steps.at(-1)
    await api(
      request,
      operation + '/resolve',
      {
        operationId: attempt.operationId,
        attemptNo: attempt.attemptNo,
        decision: 'TERMINATE',
        reason: '已核实，结束任务',
      },
      admin,
    )
    expect(remote.filter((value) => value === 'B-' + mode)).toHaveLength(1)
  }
  for (const service of ['A', 'B']) {
    const items = connections.filter((entry) => entry.service === service)
    expect(items.every((entry) => entry.authorized)).toBe(true)
    expect(items.filter((entry) => entry.method === 'DELETE').length).toBeGreaterThan(0)
    expect(JSON.stringify(await api(request, path + '?manage=true'))).not.toContain(
      service === 'A' ? serviceKeys.A : serviceKeys.B,
    )
  }
})

test('S02、S03、A03、A05 · 上滚时保留阅读位置，返回底部后继续跟随，拒收保留草稿', async ({
  page,
  request,
}) => {
  const model = await api(
    request,
    models,
    {
      url: ports[1] + '/chat',
      name: '阅读位置',
      model: 'model-b',
      apiKey: alternate,
      contextTokens: 65536,
      files: true,
    },
    personal,
    201,
  )
  await api(request, models + '/' + model.id + '/activate', {})
  await connect(page)
  const feed = page.locator('.feed')
  const answer = feed.locator('.answer')
  const bottom = () => feed.evaluate((el) => el.scrollHeight - el.scrollTop - el.clientHeight)
  try {
    await send(page, '长页跟随')
    await expect(answer).toContainText('首屏😊')
    await expect(answer.locator('table')).toContainText('周二')
    await expect(answer.locator('pre code')).toContainText('const x = 1')
    expect(await answer.locator('script').count()).toBe(0)
    await expect.poll(bottom).toBeLessThan(10)
    await feed.evaluate((el) => {
      el.scrollTop = 0
    })
    await expect.poll(bottom).toBeGreaterThan(200)
    await button(page, '折叠详情栏').click()
    unblock()
    await expect(answer).toContainText('中段更新')
    await expect.poll(() => feed.evaluate((el) => el.scrollTop)).toBeLessThan(10)
    await feed.evaluate((el) => {
      el.scrollTop = el.scrollHeight
    })
    await expect.poll(bottom).toBeLessThan(10)
    unblock()
    await expect(answer).toContainText('跟随更新')
    await expect.poll(bottom).toBeLessThan(10)
  } finally {
    unblock()
  }
  await expect(answer).toContainText('文末')
  const before = calls.length
  const drag = await page.evaluateHandle(() => {
    const items = new DataTransfer()
    items.items.add(new File(['小附件'], '样本.csv', { type: 'text/csv' }))
    return items
  })
  const drop = async () => page.locator('.composer').dispatchEvent('drop', { dataTransfer: drag })
  await drop()
  await expect(page.locator('.attachments')).toContainText('样本.csv')
  await page.locator('.attachments button').first().click()
  await expect(page.locator('.attachments')).toHaveCount(0)
  await drop()
  await expect(page.locator('.attachments')).toContainText('样本.csv')
  await expect(page.locator('.attachments')).not.toContainText('取消')
  await send(page, '拒绝附件')
  await expect(page.locator('article').last()).toContainText('拒收附件')
  await expect(page.locator('.composer textarea')).toHaveValue('拒绝附件')
  await expect(page.locator('.attachments')).toContainText('样本.csv')
  expect(calls.length - before).toBe(1)
  await drag.dispose()
  await api(request, models + '/startup/activate', {})
})

test('S11、S12、R03 · 文件已写后停止，再启动时保持部分正文、待批计划和队列终态', async ({
  request,
  page,
}) => {
  test.setTimeout(120000)
  const profile = await api(
    request,
    models,
    {
      url: ports[1] + '/chat',
      name: '停止恢复',
      model: 'model-b',
      apiKey: alternate,
      contextTokens: 32768,
    },
    personal,
    201,
  )
  await api(request, models + '/' + profile.id + '/activate', {})
  await connect(page)
  await send(page, '写计划后停止')
  await button(page, '批准本次').click()
  const article = page.locator('article').last()
  const path = 'tasks/' + (await article.getAttribute('id'))!.slice(5)
  try {
    await expect(article.locator('.answer')).toContainText('写入完成，正在说明')
    await button(page, '停止生成').click()
    await waitStatus(request, path, 'CANCELLED')
  } finally {
    unblock()
  }
  const session = (await api(request, path)).sessionId
  const hold = await dispatch(request, '写计划原文')
  const waiting = await waitStatus(request, hold, 'WAITING_APPROVAL')
  const plan = 'workbench/plans/' + waiting.taskId
  const items = [{ label: '检查写入内容', checked: false }]
  await api(request, plan, { items })
  const queued = await dispatch(request, '不应派发', waiting.sessionId)
  await api(request, queued + '/stop', {})
  const retry = await dispatch(request, '反复限流')
  await expect.poll(async () => (await api(request, retry)).retryCount).toBe(1)
  await api(request, retry + '/stop', {})
  const stoppedApproval = await dispatch(request, '写计划原文')
  await waitStatus(request, stoppedApproval, 'WAITING_APPROVAL')
  await api(request, stoppedApproval + '/stop', {})
  const service = await api(
    request,
    'workbench/connectors',
    {
      name: '重启检查',
      endpoint: ports[1] + '/mcp',
      kind: 'MCP',
      enabled: true,
      apiKey: randomUUID(),
      timeoutMs: 3000,
      allowed: ['note.read'],
    },
    personal,
    201,
  )
  const before = calls.length
  await restart()
  expect(await api(request, 'workbench/connectors/' + service.revision + '/test', {})).toEqual([
    'note.read',
  ])
  for (const id of [path, queued, retry, stoppedApproval]) await waitStatus(request, id, 'CANCELLED')
  expect((await api(request, path)).partialReply).toBe('写入完成，正在说明')
  expect(await sessionFile(session)).toBe(writeText)
  expect((await api(request, plan)).items).toEqual(items)
  await decide(request, hold, 'REJECT')
  expect(calls).toHaveLength(before)
  await waitStatus(request, await dispatch(request, '文件现在如何', session), 'SUCCEEDED')
  expect(calls.at(-1)?.body).not.toContain('写入完成，正在说明')
  expect(calls.at(-1)?.body).not.toContain('写计划后停止')
  await api(request, models + '/startup/activate', {})
})

test('A06、M03、R04 · 重试原件与工具定义保持一致，排除跨页重名，重新生成可调整附件', async ({
  request,
  page,
}) => {
  const model = await api(
    request,
    models,
    {
      url: ports[1] + '/chat',
      name: '动态工具',
      model: 'model-b',
      apiKey: alternate,
      contextTokens: 8192,
      files: true,
    },
    personal,
    201,
  )
  await api(request, models + '/' + model.id + '/activate', {})
  const revisions: string[] = []
  for (const endpoint of ['/large', '/duplicate']) {
    const row = await api(
      request,
      'workbench/connectors',
      {
        name: endpoint.slice(1),
        kind: 'MCP',
        endpoint: ports[0] + endpoint,
        enabled: true,
        allowed: endpoint === '/large' ? Array.from({ length: 48 }, (_, i) => 'large' + i) : ['same'],
        timeoutMs: 3000,
      },
      personal,
      201,
    )
    revisions.push(row.revision)
  }
  await waitStatus(request, await dispatch(request, '大量定义', randomUUID(), revisions), 'SUCCEEDED')
  const large = JSON.parse(calls.at(-1)!.body).tools.map(
    (tool: { function: { name: string } }) => tool.function.name,
  )
  expect(large.filter((n: string) => n.includes('_large')).length).toBeGreaterThan(0)
  expect(large.length).toBeLessThan(48)
  expect(large.some((n: string) => n.endsWith('_same'))).toBe(false)
  expect(discoveries.filter((s) => s === '/duplicate')).toHaveLength(2)
  await connect(page)
  const count = calls.length
  await page
    .getByLabel('上传原件')
    .setInputFiles({ name: '样本.txt', mimeType: 'text/plain', buffer: Buffer.from('测试内容') })
  await expect(page.locator('.attachments')).toContainText('样本.txt')
  await expect(page.locator('.attachments')).not.toContainText('取消')
  await send(page, '重试原件')
  await expect(page.locator('.answer')).toContainText('处理完毕', { timeout: 20000 })
  expect(calls).toHaveLength(count + 2)
  expect(calls[count].body).toBe(calls[count + 1].body)
  expect(calls[count].body).toContain(Buffer.from('测试内容').toString('base64'))
  page.once('dialog', (dialog) => dialog.accept())
  await button(page, '重新发送').click()
  await expect(page.locator('.composer textarea')).toHaveValue('重试原件')
  await expect(page.locator('.attachments')).toContainText('样本.txt')
  await page.locator('.attachments button').first().click()
  await button(page, '发送消息').click()
  await expect(page.locator('article .answer')).toHaveCount(2)
  expect(calls.at(-1)?.body).not.toContain('base64,')
  await api(request, models + '/startup/activate', {})
})
