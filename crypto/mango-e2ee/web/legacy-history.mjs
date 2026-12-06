import {safeId,MAX_ATTACHMENT_BYTES,digest,toBase64,fromBase64,validateMessage} from './message-envelope.mjs';
import {boundedRecovery,decryptRecoveryBlob,recoveryReferences} from './recovery-payload.mjs';
const encoder=new TextEncoder();

export async function readLegacySnapshot(response,account,group) {
 if(!response||typeof response.content!=='string'||encoder.encode(response.content).length>9*1024*1024||
    !/^[0-9a-f]{64}$/.test(response.sha256)||await digest(encoder.encode(response.content))!==response.sha256)throw Error('Повреждён снимок старой истории');
 const data=JSON.parse(response.content);
 if(data.version!==1||data.accountId!==account||data.groupId!==group||!Array.isArray(data.messages)||data.messages.length!==response.messages||
    !data.attachmentHashes||Object.keys(data.attachmentHashes).length!==response.files)throw Error('Снимок другого аккаунта, чата или неполной истории');
 const ids=new Set(),files=new Set();let seq=0;
 for(const m of data.messages){
  if(!safeId(m.id)||ids.has(m.id)||m.conversationId!==group||!safeId(m.senderId)||!Number.isSafeInteger(m.seq)||m.seq<=seq||
     typeof m.createdAt!=='string'||!Number.isFinite(Date.parse(m.createdAt))||!Array.isArray(m.attachments))throw Error('Некорректный порядок или автор старой истории');
  ids.add(m.id);seq=m.seq;
  for(const f of m.attachments){if(!safeId(f.id)||!/^[0-9a-f]{64}$/.test(data.attachmentHashes[f.id]))throw Error('Нет контрольной суммы вложения');files.add(f.id);}
 }
 if(files.size!==response.files)throw Error('Не совпало количество файлов');
 return data;
}

// Legacy authorship was asserted by the old server, not authenticated by MLS.
// Preserve the exact old DTO (edits, deletions, replies, reactions, system events)
// inside the encrypted archive and label its provenance explicitly.
export async function migrateLegacy(client,group,fetchFile) {
 if(!safeId(group)||typeof fetchFile!=='function')throw Error('Некорректный перенос истории');
 return client.relay.locked(async()=>{
  const identity=await client.relay.identity(),path=`/e2ee/conversations/${group}/legacy-snapshot?deviceId=${identity.device_id}`;
  const source=await client.call(path),data=await readLegacySnapshot(source,client.store.accountId,group);
  const prior=await client.store.recoverySnapshot();
  const saved=prior.records.filter(r=>r.group_id===group&&JSON.parse(r.content).origin==='legacy-import');
  if(saved.length){
   if(saved.length!==source.messages||saved.some(r=>JSON.parse(r.content).sourceDigest!==source.sha256))throw Error('Исходная история изменилась после переноса. Сохранённая копия оставлена без изменений');
   for(const [binding,ref] of recoveryReferences(saved)){
    const plain=await decryptRecoveryBlob(client.crypto.bind(client),ref,prior.blobs.find(b=>b.groupId+':'+b.id===binding));plain.fill(0);
   }
   return {messages:saved.length,files:source.files,sha256:source.sha256,alreadyImported:true};
  }
  const records=[],blobs=[],descriptors=new Map();
  for(const original of data.messages){
   const attachments=[];
   for(const file of original.attachments){
    let descriptor=descriptors.get(file.id);
    if(!descriptor){
     if(!Number.isSafeInteger(file.sizeBytes)||file.sizeBytes<1||file.sizeBytes>MAX_ATTACHMENT_BYTES)throw Error('Вложение старой истории превышает предел 8 МБ. Исходники сохранены');
     const bytes=await fetchFile(file);
     try{
      if(!(bytes instanceof Uint8Array)||bytes.length!==file.sizeBytes||await digest(bytes)!==data.attachmentHashes[file.id])throw Error('Не прошла проверка старого вложения: '+file.fileName);
      const encrypted=client.crypto('attachment_encrypt',{group_id:group,attachment_id:file.id,plaintext:toBase64(bytes)});
      descriptor={...file,key:encrypted.key,nonce:encrypted.nonce,contentHash:data.attachmentHashes[file.id],cipherHash:await digest(fromBase64(encrypted.ciphertext))};
      descriptors.set(file.id,descriptor);blobs.push({groupId:group,id:file.id,ciphertext:encrypted.ciphertext});
     }finally{bytes.fill(0);}
    }else if(descriptor.sizeBytes!==file.sizeBytes||descriptor.fileName!==file.fileName||descriptor.mimeType!==file.mimeType)throw Error('Несовпадающие описания старого вложения');
    attachments.push(descriptor);
   }
   const body=original.deletedAt?'Сообщение удалено':original.body||(original.type==='SYSTEM'?'Системное событие':attachments.length?'':'Сообщение без текста');
   const message=validateMessage({version:1,id:original.id,kind:attachments.length?'media':'text',body,createdAt:original.createdAt,replyToId:original.replyTo?.messageId||null,...(attachments.length?{attachments}:{})});
   records.push({id:'legacy-'+original.id,group_id:group,content:JSON.stringify({kind:'message',origin:'legacy-import',sourceDigest:source.sha256,
    legacy:original,sender:{account_id:original.senderId,device_id:'legacy-history'},plaintext:toBase64(encoder.encode(JSON.stringify(message)))})});
   boundedRecovery({version:2,account_id:client.store.accountId,records:[...prior.records,...records],blobs:[...prior.blobs,...blobs]});
  }
  // Detect edits/deletions while downloading files. A failed check publishes no
  // partial history and never marks the old server copy safe to delete.
  const final=await client.call(path);await readLegacySnapshot(final,client.store.accountId,group);
  if(final.sha256!==source.sha256)throw Error('История изменилась во время переноса. Повторите; исходники сохранены');
  const bytes=boundedRecovery({version:2,account_id:client.store.accountId,records,blobs});
  try{
   const archiveId=crypto.randomUUID(),key=client.crypto('recovery_key',{}).key;
   const encrypted=client.crypto('history_encrypt',{account_id:client.store.accountId,archive_id:archiveId,key,plaintext:toBase64(bytes)});
   // Restore goes through the same authentication, file validation and atomic
   // storage boundary used on a second device, without restoring sending keys.
   await client.restoreHistory(JSON.stringify({format:'mango-history-v2',accountId:client.store.accountId,archiveId,...encrypted}),key);
  }finally{bytes.fill(0);}
  return {messages:records.length,files:blobs.length,sha256:source.sha256,alreadyImported:false};
 });
}
