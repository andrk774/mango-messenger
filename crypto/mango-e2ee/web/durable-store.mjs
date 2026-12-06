// Client-only persistence. Private MLS state never enters the HTTP outbox.
// IndexedDB stores a non-extractable local AES key and authenticated ciphertext.
// This does not protect an open browser from malicious same-origin JavaScript.
import {mergeRecoveryRecords,mergeRecoveryBlobs,recoveryReferences,boundedRecovery} from './recovery-payload.mjs';
import {digest,fromBase64} from './message-envelope.mjs';
import {recoveryParts} from './recovery-parts.mjs';
const text = new TextEncoder();
const decoded = new TextDecoder('utf-8', {fatal: true});
const canonical = value => JSON.stringify(value, (_key, item) => item && typeof item === 'object' && !Array.isArray(item) ? Object.fromEntries(Object.keys(item).sort().map(key => [key, item[key]])) : item);
const req = request => new Promise((resolve, reject) => {
  request.onsuccess = () => resolve(request.result);
  request.onerror = () => reject(request.error);
});
const completed = transaction => {
  const promise = new Promise((resolve, reject) => {
  transaction.oncomplete = () => resolve();
  transaction.onabort = () => reject(transaction.error || new Error('Transaction aborted'));
  transaction.onerror = () => {}; // onabort handles the final failure.
  });
  // A synchronous IDB exception may occur before the caller reaches `await`.
  // Observe the abort immediately while retaining rejection for normal awaiters.
  promise.catch(() => {});
  return promise;
};

export class MlsStore {
  static async open(accountId, transition, databaseName = 'mango-e2ee-v1') {
    if (!/^[a-zA-Z0-9-]{1,128}$/.test(accountId)) throw Error('Invalid account');
    const opening = indexedDB.open(databaseName, 4);
    opening.onupgradeneeded = () => {
      const db = opening.result;
      for (const name of ['keys', 'states', 'outbox', 'inbox', 'history', 'cursors', 'settings', 'uploads', 'legacy']) {
        if (!db.objectStoreNames.contains(name)) db.createObjectStore(name);
      }
      const inbox = opening.transaction.objectStore('inbox');
      if (!inbox.indexNames.contains('sequence')) inbox.createIndex('sequence', ['accountId', 'groupId', 'sequence'], {unique: true});
    };
    const db = await req(opening);
    db.onversionchange = () => db.close();
    return new MlsStore(accountId, transition, db);
  }

  constructor(accountId, transition, db) {
    this.accountId = accountId;
    this.transition = transition;
    this.db = db;
  }

  async localKey() {
    let tx = this.db.transaction('keys', 'readonly');
    const existing = await req(tx.objectStore('keys').get(this.accountId));
    if (existing) return existing;
    // Generation occurs outside an IDB transaction; a competing tab may win.
    const created = await crypto.subtle.generateKey({name: 'AES-GCM', length: 256}, false, ['encrypt', 'decrypt']);
    tx = this.db.transaction('keys', 'readwrite');
    const done = completed(tx);
    const store = tx.objectStore('keys');
    const winner = await req(store.get(this.accountId));
    if (!winner) store.add(created, this.accountId);
    await done;
    return winner || created;
  }

  aad(revision) { return text.encode(`mango-mls-state-v1:${this.accountId}:${revision}`); }

  async seal(value, binding) {
    const key = await this.readKey();
    if (!key) throw Error('Local encryption key unavailable; recovery required');
    const iv = crypto.getRandomValues(new Uint8Array(12));
    const plaintext = text.encode(JSON.stringify(value));
    try { return {iv, ciphertext: await crypto.subtle.encrypt({name: 'AES-GCM', iv, additionalData: text.encode(binding)}, key, plaintext)}; }
    finally { plaintext.fill(0); }
  }

  async unseal(record, binding) {
    const key = await this.readKey();
    if (!key) throw Error('Local encryption key unavailable; recovery required');
    const plaintext = await crypto.subtle.decrypt({name: 'AES-GCM', iv: record.iv, additionalData: text.encode(binding)}, key, record.ciphertext);
    try { return JSON.parse(decoded.decode(plaintext)); }
    finally { new Uint8Array(plaintext).fill(0); }
  }

