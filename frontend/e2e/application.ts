import { createServer, type Server } from 'node:http'
import { type AddressInfo } from 'node:net'
import { spawn, type ChildProcess } from 'node:child_process'
import { once } from 'node:events'
import { randomUUID, randomBytes } from 'node:crypto'
import { mkdtemp, readFile, mkdir, writeFile, rm, stat } from 'node:fs/promises'
import { join, resolve } from 'node:path'
import { tmpdir } from 'node:os'
import { setTimeout as delay } from 'node:timers/promises'

export const personal = randomUUID(),
  other = randomUUID(),
  admin = randomUUID(),
  original = randomUUID(),
  alternate = randomUUID()
export const allKeys = [personal, other, admin, original, alternate]
export const calls: { service: string; valid: boolean; body: string }[] = []
export const remote: string[] = []
export const ports: string[] = []
const servers: Server[] = []
let app: ChildProcess | undefined,
  root = '',
  logs = ''
let release: (() => void) | undefined
export function unblock() {
  release?.()
  release = undefined
}
let retryOnce = false
export const rich =
  '|标题|日期|\n|---|---|\n|计划|周二|\n\n$x^2$\n\n```js\nconst x = 1\n```\n\n<script>window.intruded=true</script>'
export const writeText = '周二\n<img src=x onerror="window.intruded=true">'
export let url = ''

export async function sessionFile(id: string) {
  const directory = Buffer.from(id, 'utf8').toString('hex')
  return readFile(join(root, 'sessions', directory, 'plan.md'), 'utf8')
}

async function mock(service: string, secret: string) {
  const server = createServer(async (req, res) => {
    if (req.method === 'DELETE') {
      res.writeHead(204).end()
      return
    }
    let body = ''
    req.setEncoding('utf8')
    for await (const chunk of req) body += chunk
    const data = JSON.parse(body)
    const send = (payload: unknown) => {
      res.setHeader('Content-Type', 'application/json')
      res.end(JSON.stringify(payload))
    }
    if (req.url === '/mcp') {
      const answer = (result: unknown) => send({ jsonrpc: '2.0', id: data.id, result })
      if (data.method === 'initialize') {
        res.setHeader('Mcp-Session-Id', 'test-session')
        answer({ protocolVersion: '2025-06-18', capabilities: { tools: {} } })
      } else if (data.method === 'notifications/initialized') {
        res.writeHead(202).end()
      } else if (data.method === 'tools/list') {
        answer({
          tools: [{ name: 'note.read', description: '读取测试笔记', inputSchema: { type: 'object' } }],
        })
      } else if (data.method === 'tools/call') {
        const operation = data.params.arguments.operation
        remote.push(operation)
        if (operation.startsWith('丢失') && remote.filter((x) => x === operation).length === 1)
          res.destroy()
        else answer({ content: [{ type: 'text', text: '测试结果' }] })
      } else res.writeHead(400).end()
      return
    }
    calls.push({ service, valid: req.headers.authorization === 'Bearer ' + secret, body })
    const last = data.messages.at(-1),
      text: string = last.content ?? ''
    const reply = (message: object) =>
      send({
        choices: [{ message: { role: 'assistant', ...message } }],
        usage: { prompt_tokens: 12, completion_tokens: 5 },
      })
    if (last.role === 'user') {
      if (text === '等待释放')
        await new Promise<void>((resolve) => {
          release = resolve
        })
      if (text === '请求失败') {
        res.writeHead(400).end()
        return
      }
      if (text === '短暂限流' && !retryOnce) {
        retryOnce = true
        res.writeHead(429).end()
        return
      }
      const tool = (name: string, args: object) =>
        reply({
          tool_calls: [{ id: 'c1', type: 'function', function: { name, arguments: JSON.stringify(args) } }],
        })
      if (text.startsWith('写计划') || text.startsWith('把学习计划')) {
        const content = text === '写计划原文' ? '周一' : /拒绝|取消/.test(text) ? '不应写入' : writeText
        tool('write_file', { path: 'plan.md', content })
        return
      }
      if (text.startsWith('远端') || text.startsWith('丢失')) {
        tool('mcp_note_read', { operation: text, token: 'private-placeholder' })
        return
      }
      if (text.startsWith('格式示例')) {
        reply({ content: rich })
        return
      }
      if (text === '回显测试') {
        reply({ content: secret })
        return
      }
    }
    reply({ content: '处理完毕 · ' + service })
  })
  await new Promise<void>((done) => server.listen(0, '127.0.0.1', done))
  servers.push(server)
  return 'http://127.0.0.1:' + (server.address() as AddressInfo).port
}

