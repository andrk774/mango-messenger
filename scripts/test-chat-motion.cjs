// node scripts/test-chat-motion.cjs [playwright path] [web assets directory]
// Browser-only fixtures. No network access or real account is required.
'use strict';
const assert = require('node:assert/strict');
const path = require('node:path');
const fs = require('node:fs');
const {chromium} = require(process.argv[2] || 'playwright');
const root = path.resolve(process.argv[3] || path.join(__dirname, '../backend/app/src/main/resources/web'));
const origin = 'https://messenger.mangoecosystem.ru';
const user = {id:'a', username:'alice', displayName:'Алиса'};
const chat = {id:'b', type:'DIRECT', title:'Тест', unreadCount:0};

async function run(browser, width, reduced) {
 const touch = width < 700;
 const ctx = await browser.newContext({
  viewport:{width,height:820},hasTouch:touch,colorScheme:touch?'dark':'light',
  reducedMotion:reduced?'reduce':'no-preference',serviceWorkers:'block'
 });
 const errors=[], posts=[], reactions=[];
 const msg = {id:'one',seq:1,type:'TEXT',senderId:'b',senderName:'Тест',body:'Готово?',createdAt:new Date().toISOString()};
 let rejectUpload=false;
 await ctx.routeWebSocket('**/*',ws=>ws.close());
 await ctx.route('**/*',async route=>{
  const req=route.request(),{origin:host,pathname:p}=new URL(req.url());
  if(host!==origin)return route.abort();
  if(p.startsWith('/web/')){
   const name=p==='/web/'?'web.html':p.slice(5);
   if(!/^[\w.-]+$/.test(name)||!fs.existsSync(path.join(root,name)))return route.fulfill({status:404});
   return route.fulfill({path:path.join(root,name)});
  }
  let json={items:[]};
  if(p==='/v1/auth/options')json={mango:true,mode:'hybrid',localLogin:true};
  if(p==='/v1/auth/refresh')json={accessToken:'test',refreshToken:'test'};
  if(p==='/v1/site')json={name:'Mango',registrationOpen:true};
  if(p==='/v1/users/me')json=user;
  if(p==='/v1/conversations')json={items:[chat]};
  if(p==='/v1/messages/one/reactions'){
   const reaction=req.postDataJSON();
   msg.reactions=reaction.add?[{userId:user.id,emoji:reaction.emoji}]:[];
   reactions.push(reaction);
  }
  if(p==='/v1/attachments/upload-ticket'){
   if(rejectUpload)return route.fulfill({status:413,json:{message:'Слишком большой файл'}});
   json={uploaded:false,uploadUrl:'/fixture/upload'};
  }
  if(p==='/v1/conversations/b/messages'){
   if(req.method()==='POST'){
    posts.push(req.postDataJSON());
    json={...posts.at(-1),seq:2,id:'sent',senderId:user.id,conversationId:chat.id,createdAt:new Date().toISOString()};
   }else json={items:[msg]};
  }
  return route.fulfill({json});
 });
 const page=await ctx.newPage();
 page.setDefaultTimeout(4500);
 page.on('pageerror',error=>{errors.push(error.message);console.error(error.stack)});
 const tap=locator=>touch?locator.tap():locator.click();
 const pick=page.locator('.mx-quick button');
 const editor=page.locator('#message-text');
 try{
  await page.goto(origin+'/web/');
  await page.waitForFunction(()=>typeof openChat==='function'&&chats.length===1);
  await page.evaluate(async()=>{
   // Browser fixtures omit the generated MLS/WASM bundle. Keep protected chats marked.
   if(window.mangoE2ee)window.mangoE2ee.protectedChat=async chat=>!!chat.e2eeRequired;
   await openChat(chats[0]);
   window.states=[];
   new MutationObserver(()=>states.push($('toast').dataset.state)).observe($('toast'),{childList:true});
  });
  await page.locator('#cloudbox-chat').waitFor();
  assert.equal(await page.evaluate(()=>window.mangoMotion.level),reduced?'off':'full');
  if(!reduced){
   const levels=await page.evaluate(()=>{
    const prefs=document.createElement('mango-motion-options');
    prefs.setAttribute('open','');
    document.body.append(prefs);
    const result=[];
    prefs.querySelector('[data-effect=reactions]').click();
    result.push(mangoMotion.enabled('reactions'),mangoMotion.enabled('emoji'));
    prefs.querySelector('[data-effect=reactions]').click();
    for(const label of ['Плавное','Выкл.','Полное']){
     [...prefs.querySelectorAll('button')].find(b=>b.textContent===label).click();
     result.push(mangoMotion.level);
    }
    prefs.remove();
    return result;
   });
   assert.deepEqual(levels,[false,true,'soft','off','full']);
  }
  await tap(page.locator('.message-menu summary'));
  await pick.first().waitFor();
  assert.equal(await pick.count(),5);
  const menu=page.locator('.message-actions');
  const bounds=await menu.boundingBox();
  assert(bounds.x>=0&&bounds.x+bounds.width<=width+1);
  const animation=await menu.evaluate(el=>getComputedStyle(el).animationName);
  assert.equal(animation,reduced?'none':'chat-enter');
  await pick.first().focus();
  if(!touch)await pick.first().hover();
  const magnified=pick.first().locator('span');
  if(!reduced){
   await page.waitForFunction(()=>Number(getComputedStyle(document.querySelector('.mx-quick button span')).scale)>1.25);
  }else assert.equal(await magnified.evaluate(el=>getComputedStyle(el).scale),'none');
  await page.keyboard.press('ArrowRight');
  assert.equal(await page.evaluate(()=>document.activeElement.textContent),'❤️');
  if(touch)await tap(pick.nth(1));else await page.keyboard.press('Enter');
  const used=page.locator('.message-reactions button[aria-pressed=true]');
  await used.waitFor();
  assert.deepEqual(reactions,[{add:true,emoji:'❤️'}]);
  await tap(used);
  await used.waitFor({state:'detached'});
  assert.deepEqual(reactions[1],{add:false,emoji:'❤️'});
  await editor.fill('До ХХ после');
  await editor.evaluate(el=>el.setSelectionRange(3,5));
  await tap(page.locator('#emoji'));
  const search=page.locator('.desk-picker input[type=search],.mx-pick-tools input,#modal-body input[type=search]').first();
  await search.fill('огонь');
  await search.press('ArrowDown');
  assert.equal(await page.evaluate(()=>document.activeElement.textContent),'🔥');
  await page.keyboard.press('Enter');
  assert.equal(await editor.inputValue(),'До 🔥 после');
  assert.equal(await editor.evaluate(el=>el.selectionStart),5);
  await page.keyboard.press('Escape');
  await editor.focus();
  await page.evaluate(()=>{
   const transfer=new DataTransfer();
   transfer.items.add(new File(['file'],'пример.txt',{type:'text/plain'}));
   for(const type of ['dragenter','dragover','drop']){
    $('messages').dispatchEvent(new DragEvent(type,{dataTransfer:transfer,bubbles:true,cancelable:true}));
    if(type==='dragenter'&&!document.querySelector('.draft-drag'))throw Error('Missing drop target');
   }
  });
  const card=page.locator('.draft-file-card').first();
  assert.equal(await card.locator('.draft-file-name').innerText(),'пример.txt');
  assert.equal(await card.evaluate(el=>getComputedStyle(el).animationName),reduced?'none':'chat-enter');
  assert(await card.evaluate(el=>{updateComposer();return el.isConnected;}));
  await page.locator('#attachment').setInputFiles({name:'second.txt',mimeType:'text/plain',buffer:Buffer.from('other')});
  assert.equal(await page.locator('.draft-file-card').count(),2);
  await tap(page.locator('.draft-file-remove').last());
  assert.equal(await page.locator('.draft-file-card').count(),1);
  assert.equal(posts.length,0);
  assert.equal(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth),true);
  await tap(page.locator('#composer button[type=submit]'));
  await page.waitForFunction(()=>states.includes('sent'));
  assert(await page.evaluate(()=>states.includes('busy')));
  assert.equal(posts.length,1);
  assert.equal(posts[0].attachmentIds.length,1);
  assert.equal(posts[0].body,'До 🔥 после');
  await page.locator('.draft-files').waitFor({state:'hidden'});
  rejectUpload=true;
  await page.locator('#attachment').setInputFiles({name:'reject.txt',mimeType:'text/plain',buffer:Buffer.from('reject')});
  await tap(page.locator('#composer button[type=submit]'));
  await page.waitForFunction(()=>states.includes('error'));
  assert.equal(posts.length,1);
  await page.evaluate(()=>{
   selected.e2eeRequired=true;
   messages.set('one',{...messages.get('one'),encrypted:true});
   renderMessages(false);
  });
  assert.equal(await pick.count(),0);
  assert.deepEqual(errors,[]);
  console.log('PASS',width,reduced?'reduced':'motion','reactions, emoji selection, files, delivery, rejection, protected chat');
 }catch(e){
  console.error(width,await page.evaluate(()=>[window.states,document.querySelector('#toast')?.textContent,document.body.innerText.slice(-440)]));
  throw e;
 }finally{await ctx.close();}
}
(async()=>{
 const browser=await chromium.launch({executablePath:process.env.BROWSER_PATH,args:['--disable-dev-shm-usage']});
 try{for(const [width,reduced]of [[1240,false],[375,true]])await run(browser,width,reduced);}
 finally{await browser.close();}
})().catch(e=>{console.error(e);process.exitCode=1;});
