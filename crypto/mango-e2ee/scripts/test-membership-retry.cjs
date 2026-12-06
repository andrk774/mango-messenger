// Actual WASM + encrypted IndexedDB, deterministic delivery and failure injection.
const {chromium}=require(process.env.PLAYWRIGHT_MODULE||'playwright');
const http=require('node:http'),fs=require('node:fs/promises'),path=require('node:path');
const root=path.resolve(__dirname,'..');
const server=http.createServer(async(req,res)=>{
 if(req.url==='/'){res.end('<!doctype html><title>Membership retry</title>');return;}
 try{const file=path.resolve(root,'.'+new URL(req.url,'http://localhost').pathname);if(!file.startsWith(root+path.sep))throw Error();res.setHeader('Content-Type',file.endsWith('.wasm')?'application/wasm':'text/javascript');res.end(await fs.readFile(file));}catch{res.writeHead(404);res.end();}
});
(async()=>{
 await new Promise(r=>server.listen(0,'127.0.0.1',r));
 const browser=await chromium.launch({headless:true,...(process.env.CHROME_PATH?{executablePath:process.env.CHROME_PATH}:{})});
 try{
  const page=await browser.newPage();await page.goto(`http://127.0.0.1:${server.address().port}`);
  const checks=await page.evaluate(async()=>{
   const core=await import('/build/web/mango_e2ee.js');await core.default();
   const {EncryptedChatClient}=await import('/web/chat-client.mjs');
   const assert=(v,m)=>{if(!v)throw Error(m);};
   const reject=async f=>{try{await f();}catch{return;}throw Error('Expected rejection');};
   const checks=[];
   for(const alreadyDone of [false,true]){
    let epoch=1,seq=1,drop=true,calls=[],events=[],receipts=new Map();
    let a;
    const request=async(_account,url,body,method)=>{
     if(method==='GET')return {items:events.filter(e=>e.sequence>Number(new URL(url,'https://test').searchParams.get('after')))};
     calls.push(structuredClone(body));
     if(receipts.has(body.operationId))return receipts.get(body.operationId);
     if(body.epoch!==epoch){const e=Error('conflict');e.status=409;throw e;}
     await a.store.apply('receive',{group_id:'chat',ciphertext:body.ciphertext},{inboxId:'peer-'+body.operationId,sequence:++seq,expectedKind:'commit'});
     const receipt={sequence:seq,epoch:++epoch};receipts.set(body.operationId,receipt);
     if(drop){drop=false;throw Error('lost receipt');}return receipt;
    };
    const db='members-'+crypto.randomUUID();
    a=await EncryptedChatClient.open('alice',request,core.transition,db+'a');
    let b=await EncryptedChatClient.open('alice',request,core.transition,db+'b');
    const c=await EncryptedChatClient.open('bob',request,core.transition,db+'c');
    const d=await EncryptedChatClient.open('charlie',request,core.transition,db+'d');
    for(const x of [a,b,c,d])await x.store.initialize();
    for(const x of [a,b,c,d])for(const y of [a,b,c,d]){const card=await y.verificationCard();await x.confirmDevice(card,JSON.parse(card).fingerprint);}
    const bid=(await b.store.read()).state.identity.device_id,cid=(await c.store.read()).state.identity.device_id,did=(await d.store.read()).state.identity.device_id;
    await a.store.apply('create',{group_id:'chat'});
    const initial=await a.store.apply('add',{group_id:'chat',key_packages:[(await b.store.apply('key_package',{})).key_package,(await c.store.apply('key_package',{})).key_package],expected_devices:[bid,cid]},{outboxId:'initial'});
    await a.store.apply('commit_accepted',{group_id:'chat'},{acknowledgeId:'initial'});
    for(const x of [b,c])await x.store.apply('join',{group_id:'chat',welcome:initial.welcome},{inboxId:'welcome',sequence:1});
    const intent=alreadyDone?{group_id:'chat',device_id:cid}:{group_id:'chat',expected_devices:[did],key_packages:[(await d.store.apply('key_package',{})).key_package]};
    await b.store.apply(alreadyDone?'remove':'add',intent,{outboxId:'intent'});
    const old=JSON.stringify(await b.store.pending('intent'));
    // A fabricated 409 without authenticated input never clears the pending commit.
    epoch=2;await reject(()=>b.relay.flush());assert(JSON.stringify(await b.store.pending('intent'))===old,'False conflict discarded intent');
    const winner=await a.store.apply('remove',{group_id:'chat',device_id:cid},{outboxId:'winner'});
    await a.store.apply('commit_accepted',{group_id:'chat'},{acknowledgeId:'winner'});
    seq=2;events=[{eventId:'winner',sequence:2,kind:'COMMIT',ciphertext:winner.commit}];
    // Fail the queue/history replacement after the incoming commit was persisted.
    const original=IDBObjectStore.prototype.put;
    IDBObjectStore.prototype.put=function(value,key){if(this.name==='history'&&key.endsWith(':intent'))throw Error('quota');return original.call(this,value,key);};
    try{await reject(()=>b.relay.flush());}finally{IDBObjectStore.prototype.put=original;}
    assert(JSON.stringify(await b.store.pending('intent'))===old,'Failed storage lost old operation');
    assert((await b.store.cursor('chat'))===2,'Authenticated commit was not saved');
    b.close();b=await EncryptedChatClient.open('alice',request,core.transition,db+'b');
    if(!alreadyDone){
     await reject(()=>b.relay.flush());
     const retry=(await b.store.pending('intent')).wire;assert(retry.deliveryId&&retry.epoch===2,'Missing new wire');
     b.close();b=await EncryptedChatClient.open('alice',request,core.transition,db+'b');await b.relay.flush();
     assert(calls.at(-1).operationId===retry.deliveryId&&receipts.size===1,'Lost receipt duplicated membership');
     await d.store.apply('join',{group_id:'chat',welcome:retry.welcome},{inboxId:'joined',sequence:3});
     const ids=(await b.groupDevices('chat')).members.map(x=>x.device_id);assert(ids.includes(did)&&!ids.includes(cid),'Membership intent lost');
     checks.push('Competing add/removal survives crash and quota failure; lost receipt retries identical wire');
    }else{
     await b.relay.flush();assert(receipts.size===0,'Already completed removal emitted another commit');
     checks.push('Identical removals finish once after authenticated change; no duplicate commit');
    }
    assert(!(await b.store.pending('intent')),'Operation still pending');
    for(const x of [a,b,c,d])x.close();
   }
   return checks;
  });console.log(JSON.stringify({passed:checks.length,checks},null,2));
 }finally{await browser.close();await new Promise(r=>server.close(r));}
})().catch(e=>{console.error(e);process.exitCode=1;server.close();});
