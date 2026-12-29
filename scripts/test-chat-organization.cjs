// BROWSER_PATH=/path/to/chromium node scripts/test-chat-organization.cjs [playwright module] [web dir]
'use strict';
const assert=require('node:assert/strict'),path=require('node:path'),fs=require('node:fs');
const {chromium}=require(process.argv[2]||'playwright');
const root=path.resolve(process.argv[3]||path.join(__dirname,'../backend/app/src/main/resources/web'));
const origin='https://messenger.example';
async function run(browser,width){
 const ctx=await browser.newContext({viewport:{width,height:814},serviceWorkers:'block'});
 const errors=[],reads=[],writes=[],external=[];
 let deny=false,owner='first',pages=0,seq=1;
 const folders=[{id:'one',title:'Команды',version:1,rule:'groups',include:[],exclude:[]}];
 const chats=[
  {id:'a',title:'Мария Волкова',type:'DIRECT',unreadCount:3,lastMessage:{body:'Договорились, до встречи!',createdAt:'2026-01-01T12:15:00Z'}},
  {id:'b',title:'Дизайн мобильного приложения',type:'GROUP',isFavourite:true,unreadCount:11,lastMessage:{body:'Готовы новые макеты',createdAt:'2025-12-23T09:15:00Z'}},
  {id:'c',title:'Илья Соколов',type:'DIRECT',unreadCount:0},
  {id:'d',title:'Команда разработки',type:'GROUP',unreadCount:2},
  {id:'e',title:'Поездка',type:'GROUP',isArchived:true,unreadCount:7}
 ];
 await ctx.routeWebSocket('**/*',ws=>ws.close());
 await ctx.route('**/*',async route=>{
  const req=route.request(),url=new URL(req.url()),p=url.pathname;
  if(url.origin!==origin){external.push(url.host);return route.abort();}
  if(p.startsWith('/web/')){
   const name=p==='/web/'?'web.html':p.slice(5);
   if(!/^[\w.-]+$/.test(name)||!fs.existsSync(path.join(root,name)))return route.fulfill({status:404});
   return route.fulfill({path:path.join(root,name)});
  }
  let json={items:[]};
  if(p==='/v1/auth/options')json={mode:'local',localLogin:true};
  if(p==='/v1/auth/refresh')json={accessToken:'test',refreshToken:'test'};
  if(p==='/v1/site')json={name:'Mango',registrationOpen:true};
  if(p==='/v1/users/me')json={id:owner,username:'test',displayName:'Тест'};
  if(p==='/v1/conversations'){
   pages++;
   json=owner!=='first'?{items:[{id:'x',title:'Новый диалог',type:'DIRECT'}]}:
    url.searchParams.get('cursor')==='next+page'?{items:chats.slice(1)}:{items:chats.slice(0,2),nextCursor:'next+page'};
  }
  if(p==='/v1/chat-folders')json={items:owner==='first'?folders:[]};
  if(p.startsWith('/v1/chat-folders/')){
   const id=p.split('/').pop(),i=folders.findIndex(f=>f.id===id);
   if(req.method()==='DELETE'){
    if(folders[i]?.version!==Number(url.searchParams.get('version')))return route.fulfill({status:409,json:{}});
    folders.splice(i,1);json={deleted:true};
   }else{
    const body=req.postDataJSON();writes.push(body);
    if((folders[i]?.version||0)!==body.version)return route.fulfill({status:409,json:{message:'Папка изменилась'}});
    json={version:body.version+1};folders[i<0?folders.length:i]={id,...body,...json};
   }
  }
  if(p.endsWith('/mute')||p.endsWith('/favourite')){
   const body=req.postDataJSON(),chat=chats.find(c=>c.id===p.split('/')[3]);writes.push(body);
   if('muted' in body)chat.mutedUntil=body.muted?'9999-12-31T00:00:00Z':null;
   if('favourite' in body)chat.isFavourite=body.favourite;
   json=chat;
  }
  if(p.endsWith('/organization')){
   const body=req.postDataJSON(),chat=chats.find(c=>c.id===p.split('/')[3]);writes.push(body);
   if(deny)return route.fulfill({status:403,json:{message:'Чат недоступен'}});
   chat.isArchived=!body.pinned&&(body.archived??!!chat.isArchived);
   chat.isPinned=!body.archived&&(body.pinned??!!chat.isPinned);json=chat;
  }
  if(/\/(read|messages)$/.test(p))reads.push(p);
  if(p.endsWith('/messages')){
   json={items:[{id:'m'+seq,conversationId:p.split('/')[3],body:'Привет',senderId:'peer',senderName:'Участник',
    seq,createdAt:'2026-01-01T12:15:00Z',type:'TEXT',attachments:[],reactions:[]}]};
  }
  return route.fulfill({json});
 });
 const page=await ctx.newPage();page.on('pageerror',e=>{errors.push(e.message);console.error(e.message);});page.setDefaultTimeout(5000);
 const get=s=>page.locator(s),list=get('#chat-list'),dialog=get('#modal'),choice=get('.organizer select[aria-label="Личная папка"]');
 const action=name=>dialog.getByRole('button',{name,exact:true}).click();
 const open=id=>get('.chat-row').filter({has:get('[data-chat-id="'+id+'"]')}).locator('.chat-organize').click();
 const filter=key=>get('[data-chat-filter="'+key+'"]').click();
 const ids=()=>list.locator('.chat-item').evaluateAll(rows=>rows.map(row=>row.dataset.chatId));
 const closed=()=>dialog.waitFor({state:'hidden'});
 async function shot(name){
  if(process.env.ORG_SHOTS)await page.screenshot({animations:'disabled',path:path.join(process.env.ORG_SHOTS,name+'-'+width+'.png')});
 }
 try{
  await page.goto(origin+'/web/');
  await get('[data-chat-id=d]').waitFor();
  await choice.locator('[value=one]').waitFor({state:'attached'});
  assert(pages>=2);assert.deepEqual(await ids(),['a','b','c','d']);
  await open('b');await shot('menu');await action('Закрепить сверху');await closed();
  assert.deepEqual(writes.at(-1),{pinned:true});
  assert.deepEqual(await ids(),['b','a','c','d']);
  await page.reload();await get('.org-pin').waitFor();await choice.locator('[value=one]').waitFor({state:'attached'});
  assert.deepEqual(await ids(),['b','a','c','d']);
  assert(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth+1&&[...document.querySelectorAll('.chat-row')].every(row=>{
   const b=row.querySelector('.badge')?.getBoundingClientRect(),r=row.querySelector('.chat-reminder').getBoundingClientRect(),a=row.querySelector('.chat-organize').getBoundingClientRect();
   return r.left>=(b?.right||0)&&a.bottom<=r.top+1&&r.right<=innerWidth&&a.width>=40;
  })));
  await shot('list');
  await filter('direct');assert.deepEqual(await ids(),['a','c']);
  await filter('unread');assert.deepEqual(await ids(),['b','a','d']);
  await open('b');await action('В архив');await closed();
  assert.deepEqual(await ids(),['a','d']);
  await get('.org-filters').click();await dialog.getByRole('button',{name:/Архив/}).click();
  assert.deepEqual(await ids(),['b','e']);assert.equal(await get('.org-pin').count(),0);
  await filter('all');await get('#chat-filter').fill('дизайн');assert.deepEqual(await ids(),['b']);
  assert.equal(await get('.org-archived').textContent(),'Архив');
  await open('b');await action('Вернуть из архива');await closed();
  await get('#chat-filter').fill('');await open('c');deny=true;await action('Закрепить сверху');
  await dialog.getByText('Чат недоступен').waitFor();assert.equal(await get('.org-pin').count(),0);deny=false;
  await page.keyboard.press('Escape');await closed();
  await open('a');await action('Отключить уведомления');await closed();
  assert.deepEqual(writes.at(-1),{muted:true});
  await get('[data-chat-id=a] [aria-label="Уведомления отключены"]').waitFor();
  await open('a');await action('Включить уведомления');await closed();
  assert.deepEqual(writes.at(-1),{muted:false});
  await open('a');await action('Добавить в избранное');await closed();
  await get('[data-chat-id=a] .chat-favourite-mark').waitFor();
  await open('a');await action('Новая папка');await dialog.locator('input[name=title]').fill('Личное <b>');
  await action('Сохранить');await closed();assert.deepEqual(await ids(),['a']);
  assert.deepEqual(writes.at(-1).include,['a']);assert.equal(await choice.locator('b').count(),0);
  await choice.selectOption('');await open('d');
  folders[0].version++;
  await action('Команды Убрать');
  await dialog.getByText(/Папка изменилась на другом устройстве/).waitFor();
  await action('Команды Убрать');await closed();
  assert.deepEqual(writes.at(-1).exclude,['d']);await choice.selectOption('one');
  assert.deepEqual(await ids(),['b']);
  await choice.selectOption('');await open('d');await action('Команды Добавить');await closed();
  await choice.selectOption('one');assert.deepEqual(await ids(),['b','d']);
  await page.getByRole('button',{name:'Править',exact:true}).click();page.once('dialog',d=>d.accept());
  await action('Удалить папку');await closed();await get('[data-chat-id=a]').waitFor();
  assert.deepEqual(await ids(),['a','b','c','d']);assert.equal(await get('[data-chat-id=a] .badge').textContent(),'3');
  await get('#new-chat').click();assert.equal(await dialog.locator('input[name=title]').getAttribute('maxlength'),'128');
  await page.keyboard.press('Escape');await closed();
  assert.deepEqual(reads,[]);
  // No generated WASM assets in this static fixture. Model a normal, unencrypted conversation.
  await page.evaluate(()=>{window.mangoE2ee={resume:async()=>{},protectedChat:async()=>false,clear(){}};});
  await page.keyboard.press('Control+k');
  assert(await get('#chat-filter').evaluate(e=>e===document.activeElement));
  await get('#chat-filter').fill('Мария');await page.keyboard.press('ArrowDown');
  await page.evaluate(()=>loadChats());
  assert(await get('[data-chat-id=a]').evaluate(e=>e===document.activeElement),'refresh must keep the keyboard selection');
  await page.keyboard.press('Enter');await get('[data-message-id=m1]').waitFor();
  await page.waitForFunction(()=>reads.get('a')===1);
  await get('#message-text').fill('Личный черновик');
  await page.keyboard.press('Control+k');await page.keyboard.press('Escape');
  await filter('drafts');assert.deepEqual(await ids(),['a']);
  await get('.org-draft').waitFor();assert(!(await list.innerText()).includes('Личный черновик'));
  if(width<600){
   seq=2;await page.evaluate(()=>loadMessages());
   assert.equal(reads.filter(path=>path.endsWith('/read')).length,1);
   await get('[data-chat-id=a]').click();await page.waitForFunction(()=>reads.get('a')===2);
   assert.equal(await get('#message-text').inputValue(),'Личный черновик');
   await page.keyboard.press('Control+k');
  }
  await open('a');const oldReads=reads.length;seq++;
  await page.evaluate(()=>loadMessages());
  assert(reads.length>oldReads&&reads.slice(oldReads).every(path=>path==='/v1/conversations/a/messages'));
  await page.keyboard.press('Escape');await closed();
  await get('#chat-filter').fill('Личный запрос');owner='second';
  await page.evaluate(()=>logoutLocal());
  assert.equal(await choice.locator('option').count(),1);assert.equal(await get('#chat-filter').inputValue(),'');
  assert.deepEqual(errors,[]);assert.deepEqual(external,[]);
  console.log('PASS',width,'pagination, pin, archive, filters, failure, private folders, draft privacy, keyboard, hidden reads, session reset');
 }catch(e){await shot('failure');throw e;}finally{await ctx.close();}
}
(async()=>{
 const browser=await chromium.launch({executablePath:process.env.BROWSER_PATH});
 try{for(const w of [1280,390,320])await run(browser,w);}finally{await browser.close();}
})().catch(e=>{console.error(e);process.exitCode=1;});
