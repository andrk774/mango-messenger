import {MlsStore} from './durable-store.mjs';
import {MlsRelaySession} from './relay-session.mjs';
import {MAX_ATTACHMENT_BYTES, validateMessage, mediaType, digest} from './message-envelope.mjs';
import {mergeRecoveryRecords,recoveryReferences,mergeRecoveryBlobs,decryptRecoveryBlob,boundedRecovery} from './recovery-payload.mjs';
import {migrateLegacy} from './legacy-history.mjs';
import {migrateLegacyPages} from './legacy-pages.mjs';
import {encodeRecovery,decodeRecovery,recoveryParts,MAX_PAYLOAD_BYTES} from './recovery-parts.mjs';

const encoder = new TextEncoder(), decoder = new TextDecoder('utf-8', {fatal: true});
export const toBase64 = bytes => {
  let text = '';for (let i=0;i<bytes.length;i+=16384) text += String.fromCharCode(...bytes.subarray(i,i+16384));
  return btoa(text);
};
export const fromBase64 = text => Uint8Array.from(atob(text), c => c.charCodeAt(0));
const id = value => typeof value === 'string' && /^[a-zA-Z0-9-]{1,128}$/.test(value);

/** Client orchestrator shared by the existing web chat and isolated acceptance tests.
 * request(account,path,body,method) is account-bound; all private material stays here.
 */
export class EncryptedChatClient {
  static async open(account, request, transition, databaseName) {
    const store = await MlsStore.open(account, transition, databaseName);
    return new EncryptedChatClient(store, request, transition);
  }
  constructor(store, request, transition) {
    this.store=store;this.rawRequest=request;this.transition=transition;
    this.request=async(account,path,body,method)=>{
      try {return await request(account,path,body,method);}
      catch(error) {
        if(error.status!==403 || error.code!=='E2EE_SESSION_BINDING_REQUIRED')throw error;
        await this.bindSession();
        return request(account,path,body,method); // One exact retry; never bypass a denied device.
      }
    };
    this.relay=new MlsRelaySession(store,this.request);
  }
  async call(path, body, method) {return this.request(this.store.accountId,path,body,method || (body===undefined?'GET':'POST'));}
  crypto(command,args) {
    const result=JSON.parse(this.transition(JSON.stringify({state:null,command,args})));
    if(!result.ok) throw Error(result.error);return result.output;
  }
  async bindSession() {
    if(this.binding)return this.binding;
    this.binding=(async()=>{
    const identity=(await this.store.read()).state?.identity;
    if(!identity)throw Error('Сначала настройте ключи этого устройства');
    const raw=(path,body)=>this.rawRequest(this.store.accountId,path,body,body===undefined?'GET':'POST');
    for(let attempt=0;attempt<2;attempt++) {
      const challenge=await raw('/e2ee/session-challenge');
      const proof=await this.store.apply('session_proof',{session_id:challenge.sessionId,challenge:challenge.challenge});
      try {
        const registered=await raw('/e2ee/devices',{deviceId:identity.device_id,signingKey:identity.signing_key,...challenge,signature:proof.signature});
        if(registered.accountId!==identity.account_id||registered.deviceId!==identity.device_id||registered.signingKey!==identity.signing_key)throw Error('Неверный ответ привязки устройства');
        break;
      } catch(error) {if(attempt || error.status!==409)throw error;}
    }
    return identity;
    })();
    try{return await this.binding;}finally{this.binding=null;}
  }
  async enroll() {
    const identity=await this.store.initialize();
    await this.bindSession();
    let pending=await this.store.setting('published-key-package');
    for(let attempt=0;attempt<3;attempt++) {
      if(!pending) {
        const key=await this.store.apply('key_package',{});
        pending={id:crypto.randomUUID(),keyPackage:key.key_package};
        await this.store.setting('published-key-package',pending);
      }
      const published=await this.call(`/e2ee/devices/${identity.device_id}/packages`,pending);
      if(published.id!==pending.id||published.deviceId!==identity.device_id||published.keyPackage!==pending.keyPackage)throw Error('Неверный ответ регистрации ключа');
      if(published.available!==false)return identity;
      pending=null;
    }
    throw Error('Не удалось подготовить свободный пакет ключей');
  }

