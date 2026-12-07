import {safeId,toBase64,fromBase64,digest} from './message-envelope.mjs';
import {MAX_RECOVERY_BYTES} from './recovery-payload.mjs';

export const MAX_ARCHIVE_BYTES=128*1024*1024;
export const MAX_PAYLOAD_BYTES=96*1024*1024;
const encoder=new TextEncoder(),decoder=new TextDecoder('utf-8',{fatal:true});
const bytes=value=>encoder.encode(JSON.stringify(value));
// Individual encrypted parts retain the crypto core's 16 MiB bound.
export function recoveryParts(records,blobs) {
 const parts=[];let batch=[],size=0,total=0;
 const add=value=>{const n=bytes(value).length;if(n>MAX_RECOVERY_BYTES-1024||(total+=n)>MAX_PAYLOAD_BYTES)throw Error('Архив превышает предел 96 МБ данных; исходная история сохранена');parts.push(value);};
 for(const row of records){const n=bytes(row).length;if(batch.length&&(size+n>4*1024*1024||batch.length===100)){add({records:batch,blobs:[]});batch=[];size=0;}batch.push(row);size+=n;}
 if(batch.length)add({records:batch,blobs:[]});
 for(const blob of blobs)add({records:[],blobs:[blob]});
 if(!parts.length)add({records:[],blobs:[]});
 return parts;
}
export async function encodeRecovery(cryptoFn,accountId,archiveId,key,records,blobs) {
 const chunks=recoveryParts(records,blobs);
 const encrypt=(id,value)=>{const plain=bytes(value);try{if(plain.length>MAX_RECOVERY_BYTES)throw Error('Часть архива слишком большая');const plaintext=toBase64(plain),out=cryptoFn('history_encrypt',{account_id:accountId,archive_id:id,key,plaintext});if(cryptoFn('history_decrypt',{account_id:accountId,archive_id:id,key,...out}).plaintext!==plaintext)throw Error('Проверка архива не прошла');return out;}finally{plain.fill(0);}};
 const size=chunks.reduce((n,p)=>n+bytes(p).length,0);
 if(size+1024<=MAX_RECOVERY_BYTES)return JSON.stringify({format:'mango-history-v2',accountId,archiveId,...encrypt(archiveId,{version:2,account_id:accountId,records,blobs})});
 const parts=[],descriptors=[];
 for(let index=0;index<chunks.length;index++){
  const id=`${archiveId}-p-${index}`,part=encrypt(id,{version:3,account_id:accountId,archive_id:archiveId,index,...chunks[index]});
  parts.push(part);descriptors.push({id,nonce:part.nonce,sha256:await digest(fromBase64(part.ciphertext))});
 }
 const manifest=encrypt(archiveId,{version:3,account_id:accountId,archive_id:archiveId,parts:descriptors,messages:records.length,files:blobs.length});
 const result=JSON.stringify({format:'mango-history-v3',accountId,archiveId,manifest,parts});
 if(encoder.encode(result).length>MAX_ARCHIVE_BYTES)throw Error('Архив превышает 128 МБ');
 return result;
}
export async function decodeRecovery(cryptoFn,accountId,text,key) {
 if(typeof text!=='string'||text.length>MAX_ARCHIVE_BYTES||encoder.encode(text).length>MAX_ARCHIVE_BYTES)throw Error('Архив слишком большой');
 const outer=JSON.parse(text);
 if(outer.accountId!==accountId||!safeId(outer.archiveId)||!['mango-history-v1','mango-history-v2','mango-history-v3'].includes(outer.format))throw Error('Архив другого аккаунта или неизвестного формата');
 let total=0;
 const decrypt=(id,part)=>{if(!part||typeof part.ciphertext!=='string'||part.ciphertext.length>23_000_000)throw Error('Повреждена часть архива');const out=cryptoFn('history_decrypt',{account_id:accountId,archive_id:id,key,nonce:part.nonce,ciphertext:part.ciphertext}),plain=fromBase64(out.plaintext);try{if(plain.length>MAX_RECOVERY_BYTES||(total+=plain.length)>MAX_PAYLOAD_BYTES)throw Error('Архив превышает предел данных');return JSON.parse(decoder.decode(plain));}finally{plain.fill(0);}};
 if(outer.format!=='mango-history-v3'){
  const payload=decrypt(outer.archiveId,outer),version=outer.format==='mango-history-v2'?2:1;
  if(payload.version!==version||payload.account_id!==accountId)throw Error('Неверный владелец архива');
  return {records:payload.records,blobs:version===2?payload.blobs:[],complete:version===2};
 }
 const manifest=decrypt(outer.archiveId,outer.manifest);
 if(manifest.version!==3||manifest.account_id!==accountId||manifest.archive_id!==outer.archiveId||!Array.isArray(manifest.parts)||manifest.parts.length<1||manifest.parts.length>8192||!Array.isArray(outer.parts)||outer.parts.length!==manifest.parts.length)throw Error('Неполный архив');
 const records=[],blobs=[];
 for(let index=0;index<manifest.parts.length;index++){
  const d=manifest.parts[index],part=outer.parts[index],id=`${outer.archiveId}-p-${index}`;
  if(d.id!==id||d.nonce!==part?.nonce||typeof part?.ciphertext!=='string'||part.ciphertext.length>23_000_000||await digest(fromBase64(part.ciphertext))!==d.sha256)throw Error('Нарушен состав или порядок частей архива');
  const payload=decrypt(id,part);
  if(payload.version!==3||payload.account_id!==accountId||payload.archive_id!==outer.archiveId||payload.index!==index||!Array.isArray(payload.records)||!Array.isArray(payload.blobs)||payload.records.length>100||payload.blobs.length>1)throw Error('Неверная часть архива');
  records.push(...payload.records);blobs.push(...payload.blobs);
  if(records.length>100000||blobs.length>100000)throw Error('Слишком много записей');
 }
 if(records.length!==manifest.messages||blobs.length!==manifest.files)throw Error('Не совпадает размер архива');
 return {records,blobs,complete:true};
}
