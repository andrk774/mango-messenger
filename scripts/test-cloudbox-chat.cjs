// node scripts/test-cloudbox-chat.cjs [path to playwright]. All HTTP requests use fixtures.
'use strict';
const {chromium} = require(process.argv[2] || 'playwright');
const assert = require('node:assert/strict');
const path = require('node:path');
const fs = require('node:fs');
const root = path.resolve(__dirname, '../backend/app/src/main/resources/web');
const mango = 'https://messenger.mangoecosystem.ru';
const cloud = 'https://cloud.mangoecosystem.ru';
const url = cloud + '/s/ABCD_efghi-123456789';
const user = {id:'a', username:'alice', displayName:'Алиса'};
const chats = ['DIRECT','GROUP'].map((type, i) => ({id:String(i), type, title:'Чат '+i, unreadCount:0}));
const space = {id:1, title:'Команда', channels:[{id:1, kind:'chat', name:'Канал', live:[], group:'Основное'}], topics:[], ready:true, canPost:true};
const messages = [], posts = [], errors = [];
let connected = true;
async function routeRequest(route) {
 const req = route.request(), {origin, pathname:p} = new URL(req.url());
 if (origin === cloud) return route.fulfill({contentType:'text/html', body:'<title>CloudBox</title>'});
 if (origin !== mango) return route.abort();
 if (p.startsWith('/web/')) {
  const name = p === '/web/' ? 'web.html' : p.slice(5);
  if (!/^[\w.-]+$/.test(name) || !fs.existsSync(path.join(root, name))) return route.fulfill({status:404});
  return route.fulfill({path:path.join(root, name)});
 }
 let json = {items:[]};
 if (p === '/v1/auth/options') json = {mango:connected, mode:connected ? 'hybrid' : 'standalone', localLogin:true};
 if (p === '/v1/auth/refresh') json = {accessToken:'test', refreshToken:'test'};
 if (p === '/v1/site') json = {name:'Mango',registrationOpen:true};
 if (p === '/v1/users/me') json = user;
 if (p === '/v1/conversations') json = {items:chats};
 if (p.endsWith('/messages')) {
  if (req.method() === 'POST') {
   json = {...req.postDataJSON(), id:'id', seq:1, senderId:user.id, createdAt:new Date().toISOString()};
   messages.push(json);
  } else json = {items:messages};
 }
 if (p === '/v1/spaces') {
  const data = req.postDataJSON();
  if (data.op === 'home') json = {spaces:[space], inbox:[], outbox:[], me:user.username};
  if (data.op === 'state') json = space;
  if (data.op === 'feed') json = {posts};
  if (data.op === 'send') posts.push({id:1, body:data.text, name:user.username, created:new Date().toISOString()});
 }
 return route.fulfill({json});
}

