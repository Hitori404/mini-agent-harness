import { createServer } from 'node:http'
import { readPage } from './reader.mjs'

// 独立部署，只信任运营者明确列出的只读公开站点。控制面密钥不继承给浏览器进程。
const key = process.env.READER_KEY
const origins = new Set(
  (process.env.READER_ORIGINS || '')
    .split(',')
    .map((v) => v.trim())
    .filter(Boolean),
)
delete process.env.READER_KEY
if (!key || key.length < 24 || !origins.size) throw Error('请配置阅读服务独立凭据和公开来源')
const tools = ['browser_read', 'browser_link', 'browser_screenshot'].map((name, index) => {
  const required = name === 'browser_link' ? ['url', 'link'] : ['url']
  return {
    name,
    description: ['读取公开网页', '读取页面中存在的公开链接或下一页', '保存当前公开页面截图'][index],
    inputSchema: {
      type: 'object',
      required,
      additionalProperties: false,
      properties: Object.fromEntries(required.map((k) => [k, { type: 'string', maxLength: 2048 }])),
    },
  }
})
let busy = false
createServer(async (req, res) => {
  if (req.method !== 'POST' || req.url !== '/mcp' || req.headers.authorization !== 'Bearer ' + key) {
    res.writeHead(403).end()
    return
  }
  try {
    let raw = ''
    req.setEncoding('utf8')
    for await (const part of req) {
      raw += part
      if (raw.length > 16384) throw Error()
    }
    const { id, method, params } = JSON.parse(raw)
    const respond = (result) =>
      res
        .writeHead(200, { 'Content-Type': 'application/json' })
        .end(JSON.stringify({ jsonrpc: '2.0', id, result }))
    if (method === 'initialize')
      return respond({
        protocolVersion: '2025-06-18',
        capabilities: { tools: {} },
        serverInfo: { name: 'public-reader', version: '1.0' },
      })
    if (method === 'notifications/initialized') return res.writeHead(202).end()
    if (method === 'tools/list') return respond({ tools })
    if (method !== 'tools/call' || busy) throw Error()
    busy = true
    try {
      const data = await readPage(params.name, params.arguments, origins)
      respond({ structuredContent: data, content: [] })
    } catch {
      respond({ isError: true, content: [{ type: 'text', text: '网页受限或不可用' }] })
    } finally {
      busy = false
    }
  } catch {
    res.writeHead(400).end()
  }
}).listen(Number(process.env.READER_PORT || 8127), '127.0.0.1')
