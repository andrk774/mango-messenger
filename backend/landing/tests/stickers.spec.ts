import { test, expect, type Page } from '@playwright/test'

const pixel = 'iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+jE1sAAAAASUVORK5CYII='

test('phone sticker sheet keeps inputs readable and stays inside the viewport', async ({ page }) => {
  await page.setViewportSize({width:320,height:740})
  await connect(page, false)
  await page.getByRole('button', {name:'Мои стикеры',exact:true}).click()
  await expect(page.getByRole('heading',{name:'Добавить стикер'})).toBeVisible()
  expect(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth)).toBe(true)
  const name=page.getByLabel('Название стикера')
  expect(await name.evaluate(el=>parseFloat(getComputedStyle(el).fontSize))).toBeGreaterThanOrEqual(16)
  await name.fill('Лисёнок')
  await page.getByRole('button',{name:'Закрыть окно'}).click()
  await expect(page.locator('#modal')).not.toBeVisible()
})
type Sticker = { id: string; title: string; image: string; mimeType: string }
async function connect(page: Page, enabled = true) {
  const state = { enabled, statusFailed: false, statusWait: null as Promise<void> | null, generations: 0, generationWait: null as Promise<void> | null, failSave: false, failGeneration: false, sends: 0, writes: [] as { id: string }[], items: [] as Sticker[] }
  const errors: string[] = []
  page.on('pageerror', e => errors.push(e.message))
  await page.routeWebSocket('**/v1/ws', socket => { socket.onMessage(() => {}) })
  // These UI tests model an ordinary chat; MLS is covered by its separate suite.
  await page.route('**/web/e2ee-entry.js', route => route.fulfill({ contentType: 'application/javascript', body: 'window.mangoE2ee={protectedChat:async()=>false,clear(){}};' }))
  await page.route('**/v1/**', async route => {
    const request = route.request(), path = new URL(request.url()).pathname
    let data: unknown = { enabled: false, items: [] }, status = 200
    const responses: Record<string, unknown> = {
      '/v1/site': { name: 'Mango', registrationOpen: true }, '/v1/auth/options': { localLogin: true },
      '/v1/auth/refresh': { accessToken: 'browser-test', refreshToken: '' }, '/v1/users/me': { id: 'me', username: 'demo', displayName: 'Мария' },
      '/v1/users/me/account': { points: 1200 }, '/v1/admin/me': { role: 'USER' },
      '/v1/conversations': { items: [{ id: 'test-chat', title: 'Тестовый чат', type: 'DIRECT', unreadCount: 0 }] },
      '/v1/gifts/catalog': [{ id: 'gift1', name: 'Сочное манго', art: 'mango', price: 10, collectible: false, supply: null, minted: 0 }],
    }
    if (path in responses) data = responses[path]
    if (path === '/v1/ai/images/status') {
      await state.statusWait
      if (state.statusFailed) { status = 503; data = { message: 'Проверка временно недоступна' } }
      else data = { enabled: state.enabled }
    }
    if (path === '/v1/ai/images' && request.method() === 'POST') {
      state.generations++
      await state.generationWait
      if (state.failGeneration) { status = 503; data = { message: 'ИИ не создал изображение' } }
      else data = { image: pixel }
    }
    if (path === '/v1/stickers') {
      if (request.method() === 'POST') {
        const body = request.postDataJSON(); state.writes.push(body)
        if (state.failSave) { status = 503; data = { message: 'Соединение потеряно' }; state.failSave = false }
        else { if (!state.items.some(x => x.id === body.id)) state.items.push({ ...body, mimeType: 'image/png' }); status = 204 }
      } else data = { items: state.items.map(({ id, title, mimeType }) => ({ id, title, mimeType, size: 68 })) }
    }
    if (path.startsWith('/v1/stickers/')) {
      const id = path.split('/')[3], item = state.items.find(x => x.id === id)
      if (request.method() === 'DELETE') { state.items = state.items.filter(x => x.id !== id); status = 204 }
      else data = { image: item?.image ?? pixel, mimeType: 'image/png' }
    }
    if (path.endsWith('/messages') && request.method() === 'POST') state.sends++
    if (status === 204) await route.fulfill({ status })
    else await route.fulfill({ status, json: data })
  })
  await page.goto('/web/')
  await expect(page.locator('#app')).toBeVisible()
  await expect(page.getByRole('button', { name: 'Мои стикеры', exact: true })).toBeVisible()
  return { state, errors }
}

