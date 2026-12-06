// Reverse half of the physical Galaxy archive acceptance. Synthetic fixtures only.
const {chromium}=require(process.env.PLAYWRIGHT_MODULE||'playwright');
const http=require('node:http'),fs=require('node:fs/promises'),path=require('node:path');
const root=path.resolve(__dirname,'..');
const server=http.createServer(async(req,res)=>{
 try {
  if(req.url==='/'){res.end('<title>Native archive acceptance</title>');return;}
  if(req.url==='/native-fixture'){res.setHeader('Content-Type','application/json');res.end(await fs.readFile(path.join(process.env.RECOVERY_FIXTURE_DIR,'native.json')));return;}
  const file=path.resolve(root,'.'+new URL(req.url,'http://localhost').pathname);if(!file.startsWith(root+path.sep))throw Error();
  res.setHeader('Content-Type',file.endsWith('.wasm')?'application/wasm':'text/javascript');res.end(await fs.readFile(file));
 }catch{res.writeHead(404);res.end();}
});
(async()=>{
 await new Promise(r=>server.listen(0,'127.0.0.1',r));const browser=await chromium.launch();
 try {
  const page=await browser.newPage();await page.goto(`http://127.0.0.1:${server.address().port}`);
  const result=await page.evaluate(async()=>{
   const core=await import('/build/web/mango_e2ee.js');await core.default();
   const {EncryptedChatClient}=await import('/web/chat-client.mjs');
   const fixture=await(await fetch('/native-fixture')).json();
   const check=(v,m)=>{if(!v)throw Error(m)};
   check(JSON.parse(fixture.archive).format==='mango-history-v3','Not native multipart archive');
   const db='native-recovery-'+crypto.randomUUID(),offline=()=>{throw Error('Network forbidden')};
   let c=await EncryptedChatClient.open('alice',offline,core.transition,db);await c.store.initialize();const state=JSON.stringify(await c.store.read());
   check(await c.restoreHistory(fixture.archive,fixture.key)===1400,'Incomplete native archive');
   c.close();c=await EncryptedChatClient.open('alice',offline,core.transition,db);
   check((await c.readonlyHistory()).length===1400,'History missing after browser reopen');
   check((await c.store.recoverySnapshot(false)).records.every(r=>JSON.parse(r.content).sourceRevision==='3'),'Native archive lost provenance');
   check(await(await c.readonlyAttachment('chat','shared-file')).text()==='one shared synthetic file','Native archive lost file');
   check(JSON.stringify(await c.store.read())===state,'Archive changed device keys');c.close();
   return {passed:5,checks:['Galaxy v3 archive restored offline in browser','1400 records survive reopen','Legacy provenance retained','Exact attachment bytes retained','Sending keys unchanged']};
  });console.log(JSON.stringify(result,null,2));
 }finally{await browser.close();await new Promise(r=>server.close(r));}
})().catch(e=>{console.error(e);process.exitCode=1});
