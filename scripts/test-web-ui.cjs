// Build the homepage in backend/landing (npm run build) before the full suite.
// Run: node scripts/test-web-ui.cjs <absolute Playwright module directory>
// Browser fixtures exercise UI behavior; backend authorization is tested separately.
const { chromium } = require(process.argv[2] || 'playwright');
const http = require('node:http');
const fs = require('node:fs');
const path = require('node:path');
const assert = require('node:assert/strict');
const root = process.env.MANGO_WEB_TEST_ROOT || path.resolve(__dirname, '../backend/app/src/main/resources');
const out = path.resolve(__dirname, '../artifacts/web-acceptance');
fs.mkdirSync(out, { recursive: true });
const routes = {'/web/welcome.js':'web/welcome.js','/':'web/index.html','/web/':'web/web.html','/web/app.js':'web/app.js','/web/style.css':'web/style.css','/admin/':'admin/index.html','/admin/app.js':'admin/app.js','/admin/style.css':'admin/style.css'};
const landing = new Set(['web/index.html','web/landing.js','web/landing.css']);
routes['/web/landing.js']='web/landing.js';
routes['/web/landing.css']='web/landing.css';
routes['/web/kanban.css']='web/kanban.css';
 routes['/web/workspace.js']='web/workspace.js';routes['/web/workspace.css']='web/workspace.css';
