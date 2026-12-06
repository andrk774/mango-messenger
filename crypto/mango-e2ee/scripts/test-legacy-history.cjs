// Real WASM and IndexedDB; synthetic legacy records and files only.
const {chromium}=require(process.env.PLAYWRIGHT_MODULE||'playwright');
const http=require('node:http'),fs=require('node:fs/promises'),path=require('node:path');
const root=path.resolve(__dirname,'..');
const server=http.createServer(async(req,res)=>{
 if(req.url==='/'){res.end('<!doctype html><title>Legacy migration acceptance</title>');return;}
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
   const {digest}=await import('/web/message-envelope.mjs');
   const assert=(v,m)=>{if(!v)throw Error(m);};
   const reject=async f=>{try{await f();}catch{return;}throw Error('Expected rejection');};
   const bytes=new TextEncoder().encode('synthetic file with a known checksum');
   const file={id:'legacy-file',fileName:'fixture.txt',mimeType:'text/plain',sizeBytes:bytes.length};
   const messages=[
    {id:'first',conversationId:'chat',senderId:'bob',seq:1,createdAt:'2026-12-05T00:00:00Z',body:'edited synthetic text',editedAt:'2026-12-05T00:00:01Z',attachments:[],reactions:[{emoji:'like',count:1}]},
    {id:'second',conversationId:'chat',senderId:'alice',seq:2,createdAt:'2026-12-05T00:00:02Z',body:'attachment',replyTo:{messageId:'first'},attachments:[file]},
    {id:'deleted',conversationId:'chat',senderId:'alice',seq:3,createdAt:'2026-12-05T00:00:03Z',body:'',deletedAt:'2026-12-05T00:00:04Z',attachments:[]},
    {id:'system',conversationId:'chat',senderId:'alice',seq:4,createdAt:'2026-12-05T00:00:05Z',body:'',type:'SYSTEM',system:{kind:'joined'},attachments:[]}
   ];
   async function snapshot(account='alice',rows=messages){const content=JSON.stringify({version:1,accountId:account,groupId:'chat',messages:rows,attachmentHashes:{[file.id]:await digest(bytes)}});return {content,sha256:await digest(new TextEncoder().encode(content)),messages:rows.length,files:1};}
   const source=await snapshot(),checks=[];
   for(const mode of ['missing','tampered','changed','foreign','quota','success']){
    let requests=0,downloads=0;
    const request=async()=>{
     requests++;
     if(mode==='foreign')return snapshot('bob');
     if(mode==='changed'&&requests>1)return snapshot('alice',messages.map((m,i)=>i?m:{...m,body:'concurrent edit'}));
     return source;
    };
    const client=await EncryptedChatClient.open('alice',request,core.transition,'legacy-'+crypto.randomUUID());await client.store.initialize();
    const stateBefore=JSON.stringify(await client.store.read()),before=JSON.stringify(await client.store.recoverySnapshot());
    const fetchFile=async()=>{downloads++;if(mode==='missing')throw Error('file unavailable');const copy=bytes.slice();if(mode==='tampered')copy[0]^=1;return copy;};
    const original=IDBObjectStore.prototype.put;
    if(mode==='quota')IDBObjectStore.prototype.put=function(){throw Error('quota exhausted');};
    try{
     if(mode==='success'){
      const result=await client.migrateLegacy('chat',fetchFile);assert(result.messages===4&&result.files===1,'Incomplete migration');
      const again=await client.migrateLegacy('chat',fetchFile);assert(again.alreadyImported&&downloads===1,'Retry downloaded or duplicated history');
      const recovered=await client.store.recoverySnapshot();
      assert(recovered.records.length===4&&recovered.blobs.length===1,'Incomplete durable state');
      for(let i=0;i<messages.length;i++)assert(JSON.stringify(JSON.parse(recovered.records[i].content).legacy)===JSON.stringify(messages[i]),'Lost original edit/reply/tombstone/system metadata');
      const exported=await client.exportHistory();
      const restored=await EncryptedChatClient.open('alice',()=>{throw Error('Recovery must be offline');},core.transition,'restored-'+crypto.randomUUID());await restored.store.initialize();
      const fresh=JSON.stringify(await restored.store.read());
      await reject(()=>restored.restoreHistory(exported.archive,restored.crypto('recovery_key',{}).key));
      assert((await restored.store.recoverySnapshot()).records.length===0,'Wrong code changed history');
      assert(await restored.restoreHistory(exported.archive,exported.key)===4,'Restore count');
      assert(JSON.stringify(await restored.store.read())===fresh,'Restored archive changed sending keys');
      const media=await restored.readonlyAttachment('chat',file.id);assert(await digest(new Uint8Array(await media.arrayBuffer()))===await digest(bytes),'File not recoverable offline');
      assert((await restored.readonlyHistory()).every(m=>m.body.startsWith('Импортировано')),'Missing provenance label');
      const visible=await restored.messages('chat');
      assert(visible.length===4&&visible.every(m=>m.historyOrigin==='legacy'),'Legacy history absent from ordinary chat');
      assert(visible[0].editedAt===messages[0].editedAt&&visible[1].replyTo.messageId==='first'&&visible[2].deletedAt,'Lost display metadata');
      const displayedFile=await restored.attachment('chat',file.id);
      assert(await digest(new Uint8Array(await displayedFile.arrayBuffer()))===await digest(bytes),'Chat attachment tried to use network after restore');
      restored.close();checks.push('Exact legacy metadata and verified files survive idempotent migration, encrypted export and offline fresh-device restore');
     }else{
      await reject(()=>client.migrateLegacy('chat',fetchFile));
      assert(JSON.stringify(await client.store.recoverySnapshot())===before,'Failure published partial archive: '+mode);
      checks.push(mode+': no partial archive and originals unchanged');
     }
    }finally{IDBObjectStore.prototype.put=original;}
    assert(JSON.stringify(await client.store.read())===stateBefore,'Migration changed sending ratchet');client.close();
   }
   return checks;
  });console.log(JSON.stringify({passed:checks.length,checks},null,2));
 }finally{await browser.close();await new Promise(r=>server.close(r));}
})().catch(e=>{console.error(e);process.exitCode=1;server.close();});