  async read() {
    const tx = this.db.transaction(['states', 'keys'], 'readonly');
    const record = await req(tx.objectStore('states').get(this.accountId));
    if (!record) return {state: null, revision: 0};
    // Reading encrypted state must not silently create a replacement key.
    const key = await this.readKey();
    if (!key) throw Error('Local encryption key unavailable; recovery required');
    const plaintext = await crypto.subtle.decrypt({name: 'AES-GCM', iv: record.iv, additionalData: this.aad(record.revision)}, key, record.ciphertext);
    try {
      const state = JSON.parse(decoded.decode(plaintext));
      if (state.identity.account_id !== this.accountId || state.revision !== record.revision) throw Error('State binding mismatch');
      return {state, revision: record.revision};
    } finally { new Uint8Array(plaintext).fill(0); }
  }

  async readKey() {
    return req(this.db.transaction('keys', 'readonly').objectStore('keys').get(this.accountId));
  }

  async initialize() {
    const current = await this.read();
    if (current.state) return current.state.identity;
    await this.localKey();
    const result = await this.apply('new_device', {account_id: this.accountId, device_id: crypto.randomUUID()});
    return result.identity;
  }

  // The returned wire is usable only after this promise resolves. A failed CAS,
  // quota error, browser close, or aborted transaction never releases it to HTTP.
  async apply(command, args, {outboxId, inboxId, acknowledgeId, sequence, expectedKind, rebase = false} = {}) {
    if (rebase && (!['send','add','remove','set_controllers'].includes(command) || !outboxId)) throw Error('Only queued operations can be rebased');
    let replaced, previousHistory;
    if (outboxId && inboxId) throw Error('A transition cannot send and receive simultaneously');
    const outgoing = ['send', 'add', 'remove', 'set_controllers'].includes(command);
    if (outgoing !== Boolean(outboxId)) throw Error('Outgoing MLS operations require a durable outbox ID');
    if (['receive', 'join'].includes(command) !== Boolean(inboxId)) throw Error('Incoming MLS operations require a durable inbox ID');
    if ((command === 'commit_accepted') !== Boolean(acknowledgeId)) throw Error('Commit acknowledgement requires its queued operation');
    for (const id of [outboxId, inboxId, acknowledgeId].filter(Boolean)) {
      if (!/^[a-zA-Z0-9-]{1,128}$/.test(id)) throw Error('Invalid operation ID');
    }
    if (sequence !== undefined && (!inboxId || !Number.isSafeInteger(sequence) || sequence <= 0)) throw Error('Invalid relay cursor');
    if (expectedKind !== undefined && (command !== 'receive' || !['message', 'commit'].includes(expectedKind))) throw Error('Invalid expected kind');
    if (outboxId) {
      const existing = await this.pending(outboxId);
      if (existing) {
        if (existing.groupId !== args.group_id || existing.command !== command) throw Error('Operation ID conflict');
        if (canonical((await this.history(outboxId))?.request) !== canonical(args)) throw Error('Operation ID reused with different content');
        if (!rebase) return {alreadyQueued: true, ...existing.wire};
        replaced = existing;
        previousHistory = await this.history(outboxId);
      }
      const previous = await this.history(outboxId);
      if (previous && !replaced) {
        if (rebase) throw Error('Message already acknowledged');
        if (previous.groupId !== args.group_id || previous.command !== command || !previous.wire || canonical(previous.request) !== canonical(args)) throw Error('Operation ID conflict');
        return {alreadyAccepted: true, ...previous.wire};
      }
    }
    let incomingHash;
    if (inboxId) {
      incomingHash = Array.from(new Uint8Array(await crypto.subtle.digest('SHA-256', text.encode(JSON.stringify([command, args.group_id, args.ciphertext || args.welcome])))), x => x.toString(16).padStart(2, '0')).join('');
      const previous = await req(this.db.transaction('inbox', 'readonly').objectStore('inbox').get(`${this.accountId}:${inboxId}`));
      if (previous) {
        if (previous.hash !== incomingHash) throw Error('Relay reused an event ID with different content');
        if (previous.groupId !== args.group_id || previous.sequence !== sequence) throw Error('Relay event sequence conflict');
        const saved = await this.history(inboxId);
        if (expectedKind !== undefined && saved.kind !== expectedKind) throw Error('Relay event kind conflict');
        return {...saved, alreadyReceived: true};
      }
    }
    const before = await this.read();
    if (rebase) {
      if (!replaced) throw Error('Queued message unavailable');
      const info = JSON.parse(this.transition(JSON.stringify({state:before.state,command:'group_info',args:{group_id:args.group_id}})));
      if (!info.ok || info.output.commit_pending || info.output.epoch <= replaced.wire.epoch) throw Error('No authenticated epoch advancement; message retained');
    }
    const membershipRetry = rebase && command !== 'send';
    const result = JSON.parse(this.transition(JSON.stringify({state: before.state,
      command: membershipRetry ? 'rebase_membership' : command,
      args: membershipRetry ? {...args,membership_command:command,old_epoch:replaced.wire.epoch} : args})));
    if (!result.ok) throw Error(result.error);
    if (expectedKind !== undefined && result.output.kind !== expectedKind) throw Error('Relay event kind conflict');
    if (!result.state || result.state.revision !== before.revision + 1) throw Error('Invalid state transition');
    const key = await this.readKey();
    if (!key) throw Error('Local encryption key unavailable; recovery required');
    const iv = crypto.getRandomValues(new Uint8Array(12));
    const plaintext = text.encode(JSON.stringify(result.state));
    let ciphertext;
    try { ciphertext = await crypto.subtle.encrypt({name: 'AES-GCM', iv, additionalData: this.aad(result.state.revision)}, key, plaintext); }
    finally { plaintext.fill(0); }
    // Explicit whitelist: no returned private state or attachment key reaches HTTP.
    const wire = command === 'send' ? {ciphertext: result.output.ciphertext, epoch: result.output.epoch} :
      {commit: result.output.commit, welcome: result.output.welcome, epoch: result.output.epoch, members: result.output.members};
    if (rebase) wire.deliveryId = crypto.randomUUID();
    const satisfied = membershipRetry && result.output.no_change === true;
    if (outboxId && !satisfied && !(wire.ciphertext || wire.commit)) throw Error('Missing encrypted wire');
    const historyId = inboxId || outboxId;
    const localResult = command === 'send' ? {kind: 'message', plaintext: args.plaintext, outgoing: true, groupId: args.group_id, command, wire, request: args, savedAt: Date.now()} :
      {...result.output, groupId: args.group_id, savedAt: Date.now(), ...(outboxId ? {command, wire, outgoing: true, request: args} : {})};
    if (previousHistory) localResult.savedAt = previousHistory.savedAt;
    const history = historyId ? await this.seal(localResult, `mango-mls-history-v1:${this.accountId}:${historyId}`) : null;
    const tx = this.db.transaction(['states', 'outbox', 'inbox', 'history', 'cursors'], 'readwrite');
    const done = completed(tx);
    try {
    const states = tx.objectStore('states');
    const current = await req(states.get(this.accountId));
    if ((current?.revision || 0) !== before.revision) {
      tx.abort();await done.catch(() => {});throw Error('Concurrent cryptographic state change; retry from current state');
    }
    // No caller-supplied record can inject a plaintext body into the wire queue.
    if (acknowledgeId) {
      const queued = await req(tx.objectStore('outbox').get(`${this.accountId}:${acknowledgeId}`));
      if (!queued || !['add', 'remove', 'set_controllers'].includes(queued.command) || queued.groupId !== args.group_id) {
        tx.abort(); await done.catch(() => {}); throw Error('Pending membership operation unavailable');
      }
      tx.objectStore('outbox').delete(`${this.accountId}:${acknowledgeId}`);
    }
    if (replaced && canonical(await req(tx.objectStore('outbox').get(`${this.accountId}:${outboxId}`))) !== canonical(replaced)) {
      tx.abort();await done.catch(()=>{});throw Error('Queue changed; message retained');
    }
    if (satisfied) tx.objectStore('outbox').delete(`${this.accountId}:${outboxId}`);
    else if (outboxId) tx.objectStore('outbox')[rebase?'put':'add']({accountId: this.accountId, id: outboxId,
      groupId: args.group_id, command, wire, revision: result.state.revision}, `${this.accountId}:${outboxId}`);
    if (inboxId) tx.objectStore('inbox').add({accountId: this.accountId, groupId: args.group_id, sequence,
      revision: result.state.revision, hash: incomingHash}, `${this.accountId}:${inboxId}`);
    if (historyId) tx.objectStore('history')[rebase?'put':'add'](history, `${this.accountId}:${historyId}`);
    if (sequence !== undefined) {
      const cursorKey = `${this.accountId}:${args.group_id}`;
      const cursor = await req(tx.objectStore('cursors').get(cursorKey));
      if (sequence <= (cursor || 0)) {
        tx.abort(); await done.catch(() => {}); throw Error('Relay event order conflict');
      }
      tx.objectStore('cursors').put(sequence, cursorKey);
    }
    states.put({revision: result.state.revision, iv, ciphertext}, this.accountId);
    await done;
    } catch(error) {
      // A synchronous IDB put/add exception does not automatically abort earlier
      // successful requests. Never commit a wire without its matching ratchet.
      try {tx.abort();} catch {}
      await done.catch(()=>{});throw error;
    }
    // Decrypted content, replay marker, ratchet and outgoing wire are now durable.
    // Only after this promise resolves may the caller acknowledge the relay event.
    return result.output;
  }

