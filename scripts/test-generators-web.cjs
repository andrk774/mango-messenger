const {chromium}=require(process.argv[2]||'playwright');
const fs=require('node:fs'),path=require('node:path'),assert=require('node:assert/strict');
const assets=path.resolve(__dirname,'../backend/app/src/main/resources/web'),output=process.argv[3]||fs.mkdtempSync(path.join(require('node:os').tmpdir(),'mango-generators-'));
const server=require('node:http').createServer((req,res)=>{const url=new URL(req.url,'http://localhost');const relative=url.pathname==='/web/'?'web.html':url.pathname.replace(/^\/web\//,'');const file=path.resolve(assets,relative);if(!file.startsWith(path.resolve(assets)+path.sep)||!fs.existsSync(file)||!fs.statSync(file).isFile()){res.writeHead(404);return res.end();}res.setHeader('Content-Type',file.endsWith('.js')?'application/javascript':file.endsWith('.css')?'text/css':'text/html; charset=utf-8');res.end(fs.readFileSync(file));});
(async()=>{
 await new Promise(resolve=>server.listen(0,'127.0.0.1',resolve));
 const base=process.env.MANGO_PUBLISHED==='1'?'https://messenger.mangoecosystem.ru':'http://127.0.0.1:'+server.address().port;
 const browser=await chromium.launch({executablePath:'C:/Program Files/Google/Chrome/Application/chrome.exe',headless:true,args:['--disable-quic']});
 const report={candidate:process.env.MANGO_PUBLISHED!=='1',realGeneration:false,checks:[]};
 try{
  const ctx=await browser.newContext({viewport:{width:1440,height:1000}});
  await ctx.route('**/v1/**',r=>{const p=new URL(r.request().url()).pathname;let result={items:[]},status=200;if(p==='/v1/auth/refresh')status=401;else if(p==='/v1/auth/options')result={localLogin:true};else if(p==='/v1/site')result={name:'Mango',registrationOpen:false};else if(p==='/v1/auth/session-provider')result={provider:'local'};else if(p==='/v1/auth/login')result={accessToken:'fixture',refreshToken:'fixture'};else if(p==='/v1/users/me')result={id:'fixture',username:'fixture',displayName:'Проверка интерфейса'};else if(p==='/v1/users/me/account')result={points:0};else if(p==='/v1/users/me/welcome')result=[];else if(p==='/v1/ai/images/status')result={enabled:true};return r.fulfill({status,json:result});});
  const page=await ctx.newPage(),errors=[];page.on('pageerror',e=>errors.push(e.message));
  page.setDefaultTimeout(30000);
  await page.goto(base+'/web/?manual',{waitUntil:'domcontentloaded',timeout:60000});
  const auth={email:'fixture@example.test',password:'Fixture-password-2026'};
  if(await page.locator('#auth').isVisible()){await page.locator('#auth-form input[name=email]').fill(auth.email);await page.locator('#auth-form input[name=password]').fill(auth.password);await page.locator('#auth-submit').click();}await page.locator('#app').waitFor({state:'visible'});
  await page.waitForFunction(()=>typeof me!=='undefined'&&me);
  await ctx.route('**/v1/ai/images/status',r=>r.fulfill({json:{enabled:true}}));
  await ctx.route('**/v1/stickers',r=>r.fulfill({json:{items:[]}}));
  await ctx.route('**/v1/gifts/catalog',r=>r.fulfill({json:[]}));
  const check=async(label)=>{console.log(label);
   assert.equal(await page.evaluate(()=>document.documentElement.scrollWidth>innerWidth+1),false,label+' page overflow');
   const dialog=page.locator('#modal');assert.equal(await dialog.evaluate(e=>e.scrollWidth>e.clientWidth+1),false,label+' dialog overflow');
   assert.equal(await page.locator('#modal-close').evaluate(e=>{const r=e.getBoundingClientRect();return r.top>=0&&r.right<=innerWidth&&r.bottom<=innerHeight;}),true,label+' close reachable');
   report.checks.push(label);await page.screenshot({path:path.join(output,'generators-'+label+'.png')});
  };
  for(const scheme of ['light','dark'])for(const width of [1440,390,320]){
   await page.emulateMedia({colorScheme:scheme});await page.setViewportSize({width,height:1000});
   await page.evaluate(()=>window.mangoOpenImageStudio());await page.getByLabel('Описание стикера',{exact:true}).waitFor();await check('sticker-'+scheme+'-'+width);await page.locator('#modal-close').click();
   await page.evaluate(()=>window.mangoOpenGifts('',null,true));try{await page.getByLabel('Название',{exact:true}).waitFor();}catch(e){console.log(await page.locator('#modal').innerText());await page.screenshot({path:path.join(output,'generators-layout-failure.png')});throw e;}await check('gift-'+scheme+'-'+width);
   await page.getByRole('button',{name:'В каталог',exact:true}).click();await page.getByRole('button',{name:'Каталог',exact:true}).waitFor();assert.equal(await page.locator('.gift-generator').count(),0);await page.locator('#modal-close').click();
  }
  await page.emulateMedia({colorScheme:'light'});await page.setViewportSize({width:390,height:1000});
  await ctx.route('**/v1/gifts/generate',async r=>{await new Promise(resolve=>setTimeout(resolve,600));await r.fulfill({status:503,json:{message:'Сервис изображений временно недоступен'}});});
  await page.evaluate(()=>window.mangoOpenGifts('',null,true));await page.getByLabel('Название',{exact:true}).fill('Проверка ошибки');await page.getByLabel('Как выглядит подарок?',{exact:true}).fill('Проверка формы без запроса к провайдеру');await page.getByRole('button',{name:'Создать дизайн с ИИ',exact:true}).click();
  assert.equal(await page.getByLabel('Название',{exact:true}).isDisabled(),true);await page.locator('.gift-generator [role=alert]').filter({hasText:'Сервис изображений временно недоступен'}).waitFor();assert.equal(await page.getByLabel('Название',{exact:true}).isEnabled(),true);await check('gift-error');await page.locator('#modal-close').click();
  await ctx.route('**/v1/ai/images',r=>r.fulfill({status:503,json:{message:'Сервис изображений временно недоступен'}}));
  await page.evaluate(()=>window.mangoOpenImageStudio());await page.getByLabel('Описание стикера',{exact:true}).fill('Проверка обработки ошибки без генерации');await page.getByRole('button',{name:'Сгенерировать стикер',exact:true}).click();await page.locator('.sticker-studio [role=alert]').filter({hasText:'Сервис изображений временно недоступен'}).waitFor();await check('sticker-error');await page.locator('#modal-close').click();
  await ctx.route('**/v1/ai/images/status',r=>r.fulfill({json:{enabled:false}}));await page.evaluate(()=>window.mangoCheckImageAI(true));assert.equal(await page.locator('.rail-more-menu .ai-generator-entry:visible').count(),0);report.checks.push('disabled-generators-hidden');
  // Exercise the actual WebView page with a synthetic native MessagePort, without credentials.
  const native=await ctx.newPage();await native.goto(base+'/web/gifts.html',{waitUntil:'domcontentloaded'});await native.waitForFunction(()=>typeof window.createMangoGifts==='function');
  await native.evaluate(()=>{const ports=new MessageChannel();ports.port1.onmessage=e=>{const q=JSON.parse(e.data);const data=q.path==='/users/me'?{id:'fixture'}:q.path==='/users/me/account'?{points:0}:q.path==='/ai/images/status'?{enabled:true}:[];ports.port1.postMessage(JSON.stringify({id:q.id,status:200,data}));};window.dispatchEvent(new MessageEvent('message',{origin:location.origin,data:'mango-native-gifts',ports:[ports.port2]}));});
  await native.getByRole('button',{name:'Создать с ИИ',exact:true}).click();await native.getByLabel('Название',{exact:true}).waitFor();
  for(const scheme of ['light','dark']){await native.emulateMedia({colorScheme:scheme});await native.setViewportSize({width:390,height:844});assert.equal(await native.evaluate(()=>document.documentElement.scrollWidth>innerWidth+1),false);await native.screenshot({path:path.join(output,'generators-gift-webview-'+scheme+'.png'),fullPage:true});report.checks.push('webview-'+scheme);}
  assert.deepEqual(errors,[]);report.pageErrors=errors;fs.writeFileSync(path.join(output,'generators-layout-result.json'),JSON.stringify(report,null,2));console.log(JSON.stringify(report));
 }finally{await browser.close();server.close();}
})().catch(e=>{console.error(e.stack);process.exitCode=1;});
