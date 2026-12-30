// BROWSER_PATH=/usr/bin/chromium node scripts/test-chat-toolkit.cjs [playwright] [web folder]
// Isolated browser fixtures. No real accounts, external URLs, payments or scheduled jobs.
'use strict';
const {chromium}=require(process.argv[2]||'playwright');
const assert=require('node:assert/strict'),fs=require('node:fs'),path=require('node:path');
const web=path.resolve(process.argv[3]||path.join(__dirname,'../backend/app/src/main/resources/web'));
const origin='https://messenger.example';
const actor={id:'u1',displayName:'Тестовый участник',username:'fixture_author',email:'private@example.invalid'};
const team={id:'room',type:'GROUP',title:'Команда',myRole:'OWNER',unreadCount:0,memberCount:3};
const direct={id:'other',type:'DIRECT',title:'Тест личного чата',unreadCount:0};
const base='/v1/conversations/'+team.id;
const scheduled='Отправить позже',temporary='Исчезающее сообщение',split='Разделить счёт';
const queue='Отложенные',polls='Опросы',profile='Мой публичный профиль';

async function test(browser,width){
 const ctx=await browser.newContext({viewport:{width,height:820},timezoneId:'Europe/Moscow',serviceWorkers:'block'});
 const errors=[],external=[],actions=[],ordinary=[],requests=[];
 const entries=[],poll={id:'poll1',question:'Какой день выбрать?',choices:['Вторник','Суббота'],votes:{},mine:-1};
 const history=[];
 let failOnce=true;
 await ctx.routeWebSocket('**/*',socket=>socket.close());
 await ctx.route('**/*',async route=>{
  const req=route.request(),method=req.method(),{origin:host,pathname:p,searchParams:params}=new URL(req.url());
  if(host!==origin){external.push(host);return route.abort();}
  if(p.startsWith('/web/')){
   const name=p==='/web/'?'web.html':p.slice(5);
   if(!/^[\w.-]+$/.test(name)||!fs.existsSync(path.join(web,name)))return route.fulfill({status:404});
   return route.fulfill({path:path.join(web,name)});
  }
  requests.push({url:req.url(),body:req.postData()});
  let json={items:[]};
  if(p==='/v1/auth/options')json={mode:'local',localLogin:true};
  if(p==='/v1/auth/refresh')json={accessToken:'fixture',refreshToken:'fixture'};
  if(p==='/v1/site')json={name:'Mango',registrationOpen:true};
  if(p==='/v1/users/me')json=actor;
  if(p==='/v1/users/search'&&params.get('q')==='fixture_peer'){
   json={items:[{...actor,id:'u2',username:'fixture_peer',displayName:'Собеседник'}]};
  }
  if(p==='/v1/conversations')json={items:[team,direct]};
  if(p.endsWith('/messages')){
   if(method==='POST')ordinary.push(req.postDataJSON());
   json={items:history};
  }
  if(/\/(scheduled|temporary|polls)(\/|$)/.test(p)){
   const data=req.postData()?req.postDataJSON():null;
   actions.push({path:p,method,data,seconds:params.get('seconds')});
   if(p===base+'/scheduled'&&method==='POST'){
    if(failOnce){
     failOnce=false;
     return route.fulfill({status:503,json:{message:'Расписание временно недоступно'}});
    }
    const {message,due}=data;
    entries.push({id:message.clientMsgId,due,body:message.body,files:0,state:'pending'});
    json={id:message.clientMsgId,due};
   }else if(p===base+'/scheduled'&&method==='GET')json={items:entries};
   else if(p===base+'/scheduled/'+entries[0]?.id&&method==='PUT'){
    entries[0].due=data.due;json={due:data.due};
   }else if(p===base+'/scheduled/'+entries[0]?.id&&method==='DELETE'){
    entries.shift();json={cancelled:true};
   }else if(p===base+'/temporary'&&method==='POST'){
    json={...data,id:'temporary-id',conversationId:team.id,seq:1,senderId:actor.id,senderName:actor.displayName,
     createdAt:new Date().toISOString(),expiresAt:new Date(Date.now()+Number(params.get('seconds'))*1000).toISOString()};
    history.push(json);
   }else if(p===base+'/polls'&&method==='GET')json={items:[poll]};
   else if(p===base+'/polls/'+poll.id&&method==='PUT'){
    poll.mine=data.choice;poll.votes={[data.choice]:1};json={ok:true};
   }else return route.fulfill({status:400,json:{message:'Неожиданный запрос'}});
  }
  return route.fulfill({json});
 });
 const page=await ctx.newPage();
 page.setDefaultTimeout(5000);
 page.on('pageerror',error=>{errors.push(error.message);console.error(error.message);});
 const modal=page.locator('#modal'),button=name=>modal.getByRole('button',{name,exact:true});
 const editor=page.locator('#message-text'),draft=modal.locator('textarea[name=body]');
 const submit=modal.locator('button[type=submit]');
 const close=async()=>{if(await modal.isVisible())await page.locator('#modal-close').click();};
 async function open(action){
  await close();
  await page.locator('#chat-toolkit-button').click();
  await button(profile).waitFor();
  await button(scheduled).waitFor();
  assert(await modal.evaluate(el=>el.scrollWidth<=el.clientWidth+1),'Toolkit width at '+width);
  if(action)await button(action).click();
 }
 try{
  await page.goto(origin+'/web/');
  await page.waitForFunction(()=>typeof openChat==='function'&&chats.length===2);
  await page.evaluate(async()=>{
   window.fixtureSecure=false;
   window.mangoE2ee={protectedChat:async()=>window.fixtureSecure,clear(){},resume:async()=>{},messages:async()=>[]};
   await openChat(chats[0]);
  });
  await open();
  for(const action of [scheduled,temporary,queue,polls,split,profile])assert(await button(action).isVisible(),action);
  await button(scheduled).click();
  await draft.fill('Сверить расписание');
  const due=await modal.locator('input[name=due]').evaluate(el=>Date.parse(el.value));
  assert(Math.abs(due-Date.now()-3600000)<90000,'Default should be one hour ahead');
  await submit.click();
  await modal.getByText('Расписание временно недоступно').waitFor();
  assert.equal(await draft.inputValue(),'Сверить расписание');
  await submit.click();await modal.waitFor({state:'hidden'});
  const schedule=actions.find(a=>a.method==='POST'&&a.path===base+'/scheduled');
  const attempts=actions.filter(a=>a.method==='POST'&&a.path===base+'/scheduled');
  assert.equal(attempts.length,2);assert.deepEqual(attempts[1].data,schedule.data,'retry should reuse the same operation id');
  assert.equal(schedule.data.due,due);
  assert.equal(schedule.data.message.body,'Сверить расписание');
  assert.equal(schedule.data.message.type,'TEXT');
  assert.match(schedule.data.message.clientMsgId,/^[0-9a-f-]{36}$/);
  await open(queue);
  await modal.getByText('Сверить расписание',{exact:false}).first().waitFor();
  await button('Изменить время').click();
  const reschedule=modal.locator('[name=due]');
  await reschedule.evaluate(input=>{input.stepUp(15);});
  await button('Перенести').click();
  await button('Изменить время').waitFor();
  assert.equal(entries[0].due,due+900000);
  page.once('dialog',d=>d.accept());
  await button('Отменить отправку').click();
  await modal.getByText('Отложенных сообщений нет.').waitFor();assert.equal(entries.length,0);
  await open(temporary);
  assert.equal(await modal.locator('select[name=seconds]').inputValue(),'60');
  await draft.fill('Через минуту исчезнет');await submit.click();
  await modal.waitFor({state:'hidden'});
  await page.locator('[data-message-id="temporary-id"] .mt-expiry').filter({hasText:/Удалится/}).waitFor();
  const temp=actions.find(a=>a.path===base+'/temporary'&&a.method==='POST');
  assert.equal(temp.seconds,'60');assert.equal(temp.data.body,'Через минуту исчезнет');
  assert.equal(temp.data.type,'TEXT');assert.notEqual(temp.data.clientMsgId,schedule.data.message.clientMsgId);
  // No server deletion event. Keep a stale sidebar preview and a cached quote.
  const expiring=history[0];
  expiring.expiresAt=new Date(Date.now()+600).toISOString();
  history.push({id:'quoted',conversationId:team.id,seq:2,senderId:'u2',senderName:'Ответ',
   createdAt:new Date().toISOString(),body:'Сам ответ сохранён',
   replyTo:{messageId:expiring.id,senderName:actor.displayName,textSnapshot:expiring.body}});
  await page.evaluate(async()=>{
   await loadMessages();
   const item=messages.get('temporary-id');
   chats.find(c=>c.id===selected.id).lastMessage={id:item.id,body:item.body};
   renderChats();
   setReply(item);
  });
  assert((await page.locator('#reply-preview').textContent()).includes(expiring.body));
  await page.locator('[data-message-id="temporary-id"]').getByText('Сообщение удалено',{exact:true}).waitFor({timeout:2400});
  await page.locator('#reply-preview').waitFor({state:'hidden'});
  assert(!(await page.locator('#chat-list').textContent()).includes(expiring.body));
  // A late history response must not resurrect an expired message.
  await page.evaluate(()=>loadMessages());
  assert(!(await page.locator('#messages').textContent()).includes(expiring.body));
  assert((await page.locator('[data-message-id="quoted"]').textContent()).includes('Сам ответ сохранён'));
  assert(await page.evaluate(()=>!messages.get('temporary-id').body&&!messages.get('quoted').replyTo.textSnapshot));
  await open(polls);
  await modal.getByText(poll.question).waitFor();
  await modal.getByRole('button',{name:/Суббота/}).click();
  await modal.getByRole('button',{name:/Суббота/,pressed:true}).waitFor();
  const vote=actions.find(a=>a.path===base+'/polls/'+poll.id&&a.method==='PUT');
  assert.deepEqual(vote.data,{choice:1});
  assert.equal(poll.mine,1);
  await modal.getByRole('button',{name:/Вторник/}).click();
  await modal.getByRole('button',{name:/Вторник/,pressed:true}).waitFor();
  assert.equal(poll.mine,0);
  await open(split);
  await modal.locator('[name=amount]').fill('1200');await modal.locator('[name=people]').fill('3');
  await submit.click();await modal.waitFor({state:'hidden'});
  assert.match(await editor.inputValue(),/400/);assert.deepEqual(ordinary,[]);
  const initial=await editor.inputValue();
  await open(split);await modal.locator('[name=amount]').fill('1,00');await modal.locator('[name=people]').fill('3');
  await submit.click();await modal.waitFor({state:'hidden'});
  const total=await editor.inputValue();
  assert(total.startsWith(initial));assert.match(total,/2 × 0,33.+1 × 0,34/);
  await open(profile);
  const card=await modal.evaluate(el=>el.outerHTML+' '+[...el.querySelectorAll('input,textarea')].map(x=>x.value).join(' '));
  assert(!card.includes(actor.email));
  const link=modal.locator('[name=link]');
  assert(await link.evaluate(input=>input.readOnly));
  assert.equal(await link.inputValue(),origin+'/web/#profile='+actor.username);
  await close();
  await page.evaluate(()=>{location.hash='profile=fixture_peer';});
  await modal.getByText('@fixture_peer').waitFor();
  assert(await button('Начать переписку').isVisible());
  assert(!(await modal.innerHTML()).includes(actor.email));await close();
  const writes=()=>actions.filter(x=>x.method!=='GET').length;
  const before=writes();
  // A background refresh can legitimately latch e2eeRequired. Give each independent
  // encryption transition a fresh, unprotected fixture rather than downgrading it.
  async function freshTeam(){
   await close();
   await page.evaluate(async chat=>{
    window.fixtureSecure=false;
    // openChat intentionally preserves the selected conversation when reselected.
    await openChat(chats.find(item=>item.id!==chat.id));
    await openChat(chat);
   },team);
  }
  for(const action of [scheduled,temporary]){
   await open(action);await draft.fill('Защищённый черновик');
   await page.evaluate(()=>{window.fixtureSecure=true;});
   await submit.click();await modal.getByText(/недоступны в защищённом чате/).waitFor();
   await freshTeam();
  }
  await page.evaluate(()=>{window.fixtureSecure=true;});
  await page.locator('#chat-toolkit-button').click();await modal.getByText(/только локальные инструменты/).waitFor();
  for(const action of [scheduled,temporary,queue,polls])assert.equal(await button(action).count(),0);
  await freshTeam();
  await open(scheduled);await draft.fill('Черновик прежнего чата');
  await page.evaluate(()=>{selected=chats[1];});
  await submit.click();await modal.getByText(/Чат изменился/).waitFor();
  await open();assert.equal(await button(polls).count(),0);
  assert.equal(writes(),before);
  assert.doesNotMatch(JSON.stringify(requests),/Защищённый черновик|Черновик прежнего чата/);
  assert.deepEqual(ordinary,[]);assert.deepEqual(external,[]);assert.deepEqual(errors,[]);
  console.log('PASS',width,'scheduled, temporary, poll votes, split draft, profile, protected and switched-chat guards');
 }finally{await ctx.close();}
}
(async()=>{
 const browser=await chromium.launch({executablePath:process.env.BROWSER_PATH});
 try{for(const width of [1280,375])await test(browser,width);}finally{await browser.close();}
})().catch(e=>{console.error(e);process.exitCode=1;});