test('unconfigured AI hides every generator but keeps personal stickers and gifts', async ({ page }) => {
  const { state, errors } = await connect(page, false)
  await page.getByRole('button', { name: 'Мои стикеры', exact: true }).click()
  await expect(page.getByRole('heading', { name: 'Мои стикеры' })).toBeVisible()
  await expect(page.getByRole('heading', { name: 'Создать с ИИ' })).toBeHidden()
  await expect(page.getByRole('button', { name: 'Добавить в мои стикеры' })).toBeDisabled()
  await page.getByRole('button', { name: 'Закрыть окно' }).click()
  await page.getByLabel('Ещё', { exact: true }).click()
  await expect(page.getByRole('button', { name: 'Генератор стикеров' })).toBeHidden()
  await expect(page.getByRole('button', { name: 'Генератор подарков' })).toBeHidden()
  await page.locator('.rail-more-menu').getByRole('button', { name: 'Подарки', exact: true }).click()
  await expect(page.getByRole('button', { name: /Сочное манго/ })).toBeVisible()
  await expect(page.getByRole('button', { name: 'Создать с ИИ', exact: true })).toBeHidden()
  expect(state.generations).toBe(0); expect(errors).toEqual([])
})

test('uploaded sticker survives reopen, retries use one ID, picking preserves the draft and deletion is explicit', async ({ page }) => {
  const { state, errors } = await connect(page)
  await page.locator('.chat-item').click()
  await page.locator('#message-text').fill('Черновик сообщения')
  await page.locator('.creation-composer').getByRole('button', { name: 'Стикеры', exact: true }).click()
  await page.getByLabel('Картинка стикера').setInputFiles({ name: 'fox.png', mimeType: 'image/png', buffer: Buffer.from(pixel, 'base64') })
  await page.getByLabel('Название стикера').fill('Мой стикер')
  state.failSave = true
  await page.getByRole('button', { name: 'Добавить в мои стикеры' }).click()
  await expect(page.getByRole('alert')).toHaveText('Соединение потеряно')
  await page.getByRole('button', { name: 'Добавить в мои стикеры' }).click()
  await expect(page.getByRole('button', { name: 'Выбрать: Мой стикер' })).toBeVisible()
  expect(state.writes).toHaveLength(2); expect(state.writes[0].id).toBe(state.writes[1].id)
  await page.getByRole('button', { name: 'Закрыть окно' }).click()
  await page.locator('.creation-composer').getByRole('button', { name: 'Стикеры', exact: true }).click()
  await page.locator('#modal').evaluate(el => { el.scrollTop = 0 })
  await page.screenshot({ path: 'test-results/stickers-desktop-library.png' })
  await page.getByRole('button', { name: 'Выбрать: Мой стикер' }).click()
  await expect(page.locator('#modal')).not.toBeVisible()
  expect(await page.locator('#attachment').evaluate((input: HTMLInputElement) => input.files?.length)).toBe(1)
  await expect(page.locator('#message-text')).toHaveValue('Черновик сообщения')
  expect(state.sends).toBe(0)
  await page.locator('.creation-composer').getByRole('button', { name: 'Стикеры', exact: true }).click()
  page.once('dialog', d => d.accept())
  await page.getByRole('button', { name: 'Удалить стикер Мой стикер' }).click()
  await expect(page.locator('.sticker-count')).toHaveText('0')
  expect(state.items).toHaveLength(0); expect(errors).toEqual([])
})

test('AI generates a preview then saves only on request; phone dark layout fits', async ({ page }) => {
  await page.setViewportSize({ width: 390, height: 844 })
  await page.emulateMedia({ colorScheme: 'dark', reducedMotion: 'reduce' })
  const { state, errors } = await connect(page)
  await page.getByRole('button', { name: 'Создать стикер с ИИ', exact: true }).click()
  await page.getByLabel('Описание стикера').fill('Лиса радостно машет лапой')
  await page.getByRole('button', { name: 'Сгенерировать стикер' }).click()
  await expect(page.getByRole('img', { name: 'Предпросмотр стикера' })).toBeVisible()
  expect(state.generations).toBe(1); expect(state.items).toHaveLength(0); expect(state.sends).toBe(0)
  await page.getByRole('button', { name: 'Добавить в мои стикеры' }).click()
  await expect(page.getByRole('button', { name: 'Выбрать: Стикер с ИИ' })).toBeVisible()
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true)
  expect(await page.locator('#modal').evaluate(el => el.scrollWidth <= el.clientWidth)).toBe(true)
  await page.locator('#modal').evaluate(el => { el.scrollTop = 0 })
  await page.screenshot({ path: 'test-results/stickers-mobile-dark.png' })
  expect(errors).toEqual([])
})

