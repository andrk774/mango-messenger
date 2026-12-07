// Existing web screen + real WASM/IndexedDB; synthetic in-memory HTTP responses.
const {chromium}=require(process.env.PLAYWRIGHT_MODULE||'playwright');
const http=require('node:http'),fs=require('node:fs/promises'),path=require('node:path'),assert=require('node:assert/strict');
const root=path.resolve(__dirname,'../../..'),web=path.join(root,'backend/app/src/main/resources/web'),cryptoRoot=path.join(root,'crypto/mango-e2ee');
const output=path.resolve(process.env.MANGO_TEST_OUTPUT||'output/e2ee-chat-ui');
const server=http.createServer(async(req,res)=>{
 try {
  const pathname=new URL(req.url,'http://localhost').pathname;
  if(pathname.startsWith('/v1/')){res.writeHead(401,{'Content-Type':'application/json'});res.end(JSON.stringify({error:{message:'Test anonymous session'}}));return;}
  let file;
  if(pathname==='/web/') {
   let html=await fs.readFile(path.join(web,'web.html'),'utf8');
   // Keep all existing scripts: responsive navigation is part of the real screen.
   res.setHeader('Content-Type','text/html; charset=utf-8');res.end(html);return;
  }
  const name=path.basename(pathname);
  if(pathname.startsWith('/web/e2ee/'))file=path.join(cryptoRoot,name.startsWith('mango_e2ee')?'build/web':'web',name);
  else if(pathname.startsWith('/web/')&&/^[a-z0-9.-]+$/i.test(name))file=path.join(web,name);
  else throw Error('path');
  const type=file.endsWith('.wasm')?'application/wasm':/\.m?js$/.test(file)?'text/javascript':file.endsWith('.css')?'text/css':'image/svg+xml';
  res.setHeader('Content-Type',type);res.end(await fs.readFile(file));
 }catch {res.writeHead(404);res.end();}
});
(async()=>{
 await fs.mkdir(output,{recursive:true});await new Promise(r=>server.listen(0,'127.0.0.1',r));
 const browser=await chromium.launch({headless:true,...(process.env.CHROME_PATH?{executablePath:process.env.CHROME_PATH}:{})});
 try {
  const page=await browser.newPage({viewport:{width:1440,height:1000}}),errors=[];
  page.on('pageerror',e=>errors.push(e.message));
  await page.addInitScript(()=>{window.startRealtime=()=>{};window.realtimeReady=()=>true;});
  await page.goto(`http://127.0.0.1:${server.address().port}/web/`);await page.evaluate(()=>window.mangoInitialSession);
  await page.evaluate(async()=>{
   me={id:'ui-alice',displayName:'Алиса · тест'};access='synthetic';$('auth').hidden=true;$('app').hidden=false;
   const chat={id:'ui-chat',title:'Защищённый тестовый чат',type:'DIRECT',e2eeRequired:true,unreadCount:0,memberCount:2,lastEventSeq:0,myRole:'OWNER'};
   window.transportCalls=[];let sequence=1;
   api=async(path,body,method)=>{
    window.transportCalls.push({path,body,method});
    if(path==='/conversations')return {items:[chat]};
    if(path.includes('/status?'))return {active:true,included:true,epoch:1};
    if(path.includes('/events?'))return {items:[]};
    if(path.endsWith('/events')&&body)return {sequence:++sequence,epoch:1};
    throw Error('Unexpected test route: '+path);
   };
   const c=await window.mangoE2ee.client(),core=await import('/web/e2ee/mango_e2ee.js'),{MlsStore}=await import('/web/e2ee/durable-store.mjs');
   await c.store.initialize();const peer=await MlsStore.open('ui-bob',core.transition,'ui-peer');await peer.initialize();
   const ai=await c.store.apply('identity',{}),bi=await peer.apply('identity',{});
   await c.store.apply('trust_device',{identity:bi.identity,confirmed_fingerprint:bi.fingerprint});await peer.apply('trust_device',{identity:ai.identity,confirmed_fingerprint:ai.fingerprint});
   await c.store.apply('create',{group_id:chat.id});const kp=await peer.apply('key_package',{});
   const add=await c.store.apply('add',{group_id:chat.id,key_packages:[kp.key_package],expected_devices:[bi.identity.device_id]},{outboxId:'ui-add'});
   await c.store.apply('commit_accepted',{group_id:chat.id},{acknowledgeId:'ui-add'});await peer.apply('join',{group_id:chat.id,welcome:add.welcome},{inboxId:'ui-welcome'});
   await c.store.setting('protected-'+chat.id,true);window.uiPeer=peer;chats=[chat];await openChat(chat);
  });
  await page.locator('#message-text').fill('Проверка защищённого сообщения 🥭');await page.locator('#composer button[type=submit]').click();
  await page.locator('#messages .body').filter({hasText:'Проверка защищённого сообщения'}).waitFor();
  assert.equal(await page.evaluate(()=>transportCalls.filter(r=>r.body&&JSON.stringify(r.body).includes('Проверка защищённого сообщения')).length),0);
  await page.screenshot({path:path.join(output,'desktop-chat.png')});
  await page.locator('#e2ee-settings').click();await page.getByRole('button',{name:'Сохранить файл ключа',exact:true}).waitFor();
  const downloadEvent=page.waitForEvent('download');await page.getByRole('button',{name:'Сохранить файл ключа',exact:true}).click();
  const download=await downloadEvent;assert.equal(download.suggestedFilename(),'mango-device-key.json');
  const downloaded=JSON.parse(await fs.readFile(await download.path(),'utf8'));
  assert.deepEqual(Object.keys(downloaded).sort(),['fingerprint','identity','version']);
  assert.deepEqual(Object.keys(downloaded.identity).sort(),['account_id','device_id','signing_key']);
  const newCard=await page.evaluate(async()=>{
   const core=await import('/web/e2ee/mango_e2ee.js'),{MlsStore}=await import('/web/e2ee/durable-store.mjs');
   const fresh=await MlsStore.open('ui-alice',core.transition,'ui-new-device');await fresh.initialize();
   const value=await fresh.apply('identity',{});fresh.close();return {version:1,identity:value.identity,fingerprint:value.fingerprint};
  });
  const trustBefore=await page.evaluate(async()=>JSON.stringify((await (await mangoE2ee.client()).store.read()).state.trusted));
  const picker=page.getByLabel('Файл ключа другого устройства',{exact:true});
  await picker.setInputFiles({name:'mango-device-key.json',mimeType:'application/json',buffer:Buffer.from(JSON.stringify(newCard))});
  await page.locator('#toast').filter({hasText:'Ключ ещё не подтверждён'}).waitFor();
  assert.equal(await page.evaluate(async()=>JSON.stringify((await (await mangoE2ee.client()).store.read()).state.trusted)),trustBefore,'File import alone must not establish trust');
  const fingerprint=page.getByLabel('Отпечаток, сверенный лично или по независимому каналу');
  assert.equal(await fingerprint.inputValue(),'');
  await fingerprint.fill('0'.repeat(64));await page.getByRole('button',{name:'Подтвердить устройство',exact:true}).click();
  await page.getByRole('alert').filter({hasText:'Отпечаток устройства не совпадает'}).waitFor();
  assert.equal(await page.evaluate(async()=>JSON.stringify((await (await mangoE2ee.client()).store.read()).state.trusted)),trustBefore,'Wrong fingerprint must not establish trust');
  await fingerprint.fill(newCard.fingerprint.match(/.{1,8}/g).join(' '));await page.getByRole('button',{name:'Подтвердить устройство',exact:true}).click();
  await page.locator('#toast').filter({hasText:'Ключ подтверждён на этом устройстве'}).waitFor();
  assert.equal(await page.getByLabel('Идентификатор подтверждённого устройства',{exact:true}).inputValue(),newCard.identity.device_id);
  const trustedNow=await page.evaluate(async()=>JSON.stringify((await (await mangoE2ee.client()).store.read()).state.trusted));
  assert.notEqual(trustedNow,trustBefore);
  await picker.setInputFiles({name:'oversized.json',mimeType:'application/json',buffer:Buffer.alloc(4097,32)});
  await page.locator('#toast').filter({hasText:'превышает 4 КБ'}).waitFor();
  assert.equal(await page.getByLabel('Карточка другого устройства',{exact:true}).inputValue(),'');
  assert.equal(await page.evaluate(async()=>JSON.stringify((await (await mangoE2ee.client()).store.read()).state.trusted)),trustedNow);
  await page.screenshot({path:path.join(output,'desktop-device-verification.png')});
  await page.keyboard.press('Tab');assert.equal(await page.evaluate(()=>document.getElementById('modal').contains(document.activeElement)),true);
  await page.locator('#modal-close').click();
  // Missing bundle cannot send a flagged conversation using the old API.
  await page.evaluate(()=>{window.savedBridge=window.mangoE2ee;window.mangoE2ee=null;});
  await page.locator('#message-text').fill('Запрет открытой отправки');await page.locator('#composer button[type=submit]').click();
  await page.locator('#toast').filter({hasText:'Модуль шифрования недоступен'}).waitFor();
  assert.equal(await page.evaluate(()=>transportCalls.filter(r=>r.path.endsWith('/messages')&&r.body).length),0);
  await page.evaluate(async()=>{window.mangoE2ee=window.savedBridge;pending=null;await openChat(chats[0]);});
  await page.setViewportSize({width:390,height:844});await page.locator('#e2ee-settings').click();
  await page.getByRole('button',{name:'Сохранить файл ключа',exact:true}).waitFor();
  await page.screenshot({path:path.join(output,'mobile-device-verification.png')});
  assert.equal(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth),true,'Horizontal overflow');
  assert.deepEqual(errors,[]);
  console.log(JSON.stringify({passed:10,checks:['Existing composer uses ciphertext','Desktop and mobile screen rendered','Dialog keyboard focus retained','Missing encryption bundle blocks plaintext send','No uncaught browser errors','Export contains public identity only','Import does not establish trust','Wrong fingerprint rejected','Verified file selects device without copying an ID','Oversized key file rejected']},null,2));
 }finally{await browser.close();server.close();}
})().catch(e=>{console.error(e);server.close();process.exitCode=1;});