(async () => {
 const browser = await chromium.launch({executablePath:process.env.BROWSER_PATH});
 try {
  const context = await browser.newContext({viewport:{width:1200,height:800}});
  await context.routeWebSocket('**/*',socket=>socket.close());
  await context.route('**/*', routeRequest);
  const page = await context.newPage();
  page.setDefaultTimeout(5000);
  page.on('pageerror', e => errors.push(e.message));
  await page.goto(mango + '/web/');
  await page.waitForFunction(() => typeof openChat === 'function' && chats.length > 1);
  await page.evaluate(() => { protectedChatRequired = async () => false; return openChat(chats[0]); });
  const button = page.locator('#cloudbox-chat'), text = page.locator('#message-text');
  async function open(button) {
   const [popup] = await Promise.all([page.waitForEvent('popup'), button.click()]);
   await popup.waitForLoadState();
   const nonce = new URL(popup.url()).hash.split('/').pop();
   assert.match(nonce, /^[a-f0-9]{32}$/);
   assert.equal(popup.url(), cloud + '/?chat=1#/chat-share/messenger/' + nonce);
   await popup.evaluate(() => {
    window.acks = [];
    window.onmessage = e => window.acks.push(e.data);
   });
   return {popup, data:{type:'mango.cloudbox.share.v1', nonce, url}};
  }
  async function reply(popup, data) {
   await popup.evaluate(({data, mango}) => window.opener.postMessage(data, mango), {data, mango});
  }
  await text.fill('Описание');
  await page.evaluate(() => {
   const open = window.open.bind(window);
   window.open = (...args) => (window.fixturePopup = open(...args));
  });
  const {popup,data} = await open(button);
  await page.evaluate(({cloud,data}) => {
   for (const [origin,source] of [[cloud,window], ['https://example.test',window.fixturePopup]]) {
    window.dispatchEvent(new MessageEvent('message', {origin,source,data}));
   }
  }, {cloud,data});
  await reply(popup, {...data,nonce:'invalid'});
  for (const bad of [url+'?download', url+'#unsafe', url+'/sub', url.replace('ru/', 'ru.example/'), [url]]) {
   await reply(popup, {...data,url:bad});
  }
  await page.waitForTimeout(75);
  assert.equal(await text.inputValue(), 'Описание');
  await reply(popup,data);
  await popup.waitForFunction(() => window.acks.length === 1);
  assert.deepEqual(await popup.evaluate(() => window.acks[0]), {type:'mango.cloudbox.accept.v1',nonce:data.nonce});
  await reply(popup,data);
  await popup.close();
  assert.equal(await text.inputValue(), 'Описание\n' + url);
  assert.equal(messages.length,0);
  await page.locator('#composer button[type=submit]').click();
  // A shared file now goes through the same destination check as every other chat link.
  await page.locator('#messages').getByRole('button',{name:url,exact:true}).click();
  assert.equal(await page.locator('#messages a[href]').count(),0);
  const link = page.locator('#modal a.verified-destination');
  assert.equal(await link.getAttribute('href'),url);
  assert.equal(await link.getAttribute('referrerpolicy'),'no-referrer');
  await page.locator('#modal-close').click();
  assert.equal(messages.length,1);
  assert.equal(messages[0].body,'Описание\n' + url);

  await page.setViewportSize({width:320,height:720});
  await button.waitFor();
  assert.ok((await text.boundingBox()).width >= 100);
  assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth));
  const stale = await open(button);
  await page.evaluate(() => openChat(chats[1]));
  await text.fill('Другой чат');
  await reply(stale.popup,stale.data);
  await page.waitForTimeout(75);
  assert.equal(await text.inputValue(),'Другой чат');
  await stale.popup.close();
  const group = await open(button);
  await reply(group.popup, group.data);
  await group.popup.waitForFunction(() => window.acks.length === 1);
  await group.popup.close();
  assert.equal(await text.inputValue(), 'Другой чат\n' + url);
  assert.equal(messages.length, 1);
  await page.evaluate(() => { window.savedOpen = window.open; window.open = () => null; });
  await button.click();
  await page.locator('.cloudbox-fallback a[href="'+cloud+'/"]').waitFor();
  await page.locator('.cloudbox-fallback button').click();
  await page.evaluate(() => { window.open = window.savedOpen; });
  await page.setViewportSize({width:1200,height:800});
  await page.locator('#spaces-launch').click();
  await page.locator('#community-spaces .tile').first().click();
  const room = page.locator('#community-spaces .write');

  const picker = await open(room.locator('[aria-label="Добавить ссылку из CloudBox"]'));
  await reply(picker.popup, picker.data);
  await picker.popup.waitForFunction(() => window.acks.length === 1);
  await picker.popup.close();
  assert.equal(await room.locator('textarea').inputValue(),url);
  assert.equal(posts.length,0);
  await room.locator('.primary').click();
  await page.locator('#community-spaces a[href="'+url+'"]').waitFor();
  assert.equal(posts.length,1);

  connected = false;
  await page.reload();
  await page.evaluate(() => workspaceEcosystemRequest);
  assert.equal(await button.count(),0);
  assert.deepEqual(errors, []);
  console.log('CloudBox chat browser checks passed');
 } catch (err) {
  console.error('Browser errors', errors);
  throw err;
 } finally {
  await browser.close();
 }
})().catch(err => { console.error(err); process.exitCode=1; });
