// This is an application format inside authenticated MLS plaintext, never relay JSON.
export const MAX_ATTACHMENT_BYTES = 8 * 1024 * 1024;
export const safeId = value => typeof value === 'string' && /^[a-zA-Z0-9-]{1,128}$/.test(value);
export const toBase64 = bytes => {
  let text = ''; for(let i=0;i<bytes.length;i+=16384) text+=String.fromCharCode(...bytes.subarray(i,i+16384));
  return btoa(text);
};
export const fromBase64 = text => Uint8Array.from(atob(text), c=>c.charCodeAt(0));
export const digest = async bytes => [...new Uint8Array(await crypto.subtle.digest('SHA-256',bytes))].map(b=>b.toString(16).padStart(2,'0')).join('');
export function validateAttachment(a) {
  if(!a || !safeId(a.id) || typeof a.fileName!=='string' || !a.fileName.length || a.fileName.length>255 || /[\x00-\x1f/\\]/.test(a.fileName) ||
    typeof a.mimeType!=='string' || !/^[a-z0-9.+-]+\/[a-z0-9.+-]+$/.test(a.mimeType) || a.mimeType.length>127 ||
    !Number.isSafeInteger(a.sizeBytes) || a.sizeBytes<1 || a.sizeBytes>MAX_ATTACHMENT_BYTES ||
    !/^[0-9a-f]{64}$/.test(a.cipherHash) || !/^[0-9a-f]{64}$/.test(a.contentHash)) throw Error('Некорректное защищённое вложение');
  for(const [key,length] of [['key',32],['nonce',12]]) {
    if(typeof a[key]!=='string' || a[key].length>64) throw Error('Некорректный ключ вложения');
    const bytes=fromBase64(a[key]); if(bytes.length!==length || toBase64(bytes)!==a[key]) throw Error('Некорректный ключ вложения');
  }
  return a;
}
export function validateMessage(m) {
  if(!m || m.version!==1 || !safeId(m.id) || !['text','media'].includes(m.kind) || typeof m.body!=='string' || m.body.length>16000 ||
    typeof m.createdAt!=='string' || !Number.isFinite(Date.parse(m.createdAt)) || (m.replyToId!=null && (typeof m.replyToId!=='string' || m.replyToId.length>300))) throw Error('Некорректное защищённое сообщение');
  if(m.kind==='media') {
    if(!Array.isArray(m.attachments) || !m.attachments.length || m.attachments.length>20) throw Error('Некорректный список вложений');
    m.attachments.forEach(validateAttachment);
    if(new Set(m.attachments.map(a=>a.id)).size!==m.attachments.length)throw Error('Повтор идентификатора вложения');
  } else if(!m.body.trim() || m.attachments?.length) throw Error('Некорректный текст');
  return m;
}
export function mediaType(attachments) {
  const types=attachments.map(a=>a.mimeType.startsWith('image/')?'IMAGE':a.mimeType.startsWith('video/')?'VIDEO':a.mimeType.startsWith('audio/')?'VOICE':'FILE');
  return types.length ? (types.every(t=>t===types[0])?types[0]:'FILE') : 'TEXT';
}
