// node scripts/test-mango-security.cjs [playwright module] [web assets directory]
// Browser fixtures only. No account, camera, microphone, screen or external requests.
'use strict';
const assert=require('node:assert/strict'),fs=require('node:fs'),path=require('node:path');
const {chromium}=require(process.argv[2]||'playwright');
const root=path.resolve(process.argv[3]||path.join(__dirname,'../backend/app/src/main/resources/web'));
const origin='https://messenger.example';
const chat={id:'b',type:'DIRECT',title:'Контакт',unreadCount:1,lastMessage:{body:'Личная строка'}};
const msg={id:'message',seq:1,type:'TEXT',senderId:'b',senderName:'Тест',body:'https://пример.рф/p?utm_medium=feed&variant=42',createdAt:'2026-01-01T12:00:00Z'};
async function run(browser,width){
 const ctx=await browser.newContext({viewport:{width,height:800},colorScheme:width>700?'light':'dark',serviceWorkers:'block'});
 const errors=[],external=[],receipts=[],sent=[];
 let uploadStatus=503;
 let active=[];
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
  if(p==='/v1/calls/active')json={items:active};
  if(p==='/v1/conversations/b/messages'){
   if(req.method()==='POST')sent.push(req.postDataJSON());
   json={items:[msg]};
  }
  if(p==='/v1/conversations/b/read')receipts.push(req.method());
  if(p==='/v1/attachments/upload-ticket')json={uploaded:false,uploadUrl:'/fixture/upload'};
  if(p==='/fixture/upload')return route.fulfill({status:uploadStatus,json:{message:uploadStatus===415?'Файл не прошёл проверку':'Проверка недоступна'}});
  return route.fulfill({json});
 });
 try{
  const page=await ctx.newPage();
  page.on('pageerror',e=>errors.push(e.message));page.setDefaultTimeout(7000);
  await page.goto(origin+'/web/');
  await page.waitForFunction(()=>typeof openChat==='function'&&chats.length===1);
  assert.match(await page.locator('#chat-list').textContent(),/Личная строка/);
  await page.locator('.rail-more > summary').click();
  await page.locator('#chat-protection').click();
  await page.locator('[name=hidePreview]').check();await page.locator('[name=hideReceipts]').check();
  await page.locator('[name=privateInput]').check();await page.locator('[name=buttonOnly]').check();
  await page.locator('[name=favouriteCalls]').check();
  assert.doesNotMatch(await page.locator('#chat-list').textContent(),/Личная строка/);
  await page.locator('#modal-close').click();await page.reload();
  await page.waitForFunction(()=>typeof openChat==='function'&&chats.length===1);
  assert.doesNotMatch(await page.locator('#chat-list').textContent(),/Личная строка/);
  await page.evaluate(async()=>{
   if(window.mangoE2ee)window.mangoE2ee.protectedChat=async chat=>!!chat.e2eeRequired;
   await openChat(chats[0]);
  });
  assert.deepEqual(receipts,[]);
  await page.locator('.inspect-chat-link').click();
  assert.equal(await page.locator('.link-destination strong').textContent(),'xn--e1afmkfd.xn--p1ai');
  await page.getByText('Убрать рекламные метки').click();
  assert.equal(await page.locator('.verified-destination').getAttribute('href'),'https://xn--e1afmkfd.xn--p1ai/p?variant=42');
  await page.getByText('Отмена',{exact:true}).filter({visible:true}).first().click();
  await page.evaluate(()=>inspectLink());
  const address=page.locator('.privacy-controls input[type=url]');
  await address.fill('http://192.0.2.1/path');await page.getByText('Посмотреть адрес',{exact:true}).click();
  assert.match(await page.locator('.link-destination').textContent(),/IP-адрес/);
  await address.fill('https://user@example.org');await page.getByText('Посмотреть адрес',{exact:true}).click();
  assert.equal(await page.locator('.verified-destination').count(),0);
  await page.locator('#modal-close').click();
  await page.keyboard.press('Control+Shift+Space');await page.locator('.privacy-cover').waitFor();
  await page.getByText('Вернуться к переписке').click();
  await page.locator('#message-text').fill('строка');await page.keyboard.press('Enter');
  assert.equal(await page.locator('#message-text').inputValue(),'строка\n');
  assert.equal(await page.locator('#message-text').getAttribute('autocomplete'),'off');
  assert.equal(await page.locator('#message-text').getAttribute('spellcheck'),'false');
  await page.locator('#message-text').fill('черновик');
  await page.locator('#attachment').setInputFiles({name:'a'.repeat(80)+'\u202e.pdf.exe',mimeType:'text/plain',buffer:Buffer.from('hello')});
  const file=page.locator('.draft-file-name');
  assert.match(await file.textContent(),/\[U\+202E\]\.pdf\.exe$/);
  assert.equal(await file.locator('.active-extension').textContent(),'.exe');
  await page.locator('#composer button[type=submit]').click();
  await page.waitForFunction(()=>document.querySelector('#toast').textContent.includes('Проверка не завершена'));
  assert(await page.evaluate(()=>!!pending));uploadStatus=415;
  await page.locator('#composer button[type=submit]').click();
  await page.waitForFunction(()=>document.querySelector('#pending-hint').textContent.includes('отклонено'));
  assert.equal(await page.evaluate(()=>!!pending),false);
  assert.equal(await page.locator('.draft-file-remove').isEnabled(),true);
  assert.deepEqual(sent,[]);
  await page.evaluate(()=>chatSecurity.options());
  page.once('dialog',d=>d.accept());await page.getByText('Очистить черновики').click();
  assert.equal(await page.locator('#message-text').inputValue(),'');
  assert.equal(await file.count(),0);assert.equal(await page.locator('.inspect-chat-link').count(),1);
  assert(await page.evaluate(()=>{
   const audio=document.createElement('audio'),box=document.createElement('div');
   box.className='voice-message';box.append(audio);document.body.append(box);
   let paused=false;Object.defineProperty(audio,'paused',{value:false});audio.pause=()=>{paused=true;};
   navigator.mediaDevices.dispatchEvent(new Event('devicechange'));box.remove();return paused;
  }));
  const incoming=page.locator('.incoming-call-dialog');
  const poll=async()=>{
   const response=page.waitForResponse(r=>r.url().endsWith('/calls/active'));
   await page.evaluate(()=>document.dispatchEvent(new Event('visibilitychange')));
   await (await response).finished();
   await page.evaluate(()=>new Promise(r=>requestAnimationFrame(()=>requestAnimationFrame(r))));
  };
  active=[{conversationId:'b',participants:1,sid:'session1'}];await poll();
  assert(!(await incoming.isVisible()));
  await page.evaluate(()=>chatSecurity.options());await page.locator('[name=favouriteCalls]').uncheck();
  await page.locator('#modal-close').click();
  await poll();await incoming.getByText('Отклонить').click();
  active=[];await poll();active=[{conversationId:'b',participants:1,sid:'session2'}];await poll();
  assert(!(await incoming.isVisible()));assert(await page.locator('.active-call-notice').isVisible());
  await page.evaluate(()=>{const old=Date.now;Date.now=()=>old()+16*60*1000;});
  await poll();await incoming.waitFor();
  assert.deepEqual(external,[]);assert.deepEqual(errors,[]);
  console.log('PASS',width,'privacy, link review, EICAR-free upload fixtures, error recovery, draft handling');
 } finally {await ctx.close();}
}
async function calls(browser){
 const p=await browser.newPage({viewport:{width:375,height:812}});
 const errors=[];p.on('pageerror',e=>errors.push(e.message));
 await p.route('**/*',route=>{
  const {origin:host,pathname:name}=new URL(route.request().url());
  if(host!==origin||!/^\/web\/call\.(html|js|css)$/.test(name))return route.abort();
  return route.fulfill({path:path.join(root,path.basename(name))});
 });
 await p.addInitScript(()=>{
  const events={},api={quality:{resolution:{width:640,height:360},encoding:{}}};
  const local={identity:'a',isMicrophoneEnabled:false,isCameraEnabled:false,
   async setMicrophoneEnabled(on){this.isMicrophoneEnabled=on;},
   async setCameraEnabled(on){this.isCameraEnabled=on;},
   async publishTrack(t){events.published.push(t);},async unpublishTrack(t){t.unpublished=true;}};
  events.published=[];events.local=local;window.scenario=events;
  const devices=Object.assign(new EventTarget(),{getDisplayMedia(){},async getUserMedia(opts){
   events.camera=opts;
   const canvas=document.createElement('canvas');canvas.width=canvas.height=32;
   events.stream=canvas.captureStream();return events.stream;
  }});
  Object.defineProperty(navigator,'mediaDevices',{value:devices});
  window.LivekitClient={Track:{Source:{Camera:'camera',Microphone:'microphone'}},VideoPresets:{h1080:api.quality,h720:api.quality},RoomEvent:new Proxy({},{get:(_,k)=>k}),
   async createLocalScreenTracks(options){
    events.options=options;
    return events.captured=(options.audio?['video','audio']:['video']).map(kind=>({kind,
     mediaStreamTrack:Object.assign(new EventTarget(),{getSettings:()=>({displaySurface:events.surface})}),stop(){this.stopped=true;}}));
   },
   Room:class {
    localParticipant=local;remoteParticipants=new Map();
    on(k,fn){events[k]=fn;return this;}async connect(url,token,options){events.connected=options;}disconnect(){}
   }};
 });
 await p.goto(origin+'/web/call.html');p.setDefaultTimeout(4000);
 await p.evaluate(()=>startMangoCall({autoJoin:true,video:true,url:'fixture',token:'fixture',relayOnly:true}));
 await p.getByText(/TURN не настроен/).waitFor();assert(await p.evaluate(()=>!scenario.connected));
 await p.reload();
 await p.evaluate(()=>startMangoCall({autoJoin:true,video:true,url:'fixture',token:'fixture',
  relayOnly:true,iceServers:[{urls:['turn:example.org']}]}));
 await p.locator('#mic:enabled').waitFor();
 const muted=()=>p.evaluate(()=>!scenario.local.isMicrophoneEnabled&&!scenario.local.isCameraEnabled);
 assert(await muted());await p.click('#mic');await p.click('#camera');await p.click('#quiet-mode');assert(await muted());
 assert.equal(await p.evaluate(()=>scenario.connected.rtcConfig.iceTransportPolicy),'relay');
 await p.click('#mic');await p.evaluate(()=>navigator.mediaDevices.dispatchEvent(new Event('devicechange')));
 assert(await muted());
 await p.click('#try-camera');await p.locator('dialog[open] video').waitFor();
 assert(await p.evaluate(()=>scenario.camera.video&&!scenario.camera.audio&&!scenario.published.length));
 assert(await muted());await p.locator('dialog[open] button').click();
 assert(await p.evaluate(()=>scenario.stream.getTracks().every(t=>t.readyState==='ended')));
 for(const surface of [undefined,'monitor']){
  await p.evaluate(surface=>scenario.surface=surface,surface);await p.click('#share-screen');
  assert(await p.evaluate(()=>scenario.options.monitorTypeSurfaces==='exclude'&&
   scenario.captured.every(t=>t.stopped)&&!scenario.published.length));
 }
 await p.evaluate(()=>scenario.surface='window');
 await p.click('#share-screen');
 assert.deepEqual(await p.evaluate(()=>[scenario.options.audio,scenario.options.video.displaySurface]),[false,'window']);
 await p.evaluate(()=>scenario.ParticipantConnected({identity:'guest'}));
 assert(await p.evaluate(()=>scenario.published[0].stopped));
 await p.evaluate(()=>scenario.surface='monitor');
 await p.check('#share-monitor');
 await p.check('#share-audio');await p.click('#share-screen');
 assert(await p.evaluate(()=>scenario.options.audio));await p.evaluate(()=>scenario.Reconnecting());
 assert(await p.evaluate(()=>scenario.published.every(t=>t.stopped)));
 assert.equal(await p.isChecked('#share-audio'),false);
 assert.equal(await p.isChecked('#share-monitor'),false);await p.evaluate(()=>scenario.surface='browser');
 await p.clock.install();await p.click('#share-screen');await p.clock.fastForward(15*60000+1);
 assert(await p.evaluate(()=>scenario.published.at(-1).stopped));
 assert(await p.isEnabled('#mic'));assert.deepEqual(errors,[]);
 await p.close();console.log('PASS LiveKit interface fixture, quiet mode, sharing, timeout, reconnect');
}
(async()=>{
 const browser=await chromium.launch({executablePath:process.env.BROWSER_PATH,args:['--disable-dev-shm-usage']});
 try{await calls(browser);for(const width of [1260,375])await run(browser,width);}
 finally{await browser.close();}
})().catch(e=>{console.error(e);process.exitCode=1;});
