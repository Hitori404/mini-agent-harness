import { test, expect } from '@playwright/test'
import { resolve } from 'node:path'
import { pathToFileURL } from 'node:url'

test('AC1 · 断网后仍可从本地文件打开旧演示页并创建模拟任务', async ({ page, context }) => {
  await context.setOffline(true)
  await page.goto(pathToFileURL(resolve('../demo/agent-run-demo.html')).href)
  await page.locator('#ma-new').click()
  await page.locator('textarea[name="message"]').fill('离线演示检查')
  await page.locator('[data-act="submit"]').click()
  await expect(page.locator('#ma-inspect h1')).toHaveText('离线演示检查')
})
