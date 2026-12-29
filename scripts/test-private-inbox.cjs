// node scripts/test-private-inbox.cjs [playwright module] [web directory]
// Browser-only fixtures. No network traffic, devices or actual screen capture.
'use strict';
const assert=require('node:assert/strict'),fs=require('node:fs'),path=require('node:path');
const {chromium}=require(process.argv[2]||'playwright');
const root=path.resolve(process.argv[3]||path.join(__dirname,'../backend/app/src/main/resources/web'));
const origin='https://messenger.example';
const chat={id:'b',type:'DIRECT',title:'lena',isFavourite:true,unreadCount:1};
function mediaFixture(){
 const log=window.captureLog={pc:[],screens:[],tracks:[],sent:[]};
 function stream(kinds){
  const tracks=kinds.map(kind=>({kind,getSettings(){return {displaySurface:log.surface};},stop(){this.stopped=true;}}));
  log.tracks.push(...tracks);
  return {getTracks:()=>tracks,getVideoTracks:()=>tracks.filter(t=>t.kind==='video'),getAudioTracks:()=>tracks.filter(t=>t.kind==='audio')};
 }
 const devices=Object.assign(new EventTarget(),{
  getDisplayMedia:async options=>{log.screens.push(options);return stream(['video','audio']);},
  getUserMedia:async()=>stream(['audio'])
 });
 Object.defineProperty(navigator,'mediaDevices',{value:devices,configurable:true});
 window.RTCPeerConnection=class{
  constructor(config){log.pc.push(config);this.id=log.pc.length;this.trans=[];}
  addTransceiver(){const tr={sender:{replaceTrack:async track=>log.sent.push([this.id,track?.kind||'off'])}};this.trans.push(tr);return tr;}
  getTransceivers(){return this.trans;}
  async createOffer(){return {type:'offer',sdp:'fixture'};}
  async setLocalDescription(d){this.localDescription=d;}
  close(){}
 };
}
async function run(browser,width){
 const ctx=await browser.newContext({viewport:{width,height:820},serviceWorkers:'block'});
 const errors=[],external=[],ops=[],receipts=[];
 const intro={name:'lena',note:'Текст https://example.org/ <img src=x>\u202e',created:'2026-12-15T08:00:00Z'};
 const inbox=[intro,{...intro,name:'mango',note:'Служба Mango'}];
 let deny=true,approval=false,turn=false,live=['test'],peers=[{peer:'a',name:'test'},{peer:'b',name:'lena'}];
 await ctx.routeWebSocket('**/*',ws=>ws.close());
 await ctx.route('**/*',async route=>{
  const req=route.request(),{origin:host,pathname:p}=new URL(req.url());
  if(host!==origin){external.push(host);return route.abort();}
  if(p==='/web/livekit-client.umd.js')return route.fulfill({body:'',contentType:'application/javascript'});
  if(p.startsWith('/web/')){
   const name=p==='/web/'?'web.html':p.slice(5);
   if(!/^[\w.-]+$/.test(name)||!fs.existsSync(path.join(root,name)))return route.fulfill({status:404});
   return route.fulfill({path:path.join(root,name)});
  }
  let json={items:[]};
  if(p==='/v1/auth/options')json={mango:true,mode:'hybrid',localLogin:true};
  if(p==='/v1/auth/refresh')json={accessToken:'test',refreshToken:'test'};
  if(p==='/v1/site')json={name:'Mango',registrationOpen:true};
  if(p==='/v1/users/me')json={id:'a',username:'test',displayName:'Тест'};
  if(p==='/v1/conversations')json={items:[chat]};
  if(p==='/v1/conversations/b/members')json={items:[{userId:'a',username:'test'},{userId:'b',username:'lena_old'}]};
  if(p.endsWith('/read')||p.endsWith('/messages'))receipts.push(p);
  if(p==='/v1/spaces'){
   const body=req.postDataJSON();ops.push(body);json={};
   if(body.op==='home')json={me:'test',spaces:[{title:'Клуб',id:1}],inbox,outbox:[],approval};
   if(body.op==='approval'){
    if(deny)return route.fulfill({status:403,json:{message:'Не сохранено'}});
    approval=body.enabled;
   }
   if(body.op==='answer')inbox.splice(inbox.findIndex(x=>x.name===body.name),1);
   if(body.op==='state')json={id:1,title:'Клуб',members:[{name:'admin',owner:true}],bot:'Друг',
    command:'rules',topics:[],ready:true,speak:true,share:true,canPost:true,
    channels:[{id:5,name:'Общая',group:'Обсуждение',kind:'voice',live}]};
   if(body.op==='feed')json={posts:[{id:1,name:'lena',bot:'Друг',tag:'poll',body:'Вопрос',agree:1,disagree:0,created:intro.created}]};
   if(['connect','pulse'].includes(body.op))json={peer:'a',peers,packets:[],iceServers:turn?[{urls:['turn:example.org']}]:[]};
  }
  return route.fulfill({json});
 });
 try{
  const page=await ctx.newPage();page.on('pageerror',e=>{errors.push(e.message);console.error(e.message);});page.setDefaultTimeout(9000);
  await page.addInitScript(mediaFixture);
  await page.goto(origin+'/web/');await page.waitForFunction(()=>typeof openChat==='function'&&chats.length===1);
  const spaces=page.locator('#community-spaces'),card=spaces.locator('.intro').first(),click=(where,name)=>where.getByRole('button',{name,exact:true}).click();
  await page.locator('#chat-requests').click();await card.waitFor();
  await card.locator('summary').click();
  assert.match(await card.innerText(),/\[U\+202E\]/);
  assert.equal(await card.locator('a,img').count(),0);
  await click(card,'Сверить с чатами');await card.getByText(/lena_old/).waitFor();
  assert(ops.every(x=>x.op==='home'));assert.deepEqual(receipts,[]);
  assert.equal(await spaces.locator('.content').evaluate(e=>e.scrollWidth<=e.clientWidth+1),true);
  if(process.env.INBOX_SHOTS)await page.screenshot({path:path.join(process.env.INBOX_SHOTS,width+'.png')});
  await spaces.locator('[name=enabled]').check();await click(spaces,'Сохранить');
  await spaces.getByText('Не сохранено',{exact:true}).waitFor();
  assert(!approval);assert(!(await spaces.locator('[name=enabled]').isChecked()));
  deny=false;
  await spaces.locator('[name=enabled]').check();await click(spaces,'Сохранить');
  await spaces.locator('.request-policy').getByText('Согласие включено').waitFor();assert(approval);
  await click(card,'Принять');await click(card,'Отмена');
  await click(card,'Принять');intro.note='Текст изменён';
  await click(card,'Разрешить чат');await spaces.getByText(/Запрос изменился/).waitFor();
  assert(!ops.some(o=>o.op==='answer'));
  await card.locator('summary').click();await click(card,'Игнорировать');
  await card.locator('[name=reason]').selectOption('Спам');await click(card,'Скрыть запрос');
  await spaces.locator('.local-reasons').waitFor();
  assert.deepEqual(ops.filter(o=>o.op==='answer'),[{op:'answer',name:'lena',yes:false}]);
  assert(!JSON.stringify(ops).includes('Спам'));
  await spaces.locator('.local-reasons summary').click();page.once('dialog',d=>d.accept());
  await click(spaces,'Очистить причины');await spaces.locator('.local-reasons').waitFor({state:'detached'});
  await card.locator('summary').click();await click(card,'Принять');await click(card,'Разрешить чат');
  await spaces.getByText('Пока нет новых запросов.').waitFor();
  assert.deepEqual(ops.filter(o=>o.op==='answer').at(-1),{op:'answer',name:'mango',yes:true});
  await spaces.locator('[name=name]').fill('@alex');
  await spaces.locator('[name=text]').fill('Тестовый текст');
  page.once('dialog',d=>{assert.match(d.message(),/@alex/);return d.dismiss();});
  await click(spaces,'Отправить запрос');
  assert(!ops.some(o=>o.op==='request'));
  page.once('dialog',d=>d.accept());await click(spaces,'Отправить запрос');
  await spaces.getByText('Запрос учтён').waitFor();
  assert.deepEqual(ops.filter(o=>o.op==='request'),[{op:'request',name:'alex',text:'Тестовый текст'}]);
  assert(await page.evaluate(()=>chatSecurity.hidden()));
  await click(spaces,'Закрыть');
  inbox.push(...['older','changed','oldest'].map(name=>({...intro,name,created:'2020-01-01T12:00:00Z'})),
    {...intro,name:'new',created:new Date().toISOString()});
  await page.evaluate(()=>chatSecurity.options());
  await page.locator('[name=buttonOnly]').check();await page.locator('[name=privateInput]').check();
  await click(page,'Запросы и согласие на переписку');
  await spaces.getByText('Согласие включено').waitFor();assert.deepEqual(receipts,[]);
  await spaces.getByText('Старше месяца · 3').click();
  page.once('dialog',d=>d.dismiss());await click(spaces,'Скрыть старые запросы');
  assert.equal(inbox.length,4);inbox[1].created=new Date().toISOString();
  page.once('dialog',d=>d.accept());await click(spaces,'Скрыть старые запросы');
  await spaces.getByText(/Скрыто 2 из 3/).waitFor();
  assert.deepEqual(inbox.map(x=>x.name),['changed','new']);
  assert.deepEqual(ops.filter(o=>o.op==='answer').slice(-2).map(o=>[o.name,o.yes]),[['older',false],['oldest',false]]);
  console.log('PASS',width,'readless, comparison, confirmation, stale request, private notes, server preference');
  if(width<700)return;
  await spaces.locator('.navitem').filter({hasText:'Клуб'}).click();
  await spaces.getByText(/владелец сервера @admin/).waitFor();
  await spaces.getByText(/Участники видят итоги/).waitFor();
  assert.match(await spaces.locator('.heading').textContent(),/Бот · Клуб/);
  const draft=spaces.locator('textarea[name=text]');await draft.fill('текст');await draft.press('Enter');
  assert.equal(await draft.inputValue(),'текст\n');assert.equal(await draft.getAttribute('spellcheck'),'false');
  assert(!ops.some(o=>o.op==='send'));
  await spaces.locator('[name=relay]').check();live=['test','lena'];
  await spaces.locator('#join-voice').click();await spaces.getByText(/Состав комнаты изменился/).waitFor();
  assert(!ops.some(o=>o.op==='connect'));
  await spaces.locator('#join-voice').click();await spaces.getByText(/TURN не настроен/).waitFor();
  assert.equal(await page.evaluate(()=>captureLog.pc.length),0);
  turn=true;await spaces.locator('#join-voice').click();
  await page.waitForFunction(()=>captureLog.pc.length===1);
  assert.equal(await page.evaluate(()=>captureLog.pc[0].iceTransportPolicy),'relay');
  await click(spaces,'Включить микрофон');await spaces.getByText('Выключить микрофон').waitFor();
  await page.evaluate(()=>navigator.mediaDevices.dispatchEvent(new Event('devicechange')));
  assert(await page.evaluate(()=>captureLog.tracks[0].stopped));
  await page.evaluate(()=>captureLog.surface='monitor');
  await click(spaces,'Показать экран');await spaces.getByText(/Показ не начат/).waitFor();
  assert(await page.evaluate(()=>captureLog.tracks.every(t=>t.stopped)&&!captureLog.sent.some(([,kind])=>kind==='video')));
  await page.evaluate(()=>captureLog.surface='window');
  await click(spaces,'Показать экран');await spaces.getByText('Завершить показ').waitFor();
  assert(await page.evaluate(()=>!captureLog.screens[1].audio&&captureLog.tracks.at(-1).stopped));
  await click(spaces,'Завершить показ');await spaces.locator('[name=systemSound]').check();
  await click(spaces,'Показать экран');await spaces.getByText('Завершить показ').waitFor();
  assert(await page.evaluate(()=>captureLog.screens[2].audio));
  peers.push({peer:'c',name:'guest'});
  await page.waitForFunction(()=>captureLog.pc.length===2);
  assert(await page.evaluate(()=>captureLog.tracks.every(t=>t.stopped)&&!captureLog.sent.some(([id,type])=>id===2&&type==='video')));
  assert(!(await spaces.locator('[name=systemSound]').isChecked()));
  await click(spaces,'Выйти из комнаты');
  console.log('PASS voice audience, relay-only, device change, display sound opt-in, newcomer');
 }finally{await ctx.close();assert.deepEqual(errors,[]);assert.deepEqual(external,[]);}
}
(async()=>{
 const browser=await chromium.launch({executablePath:process.env.BROWSER_PATH});
 try{for(const width of [1260,375])await run(browser,width);}finally{await browser.close();}
})().catch(e=>{console.error(e);process.exitCode=1;});
