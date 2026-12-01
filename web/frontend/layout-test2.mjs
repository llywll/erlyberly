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

const widths = () => page.evaluate(() => {
  const s = [...document.querySelectorAll('.eb-splitter')]
  if (!s.length) return null
  const left = s[0].previousElementSibling, mid = s[1].previousElementSibling, right = s[1].nextElementSibling
  const w = el => Math.round(el.getBoundingClientRect().width)
  return { left: w(left), mid: w(mid), right: w(right) }
})
console.log('initial:', await widths())

// 拖动左分隔条 +150px
let box = await page.locator('.eb-splitter').first().boundingBox()
await page.mouse.move(box.x + 3, box.y + 200)
await page.mouse.down()
await page.mouse.move(box.x + 3 + 150, box.y + 200, { steps: 10 })
await page.mouse.up()
await page.waitForTimeout(300)
console.log('after drag left splitter +150:', await widths())

// 右键进程 → 获取进程状态
await page.locator('.n-data-table tbody tr').first().click({ button: 'right' })
await page.waitForTimeout(500)
await page.getByText('获取进程状态', { exact: true }).click()
await page.waitForTimeout(2500)
const tabLabels = await page.evaluate(() => [...document.querySelectorAll('.eb-term-tabs .n-tabs-tab__label')].map(e => e.textContent?.trim()))
console.log('right-pane tabs:', tabLabels)

// 最大化中列
await page.locator('button[title="最大化"]').nth(1).click()
await page.waitForTimeout(400)
console.log('after maximize mid (左右应隐藏):', await widths())
// 还原
await page.locator('button[title="还原"]').first().click()
await page.waitForTimeout(400)
console.log('after restore:', await widths())
// 最小化左列
await page.locator('button[title="最小化"]').nth(0).click()
await page.waitForTimeout(400)
console.log('after minimize left:', await widths())
await page.screenshot({ path: '/tmp/layout-verify.png' })
console.log('pageerrors:', errors.length ? errors : 'none')
await browser.close()