test('closing an in-flight generator retains its one result without another request', async ({ page }) => {
  const { state, errors } = await connect(page)
  let release = () => {}
  state.generationWait = new Promise<void>(resolve => { release = resolve })
  await page.getByRole('button', { name: 'Создать стикер с ИИ', exact: true }).click()
  await page.getByLabel('Описание стикера').fill('Счастливый кот')
  await page.getByRole('button', { name: 'Сгенерировать стикер' }).click()
  await expect.poll(() => state.generations).toBe(1)
  await page.getByRole('button', { name: 'Закрыть окно' }).click()
  await page.getByRole('button', { name: 'Мои стикеры', exact: true }).click()
  await expect(page.getByRole('button', { name: 'Создаём стикер…' })).toBeDisabled()
  release()
  await expect(page.getByRole('img', { name: 'Предпросмотр стикера' })).toBeVisible()
  await expect(page.getByRole('button', { name: 'Добавить в мои стикеры' })).toBeEnabled()
  expect(state.generations).toBe(1); expect(state.items).toHaveLength(0); expect(errors).toEqual([])
})

test('configured gift shortcut opens generation; disabled provider removes it on reopen', async ({ page }) => {
  const { state, errors } = await connect(page)
  await page.getByRole('button', { name: 'Создать подарок', exact: true }).click()
  await expect(page.getByLabel('Как выглядит подарок?')).toBeVisible()
  await page.getByRole('button', { name: 'Закрыть окно' }).click()
  state.enabled = false
  await page.getByLabel('Ещё', { exact: true }).click()
  await page.locator('.rail-more-menu').getByRole('button', { name: 'Подарки', exact: true }).click()
  await expect(page.getByRole('button', { name: /Сочное манго/ })).toBeVisible()
  await expect(page.getByRole('button', { name: 'Создать с ИИ', exact: true })).toBeHidden()
  expect(errors).toEqual([])
})

test('AI status failure hides generators and pending gift check never shows the form', async ({ page }) => {
  const { state, errors } = await connect(page)
  await expect(page.getByRole('button', { name: 'Создать подарок', exact: true })).toBeVisible()
  let release = () => {}
  state.statusWait = new Promise<void>(resolve => { release = resolve })
  state.statusFailed = true
  await page.getByRole('button', { name: 'Создать подарок', exact: true }).click()
  await expect(page.getByText('Загружаем подарки…')).toBeVisible()
  await expect(page.getByLabel('Как выглядит подарок?')).toBeHidden()
  release()
  await expect(page.getByRole('button', { name: /Сочное манго/ })).toBeVisible()
  await expect(page.getByRole('button', { name: 'Создать с ИИ', exact: true })).toBeHidden()
  await page.getByRole('button', { name: 'Закрыть окно' }).click()
  await page.evaluate(async () => {
    await (window as unknown as { mangoCheckImageAI: (force: boolean) => Promise<boolean> }).mangoCheckImageAI(true)
  })
  await expect(page.getByRole('button', { name: 'Создать подарок', exact: true })).toBeHidden()
  await expect(page.getByRole('button', { name: 'Создать стикер с ИИ', exact: true })).toBeHidden()
  await page.getByRole('button', { name: 'Мои стикеры', exact: true }).click()
  await expect(page.getByRole('heading', { name: 'Создать с ИИ' })).toBeHidden()
  await expect(page.getByRole('heading', { name: 'Добавить стикер' })).toBeVisible()
  expect(state.generations).toBe(0); expect(errors).toEqual([])
})

test('failed generation keeps the uploaded file and does not claim success', async ({ page }) => {
  const { state } = await connect(page); state.failGeneration = true
  await page.getByRole('button', { name: 'Мои стикеры', exact: true }).click()
  await page.getByLabel('Картинка стикера').setInputFiles({ name: 'original.png', mimeType: 'image/png', buffer: Buffer.from(pixel, 'base64') })
  await page.getByLabel('Описание стикера').fill('Тестовый персонаж')
  await page.getByRole('button', { name: 'Сгенерировать стикер' }).click()
  await expect(page.getByRole('alert')).toContainText('ИИ не создал изображение')
  await expect(page.getByLabel('Название стикера')).toHaveValue('original')
  expect(state.items).toHaveLength(0); expect(state.sends).toBe(0)
  await page.screenshot({ path: 'test-results/stickers-desktop.png' })
})
