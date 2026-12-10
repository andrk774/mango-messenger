// Local browser acceptance; all API traffic is served by the fixture below.
const {chromium}=require(process.argv[2]||'playwright');
const http=require('node:http'),fs=require('node:fs'),path=require('node:path'),assert=require('node:assert/strict');
const root=path.resolve(__dirname,'../backend/app/src/main/resources/web');
const out=path.resolve(__dirname,'../artifacts/attachments-acceptance');fs.mkdirSync(out,{recursive:true});
const png=Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+aT1kAAAAASUVORK5CYII=','base64');
const user={id:'alice',displayName:'Алиса',username:'alice'},chat={id:'chat',title:'Проверка вложений',type:'DIRECT',unreadCount:0};
const files=new Map(),messages=[];let sends=[],failSend=true,downloads=0;
const csp="default-src 'none'; script-src 'self' 'wasm-unsafe-eval'; style-src 'self'; connect-src 'self'; frame-src 'self' blob:; img-src 'self' data: blob:; media-src 'self' blob:; base-uri 'none'; form-action 'self'";
const server=http.createServer((req,res)=>{
 const p=new URL(req.url,'http://localhost').pathname;
 if(p.startsWith('/web/')){
  const name=p==='/web/'?'web.html':p.slice(5);
  if(!/^[\w.-]+$/.test(name)||!fs.existsSync(path.join(root,name))){res.writeHead(404).end();return;}
  const type=name.endsWith('.js')?'application/javascript':name.endsWith('.css')?'text/css':name.endsWith('.svg')?'image/svg+xml':'text/html';
  res.writeHead(200,{'Content-Type':type+'; charset=utf-8','Content-Security-Policy':csp});res.end(fs.readFileSync(path.join(root,name)));return;
 }
 if(p.startsWith('/blob/')){const id=p.slice(6),file=files.get(id);if(!file){res.writeHead(404).end();return;}
  if(req.method==='PUT'){const data=[];req.on('data',x=>data.push(x));req.on('end',()=>{file.data=Buffer.concat(data);res.writeHead(204).end();});}
  else{downloads++;res.writeHead(200,{'Content-Type':file.mimeType});res.end(file.data);}return;
 }
 const chunks=[];req.on('data',x=>chunks.push(x));req.on('end',()=>{
  let data;try{data=JSON.parse(Buffer.concat(chunks).toString()||'{}');}catch{res.writeHead(400).end();return;}
  let result={},status=200;
  if(p==='/v1/auth/refresh')result={accessToken:'test',refreshToken:'test'};
  else if(p==='/v1/site')result={name:'Mango',registrationOpen:true};
  else if(p==='/v1/users/me')result=user;
  else if(p==='/v1/conversations')result={items:[chat]};
  else if(p==='/v1/ai/image/status')result={enabled:false};
  else if(p==='/v1/ai/text/status')result={text:false};
  else if(p==='/v1/conversations/chat/messages'){
   if(req.method==='GET')result={items:messages};
   else{
    sends.push(data);assert.ok(data.attachmentIds.length<=20);
    let m=messages.find(x=>x.id===data.clientMsgId);
    if(!m){m={...data,id:data.clientMsgId,seq:messages.length+1,senderId:user.id,senderName:user.displayName,createdAt:new Date().toISOString(),attachments:data.attachmentIds.map(id=>({id,...files.get(id),data:undefined})),reactions:[]};messages.push(m);}
    if(failSend){failSend=false;status=503;result={message:'Ответ сервера потерян'};}else result=m;
   }
  }else if(p==='/v1/attachments/upload-ticket'){
   if(!files.has(data.attachmentId))files.set(data.attachmentId,{...data});
   result={uploadUrl:'/blob/'+data.attachmentId,uploaded:!!files.get(data.attachmentId).data};
  }else if(/^\/v1\/attachments\/[^/]+\/url$/.test(p))result={url:'/blob/'+p.split('/')[3]};
  else if(p.endsWith('/members')||p==='/v1/stories'||p==='/v1/stickers')result={items:[]};
  res.writeHead(status,{'Content-Type':'application/json'});res.end(JSON.stringify(result));
 });
});
(async()=>{
 await new Promise(r=>server.listen(0,'127.0.0.1',r));let browser;
 try{
  browser=await chromium.launch({headless:true,executablePath:process.env.BROWSER_PATH||'C:/Users/andrk/AppData/Local/ms-playwright/chromium-1248/chrome-win64/chrome.exe'});
  const page=await browser.newPage({viewport:{width:1280,height:900},acceptDownloads:true});
  const errors=[];page.on('pageerror',e=>errors.push(e.message));
  await page.goto(`http://127.0.0.1:${server.address().port}/web/`);
  await page.waitForFunction(()=>typeof openChat==='function'&&me);
  await page.evaluate(()=>{protectedChatRequired=async()=>false;return openChat(chats[0]);});
  assert.equal(await page.locator('#composer .creation-composer').count(),0);
  assert.equal(await page.locator('.rail-more-menu button').filter({hasText:/^Стикеры$/}).count(),1);
  const fixture=n=>({name:`Фото ${n}.png`,mimeType:'image/png',buffer:png});
  await page.locator('#attachment').setInputFiles(Array.from({length:19},(_,i)=>fixture(i)));
  assert.equal(await page.locator('.draft-file-card').count(),19);
  await page.locator('#attachment').setInputFiles([fixture(19)]);
  assert.equal(await page.locator('.draft-file-card').count(),20);
  await page.locator('#attachment').setInputFiles([fixture(20)]);
  assert.equal(await page.locator('.draft-file-card').count(),20);
  await page.locator('.draft-file-remove').first().click();assert.equal(await page.locator('.draft-file-card').count(),19);
  await page.locator('#attachment').setInputFiles([fixture(21)]);
  await page.locator('#message-text').fill('Один альбом');
  await page.screenshot({path:path.join(out,'draft-desktop.png')});
  await page.locator('#composer button[type=submit]').click();
  await page.waitForFunction(()=>!sending&&!!pending);
  assert.equal(sends.length,1);assert.equal(sends[0].attachmentIds.length,20);
  assert.equal(await page.locator('.draft-file-card').count(),20);
  await page.locator('#composer button[type=submit]').click();
  await page.waitForFunction(()=>!sending&&!pending&&messages.size===1);
  assert.equal(sends[1].clientMsgId,sends[0].clientMsgId);assert.deepEqual(sends[1].attachmentIds,sends[0].attachmentIds);assert.equal(messages.length,1);
  assert.equal(await page.locator('.draft-file-card').count(),0);
  await page.locator('.image-open').first().click();
  await page.locator('.av-canvas img').waitFor();assert.match(await page.locator('.av-count').textContent(),/1 из 20/);
  await page.locator('.av-next').click();await page.waitForFunction(()=>document.querySelector('.av-count').textContent==='2 из 20');
  await page.locator('.av-canvas img').waitFor();await page.screenshot({path:path.join(out,'viewer-desktop.png')});
  const downloaded=page.waitForEvent('download');await page.locator('.av-save').click();assert.match((await downloaded).suggestedFilename(),/\.png$/);
  await page.setViewportSize({width:390,height:844});await page.screenshot({path:path.join(out,'viewer-mobile.png')});
  assert.equal(await page.evaluate(()=>document.querySelector('.attachment-viewer').getBoundingClientRect().width<=innerWidth),true);
  await page.keyboard.press('Escape');
  await page.evaluate(()=>{
   window.fixtureDecryptCalls=0;window.mangoE2ee={attachment:async()=>{if(++window.fixtureDecryptCalls===1)throw Error('Ключ временно недоступен');return new Blob(['<b>Текст внутри файла</b>'],{type:'text/plain'});}};
   window.mangoOpenAttachment({id:'encrypted',encrypted:true,fileName:'Заметка.txt',mimeType:'text/plain',sizeBytes:50},null);
  });
  await page.locator('.av-retry').waitFor();const downloadCount=downloads;
  await page.locator('.av-retry').click();await page.locator('.av-text').waitFor();
  assert.equal(await page.locator('.av-text').textContent(),'<b>Текст внутри файла</b>');assert.equal(await page.locator('.av-text b').count(),0);assert.equal(downloads,downloadCount);
  await page.keyboard.press('Escape');
  await page.evaluate(()=>window.mangoOpenAttachment({id:'missing',fileName:'Нет.txt',mimeType:'text/plain',sizeBytes:12},null));
  await page.locator('.av-retry').waitFor();await page.keyboard.press('Escape');
  assert.deepEqual(errors,[]);console.log('PASS: 20 files, overflow, remove, one message, idempotent retry, gallery, download, mobile, encrypted preview and failure recovery');
 }finally{await browser?.close();await new Promise(r=>server.close(r));}
})().catch(e=>{console.error(e);process.exitCode=1});
