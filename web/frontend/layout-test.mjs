import { chromium } from 'playwright'
const browser = await chromium.launch()
const page = await browser.newPage({ viewport: { width: 1700, height: 1000 } })
const errors = []
page.on('pageerror', e => errors.push('PAGEERROR: ' + String(e).slice(0, 200)))
await page.addInitScript(() => {
  localStorage.setItem('localNodeName', 'erlyberly_web')
  localStorage.setItem('remoteNodeName', 'px_game@192.168.100.124')
  localStorage.setItem('cookie', 'game_cookie_xxx')
  localStorage.setItem('autoConnect', 'true')
})
await page.goto('http://127.0.0.1:8080/')
await page.waitForURL('**/main', { timeout: 60000 })
await page.waitForTimeout(2000)
await page.getByText('进程', { exact: true }).first().click()
await page.waitForTimeout(800)
await page.getByText('开始轮询').click()
await page.waitForTimeout(2500)

const colWidths = () => page.evaluate(() => {
  const cards = [...document.querySelectorAll('div.eb-card')].slice(0, 3)
  return cards.filter(c => c.getBoundingClientRect().width > 0).map(c => Math.round(c.getBoundingClientRect().width))
})
console.log('initial widths:', await colWidths())

// 右键第一行 → 获取进程状态 → 应在右列开页签
await page.locator('.n-data-table tbody tr').first().click({ button: 'right' })
await page.waitForTimeout(500)
await page.getByText('获取进程状态').click()
await page.waitForTimeout(2500)
const tabs = await page.evaluate(() => [...document.querySelectorAll('.n-tabs-tab__label')].map(e => e.textContent?.trim()).slice(0, 6))
console.log('right tabs after 获取进程状态:', tabs)

// 再开 发送消息 页签
await page.locator('.n-data-table tbody tr').first().click({ button: 'right' })
await page.waitForTimeout(500)
await page.getByText('发送消息', { exact: true }).click()
await page.waitForTimeout(1500)
console.log('tabs after 发送消息:', await page.evaluate(() => [...document.querySelectorAll('.n-tabs-tab__label')].map(e => e.textContent?.trim()).slice(0, 8)))

// 拖动左分隔条
const before = await colWidths()
const splitter = page.locator('.eb-splitter').first()
const box = await splitter.boundingBox()
await page.mouse.move(box.x + 3, box.y + 200)
await page.mouse.down()
await page.mouse.move(box.x + 3 + 150, box.y + 200, { steps: 8 })
await page.mouse.up()
await page.waitForTimeout(300)
const after = await colWidths()
console.log('widths before drag:', before, '→ after drag:', after)

// 最大化中列
await page.getByText('进程字典', { exact: true }).locator('..').locator('button[title="最大化"]').click()
await page.waitForTimeout(400)
console.log('widths after maximize mid:', await colWidths())
// 还原
await page.getByText('进程字典', { exact: true }).locator('..').locator('button[title="还原"]').click()
await page.waitForTimeout(400)
console.log('widths after restore:', await colWidths())
// 最小化左列
await page.getByText('进程列表', { exact: true }).locator('..').locator('button[title="最小化"]').click()
await page.waitForTimeout(400)
console.log('widths after minimize left:', await colWidths())
await page.screenshot({ path: '/tmp/layout-min.png' })
// 还原左列
await page.locator('button[title="还原"]').first().click()
await page.waitForTimeout(400)
console.log('widths final:', await colWidths())
console.log('pageerrors:', errors.length ? errors : 'none')
await browser.close()
