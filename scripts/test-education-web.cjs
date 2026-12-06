// Real local backend and Mailpit; creates two isolated demo accounts, no existing data is changed.
// node scripts/test-education-web.cjs <Playwright directory>
const {chromium,request}=require(process.argv[2]||'playwright');
const {randomUUID,randomBytes}=require('node:crypto');
const fs=require('node:fs');const path=require('node:path');const assert=require('node:assert/strict');
const base=process.env.MANGO_DEMO_BASE_URL||'http://127.0.0.1:8081';
assert(['127.0.0.1','localhost'].includes(new URL(base).hostname),'Only disposable loopback test servers are allowed');
const out=path.resolve(process.env.MANGO_TEST_OUTPUT||'artifacts/education-acceptance');fs.mkdirSync(out,{recursive:true});
async function run(){
 const api=await request.newContext({baseURL:base});
 const mail=await request.newContext({baseURL:process.env.MANGO_TEST_MAIL_URL||'http://127.0.0.1:8026'});
 async function json(method,url,data,token){const r=await api[method](url,{data,headers:token?{Authorization:'Bearer '+token}:{}});assert(r.ok(),url+' returned '+r.status());return r.status()===204?null:r.json();}
 async function account(displayName){const suffix=randomUUID().slice(0,8),email='kanban_'+suffix+'@example.test',username='kb_'+suffix,password=randomBytes(24).toString('base64url');await json('post','/v1/auth/register',{email,username,password,displayName});
  let token;for(let i=0;i<20;i++){const letters=await(await mail.get('/api/v1/messages')).json();const letter=letters.messages?.find(m=>m.To?.some(t=>t.Address===email));if(letter){const full=await(await mail.get('/api/v1/message/'+letter.ID)).json();token=full.Text.trim().split(': ').pop();break;}await new Promise(r=>setTimeout(r,500));}assert(token,'Verification mail missing');await json('post','/v1/auth/verify-email',{email,token});const pair=await json('post','/v1/auth/login',{email,password,device:{platform:'WEB',model:'Kanban demo',appVersion:'1'}});const user=await json('get','/v1/users/me',undefined,pair.accessToken);return{email,password,user,token:pair.accessToken};}
 const owner=await account('Анна · Демо'),peer=await account('Михаил · Демо');
 const chat=await json('post','/v1/conversations',{type:'GROUP',title:'Команда запуска',memberIds:[peer.user.id]},owner.token);
 const third=await account('Третий тестовый участник');
 const browser=await chromium.launch({headless:true,executablePath:process.env.CHROME_PATH||'C:/Program Files/Google/Chrome/Application/chrome.exe'});
 const first=await browser.newContext(),second=await browser.newContext();const p=await first.newPage(),q=await second.newPage();const errors=[];for(const page of [p,q])page.on('pageerror',e=>errors.push(e.message));
 async function login(page,user){if(page.url()!==base+'/web/')await page.goto(base+'/web/');await page.evaluate(()=>window.mangoInitialSession);if(await page.locator('#auth').isVisible()){await page.locator('[name=email]').fill(user.email);await page.locator('[name=password]').fill(user.password);await page.locator('#auth-submit').click();}await page.waitForFunction(()=>realtimeReady());await page.locator('.chat-item').filter({hasText:chat.title}).click();await page.waitForFunction(()=>!liveConnection.busy);}
 try{
  await login(p,owner);await login(q,peer);
  // Disable the old polling fallback: these assertions must pass through WS + sync.
  for(const page of [p,q])await page.evaluate(()=>{realtimeReady=()=>true;});
  const marker='Realtime-'+randomUUID();await p.locator('#message-text').fill(marker);await p.locator('#composer button[type=submit]').click();await q.locator('.message .body').filter({hasText:marker}).waitFor();await p.locator('.message-delivery').first().waitFor();
  const original=q.locator('.message').filter({has:q.locator('.body').filter({hasText:marker})});
  await original.locator('.message-menu summary').click();await original.getByRole('button',{name:'Ответить',exact:true}).click();
  await q.locator('#message-text').fill('Ответ с цитатой');await q.locator('#composer button[type=submit]').click();
  await p.locator('.message-quote').filter({hasText:marker}).waitFor();
  await p.reload();await login(p,owner);await p.locator('.message-quote').filter({hasText:marker}).waitFor();await p.evaluate(()=>{realtimeReady=()=>true;});
  await second.setOffline(true);await q.evaluate(()=>liveConnection.ws.close());
  const offline='Offline-'+randomUUID();await p.locator('#message-text').fill(offline);await p.locator('#composer button[type=submit]').click();await p.waitForFunction(()=>!sending);await second.setOffline(false);await q.locator('.message .body').filter({hasText:offline}).waitFor({timeout:20000});assert.equal(await q.locator('.message .body').filter({hasText:offline}).count(),1);
  // A rejected expired/invalid access token must renew via the refresh-token path.
  await q.evaluate(()=>{access='expired-test-token';startRealtime();});await q.waitForFunction(()=>liveConnection?.ready&&access!=='expired-test-token',{},{timeout:20000});
  await p.locator('#attachment').setInputFiles([{name:'one.txt',mimeType:'text/plain',buffer:Buffer.from('First live file')},{name:'two.txt',mimeType:'text/plain',buffer:Buffer.from('Second live file')}]);await p.locator('#composer button[type=submit]').click();await q.locator('.file-link').filter({hasText:'two.txt'}).waitFor();
  const history=await json('get','/v1/conversations/'+chat.id+'/messages',undefined,peer.token);const withFiles=history.items.find(m=>m.attachments?.length===2);assert(withFiles);for(const a of withFiles.attachments){const signed=await json('get','/v1/attachments/'+a.id+'/url',undefined,peer.token);const data=await(await api.get(signed.url)).text();assert.equal(data,a.fileName==='one.txt'?'First live file':'Second live file');}
  await q.locator('#chat-search').click();await q.locator('#modal [name=q]').fill(marker);await q.locator('#modal button[type=submit]').click();await q.locator('#modal .message .body').filter({hasText:marker}).waitFor();await q.locator('#modal-close').click();
  await q.locator('#chat-info').click();assert.equal(await q.getByText('Управление группой',{exact:true}).count(),0);await q.locator('#modal-close').click();
  await p.locator('#chat-info').click();await p.locator('#modal [name=q]').fill(third.user.username);await p.locator('#modal button[type=submit]').click();await p.getByRole('button',{name:'Добавить '+third.user.displayName,exact:true}).click();await p.getByRole('button',{name:'Исключить: '+third.user.displayName,exact:true}).waitFor();
  p.once('dialog',dialog=>dialog.accept());await p.getByRole('button',{name:'Исключить: '+third.user.displayName,exact:true}).click();await p.waitForFunction(()=>!document.querySelector('#modal-body').textContent.includes('Исключить: Третий тестовый участник'));
  const denied=await api.post('/v1/conversations/'+chat.id+'/members',{headers:{Authorization:'Bearer '+peer.token},data:{userIds:[third.user.id]}});assert.equal(denied.status(),403);
  const removed=await api.get('/v1/conversations/'+chat.id+'/messages',{headers:{Authorization:'Bearer '+third.token}});assert.equal(removed.status(),403);
  await p.locator('#modal-close').click();
  // Check editing, the error path, deletion and moderation from the actual message menu.
  const ownMessage=p.locator('#messages .message').filter({has:p.locator('.body').filter({hasText:marker})});
  await ownMessage.locator('summary').click();await ownMessage.getByRole('button',{name:'Редактировать',exact:true}).click();
  await p.locator('#modal textarea').fill(marker+' edited');
  await p.route('**/v1/messages/*',route=>route.request().method()==='PATCH'?route.fulfill({status:503,contentType:'application/json',body:JSON.stringify({error:{message:'Тест: сервер недоступен'}})}):route.continue());
  await p.getByRole('button',{name:'Сохранить',exact:true}).click();
  await p.locator('#modal .error').filter({hasText:/./}).waitFor();assert(await p.locator('#modal').isVisible());
  await p.unroute('**/v1/messages/*');await p.getByRole('button',{name:'Сохранить',exact:true}).click();
  await q.locator('#messages .body').filter({hasText:marker+' edited'}).waitFor();
  await ownMessage.locator('.meta').filter({hasText:'изм.'}).waitFor();
  const incoming=q.locator('#messages .message').filter({has:q.locator('.body').filter({hasText:marker+' edited'})});
  await incoming.locator('summary').click();assert.equal(await incoming.getByRole('button',{name:'Редактировать',exact:true}).count(),0);assert.equal(await incoming.getByRole('button',{name:'Удалить',exact:true}).count(),0);
  await ownMessage.locator('summary').click();await ownMessage.getByRole('button',{name:'Удалить',exact:true}).click();
  await p.getByRole('button',{name:'Отмена',exact:true}).click();assert(await ownMessage.isVisible());
  await ownMessage.locator('summary').click();await ownMessage.getByRole('button',{name:'Удалить',exact:true}).click();
  await p.getByRole('button',{name:'Удалить для всех',exact:true}).click();
  await q.locator('#messages .body').filter({hasText:'Сообщение удалено'}).waitFor();
  // Enough actual messages to require an older page; both users remain below their send quotas.
  for(let start=0;start<51;start+=5)await Promise.all(Array.from({length:Math.min(5,51-start)},(_,i)=>i+start).flatMap(i=>[owner,peer].map(user=>json('post','/v1/conversations/'+chat.id+'/messages',{clientMsgId:randomUUID(),body:'History '+user.user.username+' '+i},user.token))));
  await p.waitForFunction(()=>!liveConnection.busy);await p.reload();await login(p,owner);
  await p.locator('.history-more').waitFor();await p.locator('.history-more').click();
  await p.waitForFunction(()=>!historyPage.hasMore);assert.equal(await p.locator('.history-more').count(),0);
  const pageIds=await p.locator('#messages .message').evaluateAll(items=>items.map(i=>i.dataset.messageId));assert.equal(pageIds.length,new Set(pageIds).size);assert(pageIds.length>100);
  await p.setViewportSize({width:390,height:844});await p.screenshot({path:path.join(out,'education-mobile.png'),fullPage:true});
  assert(await p.locator('#message-text').isVisible());assert(await p.evaluate(()=>document.documentElement.scrollWidth<=innerWidth));
  await p.setViewportSize({width:1440,height:1000});
  await p.screenshot({path:path.join(out,'chat-live.png'),fullPage:true});
  await p.locator('.rail-more summary').click();await p.locator('#logout').click();await p.waitForFunction(()=>liveConnection===null);assert.equal(await p.evaluate(()=>liveConnection),null);assert.deepEqual(errors,[]);
  fs.writeFileSync(path.join(out,'chat-live-result.json'),JSON.stringify({ok:true,realBackend:true,twoBrowsers:true,checks:['WS delivery without HTTP polling','offline catch-up without duplicate messages','access-token refresh and reconnect','multi-file byte-for-byte downloads','chat search','admin add and remove member','member management denied to ordinary member','logout closes websocket','edit with 503 retains draft then succeeds','delete cancel and confirm','only eligible message actions shown','upward pagination ends with no duplicates','390px mobile layout']},null,2));
 }catch(e){await p.screenshot({path:path.join(out,'failure.png'),fullPage:true}).catch(()=>{});throw e;}finally{await first.close();await second.close();await browser.close();await api.dispose();await mail.dispose();}
 console.log('PASS: education MVP browser acceptance and message actions');
}
run().catch(e=>{console.error(e.message);process.exitCode=1;});
