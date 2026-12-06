import {safeId,validateMessage,fromBase64,digest} from './message-envelope.mjs';

export const MAX_RECOVERY_BYTES=16*1024*1024;
const decode=new TextDecoder('utf-8',{fatal:true});
const canonical=v=>JSON.stringify(v,(_k,x)=>x&&typeof x==='object'&&!Array.isArray(x)?Object.fromEntries(Object.keys(x).sort().map(k=>[k,x[k]])):x);
export function mergeRecoveryRecords(...lists) {
 const rows=new Map();
 for(const list of lists){
  if(!Array.isArray(list)||list.length>100000)throw Error('Некорректный список истории');
  for(const row of list){
   if(!row||!safeId(row.id)||!safeId(row.group_id)||typeof row.content!=='string')throw Error('Некорректная запись истории');
   const c=JSON.parse(row.content);
   if(c.kind!=='message'||!safeId(c.sender?.account_id)||!safeId(c.sender?.device_id))throw Error('Некорректный автор сообщения');
   validateMessage(JSON.parse(decode.decode(fromBase64(c.plaintext))));
   const key=row.group_id+':'+row.id,prior=rows.get(key);
   if(prior&&canonical(JSON.parse(prior.content))!==canonical(c))throw Error('Архив содержит изменённую запись с прежним идентификатором');
   rows.set(key,row);
  }
 }
 if(rows.size>100000)throw Error('Слишком много записей в архиве');
 return [...rows.values()];
}
export function recoveryReferences(records) {
 const refs=new Map();
 for(const row of records){const c=JSON.parse(row.content),m=validateMessage(JSON.parse(decode.decode(fromBase64(c.plaintext))));
  for(const d of m.attachments||[]){const key=row.group_id+':'+d.id,prior=refs.get(key);
   if(prior&&canonical(prior.descriptor)!==canonical(d))throw Error('Несовпадающие ключи одного вложения');
   refs.set(key,{groupId:row.group_id,descriptor:d});
  }
 }
 return refs;
}
export async function decryptRecoveryBlob(cryptoFn,ref,blob) {
 const d=ref.descriptor;
 if(!blob||blob.groupId!==ref.groupId||blob.id!==d.id||typeof blob.ciphertext!=='string'||blob.ciphertext.length>11_184_840)throw Error('В архиве отсутствует вложение: '+d.fileName);
 const cipher=fromBase64(blob.ciphertext);
 if(cipher.length!==d.sizeBytes+16||await digest(cipher)!==d.cipherHash)throw Error('Повреждено вложение: '+d.fileName);
 const out=cryptoFn('attachment_decrypt',{group_id:ref.groupId,attachment_id:d.id,key:d.key,nonce:d.nonce,ciphertext:blob.ciphertext});
 const plain=fromBase64(out.plaintext);
 if(plain.length!==d.sizeBytes||await digest(plain)!==d.contentHash){plain.fill(0);throw Error('Не прошла проверка вложения: '+d.fileName);}
 return plain;
}
export function mergeRecoveryBlobs(records,...lists) {
 const refs=recoveryReferences(records),result=new Map();
 for(const list of lists){
  if(!Array.isArray(list)||list.length>100000)throw Error('Некорректный список вложений');
  for(const blob of list){
   if(!blob||!safeId(blob.groupId)||!safeId(blob.id)||typeof blob.ciphertext!=='string'||blob.ciphertext.length>11_184_840)throw Error('Некорректное вложение архива');
   const key=blob.groupId+':'+blob.id,prior=result.get(key);
   if(!refs.has(key)||(prior&&prior.ciphertext!==blob.ciphertext))throw Error('Вложение не соответствует истории');
   result.set(key,blob);
  }
 }
 return [...result.values()];
}
export function boundedRecovery(payload) {
 const bytes=new TextEncoder().encode(JSON.stringify(payload));
 if(bytes.length>MAX_RECOVERY_BYTES)throw Error('Полная копия превышает 16 МБ. Архив не создан; сообщения и файлы сохранены на устройстве.');
 return bytes;
}
