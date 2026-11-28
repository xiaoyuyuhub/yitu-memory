import { test, expect } from '@playwright/test'
import { readFile } from 'node:fs/promises'
import { Buffer } from 'node:buffer'
import { randomUUID } from 'node:crypto'

const src = process.env.YITU_E2E_SOURCE
const dst = process.env.YITU_E2E_TARGET
const title = 'S5 端到端知识 ' + randomUUID().slice(0, 8)
const question = '怎样核对备份中的复习状态？'
const answer = '比较源和目标实例的排期与评分。'
const practice = '隔离实例恢复完成后核对文件摘要。'

const btn = (page, name) => page.getByRole('button', { name, exact: true })
const link = (page, name) => page.getByRole('link', { name, exact: true })
const field = (page, name) => page.getByLabel(name, { exact: true })

function namedUrl(base, path) {
  return new URL(path, base).href
}

async function get(page, base, path) {
  const response = await page.request.get(namedUrl(base, 'api/v1/' + path))
  expect(response.ok(), path + ' HTTP ' + response.status()).toBeTruthy()
  return (await response.json()).data
}

async function login(page, account, password) {
  await field(page, '用户名').fill(account)
  await field(page, '密码').fill(password)
  await btn(page, '登录').click()
}

async function capture(page, name) {
  const downloaded = page.waitForEvent('download')
  await link(page, name).click()
  const archive = await downloaded
  expect(await archive.failure()).toBeNull()
  return readFile(await archive.path())
}

function glb() {
  const description = Buffer.from(JSON.stringify({
    asset: { version: '2.0' }, scene: 0, scenes: [{ nodes: [0] }],
    nodes: [{ mesh: 0 }], meshes: [{ primitives: [{ attributes: { POSITION: 0 } }] }],
    buffers: [{ byteLength: 36 }], bufferViews: [{ buffer: 0, byteLength: 36, target: 34962 }],
    accessors: [{ bufferView: 0, count: 3, componentType: 5126, type: 'VEC3', min: [0, 0, 0], max: [1, 1, 0] }],
  }))
  const padded = (description.length + 3) & ~3
  const file = Buffer.alloc(28 + padded + 36)
  for (const [index, value] of [0x46546c67, 2, file.length, padded, 0x4e4f534a].entries()) {
    file.writeUInt32LE(value, index * 4)
  }
  file.fill(32, 20, 20 + padded)
  description.copy(file, 20)
  file.writeUInt32LE(36, 20 + padded)
  file.writeUInt32LE(0x004e4942, 24 + padded)
  ;[0, 0, 0, 1, 0, 0, 0, 1, 0].forEach((value, index) => file.writeFloatLE(value, 28 + padded + index * 4))
  return file
}