  async verificationCard() {
    await this.store.initialize();
    const result=await this.store.apply('identity',{});
    return JSON.stringify({version:1,identity:result.identity,fingerprint:result.fingerprint},null,2);
  }
  async confirmDevice(card, confirmedFingerprint) {
    const parsed=JSON.parse(card);
    if(parsed.version!==1 || parsed.fingerprint!==confirmedFingerprint || !/^[0-9a-f]{64}$/.test(confirmedFingerprint)) throw Error('Отпечаток устройства не совпадает');
    await this.store.apply('trust_device',{identity:parsed.identity,confirmed_fingerprint:confirmedFingerprint});
  }
  async status(group) {
    if(!id(group)) throw Error('Некорректный чат');
    const identity=(await this.store.read()).state?.identity;
    if(!identity) throw Error('Сначала настройте ключи этого устройства');
    const state=await this.call(`/e2ee/conversations/${group}/status?deviceId=${identity.device_id}`);
    if(typeof state.active!=='boolean' || typeof state.included!=='boolean') throw Error('Некорректный статус защиты');
    const pinned=await this.store.setting('protected-'+group);
    if(pinned && !state.active) throw Error('Сервер предложил отключить защиту. Отправка остановлена');
    if(state.active && !pinned) await this.store.setting('protected-'+group,true);
    return state;
  }
  async localGroup(group) {return Boolean((await this.store.read()).state?.groups.includes(group));}
  async activate(group, accounts) {
    await this.enroll();
    return this.relay.locked(async()=>{
      const state=(await this.store.read()).state, identity=state.identity;
      const devices=(await this.call(`/e2ee/conversations/${group}/devices`)).items;
      if(!Array.isArray(devices)||!devices.length) throw Error('Устройства участников не найдены');
      if(!Array.isArray(accounts)||!accounts.length||devices.some(d=>!accounts.includes(d.accountId)))throw Error('Список устройств не совпадает с участниками чата');
      for(const account of accounts) if(!devices.some(d=>d.accountId===account)) throw Error('Каждый участник должен сначала настроить ключи на своём устройстве');
      for(const d of devices) {
        const trusted=state.trusted[d.deviceId];
        if(!trusted||trusted.account_id!==d.accountId||trusted.signing_key!==d.signingKey) throw Error('Сначала сверьте и подтвердите ключи всех устройств участников');
      }
      const status=await this.status(group);
      if(status.active) {
        if(!status.included)throw Error('Администратор должен добавить подтверждённое устройство');
        await this.relay.flushLocked();await this.relay.pullLocked(group);
        return; // Existing groups never silently re-admit a previously removed device.
      } else if(!state.groups.includes(group)) await this.store.apply('create',{group_id:group});
      const info=await this.store.apply('group_info',{group_id:group}), planName='enroll-'+group;
      if(!info.commit_pending) {
        const added=new Set(info.members.map(d=>d.device_id)), missing=devices.filter(d=>!added.has(d.deviceId));
        if(missing.length) {
          let plan=await this.store.setting(planName);
          if(!plan){plan={id:crypto.randomUUID()};await this.store.setting(planName,plan);}
          const packages=[];
          for(const d of missing) {
            const pkg=await this.call(`/e2ee/conversations/${group}/packages/${d.deviceId}/claim?deviceId=${identity.device_id}&operationId=${plan.id}`,{});
            if(pkg.deviceId!==d.deviceId)throw Error('Пакет принадлежит другому устройству');
            packages.push(pkg.keyPackage);
          }
          await this.store.apply('add',{group_id:group,key_packages:packages,expected_devices:missing.map(d=>d.deviceId)},{outboxId:plan.id});
        }
      }
      await this.store.setting('protected-'+group,true);
      await this.call(`/e2ee/conversations/${group}/bootstrap`,{deviceId:identity.device_id});
      await this.relay.flushLocked();await this.store.setting(planName,null);
    });
  }
  async groupDevices(group) {return this.store.apply('group_info',{group_id:group});}
  async migrateLegacy(group,fetchFile) {return migrateLegacy(this,group,fetchFile);}
  async migrateLegacyPaged(group,fetchFile) {return migrateLegacyPages(this,group,fetchFile);}
  async accountDevices() {return (await this.call('/e2ee/devices')).items;}
  async revokeDevice(deviceId) {
    if(!id(deviceId))throw Error('Некорректное устройство');
    const identity=await this.relay.identity();
    if(deviceId===identity.device_id)throw Error('Отзовите это устройство с другого устройства аккаунта');
    const result=await this.call(`/e2ee/devices/${deviceId}/revoke`,{deviceId:identity.device_id});
    if(result.deviceId!==deviceId||result.revoked!==true||!Array.isArray(result.pendingGroups))throw Error('Отзыв устройства не подтверждён');
    // The server immediately blocks this device and freezes affected groups.
    // Only the authenticated MLS controller may perform the subsequent rotation.
    for(const group of result.pendingGroups) {
      if(!await this.localGroup(group))continue;
      const info=await this.groupDevices(group);
      if(!info.can_manage)continue;
      try{await this.changeDevice(group,deviceId,true);}catch{ /* Durable intent and frozen status remain visible. */ }
    }
    const current=(await this.accountDevices()).find(d=>d.deviceId===deviceId);
    if(!current?.revoked)throw Error('Не удалось подтвердить отзыв устройства');
    return current;
  }
  async finishRevocations(group) {
    const status=await this.status(group);
    for(const device of status.revokedDeviceIds||[])await this.changeDevice(group,device,true);
  }
  async changeDevice(group,deviceId,remove=false) {
    if(!id(group)||!id(deviceId))throw Error('Некорректное устройство');
    return this.relay.locked(async()=>{
      // A blocked application outbox must not prevent the key rotation that
      // unblocks it. Existing membership intents are reconciled first.
      await this.relay.flushLocked(true);await this.relay.pullLocked(group);
      const state=(await this.store.read()).state,identity=state.identity;
      const info=await this.groupDevices(group);
      if(!info.can_manage)throw Error('Изменять устройства может управляющий защитой этого чата');
      const contains=info.members.some(d=>d.device_id===deviceId);
      if(remove?!contains:contains)return;
      if(deviceId===identity.device_id)throw Error('Удалите это устройство с другого подтверждённого устройства');
      const name=(remove?'remove-':'add-')+group+'-'+deviceId;
      let plan=await this.store.setting(name);if(!plan){plan={id:crypto.randomUUID()};await this.store.setting(name,plan);}
      if(remove)await this.store.apply('remove',{group_id:group,device_id:deviceId},{outboxId:plan.id});
      else {
        const device=(await this.call(`/e2ee/conversations/${group}/devices`)).items.find(d=>d.deviceId===deviceId),trusted=state.trusted[deviceId];
        if(!device||!trusted||device.accountId!==trusted.account_id||device.signingKey!==trusted.signing_key)throw Error('Сначала сверьте ключ этого устройства');
        const pkg=await this.call(`/e2ee/conversations/${group}/packages/${deviceId}/claim?deviceId=${identity.device_id}&operationId=${plan.id}`,{});
        if(pkg.deviceId!==deviceId)throw Error('Пакет другого устройства');
        await this.store.apply('add',{group_id:group,key_packages:[pkg.keyPackage],expected_devices:[deviceId]},{outboxId:plan.id});
      }
      await this.relay.flushLocked();await this.store.setting(name,null);
    });
  }
  async setControllers(group, controller, backups) {
    if(!id(group)||!id(controller)||!Array.isArray(backups)||backups.length>8||backups.some(a=>!id(a))||new Set([controller,...backups]).size!==backups.length+1)throw Error('Выберите основного и до восьми разных резервных управляющих');
    return this.relay.locked(async()=>{
      await this.relay.flushLocked(true);await this.relay.pullLocked(group);
      const info=await this.groupDevices(group);
      if(!info.can_manage)throw Error('Назначать управляющих может только действующий управляющий защитой');
      const directory=(await this.call(`/e2ee/conversations/${group}/devices`)).items;
      for(const account of [controller,...backups]) {
        if(!info.members.some(d=>d.account_id===account) || !directory.some(d=>d.accountId===account&&d.canManage===true))throw Error('Управляющий должен быть участником защищённого чата с правами администратора');
      }
      const policy={version:2,controller,...(backups.length?{recovery_controllers:[...backups].sort()}:{})};
      if(JSON.stringify(info.policy)===JSON.stringify(policy))return;
      const operation=crypto.randomUUID();
      await this.store.apply('set_controllers',{group_id:group,expected_policy:info.policy,policy},{outboxId:operation});
      await this.relay.flushLocked(true);
      if((await this.store.history(operation))?.policy_conflict)throw Error('Другой управляющий уже изменил права. Обновите список и повторите выбор');
    });
  }
  async sync(group) {
    const state=await this.status(group);
    if(!state.active) throw Error('Сквозное шифрование этого чата ещё не настроено');
    if(!state.included) throw Error('Администратор чата должен добавить подтверждённое устройство');
    if(state.revokedDeviceIds?.length)throw Error('Отправка приостановлена: управляющий защитой должен исключить отозванные устройства');
    await this.flushUploads();
    await this.relay.sync([group]);
  }
  async sendMedia(group, operationId, body, files, replyToId=null) {
    if(!id(operationId)||!id(group)||typeof body!=='string'||body.length>16000||!Array.isArray(files)||files.length<1||files.length>20)throw Error('Некорректное сообщение');
    if(!await this.localGroup(group))throw Error('Сначала настройте защищённый чат');
    // One lock covers staging and retries across browser tabs. The key/nonce pair
    // and ciphertext are generated once and persisted before any network access.
    await this.relay.locked(async()=>{
      const saved=await this.store.history(operationId);
      let plan=(await this.store.uploads(group)).find(p=>p.id===operationId);
      const previous=saved?.request?.plaintext?JSON.parse(decoder.decode(fromBase64(saved.request.plaintext))):plan?.message;
      const attachments=[], blobs=[];
      if(previous && (previous.kind!=='media'||previous.body!==body||previous.replyToId!==replyToId||previous.attachments.length!==files.length))throw Error('Повтор отправки содержит другое сообщение');
      for(let i=0;i<files.length;i++) {
        const {file,id:blobId}=files[i];
        if(!id(blobId)||!file||file.size<1||file.size>MAX_ATTACHMENT_BYTES)throw Error('Защищённое вложение: от 1 байта до 8 МБ');
        const bytes=new Uint8Array(await file.arrayBuffer());
        try {
          const hash=await digest(bytes),old=previous?.attachments[i];
          if(old) {
            if(old.id!==blobId||old.contentHash!==hash||old.fileName!==file.name)throw Error('Файл изменился между попытками отправки');
            continue;
          }
          const encrypted=this.crypto('attachment_encrypt',{group_id:group,attachment_id:blobId,plaintext:toBase64(bytes)});
          const descriptor={id:blobId,fileName:file.name,mimeType:(file.type||'application/octet-stream').split(';')[0].toLowerCase(),sizeBytes:bytes.length,
            key:encrypted.key,nonce:encrypted.nonce,cipherHash:await digest(fromBase64(encrypted.ciphertext)),contentHash:hash};
          attachments.push(descriptor);blobs.push({id:blobId,ciphertext:encrypted.ciphertext});
        } finally {bytes.fill(0);}
      }
      if(!previous) {
        const message=validateMessage({version:1,id:operationId,kind:'media',body,replyToId,createdAt:new Date().toISOString(),attachments});
        plan={id:operationId,groupId:group,message,blobs};await this.store.stageUpload(plan);
      }
    });
    try {await this.flushUploads();await this.relay.flush();return {queued:false};}
    catch(e) {if((await this.store.uploads(group)).some(p=>p.id===operationId)||await this.store.pending(operationId))return {queued:true};throw e;}
  }
  async flushUploads() {
    await this.relay.locked(async()=>{
      const identity=(await this.store.read()).state?.identity;if(!identity)return;
      for(const plan of await this.store.uploads()) {
        validateMessage(plan.message);
        for(const blob of plan.blobs) {
          const descriptor=plan.message.attachments.find(a=>a.id===blob.id);
          if(!descriptor)throw Error('Повреждена локальная очередь вложений');
          const receipt=await this.call(`/e2ee/conversations/${plan.groupId}/blobs/${blob.id}`,{deviceId:identity.device_id,ciphertext:blob.ciphertext},'PUT');
          if(receipt.sha256!==descriptor.cipherHash)throw Error('Сервер не подтвердил целостность вложения');
        }
        await this.store.apply('send',{group_id:plan.groupId,plaintext:toBase64(encoder.encode(JSON.stringify(plan.message)))},{outboxId:plan.id});
        await this.store.finishUpload(plan.id);
      }
    });
  }
  async attachment(group, blobId) {
    const messages=await this.messages(group);
    const attachment=messages.flatMap(m=>m.attachments).find(a=>a.id===blobId);
    if(attachment?.recovered)return this.readonlyAttachment(group,blobId);
    const descriptor=attachment?.descriptor;
    if(!descriptor)throw Error('Ключ вложения отсутствует на этом устройстве');
    const plan=(await this.store.uploads(group)).find(p=>p.blobs.some(b=>b.id===blobId));
    const identity=(await this.store.read()).state.identity;
    const response=plan?plan.blobs.find(b=>b.id===blobId):await this.call(`/e2ee/conversations/${group}/blobs/${blobId}?deviceId=${identity.device_id}`);
    if(typeof response.ciphertext!=='string'||response.ciphertext.length>11_184_840)throw Error('Некорректный размер вложения');
    const cipher=fromBase64(response.ciphertext);
    if(cipher.length!==descriptor.sizeBytes+16||await digest(cipher)!==descriptor.cipherHash)throw Error('Вложение повреждено при загрузке');
    const result=this.crypto('attachment_decrypt',{group_id:group,attachment_id:blobId,key:descriptor.key,nonce:descriptor.nonce,ciphertext:response.ciphertext});
    const bytes=fromBase64(result.plaintext);
    try {
      if(bytes.length!==descriptor.sizeBytes||await digest(bytes)!==descriptor.contentHash)throw Error('Проверка вложения не прошла');
      return new Blob([bytes],{type:descriptor.mimeType});
    } finally {bytes.fill(0);}
  }
  async send(group, operationId, body, replyToId=null) {
    if(!id(operationId)||typeof body!=='string'||!body.trim()||body.length>16000) throw Error('Сообщение должно содержать от 1 до 16000 символов');
    if(!await this.localGroup(group)) throw Error('Сначала настройте защищённый чат');
    const prior=await this.store.history(operationId);
    const envelope=prior?.request?.plaintext ? JSON.parse(decoder.decode(fromBase64(prior.request.plaintext))) :
      {version:1,id:operationId,kind:'text',body,replyToId,createdAt:new Date().toISOString()};
    if(envelope.body!==body||envelope.replyToId!==replyToId) throw Error('Повтор отправки содержит другое сообщение');
    await this.store.apply('send',{group_id:group,plaintext:toBase64(encoder.encode(JSON.stringify(envelope)))},{outboxId:operationId});
    // Persistence precedes HTTP. Failure leaves a retryable encrypted operation.
    try { await this.relay.flush();return {queued:false}; }
    catch(e) { if(await this.store.pending(operationId))return {queued:true};throw e; }
  }
  async messages(group) {
    const state=(await this.store.read()).state;
    const pending=new Set((await this.store.queued()).map(r=>r.id));
    const result=new Map();
    const recovered=await this.store.recoverySnapshot(false);
    for(const row of recovered.records.filter(r=>r.group_id===group)) {
      const c=JSON.parse(row.content),message=validateMessage(JSON.parse(decoder.decode(fromBase64(c.plaintext))));
      const legacy=c.origin==='legacy-import', original=legacy?c.legacy:null;
      const stable=legacy?message.id:'e2ee-'+c.sender.device_id+'-'+message.id;
      result.set(stable,{id:stable,clientMsgId:message.id,conversationId:group,senderId:c.sender.account_id,
        senderName:original?.senderName||'Участник',body:message.body,type:mediaType(message.attachments||[]),
        seq:legacy?original.seq:Date.parse(message.createdAt),createdAt:message.createdAt,
        editedAt:original?.editedAt,deletedAt:original?.deletedAt,replyTo:original?.replyTo,
        historyOrigin:legacy?'legacy':'recovery',encrypted:true,pending:false,reactions:[],
        attachments:(message.attachments||[]).map(a=>({...a,descriptor:a,encrypted:true,recovered:true,groupId:group}))});
    }
    const histories=await this.store.histories(group);
    for(const plan of await this.store.uploads(group)) {
      if(!histories.some(r=>r.id===plan.id)) {
        pending.add(plan.id);histories.push({id:plan.id,content:{kind:'message',outgoing:true,savedAt:Date.parse(plan.message.createdAt),plaintext:toBase64(encoder.encode(JSON.stringify(plan.message)))}});
      }
    }
    for(const row of histories) {
      const c=row.content;if(c.kind!=='message'||!c.plaintext) continue;
      let message;try{message=validateMessage(JSON.parse(decoder.decode(fromBase64(c.plaintext))));}catch{continue;}
      const sender=c.outgoing?state.identity:c.sender;
      if(!sender||!id(sender.account_id)||!id(sender.device_id)) continue;
      const stable='e2ee-'+sender.device_id+'-'+message.id;
      // A live authenticated event takes precedence over a reading copy. A
      // second live event with this application ID cannot replace the first.
      if(result.has(stable)&&!result.get(stable).historyOrigin) continue;
      result.set(stable,{id:stable,clientMsgId:message.id,conversationId:group,senderId:sender.account_id,senderName:'Участник',
        body:message.body,type:mediaType(message.attachments||[]),seq:c.savedAt||Date.parse(message.createdAt),createdAt:message.createdAt,
        pending:c.outgoing&&pending.has(row.id),encrypted:true,attachments:(message.attachments||[]).map(a=>({...a,descriptor:a,encrypted:true,groupId:group})),reactions:[]});
    }
    return [...result.values()].sort((a,b)=>a.seq-b.seq);
  }
  async exportHistory(key) {
    if((await this.store.uploads()).length)throw Error('Сначала завершите отправку вложений');
    key=key||this.crypto('recovery_key',{}).key;
    const archiveId=crypto.randomUUID();
    const identity=(await this.store.read()).state?.identity;
    const live=(await this.store.histories()).filter(r=>r.content.kind==='message').map(r=>({id:r.id,group_id:r.content.groupId,
      content:JSON.stringify({...r.content,sender:r.content.outgoing?identity:r.content.sender})}));
    const prior=await this.store.recoverySnapshot(false),records=mergeRecoveryRecords(prior.records,live),blobs=[];
    let budget=recoveryParts(records,[]).reduce((n,p)=>n+encoder.encode(JSON.stringify(p)).length,0);
    for(const [binding,ref] of recoveryReferences(records)) {
      if(budget+Math.ceil((ref.descriptor.sizeBytes+16)/3)*4+1024>MAX_PAYLOAD_BYTES)throw Error('Архив превышает 96 МБ данных; исходная история сохранена');
      let blob=await this.store.recoveryBlob(ref.groupId,ref.descriptor.id);
      if(!blob){const response=await this.call(`/e2ee/conversations/${ref.groupId}/blobs/${ref.descriptor.id}?deviceId=${identity.device_id}`);blob={groupId:ref.groupId,id:ref.descriptor.id,ciphertext:response.ciphertext};}
      const verified=await decryptRecoveryBlob(this.crypto.bind(this),ref,blob);verified.fill(0);blobs.push({groupId:blob.groupId,id:blob.id,ciphertext:blob.ciphertext});
      budget+=encoder.encode(JSON.stringify(blobs.at(-1))).length+32;
    }
    return {key,archive:await encodeRecovery(this.crypto.bind(this),this.store.accountId,archiveId,key,records,blobs),files:blobs.length,count:records.length};
  }
  async restoreHistory(archiveText,key) {
    const payload=await decodeRecovery(this.crypto.bind(this),this.store.accountId,archiveText,key);
    const records=mergeRecoveryRecords(payload.records),blobs=mergeRecoveryBlobs(records,payload.blobs);
    if(payload.complete&&(records.length!==payload.records.length||blobs.length!==payload.blobs.length))throw Error('Архив содержит повторяющиеся записи');
    if(payload.complete)for(const [binding,ref] of recoveryReferences(records)) {
      const verified=await decryptRecoveryBlob(this.crypto.bind(this),ref,blobs.find(b=>b.groupId+':'+b.id===binding));verified.fill(0);
    }
    // Allocate a new local vault only after authentication; never replace an existing ratchet.
    await this.store.initialize();
    await this.store.importRecovery(records,blobs);
    return records.length;
  }
  async readonlyHistory() {
    const {records:rows,blobs}=await this.store.recoverySnapshot(false), result=[];
    for(const row of rows) {
      try {
        const content=JSON.parse(row.content), message=JSON.parse(decoder.decode(fromBase64(content.plaintext)));
        if(content.kind==='message') {
          validateMessage(message);
          result.push({groupId:row.group_id,body:(content.origin==='legacy-import'?'Импортировано из истории до E2EE\n':'')+message.body+(message.attachments?.length?'\nВложения: '+message.attachments.map(a=>a.fileName).join(', '):''),createdAt:message.createdAt,senderId:content.sender?.account_id||'Не указан',attachments:(message.attachments||[]).map(a=>({id:a.id,fileName:a.fileName,mimeType:a.mimeType,available:blobs.some(b=>b.groupId===row.group_id&&b.id===a.id)}))});
        }
      } catch { /* A read-only archive does not become a trusted live MLS event. */ }
    }
    return result;
  }
  async readonlyAttachment(group,id) {
    const snapshot=await this.store.recoverySnapshot(false),ref=recoveryReferences(snapshot.records).get(group+':'+id);
    if(!ref)throw Error('Вложение не найдено в архиве');
    const bytes=await decryptRecoveryBlob(this.crypto.bind(this),ref,await this.store.recoveryBlob(group,id));
    try{return new Blob([bytes],{type:ref.descriptor.mimeType});}finally{bytes.fill(0);}
  }
  close(){this.store.close();}
}
