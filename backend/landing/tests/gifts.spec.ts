import { test, expect, type Page } from '@playwright/test'

async function connect(page: Page, failAction = false, ai: boolean | 'unavailable' = true) {
  await page.goto('/web/gifts.html')
  await page.evaluate(({ failAction, ai }) => {
    const state = window as unknown as { giftTest: { actions: Record<string, unknown>[]; fail: boolean; designs: Record<string, unknown>[] } }
    const base = { supply: null, minted: 0, collectible: false }
    state.giftTest = { actions: [], fail: failAction, designs: [
      { ...base, id: '1', name: 'Сочное манго', art: 'mango', price: 10 },
      { ...base, id: '2', name: 'От всего сердца', art: 'heart', price: 25 },
      { ...base, id: '3', name: 'Счастливая звезда', art: 'star', price: 100, collectible: true, supply: 1000, minted: 1 },
      { ...base, id: '4', name: 'К новым высотам', art: 'rocket', price: 250, collectible: true, supply: 500, minted: 0 },
    ] }
    const channel = new MessageChannel()
    channel.port1.onmessage = event => {
      const request = JSON.parse(event.data)
      let status = 200
      let data: unknown = []
      if (request.path === '/users/me') data = { id: 'me' }
      else if (request.path === '/ai/images/status') {
        status = ai === 'unavailable' ? 503 : 200
        data = { enabled: ai === true }
      }
      else if (request.path === '/users/me/account') data = { points: 1200 }
      else if (request.path === '/gifts/catalog') data = state.giftTest.designs
      else if (request.path.includes('market=true')) data = [{ id: 'gift1', designId: '3', name: 'Счастливая звезда', art: 'star', collectible: true, serial: 14, mine: false, ownerName: 'Ирина', listingId: 'listing-123', price: 300 }]
      else if (request.path === '/gifts/actions') {
        state.giftTest.actions.push(request.body)
        if (state.giftTest.fail) { status = 503; data = { message: 'Ответ потерян. Попробуйте ещё раз.' }; state.giftTest.fail = false }
        else data = { ok: true, giftId: 'delivered' }
      } else if (request.path === '/gifts/generate') {
        status = 503; data = { message: 'Сервис изображений недоступен' }
      }
      channel.port1.postMessage(JSON.stringify({ id: request.id, status, data }))
    }
    window.postMessage('mango-native-gifts', location.origin, [channel.port2])
  }, { failAction, ai })
  await expect(page.getByRole('heading', { name: 'Маленький знак внимания' })).toBeVisible()
  await expect(page.locator('.gift-card')).toHaveCount(4)
}

for (const ai of [false, 'unavailable'] as const) {
  test(`native gift page hides generator when AI is ${ai}`, async ({ page }) => {
    await connect(page, false, ai)
    await expect(page.getByRole('button', { name: 'Создать с ИИ' })).toBeHidden()
    await page.getByRole('button', { name: /Сочное манго/ }).click()
    await expect(page.getByLabel('Кому · логин Messenger')).toBeVisible()
    expect(await page.evaluate(() => (window as unknown as { giftTest: { actions: unknown[] } }).giftTest.actions.length)).toBe(0)
  })
}

test('gift catalogue: desktop, keyboard, one send and recoverable failure retain operation id', async ({ page }) => {
  const errors: string[] = []
  page.on('pageerror', e => errors.push(e.message))
  page.on('console', m => { if (m.type() === 'error') errors.push(m.text()) })
  await connect(page, true)
  await page.screenshot({ path: 'test-results/gifts-desktop.png', fullPage: true })
  await page.getByRole('button', { name: /Сочное манго/ }).focus()
  await page.keyboard.press('Enter')
  await page.getByLabel('Кому · логин Messenger').fill('friend')
  await page.getByLabel('Ваше поздравление').fill('Спасибо за помощь!')
  await page.getByLabel('Скрыть отправителя').check()
  await page.getByRole('button', { name: 'Отправить · 10 баллов' }).click()
  await expect(page.getByText('Ответ потерян. Попробуйте ещё раз.')).toBeVisible()
  await expect(page.getByText('Подарок доставлен в коллекцию получателя')).not.toBeVisible()
  await page.getByRole('button', { name: 'Отправить · 10 баллов' }).click()
  await expect(page.getByText('Подарок доставлен в коллекцию получателя')).toBeVisible()
  const actions = await page.evaluate(() => (window as unknown as { giftTest: { actions: Record<string, unknown>[] } }).giftTest.actions)
  expect(actions).toHaveLength(2)
  expect(actions[0]).toEqual(actions[1])
  expect(actions[0]).toMatchObject({ action: 'SEND', recipient: 'friend', price: 10, anonymous: true })
  expect(errors).toEqual([])
})

