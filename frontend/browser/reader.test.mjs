import test from 'node:test'
import assert from 'node:assert/strict'
import { readPage, target } from './reader.mjs'
const url = 'https://reader.example.org/'
const origins = new Set([new URL(url).origin])

test('R07 受控动态页面支持只读翻页和 PNG 截图', async () => {
  const site = async (address) => ({
    contentType: 'text/html; charset=utf-8',
    body: Buffer.from(
      address.pathname === '/'
        ? '<a href="/page2">下一页</a><form method="post"><input></form>'
        : '<body><script>document.body.innerText = "第二页" + document.cookie</script></body>',
    ),
  })
  const page = await readPage('browser_link', { url, link: url + 'page2' }, origins, site)
  assert.equal(page.text, '第二页')
  const screenshot = await readPage('browser_screenshot', { url }, origins, site)
  assert.ok(screenshot.png.startsWith('iVBORw0KGgo'))
})
test('R08 表单、交易和受限地址均无写入请求，重定向不能访问内网', async () => {
  for (const address of [
    'http://localhost/',
    'https://127.0.0.1/',
    'file:///tmp/',
    'https://10.0.0.1/',
    url + 'pay',
    url + 'admin',
    url + 'send',
    url + 'checkout',
    url + 'order',
    url + 'submit',
  ]) {
    assert.throws(() => target(address, new Set([new URL(address).origin])))
  }
  let count = 0
  await assert.rejects(
    readPage('browser_read', { url }, origins, async () => {
      count++
      return { redirect: 'https://127.0.0.1/' }
    }),
  )
  assert.equal(count, 1)
  await assert.rejects(readPage('browser_submit', { url }, origins))
})