  async pending(id) {
    return req(this.db.transaction('outbox', 'readonly').objectStore('outbox').get(`${this.accountId}:${id}`));
  }

  async queued() {
    const records = await req(this.db.transaction('outbox', 'readonly').objectStore('outbox').getAll());
    return records.filter(r => r.accountId === this.accountId).sort((a,b) => a.revision-b.revision);
  }

  async cursor(groupId) {
    return (await req(this.db.transaction('cursors', 'readonly').objectStore('cursors').get(`${this.accountId}:${groupId}`))) || 0;
  }

  async acknowledge(id) {
    const tx = this.db.transaction('outbox', 'readwrite');const done = completed(tx);
    const record = await req(tx.objectStore('outbox').get(`${this.accountId}:${id}`));
    if (record && record.command !== 'send') {tx.abort();await done.catch(() => {});throw Error('Use commit_accepted to acknowledge membership changes');}
    tx.objectStore('outbox').delete(`${this.accountId}:${id}`);await done;
  }

  async history(id) {
    const record = await req(this.db.transaction('history', 'readonly').objectStore('history').get(`${this.accountId}:${id}`));
    return record ? this.unseal(record, `mango-mls-history-v1:${this.accountId}:${id}`) : null;
  }

  async setting(name, value) {
    if (!/^[a-zA-Z0-9-]{1,160}$/.test(name)) throw Error('Invalid local setting');
    const binding = `mango-mls-setting-v1:${this.accountId}:${name}`;
    const record = value === undefined ? null : await this.seal(value, binding);
    const tx = this.db.transaction('settings', value === undefined ? 'readonly' : 'readwrite');
    const done = completed(tx), key = `${this.accountId}:${name}`;
    if (value === undefined) {
      const stored = await req(tx.objectStore('settings').get(key));await done;
      return stored ? this.unseal(stored, binding) : null;
    }
    tx.objectStore('settings').put(record, key);await done;return value;
  }

