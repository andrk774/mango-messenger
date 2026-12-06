import {safeId,MAX_ATTACHMENT_BYTES,digest,toBase64,fromBase64,validateMessage} from './message-envelope.mjs';
const encoder=new TextEncoder();

export async function validateLegacyPage(response,account,group,after,revision=null) {
 if(!response||typeof response.content!=='string'||encoder.encode(response.content).length>2*1024*1024||
    !/^[0-9a-f]{64}$/.test(response.sha256)||await digest(encoder.encode(response.content))!==response.sha256)throw Error('Повреждена часть старой истории');
 const page=JSON.parse(response.content);
 if(page.version!==2||page.accountId!==account||page.groupId!==group||page.afterSeq!==after||
    typeof page.revision!=='string'||!/^\d{1,19}$/.test(page.revision)||(revision!==null&&page.revision!==revision)||
    !Number.isSafeInteger(page.nextSeq)||page.nextSeq<after||!Number.isSafeInteger(page.total)||page.total<0||page.total>100000||
    typeof page.complete!=='boolean'||!Array.isArray(page.messages)||page.messages.length>100||page.messages.length!==response.messages||
    !page.attachmentHashes||Object.keys(page.attachmentHashes).length!==response.files)throw Error('Часть истории относится к другому снимку');
 let seq=after;const ids=new Set(),files=new Set();
 for(const m of page.messages) {
  if(!safeId(m.id)||ids.has(m.id)||m.conversationId!==group||!safeId(m.senderId)||!Number.isSafeInteger(m.seq)||m.seq<=seq||
     typeof m.createdAt!=='string'||!Number.isFinite(Date.parse(m.createdAt))||!Array.isArray(m.attachments))throw Error('Неверный порядок старой истории');
  seq=m.seq;ids.add(m.id);
  for(const f of m.attachments){if(!safeId(f.id)||!/^[0-9a-f]{64}$/.test(page.attachmentHashes[f.id]))throw Error('Нет контрольной суммы файла');files.add(f.id);}
 }
 if(seq!==page.nextSeq||(!page.complete&&seq===after)||files.size!==response.files)throw Error('Часть истории неполна');
 return page;
}

/** Only complete, revision-consistent runs become visible. Each verified page is
 * committed locally with its cursor; closing the app resumes at that cursor.
 * A changed server revision starts a new run without replacing the last complete
 * reading copy. Neither migration nor recovery grants a sending key. */
export async function migrateLegacyPages(client,group,fetchFile) {
 if(!safeId(group)||typeof fetchFile!=='function')throw Error('Некорректный перенос истории');
 return client.relay.locked(async()=>{
  const identity=await client.relay.identity(),base=`/e2ee/conversations/${group}/legacy-page?deviceId=${identity.device_id}`;
  const fetch=async(after,revision=null)=>{
   const result=await client.call(base+`&after=${after}`+(revision===null?'':'&revision='+revision));
   return {result,page:await validateLegacyPage(result,client.store.accountId,group,after,revision)};
  };
  const first=await fetch(0),stored=await client.store.legacyManifest(group);
  if(stored?.active?.revision===first.page.revision) {
   await client.store.verifyLegacyRun(group,stored.active);
   return {messages:stored.active.messages,files:stored.active.files,sha256:stored.active.digest,alreadyImported:true};
  }
  let run=stored?.pending?.revision===first.page.revision?stored.pending:
   {id:crypto.randomUUID(),revision:first.page.revision,cursor:0,pages:0,messages:0,files:0,total:first.page.total,digest:'0'.repeat(64)};
  if(run.total!==first.page.total)throw Error('Размер снимка изменился без смены версии');
  // Verify previously committed pages before trusting a resumable cursor.
  if(run.pages)await client.store.verifyLegacyRun(group,run);
  while(true) {
   const {result,page}=run.cursor===0?first:await fetch(run.cursor,run.revision);
   if(page.total!==run.total)throw Error('Снимок истории изменился');
   const records=[],blobs=[],descriptors=new Map();
   for(const original of page.messages) {
    const attachments=[];
    for(const file of original.attachments) {
     let descriptor=descriptors.get(file.id);
     if(!descriptor)descriptor=(await client.store.legacyValue(`${group}:${run.id}:blob:${file.id}`))?.descriptor;
     if(!descriptor) {
      if(!Number.isSafeInteger(file.sizeBytes)||file.sizeBytes<1||file.sizeBytes>MAX_ATTACHMENT_BYTES)throw Error('Вложение больше 8 МБ требует переноса по частям. Прогресс сохранён, исходник не удалён');
      const bytes=await fetchFile(file);
      try {
       if(!(bytes instanceof Uint8Array)||bytes.length!==file.sizeBytes||await digest(bytes)!==page.attachmentHashes[file.id])throw Error('Не прошла проверка старого вложения');
       const encrypted=client.crypto('attachment_encrypt',{group_id:group,attachment_id:file.id,plaintext:toBase64(bytes)});
       descriptor={...file,key:encrypted.key,nonce:encrypted.nonce,contentHash:page.attachmentHashes[file.id],cipherHash:await digest(fromBase64(encrypted.ciphertext))};
       blobs.push({groupId:group,id:file.id,ciphertext:encrypted.ciphertext,descriptor});
      }finally {if(bytes instanceof Uint8Array)bytes.fill(0);}
     }else if(descriptor.sizeBytes!==file.sizeBytes||descriptor.fileName!==file.fileName||descriptor.mimeType!==file.mimeType||descriptor.contentHash!==page.attachmentHashes[file.id])throw Error('Несовпадающие описания старого вложения');
     descriptors.set(file.id,descriptor);
     attachments.push(descriptor);
    }
    const body=original.deletedAt?'Сообщение удалено':original.body||(original.type==='SYSTEM'?'Системное событие':attachments.length?'':'Сообщение без текста');
    const message=validateMessage({version:1,id:original.id,kind:attachments.length?'media':'text',body,createdAt:original.createdAt,replyToId:original.replyTo?.messageId||null,...(attachments.length?{attachments}:{})});
    records.push({id:'legacy-'+original.id,group_id:group,content:JSON.stringify({kind:'message',origin:'legacy-import',sourceDigest:result.sha256,sourceRevision:run.revision,
     legacy:original,sender:{account_id:original.senderId,device_id:'legacy-history'},plaintext:toBase64(encoder.encode(JSON.stringify(message)))})});
   }
   const next={...run,cursor:page.nextSeq,pages:run.pages+1,messages:run.messages+records.length,files:run.files+blobs.length,
    digest:await digest(encoder.encode(run.digest+result.sha256))};
   if(next.messages>next.total)throw Error('Повтор записей в снимке истории');
   // Recheck the source after downloading attachments, before publishing progress.
   if(page.complete)await fetch(page.nextSeq,run.revision);
   if(page.complete&&next.messages!==next.total)throw Error('Перенос содержит не всю историю');
   await client.store.commitLegacyPage(group,run,next,{records,blobs,sourceHash:result.sha256},page.complete);
   run=next;
   if(page.complete)return {messages:run.messages,files:run.files,sha256:run.digest,alreadyImported:false};
  }
 });
}