routes['/web/studio.css']='web/studio.css';
for(const file of ['gifts.css','gifts-ui.js','gifts-entry.js','image-studio.js','draft-files.css','draft-files.js','attachment-viewer.css','attachment-viewer.js']){
 routes['/web/'+file]='web/'+file;
}
routes['/web/browser-session.js']='web/browser-session.js';
routes['/admin/browser-session.js']='web/browser-session.js';
let browserRemembered=false;
routes['/web/admin-sso.js']='web/admin-sso.js';
routes['/web/mango-mark.svg']='web/mango-mark.svg';
routes['/web/avatar-fixture.svg']='web/mango-mark.svg';
routes['/admin/mango-mark.svg']='web/mango-mark.svg';
routes['/web/calls-ui.js']='web/calls-ui.js';
routes['/web/chat-live.js']='web/chat-live.js';
routes['/web/kanban.js']='web/kanban.js';
routes['/web/media.js']='web/media.js';
routes['/web/attachment-viewer.js']='web/attachment-viewer.js';
routes['/web/attachment-viewer.css']='web/attachment-viewer.css';
routes['/web/draft-files.js']='web/draft-files.js';
routes['/web/draft-files.css']='web/draft-files.css';
routes['/web/stories.js']='web/stories.js';
routes['/web/stories.css']='web/stories.css';
routes['/web/text-ai.js']='web/text-ai.js';
routes['/admin/desk.js']='admin/desk.js';
routes['/admin/desk.css']='admin/desk.css';
for(const name of ['admin/notices.js','admin/notices.css','web/notices.js','web/notices.css','web/notice-worker.js'])routes['/'+name]=name;
routes['/admin/kubernetes.js']='admin/kubernetes.js';
for(const name of ['backups','image-ai','text-ai'])routes['/admin/'+name+'.js']='admin/'+name+'.js';
let failTextAI=true;
const csp = "default-src 'none'; script-src 'self'; style-src 'self'; connect-src 'self'; frame-src 'self'; img-src 'self' blob: data:; media-src 'self' blob:; base-uri 'none'; frame-ancestors 'none'; form-action 'self'";
const server = http.createServer((req,res) => {
  const file = routes[new URL(req.url,'http://localhost').pathname];
  if (!file) { res.writeHead(404).end(); return; }
  const resource=landing.has(file)&&!process.env.MANGO_WEB_TEST_ROOT
    ?path.resolve(__dirname,'../backend/landing/dist',path.basename(file)):path.join(root,file);
  const source=file==='admin/app.js'&&process.env.MANGO_ADMIN_APP_JS?process.env.MANGO_ADMIN_APP_JS:resource;
  if(!fs.existsSync(source)){res.writeHead(404).end();return;}
  res.writeHead(200, {'Content-Type':file.endsWith('.svg')?'image/svg+xml':file.endsWith('.js')?'application/javascript; charset=utf-8':file.endsWith('.css')?'text/css':'text/html; charset=utf-8','Content-Security-Policy':csp});
  res.end(fs.readFileSync(source));
});
const user = {id:'10000000-0000-4000-8000-000000000001',displayName:'Тест браузера',username:'browser',email:'browser@example.test'};
let deskRole = "OWNER";
const peer = {id:'10000000-0000-4000-8000-000000000002',displayName:'Участник команды',username:'peer'};
const chat = {id:'20000000-0000-4000-8000-000000000001',title:'Проверка команды',type:'GROUP',unreadCount:0};
let chatShellFixtures=null;
const serverFavourites=new Map();
const serverReminders=new Map();
let chatReadRequests=0;
const members = [{userId:user.id,displayName:user.displayName,role:'OWNER'},{userId:peer.id,displayName:peer.displayName,role:'MEMBER'}];
let messages = [{id:'30000000-0000-4000-8000-000000000001',conversationId:chat.id,senderId:peer.id,senderName:peer.displayName,seq:1,type:'TEXT',body:'Обсудим проект: https://example.test/plan <img src=x onerror=alert(1)>',createdAt:new Date().toISOString(),reactions:[],attachments:[]}];
let kubernetes={context:'docker-desktop',namespace:'mango-dev',deployment:'backend',service:'backend'};
let externalProfiles=[];
let promos=[];
let auditCleared=false;
let boardFixture=null;
let storyFixture=null;
let tasks = [], sends = [], mutations = [], failFirstSend = true;
const welcomeTasks=['AVATAR','INVITE','CHAT','TASK'].map(kind=>({kind,status:'PENDING'}));
const violations = [];
async function fixture(route) {
 const req = route.request(), url = new URL(req.url()), p = url.pathname, method = req.method(), body = req.postDataJSON();
 let result = {}, status = 200;
 if(p==='/v1/stories') {
  if(method==='POST'){assert.match(body.image,/^[A-Za-z0-9+/=]+$/);storyFixture={...body,ownerId:user.id,displayName:user.displayName,mine:true,createdAt:new Date().toISOString(),expiresAt:new Date(Date.now()+86400000).toISOString()};result={};}
  else result=storyFixture?[storyFixture]:[];
  return route.fulfill({status:200,contentType:'application/json',body:JSON.stringify(result)});
 }
 if(p.startsWith('/v1/stories/')) {if(method==='DELETE'){storyFixture=null;result={};}else result={image:storyFixture.image};return route.fulfill({status:200,contentType:'application/json',body:JSON.stringify(result)});}
 if (method !== 'GET') mutations.push({p,body});
 if(p==='/v1/auth/options')result={};
 else if(p.endsWith('/events')&&p.startsWith('/v1/tasks/')) result={items:[user,peer].map((actor,i)=>({id:i+1,type:'UNASSIGNED',actorId:actor.id,actorName:actor.displayName,oldValue:user.id,field:'assignees',createdAt:new Date().toISOString()}))};
 else if(p==='/v1/boards') {if(method==='GET')result={items:boardFixture?[boardFixture]:[]};else{boardFixture={...body,ownerId:user.id,version:1,unread:0,columns:[{id:'todo',title:'Todo'},{id:'doing',title:'Doing'},{id:'done',title:'Done'}],cards:[],tasks,events:[]};result=boardFixture;}}
 else if(p.startsWith('/v1/boards/')) {if(method==='POST'&&!p.endsWith('/read')){assert.equal(body.version,boardFixture.version);if(body.op==='place'){boardFixture.cards=boardFixture.cards.filter(c=>c.taskId!==body.taskId);boardFixture.cards.push({...body,position:body.position||0});}if(body.op==='attach'){(boardFixture.assets??=[]).push({id:body.assetId,...body});}if(body.op==='detach'){boardFixture.assets=boardFixture.assets.filter(a=>a.id!==body.assetId);}if(body.op==='settings'){boardFixture.title=body.title;boardFixture.columns=body.columns;}boardFixture.version++;}result={...boardFixture,tasks};}
 else if (p==='/v1/auth/options') result={mango:false,mode:'local'};
 else if (p==='/v1/ai/images/status') result={enabled:false};
 else if (p==='/v1/stickers'&&method==='GET') result={items:[]};
 else if (p==='/v1/site') result={name:'Mango',registrationOpen:true};
 else if (p==='/v1/ai/text/status') result={text:true};
 else if(p==='/v1/auth/refresh'){status=browserRemembered?200:401;result=browserRemembered?{accessToken:'fixture-access',refreshToken:'browser-cookie'}:{};}
 else if(p==='/v1/auth/browser-clear'){browserRemembered=false;}
 else if(p==='/v1/auth/session-provider'){result={provider:'local'};}
 else if (p==='/v1/auth/login') {browserRemembered=true;assert.equal(body.device.platform,'WEB');result={accessToken:'fixture-access',refreshToken:'fixture-refresh'};}
 else if (p==='/v1/users/me/welcome') result=welcomeTasks;
 else if (p.startsWith('/v1/users/me/welcome/')) {const t=welcomeTasks.find(t=>t.kind===p.split('/').pop());t.status=body.status;result=t;}
 else if (p==='/v1/users/me') result=user;
 else if (p==='/v1/users/me/account') result={points:25,subscriptionUntil:null};
 else if (p==='/v1/conversations') result=method==='GET'?{items:(chatShellFixtures||[chat]).map(c=>({...c,isFavourite:serverFavourites.get(user.id)?.has(c.id)||false,returnLater:serverReminders.get(user.id)?.has(c.id)||false}))}:chat;
 else if(p.endsWith('/return-later')&&method==='PUT'){
  const id=p.split('/')[3],reminders=serverReminders.get(user.id)||new Set();
  assert.equal(typeof body.returnLater,'boolean');
  body.returnLater?reminders.add(id):reminders.delete(id);
  serverReminders.set(user.id,reminders);
  result={...(chatShellFixtures||[chat]).find(c=>c.id===id),returnLater:body.returnLater};
 }
 else if(p.endsWith('/favourite')&&method==='PUT'){const id=p.split('/')[3];const favourites=serverFavourites.get(user.id)||new Set();body.favourite?favourites.add(id):favourites.delete(id);serverFavourites.set(user.id,favourites);result={...(chatShellFixtures||[chat]).find(c=>c.id===id),isFavourite:body.favourite};}
 else if (p==='/v1/users/search') result={items:[peer]};
 else if (p.endsWith('/members')) result={items:members};
 else if (p.endsWith('/read')) {if(p.startsWith('/v1/conversations/'))chatReadRequests++;result={};}
 else if (p.endsWith('/messages')) {
  if(method==='GET') result={items:messages};
  else {
   sends.push(body);
   // Simulate committed server response lost on the first attempt.
   let existing=messages.find(m=>m.clientMsgId===body.clientMsgId);
   if(!existing){existing={...body,id:body.clientMsgId,conversationId:chat.id,senderId:user.id,senderName:user.displayName,seq:messages.length+1,createdAt:new Date().toISOString(),reactions:[],attachments:[]};messages.push(existing);}
   if(failFirstSend){failFirstSend=false;status=503;result={message:'Тест временного сбоя'};}else result=existing;
  }
 }
 else if(p.endsWith('/reactions')) {messages[0].reactions=[{emoji:body.emoji,userId:user.id}];}
 else if(p==='/v1/tasks') {
  if(method==='GET') result={items:tasks};
  else {result={...body,id:body.taskId,status:'TODO',version:1,assignees:(body.assigneeIds||[]).map(id=>({userId:id,displayName:peer.displayName})),commentCount:0};tasks.push(result);}
 }
 else if(p.endsWith('/comments')) result={items:[]};
 else if(p.startsWith('/v1/tasks/')) {result=tasks.find(t=>t.id===p.split('/')[3])||tasks[0];if(method==='PATCH'){Object.assign(result,body.changedFields);result.version++;result={task:result,conflicts:[]};}}
 else if(p==='/v1/calls/active') result={items:[]};
 else if(p==='/v1/admin/calls') result=method==='GET'?{revision:0,enabled:false,canSave:true,url:'',key:'',internalUrl:'',hasSecret:false,hasTurnSecret:false,turnUrls:[],relayOnly:false}:{ok:true};
 else if(p==='/v1/admin/calls/test') result={message:'LiveKit fixture OK'};
 else if(p==='/v1/admin/analytics') result={daily:[{date:'2026-11-27',users:2,messages:5,active:2,tasks:1}],support:[{status:'OPEN',count:1}],calls:{since:'2026-11-27T00:00:00Z',grants:2,errors:0,live:{status:'disabled'}}};
 else if(p==='/v1/admin/support') result=[{id:'ticket-test',subject:'Support <script>',status:'OPEN',updatedAt:'2026-11-27T00:00:00Z'}];
 else if(p==='/v1/admin/support/ticket-test') result=[{seq:1,id:'m1',staff:false,body:'Question <img src=x>',createdAt:'2026-11-27T00:00:00Z'}];
 else if(p.startsWith('/v1/admin/support/')&&method==='POST') result={ok:true};
 else if(p==='/v1/admin/me') result={role:'OWNER'};
 else if(p==='/v1/admin/promos'){if(method==='POST'){const promo={...body,id:'promo-fixture',used:0,enabled:true};promos.push(promo);result={id:promo.id};}else result=promos;}
 else if(p.startsWith('/v1/admin/promos/')){promos[0].enabled=body.enabled;result={ok:true};}
 else if(p==='/v1/admin/desk'){
  result={role:deskRole,community:{spaces:3,channels:8,forums:2,voice:0}};
  if(!['MANAGER','MODERATOR'].includes(deskRole)){
    result.daily=Array.from({length:14},(_,i)=>({date:'2026-11-'+(14+i),users:2,active:1,messages:4+i,tasks:1}));
  }
  if(!['ANALYST','BOARD'].includes(deskRole)){
    result.reports={OPEN:2,REVIEWING:1};result.support={OPEN:1};
  }
 }
 else if(p==='/v1/notifications')result={items:[],unread:0,hasMore:false};
 else if(p==='/v1/admin/notifications')result=[];
 else if(p==='/v1/admin/notifications/preview')result={total:body.everyone?2:1,verified:1,mailReady:true};
 else if(p==='/v1/admin/desk/users'){
  const match=body.filter==='ALL'&&(!body.q||body.q==='Участник');
  result={items:match?[{...peer,name:'<img src=x onerror=alert(1)>',email:'peer@example.test',points:0,verified:true,role:'USER',createdAt:new Date().toISOString()}]:[],hasMore:false};
 }
 else if(p==='/v1/admin/desk/reports')result={items:[],hasMore:false,counts:{}};
 else if(p==='/v1/admin/desk/support')result={items:[{id:'ticket-test',userId:peer.id,author:peer.username,subject:'Support <script>',status:'OPEN',updatedAt:'2026-11-27T00:00:00Z'}],hasMore:false,counts:{OPEN:1}};
 else if(p==='/v1/admin/overview') result={users:2,conversations:1,messages:4,tasks:1,database:'ready',environment:'TEST',uptimeSeconds:120,redisConfigured:true,firebaseConfigured:false,freeStorageBytes:20e9,maxUploadMb:100,user_blocks:0,user_reports:0};
 else if(p==='/v1/admin/users') result=[{...peer,name:'<img src=x onerror=alert(1)>',email:'peer@example.test',points:0,verified:true,createdAt:new Date().toISOString()}];
 else if(p==='/v1/admin/kubernetes/external') {if(method==='POST')externalProfiles=body.profiles;result=externalProfiles;}
 else if(p==='/v1/admin/kubernetes') {if(method==='POST')kubernetes=body;result=kubernetes;}
 else if(p==='/v1/admin/kubernetes/connections')result=[{context:'docker-desktop',namespace:'mango-dev'}];
 else if(p==='/v1/admin/kubernetes/status')result={checkedAt:new Date().toISOString(),deployment:{name:'backend',readyReplicas:1,desiredReplicas:1,availableReplicas:1,generation:2,observedGeneration:2},pods:[{name:'backend-fixture',phase:'Running',ready:1,total:1,restarts:0}],volumes:[{name:'pgdata',phase:'Bound'}],service:{name:'backend',type:'ClusterIP'}};
 else if(p==='/v1/admin/backups')result={available:false,job:{state:'idle'},copies:[]};
 else if(p==='/v1/admin/image-ai')result={enabled:false,verified:false,model:'',monthly_microusd:1000000,request_microusd:1000};
 else if(p==='/v1/admin/text-ai'){if(failTextAI){status=503;result={message:'Test AI temporarily unavailable'};}else result={mode:'off',provider:'openai',model:'',monthly_microusd:1000000,request_microusd:1000};}
 else if(p==='/v1/admin/antivirus'||p==='/v1/admin/antivirus/test') result={shared:false,disabled:false,invalid:false,target:'local:3310',targets:['local:3310','backup:3310'],timeout:45};
 else if(p==='/v1/admin/settings') result={serverName:'Mango',registrationOpen:true,smtpProfileId:null};
 else if(p==='/v1/admin/audit/archive'){auditCleared=true;result={ok:true};}
 else if(p==='/v1/admin/audit'){
  const records=[{id:1,created_at:new Date().toISOString(),action:'ROLE',actor:{...user,name:user.displayName},targetUser:{...peer,name:peer.displayName},target:peer.id,detail:'Role changed'},{id:2,created_at:new Date().toISOString(),action:'SMTP_SELECT',actor:{...user,name:user.displayName},target:'environment',detail:'Mail settings'}];
  result=url.searchParams.get('archived')==='true'?(auditCleared?records:[]):auditCleared?[]:records;
 }
 else if(p==='/v1/admin/users/'+peer.id)result={...peer,name:peer.displayName,email:'peer@example.test',points:12500,verified:true,role:'USER',createdAt:new Date().toISOString()};
 else if(['/v1/admin/reports','/v1/admin/smtp-profiles'].includes(p)&&method==='GET') result=[];
 else if(p.startsWith('/v1/admin/')&&method==='POST') result={ok:true};
 else if(p==='/v1/auth/logout') result={};
 else {throw Error('Unmocked '+method+' '+p);}
 await route.fulfill({status,contentType:'application/json',body:JSON.stringify(result)});
}
async function login(page,form) {
 await page.locator(form+' [name=email]').fill(user.email);
 await page.locator(form+' [name=password]').fill('Fixture-password-2026');
 await page.locator(form+' button[type=submit]').click();
}
async function noOverflow(page) {assert(await page.evaluate(()=>document.documentElement.scrollWidth<=window.innerWidth+1),'Horizontal page overflow');}
async function run() {
 await new Promise(resolve=>server.listen(0,'127.0.0.1',resolve));
 const base='http://127.0.0.1:'+server.address().port;
 const browser=await chromium.launch({headless:true,args:['--use-fake-device-for-media-stream','--use-fake-ui-for-media-stream'],executablePath:process.env.CHROME_PATH||'C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe'});
 try {
  if (process.argv.includes('--installed-reminders-only')) {
   assert(process.env.MANGO_WEB_TEST_ROOT, 'Load the extracted server JAR assets, not the default checkout');
   for(const name of ['draft-sync.js','group-page.js','emoji-catalog.js','text-outbox.js']){
    routes['/web/'+name]='web/'+name;
   }
   const room={...chat,title:'Темы',myRole:'OWNER',lastReadSeq:2,unreadCount:3};
   chatShellFixtures=[room,{id:'direct-1',title:'Диалог',type:'DIRECT',unreadCount:0}];
   const context=await browser.newContext({viewport:{width:1365,height:900},reducedMotion:'reduce'});
   await context.route('**/v1/**',async route=>{
    const p=new URL(route.request().url()).pathname;
    const reply=json=>route.fulfill({status:200,json});
    if(p==='/v1/chat-folders')return reply({items:[{id:'work',title:'Группы',rule:'groups',include:[],exclude:[]}]});
    if(p.endsWith('/topics'))return reply({items:[{id:'updates',title:'Новости'}]});
    if(p.endsWith('/draft'))return reply({});
    try{await fixture(route);}catch(e){violations.push(e.message);await route.fulfill({status:404,json:{}});}
   });
   const page=await context.newPage();
   page.setDefaultTimeout(6500);
   page.on('pageerror',e=>violations.push(e.message));
   try{
    await page.goto(base+'/web/');
    await login(page,'#auth-form');
    const reminder=page.locator('[data-chat-id="'+room.id+'"] + .chat-reminder');
    await reminder.waitFor();
    assert.equal(await page.locator('.chat-reminder').count(),2);
    await page.locator('.organizer select[aria-label="Личная папка"]').selectOption('work');
    assert.equal(await page.locator('.chat-item').count(),1);
    for(const width of [1365,390,320]){
     await page.setViewportSize({width,height:850});
     await noOverflow(page);
     assert(await reminder.evaluate(clock=>{
      const badge=clock.previousElementSibling.querySelector('.badge').getBoundingClientRect();
      const button=clock.getBoundingClientRect();
      return button.width>=44&&button.right<=innerWidth&&button.left>=badge.right;
     }),'The reminder must not overlap the unread count at '+width+'px');
    }
    await reminder.click();
    await page.locator('.chat-reminder[aria-pressed=true]').waitFor();
    assert.equal(await page.locator('.chat-item.selected').count(),0);
    assert.equal(chatReadRequests,0);
    await page.reload();
    await page.locator('[data-chat-filter=later]').click();
    assert.equal(await page.locator('.chat-item').count(),1);
    assert.equal(await reminder.getAttribute('aria-pressed'),'true');
    assert.equal(await page.locator('.chat-item .badge').textContent(),'3');
    await reminder.click();
    await page.getByText('Напоминаний пока нет',{exact:true}).waitFor();
    assert.equal(chatReadRequests,0);
    await page.setViewportSize({width:1365,height:850});
    await page.locator('[data-chat-filter=all]').click();
    await page.locator('[data-chat-id="'+room.id+'"]').click();
    await page.locator('.topic-tools select option[value=updates]').waitFor({state:'attached'});
    assert(await page.locator('.topic-tools').isVisible());
    await page.locator('#account').click();
    assert(await page.locator('#profile-actions').isVisible());
    assert(await page.evaluate(()=>typeof window.openVoiceChannels==='function'&&typeof window.MangoEffects?.open==='function'));
    assert.deepEqual(violations,[]);
    console.log('PASS installed web assets: folders, topic tools, profile menu, clock on 3 viewports, persistence without reading');
   }finally{
    if(violations.length) console.error(violations);
    await context.close();
   }
   return;
  }
  const nativeContext=await browser.newContext({userAgent:'MangoNativeAdmin/1'});
  await nativeContext.route('**/v1/**',fixture);
  const nativePage=await nativeContext.newPage();await nativePage.goto(base+'/admin/');
  await nativePage.evaluate(()=>{
    const ports=new MessageChannel();
    ports.port1.onmessage=async e=>{const q=JSON.parse(e.data);const r=await fetch('/v1'+q.path,{method:q.method,headers:{'Content-Type':'application/json'},body:q.body===undefined?undefined:JSON.stringify(q.body)});ports.port1.postMessage(JSON.stringify({id:q.id,status:r.status,data:await r.json()}));};
    window.dispatchEvent(new MessageEvent('message',{data:'mango-native-admin',origin:'',source:null,ports:[ports.port2]}));
  });
  await nativePage.locator('#workspace').waitFor({state:'visible'});await nativePage.locator('.md-kpis').waitFor();
  await nativePage.locator('[data-tab=users]').click();
  await nativePage.locator('.md-filters input').fill('Участник');
  await nativePage.locator('.md-filters input').press('Enter');
  await nativePage.locator('.md-open').click();
  await nativePage.locator('.user-hero').waitFor();
  await nativeContext.close();
  const context=await browser.newContext({viewport:{width:1365,height:900},reducedMotion:'reduce'});
  await context.route('**/v1/**',fixture);
  const page=await context.newPage();
  page.on('pageerror',e=>violations.push(e.message));
  page.on('console',m=>{if(m.type()==='error'&&m.text().includes('Content Security Policy'))violations.push(m.text());});
  await page.goto(base+'/admin/');
  const storageBeforeNativeLogin=await page.evaluate(()=>JSON.stringify([Object.entries(localStorage),Object.entries(sessionStorage)]));
  assert.equal(await page.evaluate(()=>window.mangoAdminSession('native-test-token')),true);
  assert(await page.locator('#workspace').isVisible());
  assert(await page.locator('#logout').isHidden());
  assert.equal(await page.evaluate(()=>JSON.stringify([Object.entries(localStorage),Object.entries(sessionStorage)])),storageBeforeNativeLogin);
  await page.route('**/v1/admin/me',r=>r.fulfill({status:403,contentType:'application/json',body:'{"message":"Forbidden"}'}));
  assert.equal(await page.evaluate(()=>window.mangoAdminSession('revoked-token')),false);
  assert(await page.locator('#workspace').isHidden());
  await page.unroute('**/v1/admin/me');
  if (process.argv.includes('--notifications-only')) {
    const sample = Array.from({length: 68}, (_, i) => ({
      id: String(i), title: 'Уведомление ' + i, body: 'Тест <img src=x>', official: false,
      read: false, createdAt: new Date(Date.now() - i * 60000).toISOString()
    }));
    let lostCursor = false, failAction = false, hold;
    async function whilePending(start, routePattern, check) {
      let release;
      hold = new Promise(resolve => { release = resolve; });
      try {
        await Promise.all([page.waitForRequest(routePattern), start()]);
        await check();
      } finally {
        release();
        hold = null;
      }
    }
    await page.route('**/v1/notifications**', async route => {
      const req = route.request(), url = new URL(req.url()), query = url.searchParams;
      if (hold && (req.method() === 'POST' || query.has('before'))) await hold;
      if (req.method() === 'POST') {
        if (failAction) {
          failAction = false;
          return route.fulfill({status: 503, json: {message: 'Ошибка сохранения'}});
        }
        const {id, action} = req.postDataJSON();
        const target = sample.find(x => x.id === id);
        if (action === 'read') target.read = true;
        if (action === 'remove') sample.splice(sample.indexOf(target), 1);
        return route.fulfill({json: {changed: 1}});
      }
      const unread = sample.filter(x => !x.read).length;
      if (query.get('countOnly') === 'true') return route.fulfill({json: {unread}});
      if (query.has('before') && lostCursor) {
        lostCursor = false;
        return route.fulfill({status: 409, json: {message: 'Курсор устарел'}});
      }
      const start = sample.findIndex(x => x.id === query.get('before')) + 1;
      const list = sample.slice(start).filter(x => !query.has('unread') || !x.read);
      return route.fulfill({json: {unread, items: list.slice(0, 30), hasMore: list.length > 30}});
    });
    await page.setViewportSize({width: 320, height: 760});
    await page.emulateMedia({colorScheme: 'dark'});
    await page.goto(base + '/web/#notifications');
    await login(page, '#auth-form');
    const rows = page.locator('.mn-entry');
    const expectRows = n => page.waitForFunction(n => document.querySelectorAll('.mn-entry').length === n, n);
    await expectRows(30);
    assert.equal(await rows.locator('img').count(), 0);
    assert(await page.locator('#notices-main').evaluate(el => el.scrollWidth <= el.clientWidth + 1));
    const whileBusy = async () => {
      assert(await page.locator('#notices-read').isDisabled(), 'read all must be disabled while waiting');
      assert(await rows.first().locator('.mn-remove').isDisabled(), 'removing must be disabled while waiting');
      assert(await rows.first().locator('.mn-open').isDisabled(), 'opening must be disabled while waiting');
      assert(await page.locator('.mn-more').isDisabled(), 'pagination must be disabled while waiting');
    };
    await whilePending(() => page.locator('.mn-more').click(), '**/v1/notifications?*before=*', whileBusy);
    await expectRows(60);
    await whilePending(() => rows.nth(39).getByText('Прочитать', {exact:true}).click(),
      '**/v1/notifications/actions', whileBusy);
    await page.locator('#notices-total').filter({hasText:'67'}).waitFor({state:'attached'});
    await rows.nth(45).getByText('Убрать', {exact:true}).click();
    await expectRows(59);
    assert(await rows.nth(39).locator('.mn-open').isDisabled(), 'read plain notices must stay disabled');
    failAction = true;
    await rows.first().locator('.mn-remove').click();
    await page.locator('#notices-status:not([hidden])').waitFor();
    assert(await rows.first().locator('.mn-remove').isEnabled(), 'failed action must be retryable');
    assert(await page.locator('#notices-read').isEnabled());
    assert.equal(await page.locator('#notices-main').getAttribute('aria-busy'), null);
    assert(await rows.nth(39).locator('.mn-open').isDisabled());
    await page.locator('.mn-more').click();
    await expectRows(67);
    await page.locator('[data-inbox=unread]').click();
    await expectRows(30);
    lostCursor = true;
    await page.locator('.mn-more').click();
    await page.locator('#notices-status').filter({hasText:'Список изменился'}).waitFor();
    await expectRows(30);
    await page.locator('#notices-close').click();
    await page.setViewportSize({width: 1365, height: 800});
    Object.assign(sample[0], {conversationId: chat.id, messageId: messages[0].id});
    const latest = Array.from({length: 100}, (_, i) => ({
      ...messages[0], id: 'page-' + i, seq: i + 2, body: 'Новая реплика ' + i
    }));
    await page.route('**/v1/conversations/*/messages?*', route => {
      const before = new URL(route.request().url()).searchParams.get('beforeSeq');
      return route.fulfill({json: {items: before === '2' ? messages : latest}});
    });
    await page.locator('#notices-toggle').click();
    await expectRows(30);
    await rows.first().locator('.mn-open').click();
    await page.locator('#messages .message').first().waitFor();
    const highlighted = page.locator('#messages .message.desk-found');
    assert.equal(await highlighted.getAttribute('data-message-id', {timeout: 2500}), messages[0].id);
    assert(await highlighted.evaluate(el => {
      const r = el.getBoundingClientRect(), parent = el.parentElement.getBoundingClientRect();
      return r.top < parent.bottom && r.bottom > parent.top;
    }), 'the linked message must be visible');
    // A notification may arrive ahead of the WebSocket update in the current chat.
    await page.locator('#message-text').fill('Черновик');
    latest.push({...messages[0], id: 'fresh', seq: 102, body: 'Новое сообщение'});
    latest.shift();
    Object.assign(sample[1], {conversationId: chat.id, messageId: 'fresh'});
    await page.locator('#notices-toggle').click();
    await expectRows(30);
    await rows.nth(1).locator('.mn-open').click();
    await page.locator('#messages .message.desk-found[data-message-id="fresh"]').waitFor({timeout: 3000});
    assert.equal(await page.locator('#message-text').inputValue(), 'Черновик');
    assert.deepEqual(violations, []);
    console.log('PASS notification pages, pending actions, read, remove, expired cursor, linked messages, escaped text and mobile layout');
    return;
  }

  if(process.argv.includes('--incoming-calls-only')){
    let active=[],joined=[],polls=0;
    await page.route('**/v1/calls/active',r=>{polls++;return r.fulfill({json:{items:active}});});
    await page.route('**/v1/conversations/*/call/join',r=>{joined.push(new URL(r.request().url()).pathname);return r.fulfill({json:{url:'wss://fixture.invalid',token:'fixture-token',room:'fixture'}});});
    await page.route('**/web/call.html',r=>r.fulfill({contentType:'text/html',body:'<!doctype html><html><body>Call fixture</body></html>'}));
    await page.goto(base+'/web/');await login(page,'#auth-form');
    await page.locator('#app').waitFor({state:'visible'});
    const prompt=page.locator('.incoming-call-dialog');
    async function poll(){const before=polls;await page.evaluate(()=>document.dispatchEvent(new Event('visibilitychange')));await page.waitForFunction(()=>true);for(let i=0;i<50&&polls===before;i++)await page.waitForTimeout(20);assert(polls>before);await page.waitForTimeout(80);}
    active=[{conversationId:chat.id,title:chat.title,participants:1}];await poll();await prompt.waitFor({state:'visible'});
    for(const width of [1365,390,320]){await page.setViewportSize({width,height:844});assert(await prompt.evaluate(d=>d.scrollWidth<=d.clientWidth+1));}
    await prompt.getByRole('button',{name:'Отклонить',exact:true}).click();await poll();assert(await prompt.isHidden());assert.equal(joined.length,0);
    active=[];await poll();active=[{conversationId:chat.id,title:chat.title,participants:1}];await poll();await prompt.waitFor({state:'visible'});
    await prompt.getByRole('button',{name:'Принять',exact:true}).click();await page.locator('.call-frame').waitFor();assert.equal(joined[0],'/v1/conversations/'+chat.id+'/call/join');
    await page.locator('#modal-close').click();await poll();assert(await prompt.isHidden());
    active=[];await poll();active=[{conversationId:chat.id,title:chat.title,participants:1}];await poll();await prompt.waitFor({state:'visible'});
    await page.evaluate(()=>logoutLocal());assert(await prompt.isHidden());
    assert.deepEqual(violations,[]);console.log('PASS incoming call prompt: any chat, accept correct room, decline suppression, disappearance, new call, logout, responsive widths');return;
  }
  if(process.argv.includes('--new-chat-only')){
    await page.goto(base+'/web/');await login(page,'#auth-form');await page.locator('#new-chat').click();
    const dialog=page.locator('#modal'),input=dialog.locator('[name=q]'),type=dialog.locator('[name=type]'),title=dialog.locator('[name=title]');
    const create=dialog.getByRole('button',{name:'Создать чат',exact:true});
    assert(await title.isHidden());assert(await create.isDisabled());
    let queries=[],created=[];
    await page.route('**/v1/users/search?*',r=>{const q=new URL(r.request().url()).searchParams.get('q');queries.push(q);return r.fulfill({json:{items:q==='nobody'||q===user.username?[]:[user,peer,{...peer,id:'peer-two',username:'second',displayName:'Второй участник'}]}});});
    await input.fill('@'+user.username);await input.press('Enter');await dialog.getByText('Это ваш логин. Для нового чата найдите другого пользователя.').waitFor();
    assert(await create.isDisabled());
    await input.fill('nobody');await input.press('Enter');await dialog.getByText('Пользователи не найдены.',{exact:false}).waitFor();
    await input.fill(' @peer ');await input.press('Enter');await dialog.getByRole('button',{name:peer.displayName+' · @'+peer.username,exact:true}).waitFor();
    assert.equal(queries.at(-1),'peer');assert.equal(await dialog.locator('[aria-pressed]').count(),2);
    await dialog.locator('[aria-pressed]').first().click();assert(await create.isEnabled());
    await type.selectOption('GROUP');assert(await title.isVisible());assert(await title.getAttribute('required')!==null);
    await dialog.getByRole('button',{name:'Второй участник · @second',exact:true}).click();assert.equal(await dialog.locator('.new-chat-selection button').count(),2);
    await type.selectOption('DIRECT');assert(await title.isHidden());assert.equal(await dialog.locator('.new-chat-selection button').count(),1);
    for(const width of [1365,390,320]){await page.setViewportSize({width,height:900});assert(await dialog.evaluate(d=>d.scrollWidth<=d.clientWidth+1));await dialog.screenshot({path:path.join(out,'new-chat-'+width+'.png')});}
    await page.route('**/v1/conversations',r=>{if(r.request().method()==='POST'){created.push(r.request().postDataJSON());return r.fulfill({json:chat});}return r.fallback();});
    await create.click();await dialog.waitFor({state:'hidden'});assert.equal(created.length,1);assert.equal(created[0].type,'DIRECT');assert.equal(created[0].title,null);assert.deepEqual(created[0].memberIds,[peer.id]);
    assert.deepEqual(violations,[]);console.log('PASS new chat: self/empty search, @ normalization, participant selection, type switch, responsive dialog, direct payload');return;
  }
  if(process.argv.includes('--chat-shell-only')){
    const today=new Date().toISOString(),yesterday=new Date(Date.now()-86400000).toISOString();
    chatShellFixtures=[{...chat,title:'Команда Mango',avatarUrl:'/web/avatar-fixture.svg',lastMessage:{body:'Новый экран чатов готов к проверке',createdAt:today,senderId:peer.id}},
      {id:'direct-1',title:'Александра Морозова',type:'DIRECT',unreadCount:3,lastMessage:{body:'Встречаемся завтра в 10:00?',createdAt:today,senderId:peer.id}},
      {id:'direct-2',title:'Дмитрий Орлов',type:'DIRECT',unreadCount:0,avatarUrl:'/missing-avatar.png',lastMessage:{body:'Спасибо, всё получилось!',createdAt:yesterday,senderId:user.id}},
      {id:'group-2',title:'Дизайн и идеи',type:'GROUP',unreadCount:12,lastMessage:{body:'Прикрепила варианты оформления',createdAt:today,senderId:peer.id}},
      {id:'direct-3',title:'<img src=x onerror=alert(1)>',type:'DIRECT',unreadCount:0,avatarUrl:'javascript:alert(1)'},
      {id:'group-3',title:'Планы на выходные',type:'GROUP',unreadCount:0,lastMessage:{body:'Давайте выберем маршрут',createdAt:yesterday,senderId:peer.id}}];
    await page.goto(base+'/web/');await login(page,'#auth-form');await page.locator('.chat-item').first().waitFor();
    await page.locator('#text-ai-entry').waitFor({state:'visible'});
    for(const width of [1365,768,390,320]){
      await page.setViewportSize({width,height:900});
      const layout=await page.locator('.list-heading').evaluate(e=>{
        // Spaces adds an extra action. On a narrow sidebar the assistant wraps to the next row.
        const controls=['h2','#new-chat','#text-ai-entry','#spaces-launch'].map(s=>e.querySelector(s).getBoundingClientRect());
        const separate=(a,b)=>a.right<=b.left||b.right<=a.left||a.bottom<=b.top||b.bottom<=a.top;
        const bell=document.querySelector('#notices-toggle').getBoundingClientRect();
        const profile=document.querySelector('#account').getBoundingClientRect();
        return {
          fits:e.scrollWidth<=e.clientWidth+1,
          separate:controls.every((a,i)=>a.width>0&&controls.slice(i+1).every(b=>separate(a,b))),
          singleLine:e.querySelector('.text-ai-label').getBoundingClientRect().height<25,
          bell:bell.width>=40&&bell.height>=40&&bell.left>=0&&bell.right<=innerWidth&&bell.bottom<=innerHeight&&separate(bell,profile),
        };
      });
      assert(Object.values(layout).every(Boolean),JSON.stringify({width,...layout}));
      await page.locator('#notices-toggle').click();
      await page.locator('#notices-main .mn-empty').waitFor();
      await page.locator('#notices-close').click();
      await page.locator('.list-heading').screenshot({path:path.join(out,'chat-heading-'+width+'.png')});
    }
    await page.locator('#new-chat').click();await page.getByRole('heading',{name:'Новый чат',exact:true}).waitFor();await page.locator('#modal-close').click();
    await page.locator('#text-ai-entry').click();await page.getByRole('heading',{name:'ИИ-ассистент',exact:true}).waitFor();await page.locator('#modal-close').click();
    await page.evaluate(()=>window.mangoClearTextAI());assert(await page.locator('#text-ai-entry').isHidden());await page.evaluate(()=>window.mangoCheckTextAI());await page.locator('#text-ai-entry').waitFor({state:'visible'});
    await page.setViewportSize({width:1365,height:900});
    assert.equal(await page.locator('.chat-item').count(),6);
    await page.waitForFunction(()=>document.querySelector('.chat-avatar img')?.naturalWidth>0);
    assert.equal(await page.locator('[data-chat-id="direct-3"] img').count(),0);
    assert.equal(await page.locator('[data-chat-id="direct-2"] img').count(),0);
    assert.equal(await page.locator('.chat-item time').count(),5);
    const readBefore=chatReadRequests;
    const clock=page.locator('[data-chat-id="direct-1"] + .chat-reminder');
    await clock.click();
    await page.locator('.chat-reminder[aria-pressed=true]').waitFor();
    assert.equal(await page.locator('[data-chat-id="direct-1"] .badge').textContent(),'3');
    assert.equal(await page.locator('.chat-item.selected').count(),0);
    assert.equal(chatReadRequests,readBefore);
    await page.reload();
    await page.locator('.chat-item').first().waitFor();
    await page.locator('[data-chat-filter=later]').click();
    assert.equal(await page.locator('.chat-item').count(),1);
    assert.equal(await clock.getAttribute('aria-pressed'),'true');
    assert.equal(await page.locator('[data-chat-id="direct-1"] .badge').textContent(),'3');
    await clock.click();
    await page.getByText('Напоминаний пока нет',{exact:true}).waitFor();
    assert.equal(await page.locator('.chat-item').count(),0);
    assert.equal(chatReadRequests,readBefore);
    await page.locator('[data-chat-filter=unread]').click();assert.equal(await page.locator('.chat-item').count(),2);
    await page.locator('[data-chat-filter=groups]').click();assert.equal(await page.locator('.chat-item').count(),3);
    await page.locator('#chat-filter').fill('не существует');await page.getByText('Ничего не найдено',{exact:true}).waitFor();
    await page.locator('#chat-filter').fill('');await page.locator('[data-chat-filter=all]').click();
    await page.locator('[data-chat-id="'+chat.id+'"]').click();await page.locator('#composer').waitFor({state:'visible'});
    await page.locator('#chat-favourite').click();await page.waitForFunction(()=>document.querySelector('#chat-favourite').getAttribute('aria-pressed')==='true');
    await page.locator('[data-chat-filter=favourites]').click();assert.equal(await page.locator('.chat-item').count(),1);
    await page.reload();await page.locator('.chat-item').first().waitFor();await page.locator('[data-chat-filter=favourites]').click();assert.equal(await page.locator('.chat-item').count(),1);
    const otherContext=await browser.newContext();await otherContext.route('**/v1/**',fixture);const other=await otherContext.newPage();await other.goto(base+'/web/');await other.locator('#app').waitFor({state:'visible'});await other.locator('[data-chat-filter=favourites]').click();await other.locator('.chat-item').first().waitFor();assert.equal(await other.locator('.chat-item').count(),1);
    await other.locator('.chat-item').click();await other.locator('#chat-favourite').click();await other.waitForFunction(()=>document.querySelector('#chat-favourite').getAttribute('aria-pressed')==='false');await page.reload();await page.locator('.chat-item').first().waitFor();await page.locator('[data-chat-filter=favourites]').click();assert.equal(await page.locator('.chat-item').count(),0);await otherContext.close();
    await page.evaluate(id=>localStorage.setItem('mango-chat-favourites:'+id,JSON.stringify(['direct-1'])),user.id);await page.reload();await page.locator('.chat-item').first().waitFor();await page.locator('[data-chat-filter=favourites]').click();await page.locator('.chat-favourites-import').click();await page.waitForFunction(()=>document.querySelectorAll('#chat-list .chat-item').length===1);assert(serverFavourites.get(user.id).has('direct-1'));
    await page.locator('[data-chat-filter=all]').click();await page.locator('.chat-item').first().click();
    await page.setViewportSize({width:1440,height:960});await noOverflow(page);await page.screenshot({path:path.join(out,'chat-shell-desktop.png')});
    // Chat details and the picker use loaded messages and the existing draft.
    await page.locator('.message').first().waitFor();
    await page.click('.desk-more summary');
    await page.locator('.desk-actions button').first().click();
    await page.locator('.desk-profile').waitFor();
    await page.locator('.desk-media-list').getByRole('button',{name:/Ссылки/}).click();
    await page.locator('.desk-media-list').getByText('https://example.test/plan').click();
    assert(await page.locator('.message.desk-found').isVisible());
    const sent=()=>mutations.filter(m=>m.p.endsWith('/messages')).length, before=sent();
    const panel=page.locator('#desk-picker');
    assert(await panel.isVisible());
    await panel.getByRole('searchbox').fill('огонь');
    await panel.getByRole('button',{name:'🔥',exact:true}).click();
    assert.equal(await page.inputValue('#message-text'),'🔥');
    const sticker='R0lGODlhAQABAIAAAAAAAP///ywAAAAAAQABAAACAUwAOw==';
    await page.route('**/v1/stickers',r=>r.fulfill({json:{items:[{id:'demo',title:'Тестовый стикер'}]}}));
    await page.route('**/v1/stickers/demo/image**',r=>r.fulfill({json:{image:sticker,mimeType:'image/gif'}}));
    await panel.getByText('Стикеры',{exact:true}).click();
    await panel.getByRole('button',{name:'Тестовый стикер'}).click();
    await page.locator('.draft-file-name').waitFor();
    assert.equal(await page.locator('.draft-file-name').textContent(),'mango-sticker.gif');
    // Re-selecting this chat must keep the attachment and the unsent text.
    await page.locator('.chat-item.selected').click();
    assert.equal(await page.inputValue('#message-text'),'🔥');
    assert.equal(await page.locator('.draft-file-name').count(),1,'Reopening the same conversation discarded a draft');
    await page.click('.draft-file-remove');
    await panel.getByText('GIF',{exact:true}).click();
    await panel.locator('input[type=file]').setInputFiles({name:'example.gif',mimeType:'image/gif',buffer:Buffer.from('R0lGODlhAQABAIAAAAAAAP///ywAAAAAAQABAAACAUwAOw==','base64')});
    assert.equal(await page.locator('.draft-file-name').textContent(),'example.gif');
    await page.click('.draft-file-remove');
    // Do not leave the old history visible under another conversation's title.
    const directRoute='**/v1/conversations/direct-1/messages?*';
    let offline=true;
    await page.route(directRoute,r=>offline?r.fulfill({status:503,json:{message:'offline'}}):r.fulfill({json:{items:[]}}));
    await page.locator('.chat-item[data-chat-id="direct-1"]').click();
    await page.locator('#messages .history-retry').waitFor({timeout:4000});
    assert.equal(await page.locator('#messages .message').count(),0);
    assert.equal(await page.inputValue('#message-text'),'');
    offline=false;
    await page.locator('#messages .history-retry').click();
    await page.locator('#messages .history-retry').waitFor({state:'detached',timeout:4000});
    assert.equal(await page.locator('#messages .message').count(),0);
    await page.locator('.chat-item[data-chat-id="'+chat.id+'"]').click();
    await page.locator('#messages .message').first().waitFor();
    assert.equal(await page.inputValue('#message-text'),'🔥');
    await page.fill('#message-text','');
    await page.setViewportSize({width:390,height:844});
    await page.click('.desk-more summary');
    await page.locator('.desk-actions').getByText('Открыть панель эмодзи').click();
    await panel.getByText('Эмодзи',{exact:true}).click();
    await panel.getByRole('button',{name:'🥭',exact:true}).click();
    assert.equal(await page.inputValue('#message-text'),'🥭');
    assert(await panel.isHidden());
    assert.equal(sent(),before);
    await page.fill('#message-text','');
    for(const width of [320,390,700,768,1024,1920]){await page.setViewportSize({width,height:844});await noOverflow(page);assert(await page.locator('#composer').isVisible());if(width<=700){await page.locator('#chat-list-toggle').click();assert(await page.locator('#chat-filter').isVisible());assert(await page.locator('.conversation').isHidden());await noOverflow(page);if(width===390)await page.screenshot({path:path.join(out,'chat-shell-mobile-list.png')});await page.locator('.chat-item').first().click();await noOverflow(page);if(width===390)await page.screenshot({path:path.join(out,'chat-shell-mobile-chat.png')});}}
    await page.locator('#tab-tasks').click();assert(await page.locator('#tasks-screen').isVisible());assert(await page.locator('#chats-screen').isHidden());
    await page.locator('#tab-boards').click();assert(await page.locator('#boards-screen').isVisible());assert(await page.locator('#tasks-screen').isHidden());
    await page.locator('#tab-chats').click();assert(await page.locator('#chats-screen').isVisible());
    await page.locator('.rail-more>summary').click();await page.locator('#logout').click();await page.locator('#auth').waitFor({state:'visible'});
    const originalId=user.id;user.id=peer.id;await login(page,'#auth-form');await page.locator('.chat-item').first().waitFor();await page.locator('[data-chat-filter=favourites]').click();assert.equal(await page.locator('.chat-item').count(),0);user.id=originalId;
    assert.deepEqual(violations,[]);console.log('PASS chat shell: group info, links, emoji, sticker and GIF drafts, filters, search/empty states, avatars/fallback, safe text, dates, favourite persistence and account isolation, return-later persistence without read receipts, separate tasks/boards, 6 viewport sizes, CSP');return;
  }
  if(process.argv.includes('--reply-tone-only')){
    const requests=[];
    await page.route('**/v1/ai/text',r=>{
      const payload=r.request().postDataJSON();requests.push(payload);
      return r.fulfill({json:{text:payload.tone==='creative'?'Творческий вариант':'Вежливый вариант'}});
    });
    await page.goto(base+'/web/');await login(page,'#auth-form');
    await page.locator('.chat-item').first().click();
    await page.locator('.message-menu>summary').first().click();
    await page.getByText('Предложить ответ с ИИ',{exact:true}).first().click();
    const tone=page.locator('#modal [name=tone]'),apply=page.getByText('Вставить в черновик',{exact:true});
    assert.equal(await tone.inputValue(),'polite');
    assert.equal(requests.length,0);
    await page.getByText(/Получить вариант ·/).click();
    await page.getByText('Вежливый вариант',{exact:true}).waitFor();
    await tone.selectOption('creative');
    assert(await apply.isHidden());
    await page.setViewportSize({width:360,height:800});
    await page.getByText(/Получить вариант ·/).click();
    await page.getByText('Творческий вариант',{exact:true}).waitFor();
    assert.deepEqual(requests.map(x=>x.tone),['polite','creative']);
    assert(requests.every(x=>x.action==='reply'&&x.message_id===messages[0].id&&!x.prompt&&!x.history));
    assert.notEqual(requests[0].request_id,requests[1].request_id);
    assert.equal(await apply.count(),1);
    await apply.click();
    assert.equal(await page.locator('#message-text').inputValue(),'Творческий вариант');
    assert.equal(sends.length,0);
    assert.deepEqual(violations,[]);
    console.log('PASS AI reply tone, draft only, no automatic sending');return;
  }
  if(process.argv.includes('--workspace-only')){
    tasks=[{id:'40000000-0000-4000-8000-000000000001',title:'Вход через Mango ID',description:'Один аккаунт для всех сервисов',priority:'HIGH',status:'IN_PROGRESS',version:1,conversationId:chat.id,assignees:[{userId:user.id,displayName:'Андрей'}],commentCount:0,dueAt:new Date().toISOString(),subtaskCount:0}, {id:'40000000-0000-4000-8000-000000000002',title:'Новый экран чатов',priority:'MEDIUM',status:'TODO',version:1,conversationId:chat.id,assignees:[],commentCount:0}];
    boardFixture={id:'50000000-0000-4000-8000-000000000001',title:'Запуск Mango',ownerId:user.id,conversationId:chat.id,version:1,unread:0,columns:[{id:'todo',title:'Запланировано'},{id:'doing',title:'В работе',wipLimit:3},{id:'review',title:'На проверке'},{id:'done',title:'Готово'}],cards:[{taskId:tasks[0].id,columnId:'doing',tags:['Mango ID'],position:0},{taskId:tasks[1].id,columnId:'todo',tags:['Дизайн'],position:0}],assets:[],events:[]};
    await page.goto(base+'/web/');await login(page,'#auth-form');await page.locator('#tab-boards').click();await page.getByRole('button',{name:'Запуск Mango Общая доска'}).click();
    await page.locator('.workspace-tabs').waitFor();await noOverflow(page);
    await page.locator('.kanban-title').first().click();
    await page.getByRole('button',{name:'История задачи',exact:true}).click();
    await page.getByText('покинул(а) задачу',{exact:true}).waitFor();
    await page.getByText('снял(а) исполнителя',{exact:true}).waitFor();
    assert(!(await page.locator('#modal-body').innerText()).includes(user.id));
    await page.getByRole('button',{name:'← К задаче'}).click();
    await page.locator('#modal-close').click();
    await page.locator('.workspace-tabs').waitFor();
    await page.locator('.kanban-card').first().dragTo(page.locator('[data-column=review]'));await page.waitForFunction(()=>document.querySelector('[data-column=review] .kanban-card'));
    await page.locator('.workspace-tabs').getByRole('button',{name:'Список',exact:true}).click();assert.equal(await page.locator('.workspace-table tbody tr').count(),2);
    await page.locator('.workspace-tabs').getByRole('button',{name:'Календарь',exact:true}).click();assert(await page.locator('.calendar-day').count()>27);
    await page.locator('.workspace-tabs').getByRole('button',{name:'Доска',exact:true}).click();await page.getByRole('button',{name:'Мои',exact:true}).click();assert.equal(await page.locator('.kanban-card').count(),1);await page.getByRole('button',{name:'Сбросить',exact:true}).click();
    await page.locator('.kanban-title').first().click();await page.getByRole('heading',{name:'Чек-лист',exact:true}).waitFor();await page.locator('#modal [name=priority]').selectOption('URGENT');await page.locator('#modal').getByRole('button',{name:'Сохранить',exact:true}).click();await page.getByRole('heading',{name:'Чек-лист',exact:true}).waitFor();assert.equal(tasks[0].priority,'URGENT');
    await page.locator('.workspace-checklist [name=title]').fill('Проверить Android');await page.locator('.workspace-checklist').getByRole('button',{name:'Добавить пункт',exact:true}).click();await page.locator('.workspace-checklist').getByLabel('Проверить Android',{exact:true}).check();await page.waitForFunction(()=>document.querySelector('.workspace-checklist input[type=checkbox]')?.checked);
    await page.locator('.workspace-files [name=title]').fill('Схема входа.pdf');await page.locator('.workspace-files [name=url]').fill('https://cloud.mangoecosystem.ru/s/abcdefgh12345678');await page.getByRole('button',{name:'Прикрепить ссылку',exact:true}).click();await page.locator('.workspace-files').getByRole('link',{name:'Схема входа.pdf ↗'}).waitFor();assert.equal(boardFixture.assets.length,1);
    await page.screenshot({path:path.join(out,'workspace-desktop.png'),fullPage:true});
    await page.locator('#modal-close').click();await page.setViewportSize({width:390,height:844});await page.locator('.workspace-stage').selectOption('doing');assert.equal(await page.locator('.kanban-column:visible').count(),1);await noOverflow(page);await page.locator('.kanban-title:visible').first().click();await page.getByRole('heading',{name:'Чек-лист',exact:true}).waitFor();await noOverflow(page);assert((await page.locator('#modal').boundingBox()).width>380);await page.screenshot({path:path.join(out,'workspace-mobile.png')});
    await page.locator('#modal-close').click();await page.locator('#tab-chats').click();assert(await page.locator('#new-chat').isVisible());assert.deepEqual(violations,[]);console.log('PASS workspace: drag, list/calendar, mine filter, priority, checklist panel, responsive stage/drawer, chat navigation, CSP');return;
  }

  if(process.argv.includes('--ops-only')){
    await page.goto(base+'/web/');
    await login(page,'#auth-form');await page.locator('.rail-more>summary').click();await page.locator('#open-admin').waitFor({state:'visible'});
    await page.reload();await page.locator('#app').waitFor({state:'visible'});await page.locator('.rail-more>summary').click();await page.locator('#open-admin').waitFor({state:'visible'});
    const standalone=await context.newPage();await standalone.goto(base+'/admin/');await standalone.locator('#workspace').waitFor({state:'visible'});await standalone.close();
    const popupPromise=context.waitForEvent('page');
    await page.locator('#open-admin').click();const admin=await popupPromise;
    admin.on('pageerror',e=>violations.push(e.message));
    await admin.locator('#workspace').waitFor({state:'visible'});
    assert.equal(await admin.evaluate(()=>access),'native');
    assert.equal(await admin.evaluate(()=>localStorage.length+sessionStorage.length),0);
    assert.equal(new URL(admin.url()).search,'');assert.equal(new URL(admin.url()).hash,'');
    await admin.locator('[data-tab=promos]').click();
    await admin.getByRole('button',{name:'Создать промокод',exact:true}).click();
    await admin.getByRole('button',{name:'Сгенерировать код',exact:true}).click();
    const first=await admin.locator('[name=code]').inputValue();assert.match(first,/^[A-HJ-NP-Z2-9]{12}$/);
    await admin.getByRole('button',{name:'Сгенерировать код',exact:true}).click();
    assert.notEqual(await admin.locator('[name=code]').inputValue(),first);
    assert.equal(promos.length,0);
    await admin.screenshot({path:path.join(out,'promo-generator.png')});
    await admin.locator('#close-dialog').click();
    await admin.locator('[data-tab=settings]').click();
    await admin.getByRole('button',{name:'Проверить состояние',exact:true}).click();
    await admin.getByText('backend-fixture',{exact:true}).waitFor();
    await admin.screenshot({path:path.join(out,'kubernetes-api.png'),fullPage:true});
    // Refreshing the admin tab repeats the scoped handshake, not a password login.
    await admin.reload();await admin.locator('#workspace').waitFor({state:'visible'});
    await admin.locator('[data-tab=audit]').click();
    await admin.getByRole('columnheader',{name:'Пользователь',exact:true}).waitFor();
    await admin.getByRole('button',{name:'Профиль '+peer.displayName,exact:true}).click();
    await admin.getByRole('button',{name:'Имя и username',exact:true}).click();
    await admin.getByRole('button',{name:'Назад к карточке пользователя',exact:true}).click();
    await admin.getByRole('button',{name:'Новый пароль',exact:true}).click();
    await admin.locator('#dialog [name=password]').fill('Unsubmitted-example');
    await admin.getByRole('button',{name:'Назад к карточке пользователя',exact:true}).click();
    assert.equal(await admin.locator('#dialog [name=password]').count(),0);
    await admin.screenshot({path:path.join(out,'user-profile-redesign.png')});
    await admin.setViewportSize({width:390,height:844});await noOverflow(admin);
    await admin.screenshot({path:path.join(out,'user-profile-mobile.png')});
    await admin.setViewportSize({width:1365,height:900});
    await admin.locator('#close-dialog').click();
    await admin.screenshot({path:path.join(out,'audit-profile-icons.png')});
    await admin.getByRole('button',{name:'Очистить журнал',exact:true}).click();
    await admin.locator('[name=confirmation]').fill('wrong');
    await admin.getByRole('button',{name:'Подтвердить очистку',exact:true}).click();
    assert.equal(auditCleared,false);
    await admin.locator('[name=confirmation]').fill('ОЧИСТИТЬ');
    await admin.getByRole('button',{name:'Подтвердить очистку',exact:true}).click();await admin.locator('#dialog').waitFor({state:'hidden'});
    assert.equal(auditCleared,true);
    await admin.getByRole('button',{name:'Архив',exact:true}).click();await admin.getByRole('button',{name:'Профиль '+peer.displayName,exact:true}).waitFor();
    await admin.locator('[data-tab=users]').click();await admin.getByRole('button',{name:'Управлять',exact:true}).click();
    await admin.getByRole('button',{name:'Изменить роль',exact:true}).click();
    await admin.locator('[name=role]').selectOption('MODERATOR');await admin.locator('[name=reason]').fill('Role acceptance');
    await admin.getByRole('button',{name:'Сохранить роль',exact:true}).click();await admin.locator('#dialog').waitFor({state:'hidden'});
    assert(mutations.some(m=>m.p.endsWith('/role')&&m.body.role==='MODERATOR'));
    deskRole='ADMIN';
    await page.route('**/v1/admin/me',r=>r.fulfill({status:200,contentType:'application/json',body:'{"role":"ADMIN"}'}));
    await admin.reload();await admin.locator('#workspace').waitFor({state:'visible'});
    assert(await admin.locator('[data-tab=calls]').isVisible());
    await admin.locator('[data-tab=calls]').click();await admin.locator('[name=turnUrls]').waitFor();
    await admin.screenshot({path:path.join(out,'livekit-turn-settings.png'),fullPage:true});
    await admin.locator('[data-tab=users]').click();await admin.getByRole('button',{name:'Управлять',exact:true}).click();
    assert(await admin.getByRole('button',{name:'Изменить роль',exact:true}).isDisabled());
    await page.unroute('**/v1/admin/me');
    deskRole='MODERATOR';
    await page.route('**/v1/admin/me',r=>r.fulfill({status:200,contentType:'application/json',body:'{"role":"MODERATOR"}'}));
    await admin.reload();await admin.locator('#workspace').waitFor({state:'visible'});
    await admin.locator('[data-tab=audit]').click();
    assert(await admin.getByRole('button',{name:'Очистить журнал',exact:true}).isEnabled());
    for(const role of ['ANALYST','BOARD','MANAGER']){
      deskRole=role;
      await page.unroute('**/v1/admin/me');
      await page.route('**/v1/admin/me',r=>r.fulfill({status:200,contentType:'application/json',body:JSON.stringify({role})}));
      await admin.reload();await admin.locator('#workspace').waitFor({state:'visible'});
      assert(await admin.locator('[data-tab=settings]').isHidden());
      assert(await admin.locator('[data-tab=calls]').isHidden());
      assert.equal(await admin.locator('[data-tab=analytics]').isVisible(),role!=='MANAGER');
      assert.equal(await admin.locator('[data-tab=users]').isVisible(),role==='MANAGER');
      if(role==='BOARD'){
        await admin.locator('[data-tab=audit]').click();
        assert.equal(await admin.getByRole('button',{name:'Очистить журнал',exact:true}).count(),0);
      }
      if(role==='MANAGER'){
        await admin.locator('[data-tab=users]').click();await admin.getByRole('button',{name:'Управлять',exact:true}).click();
        assert.equal(await admin.getByRole('button',{name:'Новый пароль',exact:true}).count(),0);
      }
    }
    await page.unroute('**/v1/admin/me');
    await page.route('**/v1/admin/me',r=>r.fulfill({status:403,contentType:'application/json',body:'{"message":"Forbidden"}'}));
    await admin.reload();await admin.locator('#login-screen').waitFor({state:'visible'});
    await page.evaluate(()=>window.mangoCheckAdmin());
    assert(await page.locator('#open-admin').isHidden());
    await page.locator('.rail-more>summary').click();await page.locator('#logout').click();await admin.waitForEvent('close').catch(()=>{});
    assert.deepEqual(violations,[]);console.log('PASS: web admin SSO, reload, role revocation, no stored credentials, promo generation, Kubernetes status');return;
  }
  if(process.argv.includes('--admin-only')){
    await page.goto(base+'/admin/');
    await login(page,'#login-form');
    await page.locator('.md-kpis').waitFor();
    await page.locator('select[aria-label="Период графика"]').selectOption('7');
    assert.equal(await page.locator('.md-chart input').getAttribute('max'),'6');
    await page.locator('[data-series=active]').click();
    await page.locator('.md-chart input').press('Home');
    assert.match(await page.locator('.md-chart output').textContent(),/21 ноября/);
    await page.locator('.md-work').first().click();
    await page.locator('.md-empty').waitFor();
    assert.equal(await page.locator('select[aria-label=Статус]').inputValue(),'PENDING');
    await page.keyboard.press('Control+k');
    await page.locator('#dialog input').fill('Участник');
    await page.locator('#dialog input').press('Enter');
    await page.locator('.md-open').waitFor();
    await page.locator('.na-one').click();
    await page.locator('.na-form textarea').fill('Preview <img src=x>');
    await page.locator('.na-form .na-check input').first().check();
    assert.equal(await page.locator('.na-preview img').count(),0);
    assert.equal(await page.locator('.na-form button[type=submit]').isEnabled(),true);
    await page.keyboard.press('Escape');
    await page.locator('.na-all').click();
    await page.locator('.na-form textarea').fill('Preview');
    await page.locator('.na-audience').filter({hasText:'вся аудитория'}).waitFor();
    assert.equal(await page.locator('.na-form button[type=submit]').isDisabled(),true);
    await page.locator('.na-warning input').check();
    assert.equal(await page.locator('.na-form button[type=submit]').isEnabled(),true);
    await page.keyboard.press('Escape');
    assert.equal(await page.locator('#view img').count(),0);
    await page.setViewportSize({width:360,height:800});await noOverflow(page);
    await page.locator('.md-menu').click();
    await page.locator('[data-tab=overview]').click();await page.locator('.md-chart').waitFor();
    await noOverflow(page);
    await page.setViewportSize({width:1365,height:900});
    await page.locator('[data-tab=calls]').click();await page.locator('[name=url]').fill('wss://calls.example.test');
    await page.locator('#view form button[type=submit]').click();
    await page.waitForFunction(()=>document.querySelector('#notice').textContent.includes('\u043f\u0440\u0438\u043c\u0435\u043d\u0435\u043d\u044b'));
    const callSave=mutations.find(m=>m.p==='/v1/admin/calls');assert.equal(callSave.body.url,'wss://calls.example.test');
    await page.locator('[data-tab=analytics]').click();await page.locator('.analytics-bar').waitFor();
    await page.screenshot({path:path.join(out,'admin-analytics.png'),fullPage:true});
    await page.locator('[data-tab=support]').click();await page.locator('#view table .md-open').click();
    await page.locator('#dialog [name=body]').fill('Fixture answer');
    const supportReply=page.waitForResponse(r=>r.url().endsWith('/v1/admin/support/ticket-test/reply')&&r.request().method()==='POST');
    await page.locator('#dialog form').first().locator('button[type=submit]').click();await supportReply;
    await page.getByText('Ответ отправлен',{exact:true}).waitFor();
    assert.equal(await page.locator('#dialog img').count(),0);
    assert(mutations.some(m=>m.p==='/v1/admin/support/ticket-test/reply'));
    await page.screenshot({path:path.join(out,'admin-support.png'),fullPage:true});
    assert.deepEqual(violations,[]);console.log('PASS: native admin channel, desk search, chart, mobile, calls settings, analytics, support reply');return;
  }
  await page.goto(base+'/');await page.getByRole('link',{name:'Войти',exact:true}).waitFor();
  await noOverflow(page);await page.screenshot({path:path.join(out,'homepage-desktop.png'),fullPage:true});
  await page.getByRole('link',{name:'Войти',exact:true}).click();
  await login(page,'#auth-form');await page.locator('#app').waitFor({state:'visible'});
  await page.getByRole('button',{name:'Истории',exact:true}).click();
  await page.getByText('Историй пока нет.',{exact:false}).waitFor();
  await page.screenshot({path:path.join(out,'stories-home-fixture.png'),fullPage:true});
  await page.getByRole('button',{name:'＋ Добавить фото',exact:true}).click();
  const storyPng=await page.evaluate(()=>{const c=document.createElement('canvas');c.width=360;c.height=640;const x=c.getContext('2d');x.fillStyle='#285642';x.fillRect(0,0,360,640);return c.toDataURL('image/png').split(',')[1];});
  await page.locator('#modal input[type=file]').setInputFiles({name:'story.png',mimeType:'image/png',buffer:Buffer.from(storyPng,'base64')});
  await page.locator('#modal canvas').waitFor({state:'visible'});
  await page.getByRole('button',{name:'👑',exact:true}).click();
  await page.getByLabel('Подпись-наклейка',{exact:true}).fill('Моя история Mango');
  await page.getByRole('button',{name:'Добавить текст',exact:true}).click();
  await page.locator('#modal').evaluate(el=>{el.scrollTop=0;});
  await page.screenshot({path:path.join(out,'stories-editor-fixture.png'),fullPage:true});
  await page.getByRole('button',{name:'Опубликовать на 24 часа',exact:true}).click();
  await page.getByRole('button',{name:/Моя история/}).click();
  await page.locator('.story-image').waitFor({state:'visible'});
  assert.equal(await page.locator('.story-image').evaluate(i=>i.complete&&i.naturalWidth===360),true);
  await page.getByRole('button',{name:'Скрыть мою историю',exact:true}).click();
  await page.getByText('Историй пока нет.',{exact:false}).waitFor();
  await page.locator('#modal-close').click();
  await page.locator('.rail-more>summary').click();await page.locator('#welcome').click();
  await page.locator('#modal .task-card').first().click();
  await page.screenshot({path:path.join(out,'welcome-avatar-fixture.png'),fullPage:true});
  await page.getByRole('button',{name:'Выполнено',exact:true}).click();
  await page.getByText('Завершено или пропущено: 1/4').waitFor();
  await page.locator('#modal .task-card').nth(1).click();
  await page.getByRole('button',{name:'Пропустить',exact:true}).click();
  await page.getByText('Завершено или пропущено: 2/4').waitFor();
  await page.locator('#modal .task-card').nth(2).click();
  await page.getByRole('button',{name:'Выбрать собеседника',exact:true}).click();
  await page.locator('#modal [name=q]').waitFor();
  await page.screenshot({path:path.join(out,'welcome-new-chat-fixture.png'),fullPage:true});
  await page.locator('#modal-close').click();
  await page.locator('.rail-more>summary').click();await page.locator('#welcome').click();
  await page.locator('#modal .task-card').nth(3).click();
  await page.getByRole('button',{name:'Создать задачу',exact:true}).click();
  await page.locator('#modal [name=title]').first().waitFor();
  await page.screenshot({path:path.join(out,'welcome-new-task-fixture.png'),fullPage:true});

  await page.locator('#modal-close').click();
  await page.locator('#tab-chats').click();
  await page.locator('.chat-item').click();await page.getByText('Обсудим проект:',{exact:false}).waitFor();
  assert.equal(await page.locator('.message img').count(),0);
  assert.equal(await page.locator('.message a').getAttribute('href'),'https://example.test/plan');
  await page.locator('#microphone').click();
  await page.waitForFunction(()=>recording?.recorder?.state==='recording');
  await page.waitForTimeout(1100);
  await page.locator('#microphone').click();
  await page.waitForFunction(()=>voiceFile?.size>0);
  assert.equal(await page.evaluate(()=>voiceFile.type),'audio/webm');
  assert.equal(await page.evaluate(()=>recording),null);
  assert.equal(await page.locator('#voice-controls .voice-player').count(),1);
  assert.equal(await page.locator('#voice-controls .voice-transcript').count(),0);
  assert.equal(await page.evaluate(()=>document.querySelector('#voice-preview').controls),false);
  await page.locator('#voice-controls .voice-play').click();
  await page.waitForFunction(()=>!document.querySelector('#voice-preview').paused);
  await page.screenshot({path:path.join(out,'voice-draft-desktop.png'),fullPage:true});
  for(const width of [390,320]){await page.setViewportSize({width,height:844});const box=await page.locator('#voice-controls').boundingBox();assert(box.x>=0&&box.x+box.width<=width+1);await page.locator('#voice-controls').screenshot({path:path.join(out,'voice-draft-'+width+'.png')});}
  await page.setViewportSize({width:1365,height:900});
  await page.locator('#voice-cancel').click();
  assert.equal(await page.evaluate(()=>voiceFile),null);
  assert(await page.evaluate(()=>document.querySelector('#voice-preview').paused));
  assert.equal(await page.locator('#voice-controls .voice-player').count(),0);
  await page.evaluate(async()=>{
    const original=attachmentBlob;
    attachmentBlob=async()=>new Blob([Uint8Array.from(atob('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+aN1sAAAAASUVORK5CYII='),c=>c.charCodeAt(0))],{type:'image/png'});
    document.querySelector('#messages').append(attachmentView({id:'fixture-image',mimeType:'image/png',fileName:'image.png',sizeBytes:68}));
    await new Promise(r=>setTimeout(r,100));attachmentBlob=original;
  });
  await page.waitForFunction(()=>document.querySelector('.attachment-preview img')?.naturalWidth===1);
  await page.locator('#message-text').fill('Сообщение с повтором');await page.locator('#composer button[type=submit]').click();
  await page.getByText('Не отправлено.',{exact:false}).waitFor();
  await page.locator('#composer button[type=submit]').click();await page.locator('#message-text').waitFor({state:'visible'});
  await page.waitForFunction(()=>document.querySelector('#message-text').value==='');
  assert.equal(sends.length,2);assert.equal(sends[0].clientMsgId,sends[1].clientMsgId);assert.equal(messages.length,2);
  await page.route('**/v1/attachments/upload-ticket',route=>route.fulfill({json:{uploaded:true}}));
  await page.locator('#microphone').click();
  await page.waitForFunction(()=>recording?.recorder?.state==='recording');
  await page.waitForTimeout(1100);await page.locator('#microphone').click();
  await page.waitForFunction(()=>voiceFile?.size>0);
  await page.locator('#composer button[type=submit]').click();
  await page.waitForFunction(()=>voiceFile===null&&!sending);
  assert.equal(sends[2].type,'VOICE');assert.equal(sends[2].attachmentIds.length,1);
  const tickets=[];let failSecond=true;
  await page.route('**/v1/attachments/upload-ticket',route=>{const ticket=route.request().postDataJSON();tickets.push(ticket);if(ticket.fileName==='second.txt'&&failSecond){failSecond=false;return route.fulfill({status:503,json:{message:'Upload interrupted'}});}return route.fulfill({json:{uploaded:true}});});
  await page.locator('#attachment').setInputFiles([{name:'first.txt',mimeType:'text/plain',buffer:Buffer.from('First file')},{name:'second.txt',mimeType:'text/plain',buffer:Buffer.from('Second file')}]);
  await page.locator('#composer button[type=submit]').click();
  await page.waitForFunction(()=>pending&&!sending&&pending.files.length===2);
  assert.equal(sends.length,3,'No incomplete message should be sent');
  await page.locator('#composer button[type=submit]').click();
  await page.waitForFunction(()=>!pending&&!sending);
  assert.equal(sends[3].attachmentIds.length,2);
  assert.equal(tickets[0].attachmentId,tickets[2].attachmentId);
  assert.equal(tickets[1].attachmentId,tickets[3].attachmentId);
  await page.locator('#attachment').setInputFiles(Array.from({length:21},(_,i)=>({name:i+'.txt',mimeType:'text/plain',buffer:Buffer.from('x')})));
  await page.getByText('Можно прикрепить до 20 файлов',{exact:true}).waitFor();
  assert.equal(await page.locator('#attachment').evaluate(input=>input.files.length),0);
  assert(await page.locator('#composer button[type=submit]').isHidden());
  assert.equal(tickets.length,4);
  await page.locator('#attachment').setInputFiles([]);
  await page.evaluate(()=>{navigator.mediaDevices.getUserMedia=async()=>{throw new DOMException('denied','NotAllowedError');};});
  await page.locator('#microphone').click();
  await page.waitForFunction(()=>recording===null);
  assert.equal(await page.locator('#microphone').getAttribute('aria-pressed'),'false');
  await page.locator('.message').first().locator('.message-menu summary').click();await page.locator('.message').first().getByRole('button',{name:'＋ Реакция'}).click();
  await page.locator('.emoji-grid button').first().click();await page.getByRole('button',{name:'👍 1',exact:true}).waitFor();
  await page.locator('.message').first().locator('.message-menu summary').click();
  await page.locator('.message').first().getByRole('button',{name:'Ответить',exact:true}).click();
  await page.locator('#reply-preview').waitFor({state:'visible'});
  assert(await page.locator('#composer button[type=submit]').isHidden());
  await page.locator('#message-text').fill('Ответ с цитатой');
  assert(await page.locator('#microphone').isHidden());
  await page.locator('#composer button[type=submit]').click();
  await page.waitForFunction(()=>!sending&&!pending&&document.querySelector('#reply-preview').hidden);
  assert.equal(sends.at(-1).replyToId,messages[0].id);
  const reply=messages.at(-1);reply.replyTo={messageId:messages[0].id,senderName:peer.displayName,textSnapshot:messages[0].body};
  // Real PCM WAV fixture makes waveform decoding, duration and seeking observable.
  await page.evaluate(async()=>{
    const original=attachmentBlob;
    const size=16000,bytes=new ArrayBuffer(44+size*2),v=new DataView(bytes),put=(o,t)=>[...t].forEach((c,i)=>v.setUint8(o+i,c.charCodeAt(0)));
    put(0,'RIFF');v.setUint32(4,36+size*2,true);put(8,'WAVE');put(12,'fmt ');v.setUint32(16,16,true);v.setUint16(20,1,true);v.setUint16(22,1,true);v.setUint32(24,8000,true);v.setUint32(28,16000,true);v.setUint16(32,2,true);v.setUint16(34,16,true);put(36,'data');v.setUint32(40,size*2,true);for(let i=0;i<size;i++)v.setInt16(44+i*2,Math.sin(i*.2)*Math.sin(i/size*3)*12000,true);
    attachmentBlob=async a=>a.mimeType==='audio/wav'?new Blob([bytes],{type:'audio/wav'}):new Blob([Uint8Array.from(atob('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+aN1sAAAAASUVORK5CYII='),c=>c.charCodeAt(0))],{type:'image/png'});
    const base={conversationId:selected.id,senderId:me.id,senderName:me.displayName,createdAt:new Date().toISOString(),reactions:[]};
    messages.set('album-fixture',{...base,id:'album-fixture',seq:100,body:'Два изображения',attachments:[1,2].map(i=>({id:'album-'+i,mimeType:'image/png',fileName:'image-'+i+'.png',sizeBytes:68}))});
    messages.set('voice-fixture',{...base,id:'voice-fixture',seq:101,attachments:[{id:'wave-fixture',mimeType:'audio/wav',fileName:'voice.wav',sizeBytes:bytes.byteLength}]});
    renderMessages(true);await new Promise(r=>setTimeout(r,200));attachmentBlob=original;
  });
  let transcriptAttempts=0;
  await page.route('**/v1/attachments/wave-fixture/transcript',route=>++transcriptAttempts===1?route.fulfill({status:503,json:{message:'Сервис расшифровки занят. Повторите позже'}}):route.fulfill({json:{text:'Распознанный текст <img src=x>'}}));
  await page.evaluate(async()=>{await loadMessages();});
  assert.equal(await page.locator('.message-quote').count(),1);
  assert.equal(await page.locator('.image-album:not(.single) img').count(),2);
  await page.waitForFunction(()=>document.querySelector('.voice-time')?.textContent.includes('0:02'));
  await page.locator('.voice-play').click();await page.waitForFunction(()=>!document.querySelector('.voice-message audio').paused);
  await page.locator('.voice-play').click();
  await page.locator('.voice-track input').fill('500');
  assert(await page.evaluate(()=>document.querySelector('.voice-message audio').currentTime>=.9));
  await page.getByRole('button',{name:'Расшифровка голосового'}).click();
  await page.getByRole('button',{name:'Повторить',exact:true}).click();
  await page.getByText('Распознанный текст <img src=x>',{exact:true}).waitFor();assert.equal(await page.locator('.voice-transcript img').count(),0);
  await page.route('**/v1/attachments/unconfigured-fixture/transcript',route=>route.fulfill({status:503,json:{message:'Расшифровка не настроена на сервере'}}));
  await page.evaluate(()=>{const wrap=node('div');wrap.id='unconfigured-voice';const audio=node('audio');wrap.append(audio);document.querySelector('#messages').append(wrap);voicePlayer(audio,{id:'unconfigured-fixture'},wrap);});
  await page.locator('#unconfigured-voice').getByRole('button',{name:'Расшифровка голосового'}).click();
  await page.getByText('Распознавание речи пока недоступно.',{exact:false}).waitFor();
  assert(await page.locator('#unconfigured-voice .voice-transcript button').isHidden());
  await page.locator('#unconfigured-voice').evaluate(e=>e.remove());
  await page.route('**/v1/attachments/album-*/url',route=>route.fulfill({json:{url:'/fixture-photo.png'}}));
  await page.route('**/fixture-photo.png',route=>route.fulfill({contentType:'image/png',
    body:Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+aN1sAAAAASUVORK5CYII=','base64')}));
  await page.locator('.image-album .image-open').first().click();
  const viewer=page.getByRole('dialog',{name:'Просмотр фотографии'});
  await viewer.locator('img.av-media').waitFor();
  await viewer.getByRole('button',{name:'Закрыть просмотр'}).click();
  await viewer.waitFor({state:'hidden'});
  await page.screenshot({path:path.join(out,'chat-desktop-fixture.png'),fullPage:true});
  await page.locator('#tab-tasks').click();await page.locator('#new-task').click();
  await page.locator('#modal [name=title]').first().fill('Задача для участника');
  await page.locator('#modal [name=conversationId]').selectOption(chat.id);
  await page.locator('#modal .member').filter({hasText:peer.displayName}).locator('input').check();
  await page.getByRole('button',{name:'Создать задачу',exact:true}).click();
  await page.locator('#modal [name=status]').waitFor();assert.deepEqual(tasks[0].assigneeIds,[peer.id]);
  await page.locator('#modal [name=status]').selectOption('IN_PROGRESS');await page.getByRole('button',{name:'Сохранить',exact:true}).click();
  await page.waitForFunction(()=>document.querySelector('.task-card')?.textContent.includes('В работе'));
  await page.locator('#modal-close').click();await page.screenshot({path:path.join(out,'tasks-desktop-fixture.png'),fullPage:true});
  await page.locator('#tab-boards').click();
  await page.locator('#boards-screen').getByRole('button',{name:'＋ Доска',exact:true}).click();
  await page.locator('#modal [name=title]').first().fill('Mango team board');
  await page.locator('#modal [name=conversationId]').selectOption(chat.id);
  await page.locator('#modal button[type=submit]').click();
  await page.locator('.kanban-column').first().waitFor();
  await page.locator('.kanban-column').first().getByRole('button',{name:'＋ Карточка'}).click();
  await page.locator('#modal button[type=submit]').click();
  await page.locator('.kanban-card').waitFor();
  await page.locator('.kanban-card').dragTo(page.locator('[data-column=doing]'));
  await page.waitForFunction(()=>document.querySelector('[data-column=doing] .kanban-card'));
  assert.equal(boardFixture.cards[0].columnId,'doing');
  await page.locator('.kanban-card').getByRole('button',{name:'Переместить / теги'}).click();
  await page.locator('#modal [name=tags]').fill('design, priority');
  await page.locator('#modal button[type=submit]').click();
  await page.waitForFunction(()=>document.querySelectorAll('.kanban-tag').length===2);
  await page.locator('#boards-screen input').first().fill('absent');assert.equal(await page.locator('.kanban-card').count(),0);
  await page.locator('#boards-screen input').first().fill('');
  await page.locator('[data-column=todo]').getByRole('button',{name:'＋ Карточка'}).click();
  await page.locator('#modal').getByRole('button',{name:'Создать новую задачу',exact:true}).click();
  await page.locator('#modal [name=title]').first().fill('Проверить дизайн доски');
  assert.equal(await page.locator('#modal [name=conversationId]').isDisabled(),true);
  await page.locator('#modal button[type=submit]').click();
  await page.waitForFunction(()=>document.querySelectorAll('.kanban-card').length===2);
  assert.equal(tasks[1].conversationId,chat.id);
  await page.locator('#boards-screen').getByRole('button',{name:'Колонки и название',exact:true}).click();
  await page.locator('.kanban-settings-row input').first().fill('Запланировано');
  await page.locator('#modal').getByRole('button',{name:'＋ Колонка',exact:true}).click();
  await page.locator('.kanban-settings-row').last().locator('input').first().fill('На проверке');
  await page.locator('#modal button[type=submit]').click();
  await page.waitForFunction(()=>document.querySelectorAll('.kanban-column').length===4);
  assert.equal(boardFixture.columns[0].title,'Запланировано');
  await page.getByRole('button',{name:'Мои',exact:true}).click();
  assert.equal(await page.getByRole('button',{name:'Мои',exact:true}).getAttribute('aria-pressed'),'true');
  assert.equal(await page.locator('.kanban-card').count(),0);
  await page.getByRole('button',{name:'Сбросить',exact:true}).click();
  assert.equal(await page.locator('.kanban-card').count(),2);
  await page.getByRole('button',{name:'Просроченные',exact:true}).click();
  assert.equal(await page.locator('.kanban-card').count(),0);
  await page.getByRole('button',{name:'Сбросить',exact:true}).click();
  await page.locator('.workspace-tabs').getByRole('button',{name:'Список',exact:true}).click();
  assert.equal(await page.locator('.workspace-table tbody tr').count(),2);
  await page.locator('.workspace-tabs').getByRole('button',{name:'Календарь',exact:true}).click();
  assert(await page.locator('.workspace-calendar').isVisible());
  await page.locator('.workspace-tabs').getByRole('button',{name:'Доска',exact:true}).click();
  await page.locator('.kanban-title:visible').first().click();
  await page.locator('#modal [name=title]').first().waitFor();
  assert.equal(await page.locator('#modal').evaluate(e=>e.classList.contains('task-drawer')),true);
  await page.screenshot({path:path.join(out,'kanban-task-drawer.png'),fullPage:true});
  await page.keyboard.press('Escape');
  await page.screenshot({path:path.join(out,'kanban-desktop-fixture.png'),fullPage:true});
  await page.setViewportSize({width:390,height:844});await noOverflow(page);
  await page.screenshot({path:path.join(out,'kanban-mobile-fixture.png'),fullPage:true});
  await page.locator('.workspace-tabs').getByRole('button',{name:'Список',exact:true}).click();
  assert.equal(await page.locator('.workspace-table tbody tr').count(),2);
  await page.locator('.workspace-tabs').getByRole('button',{name:'Календарь',exact:true}).click();
  assert(await page.locator('.workspace-calendar').isVisible());
  await page.locator('.workspace-tabs').getByRole('button',{name:'Доска',exact:true}).click();
  await page.locator('.kanban-title:visible').first().click();
  await page.locator('#modal [name=title]').first().waitFor();await noOverflow(page);
  await page.screenshot({path:path.join(out,'kanban-task-mobile.png')});
  await page.keyboard.press('Escape');
  await page.setViewportSize({width:390,height:844});await noOverflow(page);
  await page.locator('#tab-chats').click();assert(await page.locator('#new-chat').isVisible());await noOverflow(page);
  await page.screenshot({path:path.join(out,'chat-mobile-fixture.png'),fullPage:true});
  await page.locator('.app-header').screenshot({path:path.join(out,'navigation-icons-mobile.png')});
  await page.goto(base+'/');await page.getByRole('link',{name:'Войти',exact:true}).waitFor();
  await noOverflow(page);await page.screenshot({path:path.join(out,'homepage-mobile.png'),fullPage:true});
  await page.setViewportSize({width:1365,height:900});await page.goto(base+'/admin/');
  // The existing browser session must also restore the standalone admin panel.
  await page.goto(base+'/admin/');
  await page.locator('#workspace').waitFor({state:'visible'});await page.locator('.md-kpis').waitFor();
  await page.screenshot({path:path.join(out,'admin-desktop-fixture.png'),fullPage:true});
  await page.locator('[data-tab=users]').click();await page.getByRole('button',{name:'Управлять',exact:true}).click();
  assert.equal(await page.locator('#view img').count(),0);
  await page.getByRole('button',{name:'Баллы и подписка',exact:true}).click();
  await page.locator('#dialog [name=points]').fill('50');await page.locator('#dialog [name=months]').fill('1');await page.locator('#dialog [name=reason]').fill('Browser fixture');
  await page.getByRole('button',{name:'Применить корректировку'}).click();await page.locator('#dialog').waitFor({state:'hidden'});
  const change=mutations.find(m=>m.p.endsWith('/balance'));assert.equal(change.body.points,50);assert.equal(change.body.months,1);assert.match(change.body.requestId,/^[a-f0-9-]{36}$/);
  await page.locator('[data-tab=smtp]').click();await page.getByRole('button',{name:'＋ Добавить SMTP'}).click();
  await page.locator('#dialog [name=preset]').selectOption('mailpit');await page.locator('#dialog [name=sender]').fill('noreply@example.test');await page.getByRole('button',{name:'Сохранить профиль'}).click();await page.locator('#dialog').waitFor({state:'hidden'});
  const smtp=mutations.find(m=>m.p==='/v1/admin/smtp-profiles');assert.equal(smtp.body.host,'mailpit');assert.equal(smtp.body.port,1025);
  await page.locator('[data-tab=promos]').click();await page.getByRole('button',{name:'Создать промокод',exact:true}).click();
  await page.locator('#dialog [name=code]').fill('MANGO2026');await page.locator('#dialog [name=points]').fill('150');await page.locator('#dialog [name=days]').fill('7');await page.locator('#dialog [name=maxUses]').fill('20');await page.locator('#dialog [name=expiresAt]').fill('2027-12-01T12:00');
  await page.locator('#dialog button[type=submit]').click();await page.getByText('MANGO2026',{exact:true}).waitFor();
  assert.equal(promos[0].points,150);assert.equal(promos[0].days,7);assert.equal(promos[0].maxUses,20);
  await page.getByRole('button',{name:'Отключить',exact:true}).click();await page.getByRole('button',{name:'Включить',exact:true}).waitFor();assert.equal(promos[0].enabled,false);
  await page.locator('[data-tab=settings]').click();
  await page.getByRole('alert').filter({hasText:'Test AI temporarily unavailable'}).waitFor();
  await page.locator('[name=serverName]').waitFor();
  await page.locator('[name=context]').waitFor();
  const scanner=page.locator('.settings-section').filter({hasText:'Проверка файлов · ClamAV'});
  await scanner.getByLabel('Адрес сканера').selectOption('backup:3310');
  await scanner.getByLabel('Время ожидания').fill('75');
  await scanner.getByText('Проверить подключение').click();
  await scanner.getByText('ClamAV проверил тестовый файл.').waitFor();
  assert.equal(mutations.filter(m=>m.p==='/v1/admin/antivirus').length,0);
  await scanner.getByText('Проверить и сохранить').click();
  await scanner.getByText('Проверка пройдена. Настройки сохранены.').waitFor();
  assert.deepEqual(mutations.find(m=>m.p==='/v1/admin/antivirus').body,{target:'backup:3310',timeout:75});
  const failedAI=page.locator('.settings-section').filter({hasText:'ИИ · текстовый помощник'});
  failTextAI=false;await failedAI.getByRole('button',{name:'Повторить загрузку'}).click();
  await failedAI.locator('[name=model]').waitFor();
  assert.equal(await failedAI.getByText('Test AI temporarily unavailable',{exact:false}).count(),0);
  await page.locator('[name=context]').fill('operator-cluster');
  const namespace=page.locator('[name=namespace]');await namespace.fill('team-dev');
  await namespace.locator('xpath=ancestor::form').locator('button[type=submit]').click();
  await page.waitForFunction(()=>Array.from(document.querySelectorAll('textarea')).some(x=>x.value.includes('--context=operator-cluster --namespace=team-dev')));
  assert.equal(mutations.filter(m=>m.p==='/v1/admin/kubernetes').length,1);
  await page.locator('summary').filter({hasText:'Добавить внешний кластер'}).click();
  await page.locator('[name=external-name]').fill('production');
  await page.locator('[name=external-context]').fill('external-mango');
  await page.locator('[name=external-publicHost]').fill('mango.example.com');
  await page.getByRole('button',{name:'Добавить внешний кластер',exact:true}).click();
  await page.getByText('Статус: подключение не проверено',{exact:true}).waitFor();
  assert.equal(externalProfiles[0].context,'external-mango');
  await page.waitForFunction(()=>Array.from(document.querySelectorAll('textarea')).some(x=>x.value.includes('--context=external-mango --namespace=mango-prod')));
  await page.locator('[data-tab=overview]').click();await page.locator('.md-kpis').waitFor();
  await page.locator('[data-tab=settings]').click();
  await page.locator('[name=external-name]').first().waitFor();
  assert.equal(await page.locator('[name=external-name]').first().inputValue(),'production');
  await page.locator('[name=external-namespace]').first().fill('mango-stage');
  await page.getByRole('button',{name:'Сохранить профиль',exact:true}).click();
  await page.waitForFunction(()=>Array.from(document.querySelectorAll('textarea')).some(x=>x.value.includes('--context=external-mango --namespace=mango-stage')));
  await page.getByRole('button',{name:'Удалить только профиль',exact:true}).click();
  await page.getByText('Статус: подключение не проверено',{exact:true}).waitFor({state:'hidden'});
  assert.equal(externalProfiles.length,0);
  await page.setViewportSize({width:390,height:844});await noOverflow(page);
  await page.screenshot({path:path.join(out,'kubernetes-settings-mobile-fixture.png'),fullPage:true});
  await page.locator('[data-tab=overview]').click();await page.locator('.md-kpis').waitFor();
  await page.locator('[data-tab=settings]').click();
  await page.waitForFunction(()=>document.querySelector('[name=context]')?.value==='operator-cluster');
  for(const tab of ['reports','settings','audit']){await page.locator('[data-tab='+tab+']').click();await page.locator('#view').getByText('Загрузка…',{exact:true}).waitFor({state:'hidden'});}
  await page.setViewportSize({width:390,height:844});await noOverflow(page);
  assert.deepEqual(violations,[]);
  fs.writeFileSync(path.join(out,'browser-result.json'),JSON.stringify({ok:true,checks:['homepage desktop/mobile','WEB login','escaped message/user content','links','idempotent send retry','reaction','shared task assignment and status','admin balance and SMTP forms','admin tabs','mobile chat action','CSP and page errors'],fixtureData:true},null,2));
  console.log('PASS: web and admin browser scenarios; screenshots in artifacts/web-acceptance');
 } finally {await browser.close();}
}
run().catch(e=>{console.error(e);process.exitCode=1;}).finally(()=>server.close());
