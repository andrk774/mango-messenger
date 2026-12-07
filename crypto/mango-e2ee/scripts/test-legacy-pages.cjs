// Real WASM/IndexedDB, interruption and disk state. Synthetic history only.
const {chromium}=require(process.env.PLAYWRIGHT_MODULE||'playwright');
const http=require('node:http'),fs=require('node:fs/promises'),path=require('node:path');
const root=path.resolve(__dirname,'..');
const server=http.createServer(async(req,res)=>{
 if(req.url==='/'){res.end('<!doctype html><title>Paged migration acceptance</title>');return;}
 try{const file=path.resolve(root,'.'+new URL(req.url,'http://localhost').pathname);if(!file.startsWith(root+path.sep))throw Error();res.setHeader('Content-Type',file.endsWith('.wasm')?'application/wasm':'text/javascript');res.end(await fs.readFile(file));}catch{res.writeHead(404);res.end();}
});
(async()=>{
 await new Promise(r=>server.listen(0,'127.0.0.1',r));const browser=await chromium.launch();
 try{
  const page=await browser.newPage();await page.goto(`http://127.0.0.1:${server.address().port}`);
  await page.exposeFunction('saveSyntheticArchive',async archive=>{if(process.env.RECOVERY_FIXTURE_DIR){await fs.mkdir(process.env.RECOVERY_FIXTURE_DIR,{recursive:true});await fs.writeFile(path.join(process.env.RECOVERY_FIXTURE_DIR,'web.json'),JSON.stringify(archive));}});
  const checks=await page.evaluate(async()=>{
   const core=await import('/build/web/mango_e2ee.js');await core.default();
   const {EncryptedChatClient}=await import('/web/chat-client.mjs');
   const {digest}=await import('/web/message-envelope.mjs');
   const assert=(x,s)=>{if(!x)throw Error(s)},reject=async f=>{try{await f()}catch{return}throw Error('Expected failure')};
   const checks=[],bytes=new TextEncoder().encode('one shared synthetic file'),hash=await digest(bytes);
   const file={id:'shared-file',fileName:'sample.txt',mimeType:'text/plain',sizeBytes:bytes.length};
   const rows=Array.from({length:1400},(_,i)=>({id:'message-'+i,conversationId:'chat',senderId:'bob',seq:i+1,createdAt:'2026-12-06T00:00:00Z',body:'x'.repeat(7000),attachments:[0,100].includes(i)?[file]:[]}));
   assert(new TextEncoder().encode(JSON.stringify(rows)).length>8*1024*1024,'Fixture must exceed old snapshot limit');
   let revision='1',failAfter=100,downloads=0,requests=[];
   const request=async (_account,url)=>{
    const q=new URL(url,'http://test').searchParams,after=Number(q.get('after')),expected=q.get('revision');requests.push(after);
    if(expected!==null&&expected!==revision)throw Error('revision changed');
    if(after===failAfter){failAfter=-1;throw Error('simulated connection loss')}
    const messages=rows.slice(after,after+100).map(m=>({...m,body:revision==='1'?m.body:revision+':'+m.body}));
    const content=JSON.stringify({version:2,accountId:'alice',groupId:'chat',revision,afterSeq:after,nextSeq:messages.at(-1)?.seq??after,total:rows.length,complete:after+messages.length===rows.length,messages,attachmentHashes:messages.some(m=>m.attachments.length)?{[file.id]:hash}:{}});
    return {content,sha256:await digest(new TextEncoder().encode(content)),messages:messages.length,files:messages.some(m=>m.attachments.length)?1:0};
   };
   const db='legacy-pages-'+crypto.randomUUID();let client=await EncryptedChatClient.open('alice',request,core.transition,db);await client.store.initialize();
   const identity=JSON.stringify(await client.store.read());const fetchFile=async()=>{downloads++;return bytes.slice()};
   await reject(()=>client.migrateLegacyPaged('chat',fetchFile));
   assert((await client.store.legacyManifest('chat')).pending.cursor===100,'Verified cursor not persisted');
   assert((await client.store.recoverySnapshot(false)).records.length===0,'Partial migration became visible');
   client.close();client=await EncryptedChatClient.open('alice',request,core.transition,db);requests=[];
   const result=await client.migrateLegacyPaged('chat',fetchFile);
   assert(result.messages===1400&&result.files===1&&downloads===1,'Incomplete/duplicated migration or repeated file download');
   assert(requests[0]===0&&requests[1]===100,'Restart did not resume at durable cursor');
   assert(JSON.stringify(await client.store.read())===identity,'Migration changed sending state');
   checks.push('History exceeding 8 MiB resumes after reopen; only complete copy is visible; sending keys unchanged');
   const again=await client.migrateLegacyPaged('chat',fetchFile);assert(again.alreadyImported&&downloads===1,'Retry is not idempotent');
   const media=await client.readonlyAttachment('chat',file.id);assert(await digest(new Uint8Array(await media.arrayBuffer()))===hash,'Repeated cross-page file lost its key');
   const stored=await client.store.recoverySnapshot(false);assert(stored.records.length===1400&&stored.blobs.length===1&&!('ciphertext' in stored.blobs[0]),'Chat view loaded all attachment bodies');
   checks.push('Repeated file across pages retains one verified key; text reads do not load all files');
   revision='2';failAfter=100;await reject(()=>client.migrateLegacyPaged('chat',fetchFile));
   assert(JSON.parse((await client.store.recoverySnapshot(false)).records[0].content).sourceRevision==='1','Failed refresh replaced complete copy');
   revision='3';await client.migrateLegacyPaged('chat',fetchFile);
   assert((await client.store.recoverySnapshot(false)).records.every(r=>JSON.parse(r.content).sourceRevision==='3'),'Mixed revisions published');
   checks.push('A changed source revision discards stale pending pages while retaining the previous complete copy');
   const archive=await client.exportHistory();assert(JSON.parse(archive.archive).format==='mango-history-v3','Large history did not use multipart format');
   await globalThis.saveSyntheticArchive(archive);
   const restoreDb='restore-pages-'+crypto.randomUUID();let restored=await EncryptedChatClient.open('alice',async()=>{throw Error('Restore must be offline')},core.transition,restoreDb);
   assert(await restored.restoreHistory(archive.archive,archive.key)===1400,'Incomplete multipart restore');
   const ratchet=JSON.stringify(await restored.store.read());
   restored.close();restored=await EncryptedChatClient.open('alice',async()=>{throw Error('Offline')},core.transition,restoreDb);
   assert((await restored.readonlyHistory()).length===1400,'Restored pages lost on reopen');
   assert(await digest(new Uint8Array(await (await restored.readonlyAttachment('chat',file.id)).arrayBuffer()))===hash,'Restored file differs');
   const invalid=JSON.parse(archive.archive);invalid.parts.pop();await reject(()=>restored.restoreHistory(JSON.stringify(invalid),archive.key));
   const shuffled=JSON.parse(archive.archive);[shuffled.parts[0],shuffled.parts[1]]=[shuffled.parts[1],shuffled.parts[0]];await reject(()=>restored.restoreHistory(JSON.stringify(shuffled),archive.key));
   const corrupted=JSON.parse(archive.archive);corrupted.parts[0].ciphertext='AAAA'+corrupted.parts[0].ciphertext.slice(4);await reject(()=>restored.restoreHistory(JSON.stringify(corrupted),archive.key));
   assert((await restored.readonlyHistory()).length===1400&&JSON.stringify(await restored.store.read())===ratchet,'Rejected archive changed history or ratchet');
   assert((await restored.store.recoverySnapshot(false)).blobs.every(b=>!b.ciphertext),'Metadata read decrypted file bodies');
   assert(await restored.restoreHistory(archive.archive,archive.key)===1400&&(await restored.readonlyHistory()).length===1400,'Repeat restore duplicated messages');
   restored.close();checks.push('Multipart archive exceeding 16 MiB restores offline after reopen; missing, reordered and modified parts rejected atomically');
   const active=(await client.store.legacyManifest('chat')).active;
   const tx=client.store.db.transaction('legacy','readwrite');tx.objectStore('legacy').delete(`alice:chat:${active.id}:blob:shared-file`);
   await new Promise((r,j)=>{tx.oncomplete=r;tx.onabort=j});
   await reject(()=>client.migrateLegacyPaged('chat',fetchFile));
   checks.push('Missing saved file is detected before declaring an existing migration complete');
   client.close();return checks;
  });
  console.log(JSON.stringify({passed:checks.length,checks},null,2));
 }finally{await browser.close();await new Promise(r=>server.close(r));}
})().catch(e=>{console.error(e);process.exitCode=1});