test('market requires explicit confirmation and preserves the quoted listing', async ({ page }) => {
  await connect(page)
  await page.getByRole('button', { name: 'Маркет', exact: true }).click()
  await page.getByRole('button', { name: /Счастливая звезда/ }).click()
  await page.getByRole('button', { name: 'Купить за 300 баллов' }).click()
  await expect(page.getByRole('heading', { name: 'Подтвердите покупку' })).toBeVisible()
  expect(await page.evaluate(() => (window as unknown as { giftTest: { actions: unknown[] } }).giftTest.actions.length)).toBe(0)
  await page.getByRole('button', { name: 'Купить · 300 баллов' }).click()
  await expect(page.getByText('Подарок теперь ваш')).toBeVisible()
  expect(await page.evaluate(() => (window as unknown as { giftTest: { actions: unknown[] } }).giftTest.actions[0])).toMatchObject({ action: 'BUY', listingId: 'listing-123', price: 300, giftId: 'gift1' })
})

test('mobile dark catalogue fits, AI failure does not claim success or send a gift', async ({ page }) => {
  await page.setViewportSize({ width: 360, height: 800 })
  await page.emulateMedia({ colorScheme: 'dark', reducedMotion: 'reduce' })
  await connect(page)
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true)
  await page.screenshot({ path: 'test-results/gifts-mobile-dark.png', fullPage: true })
  await page.getByRole('button', { name: 'Создать с ИИ' }).click()
  await page.getByLabel('Название', { exact: true }).fill('Хрустальный кот')
  await page.getByLabel('Как выглядит подарок?').fill('Хрустальный кот с золотым сердцем')
  await page.getByRole('button', { name: 'Создать дизайн с ИИ' }).click()
  await expect(page.getByText('Сервис изображений недоступен')).toBeVisible()
  await expect(page.getByText('Дизайн сохранён в вашем каталоге')).not.toBeVisible()
  expect(await page.evaluate(() => (window as unknown as { giftTest: { actions: unknown[] } }).giftTest.actions.length)).toBe(0)
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true)
})

test('gifts open from the existing web account menu and release modal styles on close', async ({ page }) => {
  const errors: string[] = []
  page.on('pageerror', error => errors.push(error.message))
  await page.routeWebSocket('**/v1/ws', socket => { socket.onMessage(() => {}) })
  await page.route('**/v1/**', async route => {
    const path = new URL(route.request().url()).pathname
    const responses: Record<string, unknown> = {
      '/v1/site': { name: 'Mango', registrationOpen: true },
      '/v1/auth/options': { localLogin: true },
      '/v1/auth/refresh': { accessToken: 'browser-test', refreshToken: '' },
      '/v1/users/me': { id: 'me', username: 'demo', displayName: 'Мария' },
      '/v1/users/me/account': { points: 1200 },
      '/v1/admin/me': { role: 'USER' },
      '/v1/conversations': { items: [] },
      '/v1/gifts/catalog': [{ id: '1', name: 'Сочное манго', art: 'mango', price: 10, collectible: false, supply: null, minted: 0 }],
    }
    await route.fulfill({ json: responses[path] ?? { enabled: false, items: [] } })
  })
  await page.goto('/web/')
  await expect(page.locator('#app')).toBeVisible()
  await page.getByLabel('Ещё', { exact: true }).click()
  await page.locator('.rail-more-menu').getByRole('button', { name: 'Подарки', exact: true }).click()
  await expect(page.locator('dialog.gift-modal')).toBeVisible()
  await expect(page.getByRole('button', { name: /Сочное манго/ })).toBeVisible()
  await page.getByRole('button', { name: 'Закрыть окно' }).click()
  await expect(page.locator('#modal-body')).not.toHaveClass(/mango-gifts/)
  await page.setViewportSize({ width: 390, height: 844 })
  await page.getByLabel('Ещё', { exact: true }).click()
  await page.locator('.rail-more-menu').getByRole('button', { name: 'Подарки', exact: true }).click()
  await expect(page.getByRole('button', { name: /Сочное манго/ })).toBeVisible()
  expect(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth)).toBe(true)
  expect(errors).toEqual([])
})
