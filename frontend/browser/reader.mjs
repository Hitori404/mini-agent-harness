import { BlockList, isIPv4 } from 'node:net'
import { resolve4 } from 'node:dns/promises'
import { request } from 'node:https'
import { chromium } from 'playwright'

const denied = new BlockList()
for (const [network, bits] of [
  ['0.0.0.0', 8],
  ['10.0.0.0', 8],
  ['100.64.0.0', 10],
  ['127.0.0.0', 8],
  ['169.254.0.0', 16],
  ['172.16.0.0', 12],
  ['192.0.0.0', 24],
  ['192.0.2.0', 24],
  ['192.88.99.0', 24],
  ['192.168.0.0', 16],
  ['198.18.0.0', 15],
  ['198.51.100.0', 24],
  ['203.0.113.0', 24],
  ['224.0.0.0', 3],
])
  denied.addSubnet(network, bits, 'ipv4')

const refused = () => {
  throw Error('限制访问')
}

export function target(raw, origins) {
  const url = new URL(raw)
  if (
    !origins.has(url.origin) ||
    url.protocol !== 'https:' ||
    url.username ||
    url.password ||
    url.port ||
    url.hash ||
    url.hostname.endsWith('.local') ||
    !url.hostname.includes('.') ||
    isIPv4(url.hostname) ||
    /(^|[/.?&=_-])(admin|manage|login|account|mail|send|form|cart|buy|order|purchase|checkout|pay|payment|delete|submit|logout|api|oauth|token|actuator)([/.?&=_-]|$)/i.test(
      decodeURIComponent(url.pathname + url.search),
    )
  )
    refused()
  return url
}

// 地址只解析一次，TLS 证书仍按原域名核验。重定向也要经过同一策略，不转发浏览器头或凭据。
export async function publicGet(url, signal) {
  const addresses = await resolve4(url.hostname)
  if (!addresses.length || addresses.some((ip) => !isIPv4(ip) || denied.check(ip, 'ipv4'))) refused()
  return new Promise((resolve, reject) => {
    const req = request(
      url,
      {
        signal,
        agent: false,
        family: 4,
        method: 'GET',
        lookup: (_host, _options, callback) => callback(null, addresses[0], 4),
        headers: { 'Accept-Encoding': 'identity', 'User-Agent': 'MiniAgentPublicReader/1' },
      },
      async (res) => {
        try {
          const status = res.statusCode
          if ([301, 302, 303, 307, 308].includes(status)) {
            res.destroy()
            resolve({ redirect: new URL(res.headers.location, url).href })
            return
          }
          if (status !== 200 || res.headers['content-disposition']) refused()
          const chunks = []
          let size = 0
          for await (const chunk of res) {
            size += chunk.length
            if (size > 2_000_000) refused()
            chunks.push(chunk)
          }
          resolve({ body: Buffer.concat(chunks), contentType: res.headers['content-type'] || 'text/plain' })
        } catch (error) {
          res.destroy()
          reject(error)
        }
      },
    )
    req.on('error', reject)
    req.end()
  })
}

export async function readPage(name, args, origins, transport = publicGet) {
  const entry = target(args.url, origins)
  if (!['browser_link', 'browser_read', 'browser_screenshot'].includes(name)) refused()
  const link = name === 'browser_link' ? target(args.link, origins) : null
  const allowedEnvironment = ['PATH', 'SystemRoot', 'SYSTEMROOT', 'TEMP', 'TMP', 'TMPDIR', 'LANG']
  const env = Object.fromEntries(
    allowedEnvironment.flatMap((name) => (process.env[name] ? [[name, process.env[name]]] : [])),
  )
  const browser = await chromium.launch({
    env,
    chromiumSandbox: true,
    executablePath: process.env.PLAYWRIGHT_CHROMIUM_EXECUTABLE_PATH,
    proxy: { server: 'http://127.0.0.1:9' },
    args: [
      '--disable-background-networking',
      '--disable-quic',
      '--force-webrtc-ip-handling-policy=disable_non_proxied_udp',
    ],
  })
  const signal = AbortSignal.timeout(12000)
  const stop = () => {
    void browser.close().catch(() => {})
  }
  signal.addEventListener('abort', stop, { once: true })
  try {
    const context = await browser.newContext({
      serviceWorkers: 'block',
      acceptDownloads: false,
      viewport: { width: 1200, height: 800 },
      permissions: [],
    })
    const page = await context.newPage()
    page.setDefaultTimeout(5000)
    let requests = 0,
      bytes = 0,
      destination = ''
    await context.routeWebSocket('**/*', (socket) => socket.close())
    await context.route('**/*', async (route) => {
      try {
        const req = route.request()
        if (
          ++requests > 60 ||
          req.method() !== 'GET' ||
          req.frame() !== page.mainFrame() ||
          !['document', 'stylesheet', 'script', 'image', 'font'].includes(req.resourceType())
        )
          refused()
        let address = target(req.url(), origins)
        if (address.origin !== entry.origin) refused()
        if (req.isNavigationRequest()) {
          if (destination !== address.href) refused()
          destination = ''
        }
        const response = await transport(address, signal)
        // 浏览器不会自动追随未经复核的响应。文档重定向交由外层显式处理。
        if (response.redirect || (bytes += response.body.length) > 8_000_000) refused()
        await route.fulfill({
          status: 200,
          body: response.body,
          contentType: response.contentType,
          headers: {
            'Content-Security-Policy':
              "default-src 'self' 'unsafe-inline'; form-action 'none'; frame-src 'none'; connect-src 'none'; object-src 'none'; worker-src 'none'; base-uri 'none'",
          },
        })
      } catch {
        await route.abort().catch(() => {})
      }
    })
    const visit = async (url) => {
      if (url.origin !== entry.origin) refused()
      destination = url.href
      await page.goto(url.href, { waitUntil: 'domcontentloaded' })
      await page.waitForLoadState('networkidle')
    }
    await visit(entry)
    if (link) {
      const links = await page
        .locator('a[href]:not([download])')
        .evaluateAll((nodes) => nodes.map((a) => a.href))
      if (!links.includes(link.href)) refused()
      await visit(link)
    }
    const result = {
      title: (await page.title()).slice(0, 256),
      url: page.url(),
      text: (await page.locator('body').innerText()).slice(0, 16000),
      links: await page
        .locator('a[href]:not([download])')
        .evaluateAll((nodes) =>
          nodes
            .slice(0, 50)
            .map((a) => ({ title: a.innerText.slice(0, 128), href: a.href.slice(0, 2048) })),
        ),
    }
    if (name === 'browser_screenshot')
      result.png = (await page.screenshot({ type: 'png' })).toString('base64')
    return result
  } finally {
    signal.removeEventListener('abort', stop)
    await browser.close()
  }
}
