import { test, expect } from '@playwright/test'
import { Buffer } from 'node:buffer'
import { readFile } from 'node:fs/promises'

const base = process.env.YITU_E2E_SOURCE
const btn = (page, name) => page.getByRole('button', { name, exact: true })
const field = (page, name) => page.getByLabel(name, { exact: true })
const url = path => new URL(path, base).href

async function signIn(page, path) {
  await page.goto(url(path))
  await field(page, '用户名').fill(process.env.YITU_E2E_SOURCE_USER ?? 'admin')
  await field(page, '密码').fill(process.env.YITU_E2E_SOURCE_PASSWORD)
  await btn(page, '登录').click()
  await expect(page).toHaveURL(url(path))
}

async function scene(page) {
  const response = await page.request.get(url('api/v1/palace/scene'))
  expect(response.ok()).toBeTruthy()
  return (await response.json()).data
}

async function context(browser, extra = {}) {
  return browser.newContext({
    ignoreHTTPSErrors: process.env.YITU_E2E_TRUST_LOCAL_CERT === 'true',
    viewport: { width: 1440, height: 1000 },
    ...extra,
  })
}

test('八个业务页、桌面和平板导航、手机抽屉及减少动态效果', async ({ browser }, info) => {
  test.setTimeout(90_000)
  const frame = await context(browser)
  try {
    const page = await frame.newPage()
    const loaded = []
    const errors = []
    page.on('request', request => loaded.push(request.url()))
    page.on('pageerror', error => errors.push(error.message))
    const trendRoute = '**/api/v1/insights/review-trend'
    await page.route(trendRoute, route => route.fulfill({ status: 503 }))
    await signIn(page, 'dashboard')
    await expect(page.getByText('暂时无法读取趋势，可刷新重试。')).toBeVisible()
    await expect(page.getByText('可学新知识', { exact: true })).toBeVisible()
    await page.unroute(trendRoute)
    await btn(page, '刷新').click()
    await expect(page.locator('.dashboard-secondary .day-bars li')).toHaveCount(7)
    await expect(page.getByRole('link', { name: /收集新知识/ })).toBeVisible()
    await page.screenshot({ path: info.outputPath('dashboard-desktop.png'), fullPage: true })
    expect(loaded.some(address => /\/PalaceView-[^/]+\.js/.test(address))).toBe(false)
    const pages = [
      ['dashboard', '记忆工作台'], ['review', '每日训练'], ['inbox', '收集与 AI 加工'],
      ['library', '知识卡库'], ['images', '图像联想'], ['insights', '复习分析'], ['settings', '设置'],
    ]
    for (const width of [1440, 1024, 820, 390, 360]) {
      await page.setViewportSize({ width, height: 900 })
      for (const [path, heading] of pages) {
        await page.goto(url(path))
        await expect(page.getByRole('heading', { name: heading, exact: true })).toBeVisible()
        expect(await page.evaluate(() => document.documentElement.scrollWidth), path + ' @' + width).toBe(width)
      }
      await page.goto(url('palace'))
      await expect(field(page, '三维宫殿编辑画布')).toBeVisible()
      expect(await page.evaluate(() => document.documentElement.scrollWidth), 'palace @' + width).toBe(width)
    }
    await page.setViewportSize({ width: 390, height: 844 })
    const nav = page.getByRole('navigation', { name: '手机快捷导航' })
    await expect(nav.getByRole('link')).toHaveCount(4)
    for (const name of ['工作台', '每日训练', '收集与 AI 加工', '记忆宫殿']) {
      const target = nav.getByRole('link', { name, exact: true })
      expect((await target.boundingBox()).height).toBeGreaterThanOrEqual(44)
    }
    await btn(page, '更多').click()
    const dialog = page.getByRole('dialog', { name: '更多功能' })
    await expect(dialog).toBeVisible()
    await expect(btn(page, '关闭')).toBeFocused()
    await page.screenshot({ path: info.outputPath('mobile-more.png'), fullPage: false })
    await page.keyboard.press('Escape')
    await expect(dialog).toBeHidden()
    await expect(btn(page, '更多')).toBeFocused()
    await btn(page, '更多').click()
    await page.setViewportSize({ width: 820, height: 900 })
    await expect(dialog).toBeHidden()
    await expect(page.getByRole('navigation', { name: '主要导航' }).getByRole('link', { name: '知识卡库' })).toBeEnabled()
    await page.setViewportSize({ width: 390, height: 844 })
    await btn(page, '更多').click()
    await dialog.getByRole('link', { name: '设置' }).click()
    await expect(page).toHaveURL(url('settings'))
    await expect(dialog).toBeHidden()
    await btn(page, '查看可清理文件').click()
    await expect(page.getByText('当前没有可清理的文件。')).toBeVisible()
    await expect(btn(page, '清理当前列表')).toHaveCount(0)
    await nav.getByRole('link', { name: '工作台' }).click()
    await expect(page.getByRole('heading', { name: '记忆工作台' })).toBeVisible()
    await page.emulateMedia({ reducedMotion: 'reduce' })
    expect(await page.locator('.dashboard-view').evaluate(view => getComputedStyle(view).animationName)).toBe('none')
    await page.evaluate(() => window.scrollTo(0, 0))
    await page.screenshot({ path: info.outputPath('dashboard-mobile.png') })
    await nav.getByRole('link', { name: '记忆宫殿' }).click()
    await expect(field(page, '三维宫殿编辑画布')).toBeVisible()
    const canvas = field(page, '三维宫殿编辑画布')
    const original = await canvas.screenshot()
    await btn(page, '顶视').click()
    const top = await canvas.screenshot()
    expect(top.equals(original)).toBe(false)
    // 四个面板共享同一绘制节点，切换时不重建画布。
    await canvas.evaluate(node => { node.dataset.continuity = 'true' })
    for (const label of ['属性', '场景列表', '布局', '物件库']) {
      await btn(page, label).click()
      await expect(canvas).toHaveAttribute('data-continuity', 'true')
    }
    await page.evaluate(() => window.scrollTo(0, 0))
    await page.screenshot({ path: info.outputPath('palace-mobile.png') })
    expect(loaded.filter(item => item.startsWith(new URL(base).origin)).every(item => item.startsWith(base))).toBe(true)
    expect(errors).toEqual([])
  } finally {
    await frame.close()
  }
})

