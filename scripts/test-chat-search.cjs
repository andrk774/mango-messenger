// Offline browser fixtures. BROWSER_PATH=/usr/bin/chromium node scripts/test-chat-search.cjs [playwright] [web folder]
'use strict';
const assert=require('node:assert/strict'),fs=require('node:fs'),path=require('node:path');
const {chromium}=require(process.argv[2]||'playwright');
const root=path.resolve(process.argv[3]||path.join(__dirname,'../backend/app/src/main/resources/web'));
const origin='https://messenger.example';
const chat={id:'b',type:'DIRECT',title:'Маша',unreadCount:1};
const items=Array.from({length:80},(_,i)=>({
 id:'msg-'+(80-i),seq:80-i,conversationId:chat.id,senderName:i%2?'Маша':'Дима',senderId:'b',
 type:'TEXT',createdAt:'2026-12-25T21:20:00Z',body:'Событие '+(80-i),attachments:[]
}));
items[1].body='Маршрут [v2] <img src=x> https://outside.example/план?x=1';
items[2].attachments=[{fileName:'вид.jpg',mimeType:'image/jpeg'}];
items[3].attachments=[{fileName:'запись.ogg',mimeType:'audio/ogg'}];
items[4].body='Событие скрыто';items[4].deletedAt=items[4].createdAt;
items[5].body='Событие из другой беседы';items[5].conversationId='c';
items[60].attachments=[{fileName:'План\u202epdf.exe',mimeType:'application/octet-stream'}];

