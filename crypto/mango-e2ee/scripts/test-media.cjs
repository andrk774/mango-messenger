// Real browser WASM + IndexedDB. HTTP delivery is a strict, synthetic relay;
// production/backend integration is a separate acceptance test.
const {chromium}=require(process.env.PLAYWRIGHT_MODULE||'playwright');
const http=require('node:http'),fs=require('node:fs/promises'),path=require('node:path');
const root=path.resolve(__dirname,'..');
const server=http.createServer(async(req,res)=>{
  if(req.url==='/'){res.end('<!doctype html><title>Encrypted media acceptance</title>');return;}
  try {const file=path.resolve(root,'.'+new URL(req.url,'http://localhost').pathname);if(!file.startsWith(root+path.sep))throw Error();res.setHeader('Content-Type',file.endsWith('.wasm')?'application/wasm':'text/javascript');res.end(await fs.readFile(file));}
  catch{res.writeHead(404);res.end();}
});
(async()=>{
 await new Promise(r=>server.listen(0,'127.0.0.1',r));
 const browser=await chromium.launch({headless:true,...(process.env.CHROME_PATH?{executablePath:process.env.CHROME_PATH}:{})});
 try {
  const page=await browser.newPage();await page.goto(`http://127.0.0.1:${server.address().port}`);
  const result=await page.evaluate(async()=>{
    const core=await import('/build/web/mango_e2ee.js');await core.default();
    const {EncryptedChatClient,toBase64,fromBase64}=await import('/web/chat-client.mjs');
    const assert=(value,message)=>{if(!value)throw Error(message);};
    const rejects=async action=>{try{await action();}catch{return;}throw Error('Expected rejection');};
    const passed=[],db='media-'+crypto.randomUUID(),blobs=new Map(),calls=[],receipts=new Map();let offline=false,dropReceipt=false,tamper=false,seq=10,peer;
    const request=async(account,url,body,method)=>{
      calls.push({account,url,body,method});if(offline)throw Error('offline');
      if(url.includes('/blobs/')){
        const id=url.split('/blobs/')[1].split('?')[0];
        if(method==='PUT') {
          assert(Object.keys(body).sort().join(',')==='ciphertext,deviceId','Leaking upload metadata');
          const old=blobs.get(id);assert(!old||old.ciphertext===body.ciphertext,'Immutable blob changed');
          const hash=[...new Uint8Array(await crypto.subtle.digest('SHA-256',fromBase64(body.ciphertext)))].map(b=>b.toString(16).padStart(2,'0')).join('');
          blobs.set(id,{id,ciphertext:body.ciphertext,sha256:hash});
          if(dropReceipt){dropReceipt=false;throw Error('lost blob receipt');}
          return {id,ciphertext:'',sha256:hash};
        }
        const row=blobs.get(id);assert(row,'Missing blob');return {...row,ciphertext:tamper?'AAAA'+row.ciphertext.slice(4):row.ciphertext};
      }
      if(url.endsWith('/events')){
        const old=receipts.get(body.operationId);if(old)return old;
        assert(body.kind==='MESSAGE','Unexpected commit in media test');
        await peer.store.apply('receive',{group_id:'media-chat',ciphertext:body.ciphertext},{inboxId:'event-'+body.operationId,sequence:++seq,expectedKind:'message'});
        const receipt={sequence:seq,epoch:body.epoch};receipts.set(body.operationId,receipt);return receipt;
      }
      throw Error('Unexpected route '+url);
    };
    let a=await EncryptedChatClient.open('alice',request,core.transition,db);
    peer=await EncryptedChatClient.open('bob',request,core.transition,db+'-bob');
    await a.store.initialize();await peer.store.initialize();
    const ai=await a.store.apply('identity',{}),bi=await peer.store.apply('identity',{});
    await a.confirmDevice(await peer.verificationCard(),bi.fingerprint);await peer.confirmDevice(await a.verificationCard(),ai.fingerprint);
    await a.store.apply('create',{group_id:'media-chat'});const kp=await peer.store.apply('key_package',{});
    const add=await a.store.apply('add',{group_id:'media-chat',key_packages:[kp.key_package]},{outboxId:'initial-add'});
    await a.store.apply('commit_accepted',{group_id:'media-chat'},{acknowledgeId:'initial-add'});
    await peer.store.apply('join',{group_id:'media-chat',welcome:add.welcome},{inboxId:'initial-welcome',sequence:1});
    const secret='secret-media-content-'+crypto.randomUUID(),bytes=new TextEncoder().encode(secret),file=new File([bytes],'private-voice.webm',{type:'audio/webm'}),blobId=crypto.randomUUID();
    offline=true;const queued=await a.sendMedia('media-chat','media-operation','private-caption',[{id:blobId,file}]);
    assert(queued.queued && (await a.store.uploads()).length===1,'Offline file was not durable');
    assert((await a.messages('media-chat'))[0].pending,'Offline bubble absent');
    assert(await (await a.attachment('media-chat',blobId)).text()===secret,'Local staged preview failed');
    a.close();a=await EncryptedChatClient.open('alice',request,core.transition,db);
    offline=false;dropReceipt=true;await rejects(()=>a.flushUploads());
    assert((await a.store.uploads()).length===1,'Lost acknowledgement discarded file');
    await a.flushUploads();await a.relay.flush();await a.flushUploads();await a.relay.flush();
    const received=await peer.messages('media-chat');assert(received.length===1&&received[0].type==='VOICE','Duplicate or missing voice message');
    assert(await (await peer.attachment('media-chat',blobId)).text()===secret,'Received audio bytes differ');
    assert(!JSON.stringify(calls).includes(secret)&&!JSON.stringify(calls).includes('private-caption')&&!JSON.stringify(calls).includes(file.name),'Relay saw plaintext');
    passed.push('Voice ciphertext survives restart and lost PUT acknowledgement without duplicate message');
    passed.push('Receiver authenticates and restores exact audio bytes; relay has no caption/name/body/key');
    tamper=true;await rejects(()=>peer.attachment('media-chat',blobId));tamper=false;
    await rejects(()=>peer.attachment('other-chat',blobId));passed.push('Corruption and cross-chat attachment access rejected');
    await rejects(()=>a.sendMedia('media-chat','media-operation','changed',[{id:blobId,file}]));
    const count=calls.length;await rejects(()=>a.sendMedia('media-chat','oversized','',[{id:crypto.randomUUID(),file:new File([new Uint8Array(8*1024*1024+1)],'large.zip')}]));
    assert(calls.length===count,'Rejected file reached network');passed.push('Operation reuse and oversize rejected before network');
    offline=true;await rejects(()=>a.exportHistory());offline=false;
    const backup=await a.exportHistory();const before=(await a.store.read()).revision;
    await a.restoreHistory(backup.archive,backup.key);assert((await a.readonlyHistory())[0].body.includes(file.name),'Media archive missing descriptor');
    await rejects(()=>a.restoreHistory(backup.archive,toBase64(crypto.getRandomValues(new Uint8Array(32)))));
    await rejects(()=>peer.restoreHistory(backup.archive,backup.key));
    assert((await a.store.read()).revision===before,'Recovery replaced live ratchet');
    const olderContent={kind:'message',sender:ai.identity,plaintext:toBase64(new TextEncoder().encode(JSON.stringify({version:1,id:'older-text',kind:'text',body:'older recovered text',createdAt:new Date().toISOString()})))};
    const older={id:'older',group_id:'media-chat',content:JSON.stringify(olderContent)};
    await a.store.importReadonly([older]);await a.restoreHistory(backup.archive,backup.key);
    assert((await a.store.setting('readonly-history')).some(r=>r.id==='older'),'Restore erased prior recovered records');
    passed.push('Recovery code authenticates archive, binds account and merges history without restoring ratchet');
    const fresh=await EncryptedChatClient.open('alice',request,core.transition,db+'-fresh');
    offline=true;await fresh.restoreHistory(backup.archive,backup.key);
    assert(await (await fresh.readonlyAttachment('media-chat',blobId)).text()===secret,'Offline recovery lost file bytes');
    assert(!(await fresh.localGroup('media-chat')),'Reading backup became a live MLS group');
    const reexport=await fresh.exportHistory();assert(reexport.files===1&&reexport.count===1,'Re-export lost recovered history');
    const snapshot=JSON.stringify(await fresh.store.recoverySnapshot()),outer=JSON.parse(backup.archive);
    const recovered=fresh.crypto('history_decrypt',{account_id:'alice',archive_id:outer.archiveId,key:backup.key,nonce:outer.nonce,ciphertext:outer.ciphertext});
    const payload=JSON.parse(new TextDecoder().decode(fromBase64(recovered.plaintext)));payload.blobs=[];
    const corrupt=fresh.crypto('history_encrypt',{account_id:'alice',archive_id:outer.archiveId,key:backup.key,plaintext:toBase64(new TextEncoder().encode(JSON.stringify(payload)))});
    await rejects(()=>fresh.restoreHistory(JSON.stringify({...outer,...corrupt}),backup.key));
    assert(JSON.stringify(await fresh.store.recoverySnapshot())===snapshot,'Incomplete archive partially overwrote history');
    payload.version=1;delete payload.blobs;
    const legacyCipher=fresh.crypto('history_encrypt',{account_id:'alice',archive_id:outer.archiveId,key:backup.key,plaintext:toBase64(new TextEncoder().encode(JSON.stringify(payload)))});
    const legacy=await EncryptedChatClient.open('alice',request,core.transition,db+'-legacy');
    await legacy.restoreHistory(JSON.stringify({...outer,format:'mango-history-v1',...legacyCipher}),backup.key);
    assert(!(await legacy.readonlyHistory())[0].attachments[0].available,'Legacy archive fabricated a file');
    await rejects(()=>legacy.readonlyAttachment('media-chat',blobId));legacy.close();fresh.close();offline=false;
    passed.push('Self-contained v2 restores exact file offline on fresh device, rejects incomplete copy atomically, supports v1');
    const wire=JSON.stringify(calls);for(const item of received[0].attachments)assert(!wire.includes(item.key),'File key leaked to relay');
    const raw=await new Promise((resolve,reject)=>{const q=a.store.db.transaction('history').objectStore('history').getAll();q.onsuccess=()=>resolve(q.result);q.onerror=()=>reject(q.error);});
    assert(!JSON.stringify(raw).includes('private-caption'),'IndexedDB history not sealed');
    passed.push('IndexedDB history and upload plans use encrypted local storage');
    const batch=Array.from({length:20},(_,i)=>({id:crypto.randomUUID(),file:new File(['private batch '+i],'batch-'+i+'.txt',{type:'text/plain'})}));
    await a.sendMedia('media-chat','batch-operation','Twenty encrypted files',batch);
    await a.sendMedia('media-chat','batch-operation','Twenty encrypted files',batch);
    const delivered=(await peer.messages('media-chat')).filter(m=>m.clientMsgId==='batch-operation');
    assert(delivered.length===1&&delivered[0].attachments.length===20,'Batch duplicated or lost files');
    for(let i=0;i<batch.length;i++)assert(await (await peer.attachment('media-chat',batch[i].id)).text()==='private batch '+i,'Wrong decrypted batch content');
    const callsBefore=calls.length;
    await rejects(()=>a.sendMedia('media-chat','overflow','',[...batch,{id:crypto.randomUUID(),file}]));
    assert(calls.length===callsBefore,'21 files reached network');
    passed.push('20 real encrypted files arrive in one message; retry is idempotent; 21 rejected before network');
    a.close();peer.close();return {passed:passed.length,checks:passed};
  });
  console.log(JSON.stringify(result,null,2));
 } finally {await browser.close();server.close();}
})().catch(e=>{console.error(e);server.close();process.exitCode=1;});
