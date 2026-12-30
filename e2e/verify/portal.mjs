import { chromium, expect } from '@playwright/test'
import { join } from 'node:path'
import { digest, folder, save } from './evidence.mjs'

const [role, dest] = process.argv.slice(2)
const {
  BI_PORTAL_ORIGIN: origin,
  BI_PORTAL_USER: user,
  BI_PORTAL_PASSWORD: password,
  BI_DEPLOYED_SHA: version,
  BI_WEB_ASSET: asset,
} = process.env
delete process.env.BI_PORTAL_PASSWORD
delete process.env.BI_PORTAL_USER
if (!dest || !['admin', 'analyst'].includes(role)) {
  console.error('node e2e/verify/portal.mjs admin|analyst 新目录')
  process.exit(2)
}
const dir = folder(dest)
const report = {
  layer: 'staffos',
  role,
  started: new Date().toISOString(),
  status: 'BLOCKED',
  stage: 'configuration',
}
let browser
try {
  if (
    !origin ||
    !user ||
    !password ||
    !/^[0-9a-f]{40}$/.test(version) ||
    !/^index-[\w-]+\.js$/.test(asset) ||
    new URL(origin).origin !== origin ||
    !/^https?:/.test(origin)
  )
    throw Error()
  report.version = version
  report.stage = 'login'
  browser = await chromium.launch({ headless: true, args: ['--no-proxy-server'] })
  const page = await browser.newPage({ viewport: { width: 1500, height: 980 }, locale: 'zh-CN' })
  page.setDefaultTimeout(20000)
  await page.goto(origin + '/apps/bi/')
  await page.locator('input[type=password]').first().waitFor()
  const where = new URL(page.url())
  if (where.origin !== origin || where.pathname !== '/login') throw Error()
  await page.locator('input[name=username]').fill(user)
  await page.locator('input[type=password]').first().fill(password)
  await page.locator('button').first().click()
  await page.waitForURL((url) => url.origin === origin && url.pathname !== '/login')
  report.stage = 'identity'
  const api = (route) =>
    page.request.get(origin + '/api/bi/api/v1' + route, {
      maxRedirects: 0,
      headers: { 'X-Requested-With': 'fetch' },
    })
  const me = await api('/auth/me')
  if (!me.ok()) throw Error()
  const { roles } = await me.json()
  if (
    !Array.isArray(roles) ||
    roles.includes('admin') !== (role === 'admin') ||
    (role === 'analyst' && !roles.includes('analyst'))
  )
    throw Error()
  report.identityConfirmed = true
  const visit = async () => {
    await page.goto(origin + '/apps/bi/')
    const nav = page.getByRole('navigation', { name: '主导航' })
    await expect(nav).toBeVisible()
    const src = await page.locator('script[type=module][src]').first().getAttribute('src')
    if (new URL(src, page.url()).pathname.split('/').pop() !== asset) throw Error()
    if (await page.evaluate(() => !!sessionStorage.getItem('bi.token'))) throw Error()
    report.asset = asset
    report.withoutToken = true
    await nav.getByRole('button', { name: '企业', exact: true }).click()
    const org = page.getByRole('navigation', { name: '企业导航' })
    await expect(org.getByRole('button', { name: '指标目录' })).toBeVisible()
    return org.getByRole('button', { name: '运行诊断', exact: true })
  }
  report.stage = 'gateway'
  const entry = await visit()
  report.visible = await entry.isVisible()
  const overview = await api('/diagnostics/overview?hours=24&filter=ALL&page=0')
  report.api = overview.status()
  if (report.api === 200 && !Array.isArray((await overview.json()).trend)) throw Error()
  if (![200, 403].includes(report.api)) throw Error()
  report.stage = 'role'
  const admin = role === 'admin'
  if (report.visible !== admin || report.api !== (admin ? 200 : 403)) report.status = 'FAIL'
  else {
    if (admin) {
      report.stage = 'overview'
      await entry.click()
      for (const name of ['提交趋势', '处理与交付'])
        await expect(page.getByRole('region', { name })).toBeVisible({ timeout: 20000 })
      report.overview = true
      // 只保存导航入口，避免记录用户问题、账号和业务数据。
      const png = join(dir, 'entry.png')
      await entry.screenshot({ path: png })
      report.screenshot = digest(png)
    }
    report.stage = 'complete'
    report.status = 'PASS'
  }
} catch {
  console.error('未取得充分证据，阶段 ' + report.stage)
} finally {
  await browser?.close()
  report.finished = new Date().toISOString()
  save(dir, report)
}