test('HTTPS 门户完整业务链路与不同账号隔离恢复', async ({ browser }, info) => {
  test.setTimeout(150_000)
  expect(src && dst && src !== dst && src.endsWith('/') && dst.endsWith('/'),
    '配置两个带尾斜杠、不同路径的隔离验收入口').toBeTruthy()
  const source = new URL(src)
  const target = new URL(dst)
  const credentials = process.env
  expect(credentials.YITU_E2E_SOURCE_PASSWORD && credentials.YITU_E2E_TARGET_PASSWORD,
    '由环境提供两个测试账号密码').toBeTruthy()
  const options = {
    ignoreHTTPSErrors: credentials.YITU_E2E_TRUST_LOCAL_CERT === 'true',
    viewport: { width: 1440, height: 1000 },
  }
  const sourceContext = await browser.newContext(options)
  const targetContext = await browser.newContext(options)
  const page = await sourceContext.newPage()
  const restore = await targetContext.newPage()
  const outside = []
  const pageErrors = []
  for (const [context, base] of [[sourceContext, source], [targetContext, target]]) {
    context.on('request', request => {
      const url = new URL(request.url())
      if (['http:', 'https:'].includes(url.protocol) &&
        (url.origin !== base.origin || !url.pathname.startsWith(base.pathname))) outside.push(request.url())
    })
  }
  for (const tab of [page, restore]) tab.on('pageerror', error => pageErrors.push(error.message))
  const png = Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+a8RgAAAAASUVORK5CYII=', 'base64')
  const imageFile = { name: 's5-badge.png', mimeType: 'image/png', buffer: png }
  const model = glb()
  let card
  let scene
  let archive
  let review
  let diagramId
  let schedule
  let summary
  try {
    await test.step('深链接登录与受保护路径', async () => {
      await page.goto(namedUrl(src, 'inbox?from=portal'))
      await login(page, credentials.YITU_E2E_SOURCE_USER ?? 'admin', credentials.YITU_E2E_SOURCE_PASSWORD)
      await expect(page).toHaveURL(namedUrl(src, 'inbox?from=portal'))
      const cookie = (await sourceContext.cookies()).find(item => item.name === 'YITU_SESSION')
      expect(cookie).toMatchObject({ path: source.pathname.slice(0, -1), secure: source.protocol === 'https:', httpOnly: true })
      expect((await page.request.get(namedUrl(src, 'api/v1/unknown'))).status()).toBe(404)
    })

    await test.step('保存原文、人工加工、PNG 关联并审核入库', async () => {
      await field(page, '知识标题').fill(title)
      await field(page, '原始内容').fill('通过隔离实例核对归档。')
      await field(page, '原文分类').fill('交付验收')
      await btn(page, '仅保存原文').click()
      await btn(page, '开始人工加工').click()
      await field(page, '训练问题').fill(question)
      await field(page, '参考答案').fill(answer)
      await field(page, '记忆联想').fill('一个有复核标签的文件夹')
      await field(page, '应用情景').fill(practice)
      await field(page, '联想图片').setInputFiles(imageFile)
      await expect(page.getByAltText('联想图片预览')).toBeVisible()
      await expect.poll(() => page.getByAltText('联想图片预览').evaluate(img => img.naturalWidth)).toBe(1)
      await btn(page, '保存草稿').click()
      await btn(page, '确认入库').click()
      await link(page, '打开知识卡').click()
      await expect(field(page, '训练问题')).toHaveValue(question)
      card = (await get(page, src, 'cards?q=' + encodeURIComponent(title))).items[0]
      expect(card.title).toBe(title)
    })

    await test.step('独立回忆、实践、评分和 FSRS 统计', async () => {
      await link(page, '单卡训练').click()
      await btn(page, '开始训练').click()
      await expect(page.getByRole('heading', { name: question })).toBeVisible()
      await field(page, '我的回忆').fill(answer)
      await Promise.all([
        page.waitForResponse(response => response.url().endsWith("/recall") && response.ok()),
        btn(page, "保存回忆").click(),
      ])
      await page.reload()
      await expect(field(page, '我的回忆')).toHaveValue(answer)
      await btn(page, '揭晓答案').click()
      await expect(page.getByText(answer, { exact: true }).last()).toBeVisible()
      await field(page, '应用实践（选填）').fill(practice)
      await btn(page, '保存实践').click()
      await expect(btn(page, '记得')).toHaveAccessibleDescription('正常想起来')
      await btn(page, '记得').click()
      await expect(page.getByRole('status')).toContainText('评分已保存')
      await expect(page.getByRole('heading', { name: '本次训练完成' })).toBeVisible()
      review = (await get(page, src, 'cards/' + card.id + '/reviews'))[0]
      expect(review).toMatchObject({ rating: 3, hintUsed: false, source: 'NATIVE' })
      schedule = await get(page, src, 'cards/' + card.id)
      expect(Date.parse(schedule.dueAt)).toBeGreaterThan(Date.parse(review.reviewedAt))
      summary = await get(page, src, 'dashboard')
      expect(summary.totalReviews).toBeGreaterThan(0)
      const svg = '<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 20 20"><circle cx="10" cy="10" r="5"/></svg>'
      const csrf = await get(page, src, 'auth/csrf')
      const drawing = await page.request.put(namedUrl(src, 'api/v1/cards/' + card.id + '/svg'), {
        headers: { [csrf.headerName]: csrf.token }, data: { version: schedule.version, svg },
      })
      expect(drawing.ok()).toBeTruthy()
      diagramId = (await drawing.json()).data
    })

    await test.step('编辑宫殿、加载 PNG 与 GLB、刷新保持场景', async () => {
      await link(page, '记忆宫殿').click()
      await expect(page.getByLabel('三维宫殿编辑画布')).toBeVisible()
      let releaseCards
      const cardsReady = new Promise(resolve => { releaseCards = resolve })
      const cardResponse = page.waitForResponse(response => new URL(response.url()).pathname.endsWith('/cards') && response.ok())
      const intercept = async route => {
        await cardsReady
        await route.continue()
      }
      await page.route('**/api/v1/cards?*', intercept)
      try {
        await btn(page, '文字标签').click()
        await field(page, '名称').fill('S5 归档标记')
        releaseCards()
        await cardResponse
        await page.getByRole('option', { name: title, exact: true }).waitFor({ state: 'attached' })
        await expect(field(page, '名称')).toHaveValue('S5 归档标记')
        await field(page, '名称').press('Tab')
      } finally {
        releaseCards()
        await page.unroute('**/api/v1/cards?*', intercept)
      }
      await field(page, 'Y（米）').fill('2.125')
      await field(page, 'Y（米）').press('Tab')
      await btn(page, '保存场景').click()
      await expect(page.locator('.palace-save-state')).toHaveText('已保存')
      for (const [selector, asset] of [
        ['input[accept="image/png,image/jpeg,image/webp"]', imageFile],
        ['input[accept=".glb,model/gltf-binary"]', { name: 's5-triangle.glb', mimeType: 'model/gltf-binary', buffer: model }],
      ]) {
        await btn(page, '物件库').click()
        await page.locator(selector).setInputFiles(asset)
        await expect(field(page, '名称')).toHaveValue(asset.name)
        await expect(page.locator('.palace-save-state')).toHaveText('已保存')
      }
      await page.reload()
      await btn(page, '场景列表').click()
      await page.locator('.palace-list button').filter({ hasText: 'S5 归档标记' }).click()
      await expect(field(page, 'Y（米）')).toHaveValue('2.125')
      scene = await get(page, src, 'palace/scene')
      const triangle = scene.objects.find(item => item.name === 's5-triangle.glb')
      expect(triangle.kind).toBe('GLB')
      expect(await (await page.request.get(namedUrl(src, 'api/v1/assets/' + triangle.assetId + '/content'))).body()).toEqual(model)
      await link(page, '设置').click()
      archive = await capture(page, '导出完整备份')
      expect(archive.subarray(0, 2).toString()).toBe('PK')
    })

    await test.step('目标为空时预检、明确恢复、重新登录及逐项对比', async () => {
      await restore.goto(namedUrl(dst, 'settings'))
      const user = credentials.YITU_E2E_TARGET_USER ?? 'admin'
      await login(restore, user, credentials.YITU_E2E_TARGET_PASSWORD)
      await expect(restore.getByRole('heading', { name: '备份与恢复' })).toBeVisible()
      expect((await get(restore, dst, 'cards')).items).toHaveLength(0)
      expect((await get(restore, dst, 'notes')).items).toHaveLength(0)
      await field(restore, '校验 ZIP 或 V6 JSON').setInputFiles({
        name: 'YITU_BACKUP.zip', mimeType: 'application/zip', buffer: archive,
      })
      await expect(restore.getByRole('heading', { name: '覆盖当前业务数据' })).toBeVisible()
      await expect(btn(restore, '确认恢复')).toBeDisabled()
      await field(restore, '输入「覆盖数据」确认').fill('覆盖数据')
      await btn(restore, '确认恢复').click()
      await expect(restore).toHaveURL(new RegExp('/login'))
      expect((await restore.request.get(namedUrl(dst, 'api/v1/auth/me'))).status()).toBe(401)
      await login(restore, user, credentials.YITU_E2E_TARGET_PASSWORD)
      await expect(restore.getByText('恢复完成。恢复前的 ZIP 可在下方下载。')).toBeVisible()
      await expect(restore.getByRole('link', { name: /下载预备份/ })).toBeVisible()
      const restored = await get(restore, dst, 'cards/' + card.id)
      expect(restored).toMatchObject({ title, dueAt: schedule.dueAt, visualAssetId: diagramId })
      expect((await get(restore, dst, 'cards/' + card.id + '/reviews'))[0]).toEqual(review)
      expect((await get(restore, dst, 'cards/' + card.id + '/practices'))[0].content).toBe(practice)
      expect(await get(restore, dst, 'palace/scene')).toEqual(scene)
      expect((await get(restore, dst, 'dashboard')).totalReviews).toBe(summary.totalReviews)
      const picture = scene.objects.find(item => item.kind === 'IMAGE')
      const triangle = scene.objects.find(item => item.kind === 'GLB')
      expect(await (await restore.request.get(namedUrl(dst, 'api/v1/assets/' + picture.assetId + '/content'))).body()).toEqual(png)
      expect(await (await restore.request.get(namedUrl(dst, 'api/v1/assets/' + triangle.assetId + '/content'))).body()).toEqual(model)
      const diagram = await restore.request.get(namedUrl(dst, 'api/v1/assets/' + diagramId + '/content'))
      expect(diagram.headers()['content-type']).toContain('image/svg+xml')
      expect(await diagram.text()).toContain('<circle')
      await restore.screenshot({ path: info.outputPath('restored-settings.png'), fullPage: true })
      await restore.setViewportSize({ width: 390, height: 844 })
      const panel = restore.getByRole('heading', { name: '备份与恢复' })
      await panel.scrollIntoViewIfNeeded()
      expect(await restore.evaluate(() => document.documentElement.scrollWidth)).toBe(390)
      await restore.locator('.backup-panel').screenshot({ path: info.outputPath('restored-backup-mobile.png') })
    })
    expect(pageErrors).toEqual([])
    expect(outside).toEqual([])
  } finally {
    await Promise.allSettled([sourceContext.close(), targetContext.close()])
  }
})