test('无 WebGL 时仍可读属性，无效 GLB 保留场景', async ({ browser }) => {
  const frame = await context(browser)
  try {
    const page = await frame.newPage()
    await page.addInitScript(() => {
      const getContext = HTMLCanvasElement.prototype.getContext
      HTMLCanvasElement.prototype.getContext = function (kind, ...args) {
        return kind.startsWith('webgl') ? null : getContext.call(this, kind, ...args)
      }
    })
    await signIn(page, 'palace')
    await expect(page.getByText(/当前设备无法启动 WebGL/)).toBeVisible()
    const before = await scene(page)
    await btn(page, '场景列表').click()
    await page.locator('.palace-list button').filter({ hasText: '玄关检查牌' }).click()
    await expect(field(page, 'Y（米）')).toBeEnabled()
    await btn(page, '物件库').click()
    await page.locator('input[accept=".glb,model/gltf-binary"]').setInputFiles({
      name: 'invalid-glb.glb', mimeType: 'model/gltf-binary', buffer: Buffer.from('invalid'),
    })
    await expect(page.getByRole('alert')).toBeVisible()
    expect(await scene(page)).toEqual(before)
  } finally {
    await frame.close()
  }
})

async function pick(page) {
  await btn(page, '场景列表').click()
  await page.locator('.palace-list button').filter({ hasText: '玄关检查牌' }).click()
}

async function height(page, value) {
  const input = field(page, 'Y（米）')
  await input.fill(String(value))
  await input.press('Tab')
}

const saved = page => expect(page.locator('.palace-save-state')).toHaveText('已保存')

test('慢回包串行保存、双标签冲突导出和恢复', async ({ browser }) => {
  test.setTimeout(60_000)
  const frame = await context(browser)
  try {
    const page = await frame.newPage()
    await signIn(page, 'palace')
    await pick(page)
    const original = (await scene(page)).objects.find(item => item.name === '玄关检查牌')
    const route = '**/api/v1/palace/scene'
    let release
    let started
    const wait = new Promise(resolve => { release = resolve })
    const first = new Promise(resolve => { started = resolve })
    const payloads = []
    const intercept = async handler => {
      if (handler.request().method() !== 'PUT') return handler.continue()
      payloads.push(handler.request().postDataJSON())
      if (payloads.length === 1) {
        started()
        await wait
      }
      await handler.fulfill({ response: await handler.fetch() })
    }
    await page.route(route, intercept)
    try {
      await height(page, 1.61)
      await first
      await height(page, 1.73)
      await page.waitForTimeout(850)
      expect(payloads).toHaveLength(1)
      release()
      await saved(page)
      expect(payloads).toHaveLength(2)
      expect(payloads[0].expectedRevision).not.toBe(payloads[1].expectedRevision)
      expect(payloads[1].objects.find(item => item.id === original.id).position.y).toBe(1.73)
    } finally {
      release()
      await page.unroute(route, intercept)
    }

    const other = await frame.newPage()
    await other.goto(url('palace'))
    await pick(other)
    await height(other, 1.89)
    await saved(other)
    await height(page, 1.91)
    await expect(page.locator('.palace-save-state')).toHaveText('版本冲突')
    const download = page.waitForEvent('download')
    await btn(page, '导出本地草稿').click()
    const local = JSON.parse(await readFile(await (await download).path(),'utf8'))
    expect(local.objects.find(item => item.id === original.id).position.y).toBe(1.91)
    page.once('dialog', dialog => dialog.accept())
    await btn(page, '重新加载场景').click()
    await saved(page)
    await expect(field(page, 'Y（米）')).toHaveValue('1.89')

    // 恢复这条演示物件坐标，供后续端到端用例使用同一隔离实例。
    await height(other, original.position.y)
    await saved(other)
    expect((await scene(other)).objects.find(item => item.id === original.id)).toEqual(original)
  } finally {
    await frame.close()
  }
})

