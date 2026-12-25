// Real local backend and Mailpit; creates three isolated demo accounts, no existing data is changed.
// node scripts/test-chat-live.cjs <Playwright directory>
const {chromium,request}=require(process.argv[2]||'playwright');
const {randomUUID,randomBytes}=require('node:crypto');
const fs=require('node:fs');const path=require('node:path');const assert=require('node:assert/strict');
const base=process.env.MANGO_DEMO_BASE_URL||'http://127.0.0.1:8081';
const out=path.resolve('artifacts/chat-live-acceptance');fs.mkdirSync(out,{recursive:true});
async function run(){
 const api=await request.newContext({baseURL:base});
 const mail=await request.newContext({baseURL:'http://127.0.0.1:8026'});
 async function json(method,url,data,token){const r=await api[method](url,{data,headers:token?{Authorization:'Bearer '+token}:{}});assert(r.ok(),url+' returned '+r.status());return r.status()===204?null:r.json();}
 async function account(displayName){const suffix=randomUUID().slice(0,8),email='kanban_'+suffix+'@example.test',username='kb_'+suffix,password=randomBytes(24).toString('base64url');await json('post','/v1/auth/register',{email,username,password,displayName});
  let token;for(let i=0;i<20;i++){const letters=await(await mail.get('/api/v1/messages')).json();const letter=letters.messages?.find(m=>m.To?.some(t=>t.Address===email));if(letter){const full=await(await mail.get('/api/v1/message/'+letter.ID)).json();token=full.Text.trim().split(': ').pop();break;}await new Promise(r=>setTimeout(r,500));}assert(token,'Verification mail missing');await json('post','/v1/auth/verify-email',{email,token});const pair=await json('post','/v1/auth/login',{email,password,device:{platform:'WEB',model:'Kanban demo',appVersion:'1'}});const user=await json('get','/v1/users/me',undefined,pair.accessToken);return{email,password,user,token:pair.accessToken};}
 const owner=await account('Анна · Демо'),peer=await account('Михаил · Демо');
 const chat=await json('post','/v1/conversations',{type:'GROUP',title:'Команда запуска',memberIds:[peer.user.id]},owner.token);
 const third=await account('Третий тестовый участник');
 const direct=await json('post','/v1/conversations',{type:'DIRECT',memberIds:[peer.user.id]},owner.token);
 for(let n=0;n<101;n++){
  await json('post','/v1/conversations/'+direct.id+'/messages',{
   clientMsgId:randomUUID(),type:'TEXT',body:'History #'+String(n).padStart(3,'0')
  },n%2?peer.token:owner.token);
 }
 const browser=await chromium.launch({headless:true,executablePath:process.env.CHROME_PATH||'C:/Program Files/Google/Chrome/Application/chrome.exe'});
 const first=await browser.newContext(),second=await browser.newContext();const p=await first.newPage(),q=await second.newPage();p.setDefaultTimeout(12000);q.setDefaultTimeout(12000);const errors=[];for(const page of [p,q])page.on('pageerror',e=>errors.push(e.message));
 async function login(page,user){await page.goto(base+'/web/');await page.locator('[name=email]').fill(user.email);await page.locator('[name=password]').fill(user.password);await page.locator('#auth-submit').click();await page.waitForFunction(()=>realtimeReady());await page.locator('.chat-item').filter({hasText:chat.title}).click();await page.waitForFunction(()=>!liveConnection.busy);}
 try{
  const summaries=[];
  await p.route('**/v1/ai/text/status',route=>route.fulfill({json:{text:true,meeting_notes:true}}));
  await p.route('**/v1/ai/text',route=>{
   summaries.push(route.request().postDataJSON());
   return route.fulfill({json:{text:'Тестовая сводка'}});
  });
  await login(p,owner);await login(q,peer);
  // Disable the old polling fallback: these assertions must pass through WS + sync.
  for(const page of [p,q])await page.evaluate(()=>{realtimeReady=()=>true;});
  const marker='Realtime-'+randomUUID();await p.locator('#message-text').fill(marker);await p.locator('#composer button[type=submit]').click();await q.locator('.message .body').filter({hasText:marker}).waitFor();await p.locator('.message-delivery').first().waitFor();
  // Mute is per-member. Live delivery and read markers still work while muted.
  const chatMenu=p.locator('.desk-more > summary[aria-label="Меню чата"]');
  const toggle=async(label,muted)=>{
   await chatMenu.click();
   await p.locator('.desk-actions').getByRole('button',{name:label,exact:true}).click();
   await p.waitForFunction(expected=>(Date.parse(selected.mutedUntil)>Date.now())===expected,muted);
  };
  await toggle('Отключить уведомления',true);
  await p.locator('#chat-info').click();
  await p.locator('.insert-mention').filter({hasText:'@'+peer.user.username}).click();
  assert.equal(await p.locator('#message-text').inputValue(),'@'+peer.user.username+' ');
  await p.locator('#message-text').pressSequentially('report');
  await p.locator('#composer button[type=submit]').click();
  const mention='@'+peer.user.username;
  await q.locator('.message-mention').filter({hasText:mention}).waitFor();
  const mentioned=p.locator('#messages .message.mine').filter({hasText:mention});
  const messageId=await mentioned.getAttribute('data-message-id');
  await p.waitForFunction(async({id,messageId,peer})=>{
   const marker=(await api('/conversations/'+id+'/members')).items.find(u=>u.userId===peer);
   return marker.lastReadSeq>=messages.get(messageId).seq;
  },{id:chat.id,messageId,peer:peer.user.id},{polling:250,timeout:7000});
  await mentioned.locator('.message-menu summary').click();
  await mentioned.getByRole('button',{name:'Кто прочитал',exact:true}).click();
  await p.locator('.read-receipts .read').waitFor();
  await p.locator('#modal-close').click();
  await toggle('Включить уведомления',false);
  const original=q.locator('.message').filter({has:q.locator('.body').filter({hasText:marker})});
  await original.locator('.message-menu summary').click();await original.getByRole('button',{name:'Ответить',exact:true}).click();
  await q.locator('#message-text').fill('Ответ с цитатой');await q.locator('#composer button[type=submit]').click();
  await p.locator('.message-quote').filter({hasText:marker}).waitFor();
  // Refresh cookie restores the account on reload. Wait for that session before opening its chat.
  await p.reload();await p.waitForFunction(()=>realtimeReady());
  await p.locator('.chat-item').filter({hasText:chat.title}).click();await p.locator('.message-quote').filter({hasText:marker}).waitFor();await p.evaluate(()=>{realtimeReady=()=>true;});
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
  await p.locator('#modal-close').click();await p.screenshot({path:path.join(out,'chat-live.png'),fullPage:true});
  // Exercise the real web UI, including a page boundary with 101 direct messages.
  await p.locator('#new-chat').click();
  await p.locator('#modal [name=q]').fill(peer.user.username);
  await p.getByRole('button',{name:'Найти пользователей',exact:true}).click();
  await p.locator('#modal .result-user').filter({hasText:peer.user.username}).click();
  await p.getByRole('button',{name:'Создать чат',exact:true}).click();
  await p.waitForFunction(id=>selected?.id===id&&messages.size===100,direct.id);
  const privateItems=p.locator('#messages .message .body');
  assert.equal(await privateItems.filter({hasText:'History #000'}).count(),0);
  await p.locator('.history-more').click();
  await privateItems.filter({hasText:'History #000'}).waitFor();
  assert.equal(await privateItems.count(),101);
  assert.equal(await p.locator('.history-more').count(),0);
  const firstOwn=p.locator('#messages .message.mine').filter({hasText:'History #000'});
  const menuAction=async(target,name)=>{
   await target.locator('.message-menu summary').click();
   await target.getByRole('button',{name,exact:true}).click();
  };
  await menuAction(firstOwn,'Редактировать');
  await p.locator('#modal [name=body]').fill('Edited in direct');
  await p.locator('#modal button[type=submit]').click();
  const edited=p.locator('#messages .message.mine').filter({hasText:'Edited in direct'});
  await edited.locator('time').filter({hasText:'изм.'}).waitFor();
  await menuAction(edited,'＋ Реакция');
  await p.locator('#modal .emoji-grid').getByRole('button',{name:'👍',exact:true}).click();
  await edited.locator('.message-reactions').filter({hasText:'👍 1'}).waitFor();
  await menuAction(edited,'Удалить');
  await p.locator('#modal button[type=submit]').click();
  await privateItems.filter({hasText:'Сообщение удалено'}).waitFor();
  const privateHistory=await json('get','/v1/conversations/'+direct.id+'/messages?beforeSeq=2',undefined,peer.token);
  assert(privateHistory.items[0]?.deletedAt);
  assert(!privateHistory.items[0]?.body);
  // Only text AI is stubbed. Never contact a paid provider from a browser test.
  await menuAction(p.locator('#messages .message').filter({hasText:'History #100'}),'Итоги обсуждения');
  await p.locator('.notes-model > summary').click();
  const preview=await p.locator('.notes-model pre').innerText();
  assert.equal(preview.split('\n').length,20);
  assert(preview.includes('History #081')&&preview.includes('History #100'));
  assert(!preview.includes('History #080')&&!preview.includes(marker));
  assert.equal(summaries.length,0);
  await p.locator('.notes-model button').click();
  await p.locator('.notes-model [role=status]').filter({hasText:'Тестовая сводка'}).waitFor();
  assert.equal(summaries.length,1);
  assert.equal(summaries[0].action,'summary');
  assert.equal(summaries[0].prompt,preview);
  assert.deepEqual(Object.keys(summaries[0]).sort(),['action','prompt','request_id']);
  await p.locator('#modal-close').click();
  assert.equal(await privateItems.filter({hasText:'Тестовая сводка'}).count(),0);
  if(!await p.locator('#logout').isVisible())await p.locator('.rail-more > summary').click();await p.locator('#logout').click();await p.waitForFunction(()=>liveConnection===null);assert.equal(await p.evaluate(()=>liveConnection),null);assert.deepEqual(errors,[]);
  fs.writeFileSync(path.join(out,'chat-live-result.json'),JSON.stringify({ok:true,realBackend:true,twoBrowsers:true,checks:['AI preview and opt-in with a stubbed provider','direct history beforeSeq, edit, reaction and delete','mute and unmute','mention insertion and highlight','per-member read receipt','WS delivery without HTTP polling','offline catch-up without duplicate messages','access-token refresh and reconnect','multi-file byte-for-byte downloads','chat search','admin add and remove member','member management denied to ordinary member','logout closes websocket']},null,2));
 }finally{await first.close();await second.close();await browser.close();await api.dispose();await mail.dispose();}
 console.log('PASS: live chat, reconnect, history and search, receipts, mute, mentions, moderation, files, AI preview (stub)');
}
run().catch(e=>{console.error(e.message.replace(/fill\(.*?\)/g,'fill(…)'));process.exitCode=1;});