  async histories(groupId) {
    const tx = this.db.transaction('history', 'readonly'), done = completed(tx), store = tx.objectStore('history');
    const range = IDBKeyRange.bound(`${this.accountId}:`, `${this.accountId}:\uffff`);
    const keysPromise = req(store.getAllKeys(range)), rowsPromise = req(store.getAll(range));
    const [keys, rows] = await Promise.all([keysPromise, rowsPromise]);await done;
    const result = [];
    for (let i = 0; i < keys.length; i++) {
      const id = keys[i].slice(this.accountId.length + 1);
      const content = await this.unseal(rows[i], `mango-mls-history-v1:${this.accountId}:${id}`);
      if (groupId === undefined || content.groupId === groupId) result.push({id, content});
    }
    return result;
  }

  async legacyValue(key) {
    const binding=`mango-legacy-v1:${this.accountId}:${key}`;
    const row=await req(this.db.transaction('legacy','readonly').objectStore('legacy').get(`${this.accountId}:${key}`));
    return row?this.unseal(row,binding):null;
  }
  async legacyManifest(group) {return this.legacyValue(group+':manifest');}
  async commitLegacyPage(group,previous,next,page,complete) {
    const manifestKey=`${this.accountId}:${group}:manifest`;
    const oldRow=await req(this.db.transaction('legacy','readonly').objectStore('legacy').get(manifestKey));
    const manifest=oldRow?await this.unseal(oldRow,`mango-legacy-v1:${this.accountId}:${group}:manifest`):{};
    if(manifest.pending?.id===previous.id&&(manifest.pending.pages!==previous.pages||manifest.pending.cursor!==previous.cursor))throw Error('Прогресс переноса изменён другим окном');
    if(manifest.pending&&manifest.pending.id!==previous.id&&manifest.pending.revision===previous.revision)throw Error('Перенос уже выполняется другим окном');
    const payload={records:page.records,blobIds:page.blobs.map(b=>b.id),sourceHash:page.sourceHash};
    const values=[[`${group}:${next.id}:page:${previous.pages}`,payload],...page.blobs.map(b=>[`${group}:${next.id}:blob:${b.id}`,b])];
    const target={active:complete?next:manifest.active||null,pending:complete?null:next};
    values.push([group+':manifest',target]);
    // Crypto is completed outside the IDB transaction; all encrypted page parts,
    // cursor and visible-generation pointer are committed together.
    const sealed=await Promise.all(values.map(async([key,value])=>[`${this.accountId}:${key}`,await this.seal(value,`mango-legacy-v1:${this.accountId}:${key}`)]));
    const tx=this.db.transaction('legacy','readwrite'),done=completed(tx),store=tx.objectStore('legacy');
    const current=await req(store.get(manifestKey));
    if(current?.stamp!==oldRow?.stamp){tx.abort();await done;throw Error('Прогресс переноса изменился');}
    for(const row of page.records)store.add(true,`${this.accountId}:${group}:${next.id}:seen:${row.id}`);
    for(const [key,value] of sealed)store.put(key===manifestKey?{...value,stamp:crypto.randomUUID()}:value,key);
    for(const old of [manifest.pending,complete?manifest.active:null])if(old&&old.id!==next.id){
      const prefix=`${this.accountId}:${group}:${old.id}:`;store.delete(IDBKeyRange.bound(prefix,prefix+'\uffff'));
    }
    await done;
  }
  async verifyLegacyRun(group,run) {
    let messages=0,files=0,chain='0'.repeat(64),last=0;const ids=new Set();
    for(let i=0;i<run.pages;i++) {
      const page=await this.legacyValue(`${group}:${run.id}:page:${i}`);
      if(!page||!Array.isArray(page.records)||!Array.isArray(page.blobIds)||!/^[0-9a-f]{64}$/.test(page.sourceHash))throw Error('Повреждена сохранённая часть истории');
      mergeRecoveryRecords(page.records);
      for(const row of page.records){const c=JSON.parse(row.content);if(ids.has(row.id)||row.group_id!==group||c.sourceRevision!==run.revision||c.legacy.seq<=last)throw Error('Нарушен порядок сохранённой истории');ids.add(row.id);last=c.legacy.seq;}
      const refs=recoveryReferences(page.records);
      for(const ref of refs.values()){
        const blob=await this.legacyValue(`${group}:${run.id}:blob:${ref.descriptor.id}`);
        if(!blob||canonical(blob.descriptor)!==canonical(ref.descriptor)||await digest(fromBase64(blob.ciphertext))!==ref.descriptor.cipherHash)throw Error('Повреждено сохранённое вложение');
      }
      if(new Set(page.blobIds).size!==page.blobIds.length||page.blobIds.some(id=>!refs.has(group+':'+id)))throw Error('Неверный список файлов части истории');
      messages+=page.records.length;files+=page.blobIds.length;chain=await digest(text.encode(chain+page.sourceHash));
    }
    if(messages!==run.messages||files!==run.files||chain!==run.digest||last!==run.cursor)throw Error('Неверный прогресс переноса истории');
  }
  async legacySnapshot(group,includeBlobs=true) {
    const manifest=await this.legacyManifest(group),run=manifest?.active;
    if(!run)return {records:[],blobs:[]};
    const records=[],blobs=[];
    for(let i=0;i<run.pages;i++){
      const page=await this.legacyValue(`${group}:${run.id}:page:${i}`);if(!page)throw Error('Часть перенесённой истории отсутствует');
      records.push(...page.records);
      for(const id of page.blobIds){const blob=includeBlobs?await this.legacyValue(`${group}:${run.id}:blob:${id}`):{groupId:group,id};if(!blob)throw Error('Вложение перенесённой истории отсутствует');blobs.push(blob);}
    }
    return {records,blobs};
  }
  async legacyGroups() {
    const prefix=this.accountId+':',range=IDBKeyRange.bound(prefix,prefix+'\uffff');
    const keys=await req(this.db.transaction('legacy','readonly').objectStore('legacy').getAllKeys(range));
    return keys.filter(k=>k.endsWith(':manifest')&&!k.startsWith(prefix+'@')).map(k=>k.slice(prefix.length,-':manifest'.length));
  }