test('卡库选中态、手机确认框与知识卡删除', async ({ browser }, info) => {
  const frame = await context(browser)
  try {
    const page = await frame.newPage()
    const deletes = []
    page.on('request', request => {
      if (request.method() === 'DELETE') deletes.push(request.url())
    })
    const title = '浏览器验收 · 系统设计 ' + Date.now().toString().slice(-5)
    await signIn(page, 'inbox')
    await field(page, '知识标题').fill(title)
    await field(page, '原始内容').fill('复习卡测试原文')
    await field(page, '原文分类').fill('工程笔记')
    await btn(page, '仅保存原文').click()
    await expect(page).toHaveURL(/inbox\?note=/)
    const noteUrl = page.url()
    await btn(page, '开始人工加工').click()
    await field(page, '训练问题').fill('什么是应用路径前缀？')
    await field(page, '参考答案').fill('它用于区分同一个域名下的应用入口。')
    await page.getByRole('combobox', { name: /记忆类型/ }).selectOption('SEQUENCE')
    await btn(page, '保存草稿').click()
    await expect(page.getByRole('status')).toContainText('草稿已保存')
    await btn(page, '确认入库').click()
    await page.getByRole('link', { name: '打开知识卡', exact: true }).click()
    await expect(page).toHaveURL(/library\?card=/)
    const cardUrl = page.url()
    const card = page.locator('.knowledge-list').getByRole('button', { name: new RegExp(title) })
    await expect(card).toHaveAttribute('aria-pressed', 'true')
    await expect(card).toContainText('工程笔记')
    await expect(card).toContainText('顺序')
    await page.screenshot({ path: info.outputPath('knowledge-library-desktop.png'), animations: 'disabled' })

    await expect(page.getByText('服务端尚未配置 AI，可以继续手工加工。')).toBeVisible()
    const other = await frame.newPage()
    await other.goto(cardUrl)
    await field(other, '加工分类').fill('远端新增分类')
    await btn(other, '保存知识卡').click()
    await expect(other.getByRole('status')).toContainText('知识卡已保存')
    await other.close()

    await field(page, '参考答案').fill('本地更新答案')
    await btn(page, '保存知识卡').click()
    const comparison = page.getByRole('region', { name: '这张卡在其他窗口有更新' })
    await expect(comparison.getByText('远端新增分类')).toBeVisible()
    await expect(comparison.getByText('本地更新答案')).toBeVisible()
    await btn(page, '保留我的改动').click()
    await expect(field(page, '参考答案')).toHaveValue('本地更新答案')
    await expect(field(page, '加工分类')).toHaveValue('远端新增分类')
    await btn(page, '保存知识卡').click()
    await expect(page.getByRole('status')).toContainText('知识卡已保存')

    await field(page, '加工标题').fill('未保存的编辑')
    await btn(page, '删除知识卡').click()
    await expect(page.getByRole('alert').filter({ hasText: '请先保存或撤销编辑' })).toBeVisible()
    expect(deletes).toHaveLength(0)
    await btn(page, '撤销未保存编辑').click()

    await page.setViewportSize({ width: 390, height: 844 })
    expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBe(390)
    await expect(card).toBeHidden()
    await btn(page, '返回卡库').click()
    await field(page, '搜索知识卡').fill(title)
    await btn(page, '搜索').click()
    await card.click()
    await expect(page.getByRole('heading', { name: '知识卡详情' })).toBeFocused()
    await btn(page, '返回卡库').click()
    await expect(field(page, '搜索知识卡')).toHaveValue(title)
    await expect(card).toBeFocused()
    await card.click()
    await btn(page, '删除知识卡').click()
    const dialog = page.getByRole('dialog')
    await expect(dialog).toContainText(title)
    await expect(dialog).toContainText('删除后无法在卡库恢复')
    expect((await dialog.locator('.card-delete-dialog').boundingBox()).width).toBeLessThan(390)
    await page.screenshot({ path: info.outputPath('knowledge-delete-mobile.png'), animations: 'disabled' })
    await page.keyboard.press('Escape')
    await expect(dialog).toBeHidden()
    await expect(page).toHaveURL(cardUrl)
    expect(deletes).toHaveLength(0)

    await btn(page, '删除知识卡').click()
    await btn(page, '确认删除').click()
    await expect(page.getByRole('status')).toContainText('知识卡已删除')
    await expect(page).toHaveURL(url('library'))
    await expect(card).toHaveCount(0)
    expect(deletes).toHaveLength(1)
    expect(new URL(deletes[0]).pathname).toMatch(/\/api\/v1\/cards\//)
    await page.reload()
    await expect(card).toHaveCount(0)
    await page.goto(noteUrl)
    await expect(page.getByText('原文已保留，关联的知识卡已删除。')).toBeVisible()
    await expect(field(page, '原始内容')).toBeDisabled()
    await expect(page.getByRole('link', { name: '打开知识卡', exact: true })).toHaveCount(0)

    await btn(page, '用这条原文重新加工').click()
    await expect(page.getByRole('heading', { name: '人工加工草稿' })).toBeFocused()
    expect(page.url()).not.toBe(noteUrl)
    await expect(field(page, '原始内容')).toHaveValue('复习卡测试原文')
    await expect(field(page, '参考答案')).toHaveValue('')
    await field(page, '训练问题').fill('重新制卡后显示什么问题？')
    await field(page, '参考答案').fill('这是新卡的答案。')
    await btn(page, '保存草稿').click()
    await btn(page, '确认入库').click()
    await page.getByRole('link', { name: '打开知识卡', exact: true }).click()
    await expect(field(page, '参考答案')).toHaveValue('这是新卡的答案。')
    expect(page.url()).not.toBe(cardUrl)
  } finally {
    await frame.close()
  }
})

test('长答案审核和 AI 进度重连保留草稿', async ({ browser }) => {
  const frame = await context(browser, { viewport: { width: 390, height: 844 } })
  try {
    const page = await frame.newPage()
    await page.route('**/api/v1/ai/status', route =>
      route.fulfill({ json: { data: { available: true, reason: 'READY' } } }))
    let polls = 0
    let submitted = false
    const job = { id: 'long-card-job', kind: 'ANALYZE', status: 'RUNNING', attempt: 1, message: null }
    await page.route(url => url.pathname.endsWith('/api/v1/ai-jobs'), route => {
      if (!submitted) return route.fulfill({ json: { data: [] } })
      polls++
      if (polls === 2) return route.fulfill({ status: 503 })
      return route.fulfill({ json: { data: [{ ...job, status: polls >= 3 ? 'SUCCEEDED' : 'RUNNING' }] } })
    })
    await page.route('**/api/v1/notes/*/analysis-jobs', route => {
      submitted = true
      return route.fulfill({ status: 202, json: { data: job } })
    })
    await signIn(page, 'inbox')
    await field(page, '知识标题').fill('长答案审核')
    await field(page, '原始内容').fill(Array.from({ length: 14 }, (_, i) => `${i + 1}. 内容${i + 1}`).join('\n'))
    await btn(page, '仅保存原文').click()
    await btn(page, '开始人工加工').click()
    await field(page, '训练问题').fill('如何复述十四条？')
    const answer = Array.from({ length: 14 }, (_, i) => `${i + 1}. 【线索${i + 1}】正文${i + 1}`).join('\n')
    await field(page, '参考答案').fill(answer)
    await expect(field(page, '参考答案')).toHaveAttribute('rows', '14')
    await btn(page, '保存草稿').click()
    const noteAi = page.getByRole('region', { name: 'DeepSeek 加工' })
    await noteAi.getByRole('button', { name: '提交 AI 加工' }).click()
    await expect(noteAi.getByText('暂时无法读取进度，正在重连。')).toBeVisible()
    await noteAi.getByRole('button', { name: '载入结果' }).click()
    await expect(noteAi.getByText('暂时无法读取进度，正在重连。')).toHaveCount(0)
    await expect(page.getByRole('heading', { name: '人工加工草稿' })).toBeFocused()
    await expect(field(page, '参考答案')).toHaveValue(answer)
    expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBe(390)
  } finally {
    await frame.close()
  }
})