export async function start() {
  const db = process.env.AGENT_TEST_DB_URL || ''
  if (!/^jdbc:mysql:\/\/127\.0\.0\.1:\d+\/mini_agent_harness_test_browser\w*$/.test(db))
    throw Error('请为浏览器测试新建独立空库')
  const target = resolve('../target')
  const jar = join(target, 'mini-agent-harness-0.0.1-SNAPSHOT.jar')
  await stat(jar)
  root = await mkdtemp(join(tmpdir(), 'agent-browser-'))
  const skill = join(root, 'skills', 'study')
  await mkdir(skill, { recursive: true })
  await writeFile(join(skill, 'SKILL.md'), 'test-skill-body')
  ports.push(await mock('A', original), await mock('B', alternate))
  const env: NodeJS.ProcessEnv = {
    PATH: process.env.PATH,
    SystemRoot: process.env.SystemRoot,
    TMP: tmpdir(),
    TEMP: tmpdir(),
    AGENT_TEST_DB_URL: db,
    AGENT_DB_USERNAME: process.env.AGENT_DB_USERNAME || 'root',
    AGENT_DB_PASSWORD: process.env.AGENT_DB_PASSWORD || '',
    AGENT_WORKSPACE: root,
    AGENT_CALLERS: 'alice=' + personal + ',bob=' + other,
    AGENT_ADMIN_KEY: admin,
    AGENT_WORKBENCH_OWNER: 'alice',
    AGENT_WORKBENCH_KEY: randomBytes(32).toString('base64'),
    AGENT_MCP_URL: ports[0] + '/mcp',
    AGENT_MODEL_URL: ports[0] + '/chat',
    AGENT_MODEL_NAME: 'model-a',
    AGENT_MODEL_API_KEY: original,
  }
  app = spawn(
    'java',
    [
      '-Dloader.path=' + join(target, 'test-classes'),
      '-Dloader.main=com.xq.miniagent.BrowserTestApplication',
      '-cp',
      jar,
      'org.springframework.boot.loader.launch.PropertiesLauncher',
    ],
    { env, windowsHide: true },
  )
  app.stdout?.on('data', (chunk) => {
    logs += chunk
  })
  app.stderr?.on('data', (chunk) => {
    logs += chunk
  })
  for (let i = 0; i < 400; i++) {
    const port = await readFile(join(root, 'test-port'), 'utf8').catch(() => null)
    if (port) {
      url = 'http://127.0.0.1:' + port
      return
    }
    if (app.exitCode !== null) break
    await delay(100)
  }
  throw Error(
    '测试 JAR 未就绪。' +
      logs
        .split('\n')
        .filter(
          (line) =>
            /Caused by:|Exception in thread|APPLICATION FAILED/.test(line) &&
            allKeys.every((key) => !line.includes(key)),
        )
        .slice(-4)
        .join('\n'),
  )
}
export async function stop() {
  unblock()
  if (app && app.exitCode === null) {
    app.stdin?.end()
    const timeout = setTimeout(() => app?.kill(), 12000)
    await once(app, 'exit')
    clearTimeout(timeout)
  }
  servers.forEach((s) => {
    s.close()
    s.closeAllConnections()
  })
  if (root) await rm(root, { recursive: true, force: true })
  if (allKeys.some((key) => logs.includes(key))) throw Error('服务日志包含测试凭据')
}