  async readingSnapshot(includeBlobs=true,onlyBlob=null) {
    const name='@reading:manifest',key=`${this.accountId}:${name}`,binding=`mango-legacy-v1:${this.accountId}:`;
    for(let attempt=0;attempt<3;attempt++) {
      const raw=await req(this.db.transaction('legacy','readonly').objectStore('legacy').get(key));
      if(!raw)return null;
      const manifest=await this.unseal(raw,binding+name);
      if(!/^[a-zA-Z0-9-]+$/.test(manifest.run)||!Number.isInteger(manifest.pages)||manifest.pages<0||manifest.pages>100000||!Array.isArray(manifest.files))throw Error('Повреждён указатель архива');
      const fileIndex=onlyBlob?manifest.files.findIndex(b=>b.groupId===onlyBlob.group&&b.id===onlyBlob.id):-1;
      const names=onlyBlob?(fileIndex<0?[]:[`@reading:${manifest.run}:blob:${fileIndex}`]):[
        ...Array.from({length:manifest.pages},(_,i)=>`@reading:${manifest.run}:page:${i}`),
        ...(includeBlobs?manifest.files.map((_,i)=>`@reading:${manifest.run}:blob:${i}`):[])];
      const tx=this.db.transaction('legacy','readonly'),done=completed(tx),store=tx.objectStore('legacy');
      const currentPromise=req(store.get(key)),rowPromises=names.map(n=>req(store.get(`${this.accountId}:${n}`)));
      const [current,rows]=await Promise.all([currentPromise,Promise.all(rowPromises)]);await done;
      if(current?.stamp!==raw.stamp)continue;
      const values=[];for(let i=0;i<rows.length;i++){if(!rows[i])throw Error('Часть архива отсутствует');values.push(await this.unseal(rows[i],binding+names[i]));}
      if(onlyBlob)return values[0]||null;
      const records=values.slice(0,manifest.pages).flatMap(v=>v.records),blobs=includeBlobs?values.slice(manifest.pages):manifest.files;
      if(records.length!==manifest.messages)throw Error('Повреждён размер архива');
      return {records,blobs};
    }
    throw Error('Архив изменяется другим окном; повторите чтение');
  }
  async saveReadingSnapshot(snapshot) {
    const chunks=recoveryParts(snapshot.records,snapshot.blobs),run=crypto.randomUUID();
    const pages=chunks.filter(p=>p.records.length),values=pages.map((p,i)=>[`@reading:${run}:page:${i}`,p]);
    snapshot.blobs.forEach((b,i)=>values.push([`@reading:${run}:blob:${i}`,b]));
    values.push(['@reading:manifest',{run,pages:pages.length,messages:snapshot.records.length,files:snapshot.blobs.map(b=>({groupId:b.groupId,id:b.id}))}]);
    const sealed=[];for(const [name,value] of values)sealed.push([`${this.accountId}:${name}`,{...await this.seal(value,`mango-legacy-v1:${this.accountId}:${name}`),stamp:run}]);
    const tx=this.db.transaction(['legacy','settings'],'readwrite'),done=completed(tx),store=tx.objectStore('legacy');
    const prefix=`${this.accountId}:@reading:`;store.delete(IDBKeyRange.bound(prefix,prefix+'\uffff'));
    for(const [key,row] of sealed)store.put(row,key);
    tx.objectStore('settings').delete(`${this.accountId}:readonly-recovery`);
    await done;
  }

