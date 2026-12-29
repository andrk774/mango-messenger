// BROWSER_PATH=/usr/bin/chromium node scripts/test-chat-extras.cjs [playwright] [web folder]
// Devices and accounts are synthetic. Recording uses Chromium's own MediaRecorder.
'use strict';
const assert=require('node:assert/strict'),fs=require('node:fs'),path=require('node:path');
const {chromium}=require(process.argv[2]||'playwright');
const web=path.resolve(process.argv[3]||path.join(__dirname,'../backend/app/src/main/resources/web'));
const origin='https://messenger.example';
const room={id:'team',type:'GROUP',title:'Команда',unreadCount:1,memberCount:3,myRole:'OWNER'};
const message={id:'q1',seq:9,type:'TEXT',conversationId:room.id,senderName:'Олег',senderId:'b',body:'Запуск проекта в мае',createdAt:'2026-12-20T13:15:22Z',attachments:[],reactions:[]};
async function test(browser,width){
 const ctx=await browser.newContext({viewport:{width,height:810},permissions:['camera','microphone'],serviceWorkers:'block'});
 const errors=[],external=[],sent=[],ai=[],calls=[];
 await ctx.routeWebSocket('**/*',ws=>ws.close());
 await ctx.route('**/*',async route=>{
  const req=route.request(),{origin:host,pathname:p}=new URL(req.url());
  if(host!==origin){external.push(host);return route.abort();}
  if(p.startsWith('/web/')){
   const file=p==='/web/'?'web.html':p.slice(5);
   if(!/^[\w.-]+$/.test(file)||!fs.existsSync(path.join(web,file)))return route.fulfill({status:404});
   return route.fulfill({path:path.join(web,file)});
  }
  let json={items:[]};
  if(p==='/v1/auth/options')json={mode:'local',localLogin:true};
  if(p==='/v1/auth/refresh')json={accessToken:'test',refreshToken:'test'};
  if(p==='/v1/site')json={name:'Mango',registrationOpen:true};
  if(p==='/v1/users/me')json={id:'a',username:'test',displayName:'Тест'};
  if(p==='/v1/conversations')json={items:[room]};
  if(p==='/v1/ai/text/status')json={text:true};
  if(p==='/v1/ai/text'){ai.push(req.postDataJSON());json={text:'Переведено'};}
  if(p.endsWith('/messages')&&req.method()==='GET')json={items:[message]};
  if(p.endsWith('/messages')&&req.method()==='POST'){sent.push(req.postDataJSON());json=message;}
  if(p.includes('/call/join')){calls.push(p);return route.fulfill({status:503,json:{message:'Проверка комнаты'}});}
  if(p.startsWith('/v1/attachments/'))sent.push(p);
  return route.fulfill({json});
 });
 const page=await ctx.newPage();
 page.setDefaultTimeout(7000);
 page.on('pageerror',e=>{console.error(e.message);errors.push(e.message);});
 await page.addInitScript(()=>{
  window.mangoChatToolkit=()=>{};
  const get=navigator.mediaDevices.getUserMedia.bind(navigator.mediaDevices);
  window.tracks=[];
  navigator.mediaDevices.getUserMedia=async (...args)=>{
   const stream=await get(...args);
   window.tracks.push(...stream.getTracks());return stream;
  };
 });
 const tools=page.locator('#chat-quick-tools'),dialog=page.locator('#modal');
 const act=s=>tools.getByText(s,{exact:true}).click();
 const button=s=>dialog.getByRole('button',{name:s,exact:true}).click();
 const shot=async name=>{if(process.env.EXTRAS_SHOTS)await page.screenshot({animations:'disabled',path:path.join(process.env.EXTRAS_SHOTS,name+width+'.png')});};
 const close=()=>page.locator('#modal-close').click();
 const released=async()=>await page.waitForFunction(()=>tracks.length&&tracks.every(t=>t.readyState==='ended'));
 try{
  await page.goto(origin+'/web/');await page.waitForFunction(()=>typeof openChat==='function'&&chats.length);
  await page.evaluate(()=>{
   window.fixturePrivate=false;
   window.mangoE2ee={protectedChat:async()=>window.fixturePrivate,clear(){},resume:async()=>{}};
   window.mangoChatToolkit=()=>window.testToolkit=true;
   return openChat(chats[0]);
  });
  await page.locator('#messages [data-message-id=q1]').waitFor();
  await tools.waitFor();
  const fits=()=>page.evaluate(()=>{
   const bar=document.getElementById('chat-quick-tools');
   return document.documentElement.scrollWidth<=innerWidth+1&&bar.scrollWidth<=bar.clientWidth+2;
  });
  assert(await fits(),'tool overflow at '+width);
  await shot('toolbar');await tools.locator('#chat-toolkit-button').click();
  assert(await page.evaluate(()=>window.testToolkit));
  await act('Вид');await button('Сумерки');await dialog.locator('select[name=size]').selectOption('large');
  await shot('look');await close();
  assert.equal(await page.locator('#chats-screen').getAttribute('data-cq-tone'),'dusk');
  assert.equal(await page.locator('#messages .body').first().evaluate(el=>getComputedStyle(el).fontSize),'19px');
  await act('Звонок');await button('Видеозвонок');await dialog.getByText('Проверка комнаты').waitFor();await close();
  assert.deepEqual(calls,['/v1/conversations/team/call/join']);
  await act('ИИ');await button('Перевести сообщение');await dialog.getByText('Перевод с ИИ',{exact:true}).waitFor();
  assert.deepEqual(ai,[]);
  await dialog.getByRole('button',{name:/отправить выбранный текст/i}).click();
  await dialog.getByText('Переведено',{exact:true}).waitFor();
  assert.equal(ai.length,1);assert.equal(ai[0].message_id,'q1');await close();
  await page.evaluate(()=>window.fixturePrivate=true);
  await act('ИИ');await dialog.getByText(/Для защищённой переписки/).waitFor();await close();
  assert.equal(ai.length,1);await page.evaluate(()=>window.fixturePrivate=false);
  await act('Видео');assert.equal(await page.evaluate(()=>tracks.length),0);
  await button('Начать запись');
  await dialog.locator('[data-state=live] video').waitFor();
  await page.waitForFunction(()=>document.querySelector('.cq-stage video').videoWidth>0);
  await button('Пауза');await dialog.locator('[data-state=paused]').waitFor();await button('Продолжить');
  await page.waitForFunction(()=>document.querySelector('.cq-time').textContent==='0:01');
  await button('Остановить');await released();
  await dialog.locator('[data-state=preview] video').waitFor();
  await page.waitForFunction(()=>document.querySelector('.cq-stage video').readyState>=1);
  await shot('preview');await button('В черновик');
  assert(await page.evaluate(()=>{const file=document.getElementById('attachment').files[0];return file?.type.startsWith('video/')&&file.size>0;}));
  assert.deepEqual(sent,[]);
  const playback=await page.evaluate(async()=>{
   const file=$('attachment').files[0];
   const a={id:'clip',fileName:file.name,mimeType:file.type,sizeBytes:file.size};
   const previous=attachmentBlob;
   let fetched=0;
   attachmentBlob=async item=>{fetched++;return item===a?file:previous(item);};
   const card=attachmentView(a,null);
   if(fetched||!card.classList.contains('cq-clip'))return false;
   card.querySelector('.file-open').click();
   return true;
  });
  assert(playback,'clip card only fetches on click');
  await page.locator('.attachment-viewer video').waitFor();
  await page.waitForFunction(()=>document.querySelector('.attachment-viewer video').readyState>=1);
  await page.keyboard.press('Escape');
  await page.locator('.draft-file-remove').click();
  await act('Голос');await button('Начать запись');await dialog.locator('[data-state=live]').waitFor();
  await page.waitForFunction(()=>document.querySelector('.cq-time').textContent==='0:01');
  await button('Остановить');await dialog.locator('[data-state=preview] audio').waitFor();
  await released();await button('Удалить');await dialog.waitFor({state:'hidden'});
  assert.equal(await page.evaluate(()=>document.getElementById('attachment').files.length),0);
  await act('Видео');await button('Начать запись');await dialog.locator('[data-state=live]').waitFor();
  await close();await released();
  await act('Видео');await button('Начать запись');await dialog.locator('[data-state=live]').waitFor();
  await page.evaluate(()=>resetMedia());await released();await dialog.waitFor({state:'hidden'});
  // An asynchronous permission grant must not restart recording after closing the dialog.
  await page.evaluate(()=>{
   const previous=navigator.mediaDevices.getUserMedia.bind(navigator.mediaDevices);
   navigator.mediaDevices.getUserMedia=async args=>{
    const stream=await previous(args);
    await new Promise(ok=>window.grant=ok);
    return stream;
   };
  });
  await act('Видео');await button('Начать запись');
  await page.waitForFunction(()=>typeof window.grant==='function');
  await close();await page.evaluate(()=>window.grant());await released();
  assert.deepEqual(sent,[]);assert.deepEqual(errors,[]);assert.deepEqual(external,[]);
  await page.evaluate(()=>{me.id='other';window.mangoMotion.sync('other');});
  assert.equal(await page.locator('#chats-screen').getAttribute('data-cq-tone'),'original');
  console.log('PASS',width,'camera, audio, draft, close, chat change, no automatic sends, appearance isolation, conference routing, AI confirmation and E2EE');
 }catch(e){
  await shot('failed');
  console.log('Dialog:',await dialog.innerText().catch(()=>''));throw e;
 }finally{await ctx.close();}
}
(async()=>{
 const browser=await chromium.launch({executablePath:process.env.BROWSER_PATH,args:['--use-fake-device-for-media-stream','--use-fake-ui-for-media-stream']});
 try{for(const width of [1280,375,320])await test(browser,width);}finally{await browser.close();}
})().catch(e=>{console.error(e);process.exitCode=1;});
