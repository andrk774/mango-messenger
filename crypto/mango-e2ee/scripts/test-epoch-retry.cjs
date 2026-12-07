// Real WASM and IndexedDB with controlled relay conflicts and storage failures.
const {chromium}=require(process.env.PLAYWRIGHT_MODULE||'playwright');
const http=require('node:http'),fs=require('node:fs/promises'),path=require('node:path');
const root=path.resolve(__dirname,'..');
const server=http.createServer(async(req,res)=>{
 if(req.url==='/'){res.end('<!doctype html><title>Epoch retry acceptance</title>');return;}
 try{const file=path.resolve(root,'.'+new URL(req.url,'http://localhost').pathname);if(!file.startsWith(root+path.sep))throw Error();res.setHeader('Content-Type',file.endsWith('.wasm')?'application/wasm':'text/javascript');res.end(await fs.readFile(file));}catch{res.writeHead(404);res.end();}
});
(async()=>{
 await new Promise(r=>server.listen(0,'127.0.0.1',r));
 const browser=await chromium.launch({headless:true,...(process.env.CHROME_PATH?{executablePath:process.env.CHROME_PATH}:{})});
 try{
  const page=await browser.newPage();await page.goto(`http://127.0.0.1:${server.address().port}`);
  const checks=await page.evaluate(async()=>{
   const core=await import('/build/web/mango_e2ee.js');await core.default();
   const {EncryptedChatClient,toBase64}=await import('/web/chat-client.mjs');
   const assert=(value,msg)=>{if(!value)throw Error(msg);};
   const reject=async fn=>{try{await fn();}catch{return;}throw Error('Expected rejection');};
   let offline=true,drop=true,epoch=1,delivered=0,events=[],calls=[];const receipts=new Map();
   const request=async(account,url,body,method)=>{
    if(offline)throw Error('offline');
    if(method==='GET')return {items:events.filter(e=>e.sequence>Number(new URL(url,'https://test').searchParams.get('after')))};
    calls.push(structuredClone(body));
    if(receipts.has(body.operationId))return receipts.get(body.operationId);
    if(body.epoch!==epoch){const e=Error('epoch conflict');e.status=409;throw e;}
    await a.store.apply('receive',{group_id:'chat',ciphertext:body.ciphertext},{inboxId:'delivery-'+body.operationId,sequence:10+delivered,expectedKind:'message'});delivered++;
    const receipt={sequence:10+delivered,epoch};receipts.set(body.operationId,receipt);
    if(drop){drop=false;throw Error('accepted but receipt lost');}return receipt;
   };
   const db='epoch-'+crypto.randomUUID(),a=await EncryptedChatClient.open('alice',request,core.transition,db+'a');
   let b=await EncryptedChatClient.open('bob',request,core.transition,db+'b');
   const c=await EncryptedChatClient.open('bob',request,core.transition,db+'c');
   for(const client of [a,b,c])await client.store.initialize();
   for(const client of [a,b,c])for(const other of [a,b,c]){const card=await other.verificationCard();await client.confirmDevice(card,JSON.parse(card).fingerprint);}
   await a.store.apply('create',{group_id:'chat'});
   const kp=await b.store.apply('key_package',{});
   const first=await a.store.apply('add',{group_id:'chat',key_packages:[kp.key_package]},{outboxId:'initial'});
   await a.store.apply('commit_accepted',{group_id:'chat'},{acknowledgeId:'initial'});
   await b.store.apply('join',{group_id:'chat',welcome:first.welcome},{inboxId:'welcome',sequence:1});
   await b.send('chat','logical-message','offline survives membership change');
   const old=(await b.store.pending('logical-message')).wire,oldHistory=await b.store.history('logical-message');
   const kp2=await c.store.apply('key_package',{}),commit=await a.store.apply('add',{group_id:'chat',key_packages:[kp2.key_package]},{outboxId:'next-device'});
   await a.store.apply('commit_accepted',{group_id:'chat'},{acknowledgeId:'next-device'});epoch=2;
   events=[{eventId:'new-epoch',sequence:2,kind:'COMMIT',ciphertext:commit.commit}];
   offline=false;await reject(()=>b.relay.flush());
   const fresh=(await b.store.pending('logical-message')).wire;
   assert(fresh.epoch===2&&fresh.ciphertext!==old.ciphertext&&fresh.deliveryId,'Fresh epoch must use fresh wire and transport identity');
   assert(delivered===1,'Delivery expected before lost receipt');
   b.close();b=await EncryptedChatClient.open('bob',request,core.transition,db+'b');await b.relay.flush();
   assert(delivered===1&&calls.at(-1).operationId===fresh.deliveryId&&calls.at(-1).ciphertext===fresh.ciphertext,'Lost receipt must retry exact new wire');
   assert((await b.messages('chat')).length===1&&!(await b.messages('chat'))[0].pending,'Logical message duplicated or pending');
   assert((await b.store.history('logical-message')).savedAt===oldHistory.savedAt,'Message order changed');
   const checks=['Offline message crosses authenticated epoch change; exact retry after restart delivers once'];
   // A server 409 without an authenticated new epoch cannot force re-encryption.
   offline=true;await b.send('chat','bogus-conflict','retain me');offline=false;epoch=3;
   const before=await b.store.read(),queued=JSON.stringify(await b.store.pending('bogus-conflict'));
   await reject(()=>b.relay.flush());assert(JSON.stringify(await b.store.pending('bogus-conflict'))===queued,'Unproved conflict changed ciphertext');
   assert((await b.store.read()).revision===before.revision,'Unproved conflict advanced ratchet');
   checks.push('Unauthenticated epoch claim retains exact queued message and cryptographic state');
   // A synchronous IndexedDB error after an outbox write must abort everything.
   const original=IDBObjectStore.prototype.add;
   IDBObjectStore.prototype.add=function(value,key){if(this.name==='history')throw new DOMException('injected quota failure','QuotaExceededError');return original.call(this,value,key);};
   try{await reject(()=>b.store.apply('send',{group_id:'chat',plaintext:toBase64(new TextEncoder().encode('must rollback'))},{outboxId:'failed-storage'}));}finally{IDBObjectStore.prototype.add=original;}
   assert(!(await b.store.pending('failed-storage'))&&(await b.store.read()).revision===before.revision,'Synchronous storage failure partially committed');
   checks.push('Synchronous history write failure atomically rolls back ciphertext and sending ratchet');
   a.close();b.close();c.close();return checks;
  });console.log(JSON.stringify({passed:checks.length,checks},null,2));
 }finally{await browser.close();await new Promise(r=>server.close(r));}
})().catch(e=>{console.error(e);process.exitCode=1;server.close();});