  async importReadonly(records) {
    // Separate archive namespace: recovered records never consume/recreate MLS state.
    if(!Array.isArray(records)||records.length>100000)throw Error('Invalid history archive');
    const merged=new Map();
    for(const row of [...await this.setting('readonly-history')||[],...records]) {
      if(!row||!row.id||!row.group_id||typeof row.content!=='string')throw Error('Invalid history record');
      const key=row.group_id+':'+row.id,previous=merged.get(key);
      if(previous&&previous.content!==row.content)throw Error('Архив содержит изменённую запись с прежним идентификатором');
      merged.set(key,row);
    }
    const result=[...merged.values()];
    if(result.length>100000 || new TextEncoder().encode(JSON.stringify(result)).length>16*1024*1024)throw Error('Восстановленная история слишком большая');
    return this.setting('readonly-history', result);
  }

  async recoverySnapshot(includeBlobs=true) {
    const prior=await this.readingSnapshot(includeBlobs)||await this.setting('readonly-recovery')||{records:[],blobs:[]};
    let records=mergeRecoveryRecords(await this.setting('readonly-history')||[],prior.records),blobs=includeBlobs?mergeRecoveryBlobs(records,prior.blobs):prior.blobs.map(b=>({groupId:b.groupId,id:b.id}));
    for(const group of await this.legacyGroups()) {
      if(!(await this.legacyManifest(group))?.active)continue;
      const paged=await this.legacySnapshot(group,includeBlobs);
      records=records.filter(r=>r.group_id!==group||JSON.parse(r.content).origin!=='legacy-import');
      const used=new Set(paged.blobs.map(b=>b.id));blobs=blobs.filter(b=>b.groupId!==group||!used.has(b.id));
      records.push(...paged.records);blobs.push(...paged.blobs);
    }
    const refs=recoveryReferences(records);
    return {records,blobs:blobs.filter(b=>refs.has(b.groupId+':'+b.id)).map(b=>includeBlobs?b:{groupId:b.groupId,id:b.id})};
  }