async function test(browser,width){
 const ctx=await browser.newContext({viewport:{width,height:840},serviceWorkers:'block',timezoneId:'Europe/Moscow'});
 const errors=[],visits=[],calls=[],reads=[];
 let hold,release;
 await ctx.routeWebSocket('**/*',ws=>ws.close());
 await ctx.route('**/*',async route=>{
  const req=route.request(),{origin:host,pathname:p,searchParams:params}=new URL(req.url());
  if(host!==origin){visits.push(host);return route.abort();}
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
  if(p.endsWith('/read'))reads.push(p);
  if(p.startsWith('/v1/conversations/b/messages')){
   const limit=Number(params.get('limit')),before=Number(params.get('beforeSeq')||999),query=params.get('q')||'';
   if(limit===100)json={items:items.slice(0,4)};
   else{
    calls.push({limit,before,query});
    if(hold&&query===hold)await new Promise(resolve=>{release=resolve;});
    json={items:items.filter(m=>m.seq<before&&m.body.toLowerCase().includes(query.toLowerCase())).slice(0,limit)};
   }
  }
  return route.fulfill({json});
 });
 try{
  const page=await ctx.newPage();page.setDefaultTimeout(4500);
  page.on('pageerror',e=>{errors.push(e.message);console.error(e.message);});
  await page.goto(origin+'/web/');
  await page.waitForFunction(()=>typeof openChat==='function'&&chats.length===1);
  await page.evaluate(()=>{
   window.fixturePrivate=false;
   const local=[{id:'secret-1',conversationId:'b',seq:2,senderName:'Маша',body:'Локальный текст',createdAt:'2026-12-20T10:00:00Z'}];
   window.mangoE2ee={resume:async()=>{},
    protectedChat:async()=>window.fixturePrivate,
    messages:async()=>local,client:async()=>({messages:async()=>local})
   };
  });
  await page.locator('.chat-item').first().click();
  await page.locator('#messages [data-message-id="msg-79"]').waitFor();
  await page.waitForFunction(()=>reads.get('b')===80);
  const baseline=reads.length;
  const modal=page.locator('#modal'),go=modal.locator('button[type=submit]'),q=modal.locator('[name=q]');
  const kind=modal.locator('[name=type]'),author=modal.locator('[name=sender]'),day=modal.locator('[name=day]');
  const results=modal.locator('.finder-results'),rows=results.locator(':scope > article'),more=modal.locator('.finder-more');
  const reset=()=>modal.getByRole('button',{name:'Сбросить'}).click();
  const search=async()=>{
   await go.click();await page.waitForFunction(()=>!document.querySelector('.message-finder button[type=submit]').disabled);
  };
  const checkSize=async()=>assert(await modal.evaluate(m=>m.scrollWidth<=m.clientWidth+1&&m.getBoundingClientRect().right<=innerWidth));
  await page.locator('#chat-search').click();
  await q.fill('[V2]');await search();
  assert.equal(await rows.count(),1);assert.equal(await results.locator('mark').textContent(),'[v2]');
  assert.equal(await results.locator('img,a').count(),0);
  assert.equal(await results.locator('.inspect-chat-link').count(),1);
  assert.equal(await results.locator('time').count(),1);
  await checkSize();
  if(process.env.SEARCH_SHOTS)await page.screenshot({path:path.join(process.env.SEARCH_SHOTS,'finder-'+width+'.png')});
  await results.getByRole('button',{name:'Показать в чате'}).click();
  await page.locator('#messages [data-message-id="msg-79"].finder-hit').waitFor();
  await page.locator('#chat-search').click();
  await q.fill('событие');await search();assert.equal(await rows.count(),48);
  assert.doesNotMatch(await rows.allTextContents().then(a=>a.join(' ')),/скрыто|другой беседы/);
  await more.click();await rows.nth(76).waitFor();assert.equal(await rows.count(),77);
  assert.equal(calls.at(-1).before,30);assert(await more.isHidden());
  await reset();await kind.selectOption('files');await q.fill('план');await search();
  assert.equal(await rows.count(),0);assert.equal(calls.at(-1).query,'');assert(await more.isVisible());
  await more.click();await rows.first().waitFor();
  assert.match(await rows.first().textContent(),/План\[U\+202E\]pdf\.exe/);
  await rows.first().getByRole('button',{name:'Контекст'}).click();
  await results.locator('.finder-current').waitFor();
  assert.equal(await results.locator('.finder-context article').count(),7);
  assert.equal(calls.at(-1).before,24);
  assert.equal(await page.locator('#messages [data-message-id]').count(),4);await checkSize();
  for(const [filter,id] of [['media',78],['audio',77],['links',79]]){
   await reset();await kind.selectOption(filter);await author.fill(id===78?'Дима':'Маша');await day.fill('2026-12-26');
   await search();assert.equal(await rows.count(),1);
  }
  // A slow response cannot replace the output after editing a filter.
  await reset();hold='маршрут';await q.fill(hold);await go.click();
  const wait=page.waitForResponse(r=>r.url().includes('/messages/search?'));
  await author.fill('Дима');const deadline=Date.now()+2000;
  while(!release&&Date.now()<deadline)await new Promise(r=>setTimeout(r,10));
  assert(release);release();await wait;await page.waitForFunction(()=>!document.querySelector('.finder-results').childElementCount);
  const beforePrivate=calls.length;
  await page.evaluate(()=>window.fixturePrivate=true);await reset();await q.fill('Не отправлять');await go.click();
  await modal.getByText(/Защита чата изменилась/).waitFor();
  await page.locator('#modal-close').click();await page.locator('#chat-search').click();
  await q.fill('Локальный');await search();assert.equal(await rows.count(),1);
  await rows.first().getByRole('button',{name:'Контекст'}).click();
  await results.locator('.finder-current').waitFor();
  assert.equal(calls.length,beforePrivate);
  await page.evaluate(()=>clearUnavailableChat());
  assert(await modal.isHidden());assert.equal(await page.locator('#modal-body').textContent(),'');
  assert.equal(reads.length,baseline);assert.deepEqual(errors,[]);assert.deepEqual(visits,[]);
  console.log('PASS',width,'search, highlighting, pagination, sender/day, media, file names, links, context, local-only protected history');
 }finally{if(release)release();await ctx.close();}
}
(async()=>{
 const browser=await chromium.launch({executablePath:process.env.BROWSER_PATH});
 try{for(const width of [1280,375,320])await test(browser,width);}finally{await browser.close();}
})().catch(e=>{console.error(e);process.exitCode=1;});