  async recoveryBlob(group,id) {
    const run=(await this.legacyManifest(group))?.active;
    if(run){const blob=await this.legacyValue(`${group}:${run.id}:blob:${id}`);if(blob)return blob;}
    return await this.readingSnapshot(false,{group,id})||(await this.setting('readonly-recovery'))?.blobs?.find(b=>b.groupId===group&&b.id===id);
  }

  async importRecovery(records,blobs) {
    return navigator.locks.request('mango-recovery:'+this.accountId,async()=>{
      const prior=await this.recoverySnapshot();
      const merged=mergeRecoveryRecords(prior.records,records);
      const snapshot={records:merged,blobs:mergeRecoveryBlobs(merged,prior.blobs,blobs)};
      // All encrypted pages and the generation pointer commit atomically.
      await this.saveReadingSnapshot(snapshot);
    });
  }

  async uploads(groupId) {
    const range=IDBKeyRange.bound(`${this.accountId}:`,`${this.accountId}:\uffff`);
    const records=await req(this.db.transaction('uploads','readonly').objectStore('uploads').getAll(range));
    const result=[];
    for(const row of records) {
      const value=await this.unseal(row,`mango-mls-upload-v1:${this.accountId}:${row.id}`);
      if(groupId===undefined || value.groupId===groupId)result.push(value);
    }
    return result;
  }
  async stageUpload(plan) {
    if(!/^[a-zA-Z0-9-]{1,128}$/.test(plan.id))throw Error('Invalid upload ID');
    const sealed=await this.seal(plan,`mango-mls-upload-v1:${this.accountId}:${plan.id}`);
    const tx=this.db.transaction('uploads','readwrite'),done=completed(tx);
    tx.objectStore('uploads').add({...sealed,id:plan.id},`${this.accountId}:${plan.id}`);await done;
  }
  async finishUpload(id) {
    // Called only after the MLS outbox/history transaction committed. A crash before
    // deletion simply repeats the same immutable blob PUT and same MLS operation.
    const tx=this.db.transaction('uploads','readwrite'),done=completed(tx);
    tx.objectStore('uploads').delete(`${this.accountId}:${id}`);await done;
  }

  close() { this.db.close(); }
}
