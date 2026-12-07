import {EncryptedChatClient} from '../web/chat-client.mjs';

/** Real WASM and browser storage; the HTTP relay is fault-injected, not production. */
export async function chatScenarios(transition) {
  const passed=[], devices=new Map(), packages=new Map(), claims=new Map(), groups=new Map(), requests=[];
  let loseClaim=false, loseBootstrap=false, loseMessage=false, offline=false, downgrade=false;
  const challenges=new Map();
  let missingBinding=false, denyStatus=false, revoked=false;
  const assert=(v,m)=>{if(!v)throw Error(m);};
  const reject=async(fn,p)=>{try{await fn();}catch(e){assert(p.test(e.message),e.message);return;}throw Error('Expected rejection '+p);};
  const request=async(account,path,body,method)=>{
    if(offline)throw Error('Offline');
    requests.push({account,path,body});
    const u=new URL(path,'https://relay.invalid'), parts=u.pathname.split('/').filter(Boolean);
    if(path==='/e2ee/session-challenge') {
      const value={sessionId:crypto.randomUUID(),challenge:btoa(String.fromCharCode(...crypto.getRandomValues(new Uint8Array(32))))};
      challenges.set(account,value);return value;
    }
    if(path==='/e2ee/devices') {
      if(revoked)throw Object.assign(Error('Revoked device'),{status:403,code:'FORBIDDEN'});
      const expected=challenges.get(account),bytes=s=>Uint8Array.from(atob(s),c=>c.charCodeAt(0));
      assert(expected?.sessionId===body.sessionId&&expected?.challenge===body.challenge,'Unbound device registration');
      const key=await crypto.subtle.importKey('raw',bytes(body.signingKey),'Ed25519',false,['verify']);
      assert(await crypto.subtle.verify('Ed25519',key,bytes(body.signature),new TextEncoder().encode(`mango-e2ee-session-v1\n${account}\n${body.sessionId}\n${body.deviceId}\n${body.challenge}`)),'Invalid device proof');
      challenges.delete(account);missingBinding=false;
      devices.set(body.deviceId,{accountId:account,deviceId:body.deviceId,signingKey:body.signingKey});return devices.get(body.deviceId);
    }
    if(parts[1]==='devices'&&parts[3]==='packages') {
      let pkg=packages.get(body.id);
      if(!pkg){pkg={...body,deviceId:parts[2],available:true};packages.set(pkg.id,pkg);}
      return {...pkg};
    }
    const group=parts[2], device=u.searchParams.get('deviceId');let g=groups.get(group);
    if(parts[3]==='devices')return {items:[...devices.values()]};
    if(parts[3]==='status' && denyStatus)throw Object.assign(Error('Forbidden'),{status:403,code:'FORBIDDEN'});
    if(parts[3]==='status' && missingBinding)throw Object.assign(Error('Binding required'),{status:403,code:'E2EE_SESSION_BINDING_REQUIRED'});
    if(parts[3]==='status')return {active:!!g&&!downgrade,included:!!g?.members.includes(device),epoch:g?.epoch};
    if(parts[3]==='packages') {
      const key=[group,device,parts[4],u.searchParams.get('operationId')].join(':');
      let pkg=claims.get(key);
      if(!pkg){pkg=[...packages.values()].find(p=>p.deviceId===parts[4]&&p.available);assert(pkg,'KeyPackage missing');pkg.available=false;claims.set(key,pkg);}
      if(loseClaim){loseClaim=false;throw Error('Claim response lost');}
      return {...pkg};
    }
    if(parts[3]==='bootstrap') {
      if(!g){g={epoch:0,seq:0,members:[body.deviceId],events:new Map(),accepted:new Map()};groups.set(group,g);}
      if(loseBootstrap){loseBootstrap=false;throw Error('Bootstrap response lost');}
      return {sequence:g.seq,epoch:g.epoch};
    }
    if(parts[3]==='events') {
      assert(g,'Group missing');
      if(method==='GET')return {items:(g.events.get(device)||[]).filter(e=>e.sequence>Number(u.searchParams.get('after'))).slice(0,100)};
      const key=body.deviceId+':'+body.operationId, wire=JSON.stringify(body);let receipt=g.accepted.get(key);
      if(receipt){assert(receipt.wire===wire,'Retry changed ciphertext');}
      else {
        assert(body.epoch===g.epoch,'Wrong epoch');
        const next=body.members||g.members;
        for(const target of new Set([...g.members,...next])) {
          if(target===body.deviceId)continue;
          const welcome=!g.members.includes(target), items=g.events.get(target)||[];
          items.push({eventId:crypto.randomUUID(),sequence:g.seq+1,kind:welcome?'WELCOME':body.kind,ciphertext:welcome?body.welcome:body.ciphertext});g.events.set(target,items);
        }
        g.seq++;if(body.kind==='COMMIT')g.epoch++;g.members=next;
        receipt={wire,sequence:g.seq,epoch:g.epoch};g.accepted.set(key,receipt);
      }
      if(body.kind==='MESSAGE'&&loseMessage){loseMessage=false;throw Error('Message response lost');}
      return {sequence:receipt.sequence,epoch:receipt.epoch};
    }
    throw Error('Unexpected route '+path);
  };
  const db='chat-'+crypto.randomUUID();let a=await EncryptedChatClient.open('alice',request,transition,db);
  const b=await EncryptedChatClient.open('bob',request,transition,db);
  await a.enroll();await b.enroll();
  const ac=JSON.parse(await a.verificationCard()),bc=JSON.parse(await b.verificationCard());
  await reject(()=>a.activate('chat',['alice','bob']),/сверьте/);
  assert(!groups.size&&!await a.localGroup('chat'),'Unverified activation changed a group');
  await reject(()=>a.confirmDevice(JSON.stringify(bc),'0'.repeat(64)),/совпадает/);
  await a.confirmDevice(JSON.stringify(bc),bc.fingerprint);await b.confirmDevice(JSON.stringify(ac),ac.fingerprint);
  passed.push('Unverified device and fingerprint mismatch cannot enable protected chat');

  loseClaim=true;await reject(()=>a.activate('chat',['alice','bob']),/Claim response/);
  assert(!groups.size,'Failed key claim froze legacy chat');const claimed=claims.size;
  loseBootstrap=true;await reject(()=>a.activate('chat',['alice','bob']),/Bootstrap response/);
  assert(claims.size===claimed&&(await a.store.queued()).length===1,'Enrollment retry consumed another package');
  a.close();a=await EncryptedChatClient.open('alice',request,transition,db);
  await a.activate('chat',['alice','bob']);await b.sync('chat');
  assert(groups.get('chat').epoch===1&&claims.size===claimed,'Enrollment was committed twice');
  passed.push('Lost claim and bootstrap replies survive browser restart with one membership commit');

  loseMessage=true;const body='Секретный текст с эмодзи 🥭', op=crypto.randomUUID();
  assert((await a.send('chat',op,body)).queued,'Lost message reply not queued');
  assert((await a.messages('chat'))[0].pending,'Queued message absent from ordinary-chat projection');
  a.close();a=await EncryptedChatClient.open('alice',request,transition,db);
  await a.sync('chat');await b.sync('chat');
  const received=await b.messages('chat');assert(received.length===1&&received[0].body===body,'Chat message lost or duplicated');
  assert(received[0].id===(await a.messages('chat'))[0].id,'Clients disagree on stable message identity');
  await a.send('chat',op,body);assert(groups.get('chat').seq===2,'Acknowledged retry duplicated message');
  await reject(()=>a.send('chat',op,'Другой текст'),/другое сообщение/);
  assert(!JSON.stringify(requests).includes(body),'Plaintext reached transport');
  passed.push('Ordinary chat projection, queued state, exact retry and Unicode content survive restart');

  offline=true;assert((await b.send('chat',crypto.randomUUID(),'Ответ без сети')).queued,'Offline send failed to persist');offline=false;
  await b.sync('chat');await a.sync('chat');assert((await a.messages('chat')).length===2,'Offline reply missing');
  downgrade=true;await reject(()=>a.sync('chat'),/отключить защиту/);downgrade=false;
  passed.push('Offline replies synchronize; persisted protection rejects server downgrade');

  const beforeRebind=(await a.store.read()).state.identity;
  missingBinding=true;await a.sync('chat');
  assert(!missingBinding&&JSON.stringify((await a.store.read()).state.identity)===JSON.stringify(beforeRebind),'New login changed device identity');
  const attempts=requests.filter(r=>r.path==='/e2ee/session-challenge').length;
  denyStatus=true;await reject(()=>a.sync('chat'),/Forbidden/);denyStatus=false;
  assert(requests.filter(r=>r.path==='/e2ee/session-challenge').length===attempts,'Ordinary forbidden response triggered re-enrollment');
  missingBinding=true;revoked=true;await reject(()=>a.sync('chat'),/Revoked/);revoked=false;missingBinding=false;
  passed.push('New login proves the existing device key; ordinary forbidden and revoked-device responses never bypass denial');

  const backup=await a.exportHistory();assert(!backup.archive.includes(body),'Archive plaintext leak');
  const fresh=await EncryptedChatClient.open('alice',request,transition,db+'-restored');await fresh.store.initialize();
  const revision=(await fresh.store.read()).revision;
  await reject(()=>fresh.restoreHistory(backup.archive,b.crypto('recovery_key',{}).key),/AUTHENTICATION/);
  await fresh.restoreHistory(backup.archive,backup.key);
  assert((await fresh.readonlyHistory()).some(r=>r.body===body),'Recovered text not readable');
  assert((await fresh.messages('chat')).some(r=>r.body===body&&r.historyOrigin==='recovery'),'Recovered text absent from ordinary chat');
  await a.restoreHistory(backup.archive,backup.key);
  const merged=await a.messages('chat');
  assert(merged.length===2&&merged.every(r=>!r.historyOrigin),'Live and recovered messages duplicated or live provenance replaced');
  assert((await fresh.store.read()).revision===revision&&!await fresh.localGroup('chat'),'Restore imported live ratchet');
  await reject(()=>fresh.send('chat',crypto.randomUUID(),'blocked'),/настройте/);
  await reject(()=>b.restoreHistory(backup.archive,backup.key),/другому аккаунту/);
  passed.push('Authenticated recovery restores readable history without replacing keys or allowing send');

  // A second chat needs a fresh one-time package after the first package was consumed.
  await b.enroll();await a.activate('second',['alice','bob']);await b.sync('second');
  await a.send('second',crypto.randomUUID(),'Другой чат');await b.sync('second');
  assert((await b.messages('second'))[0].body==='Другой чат','Consumed KeyPackage reused');
  passed.push('Consumed key packages are replenished before another chat enrollment');

  // A valid package of a different, already trusted device is still the wrong recipient.
  await a.store.apply('create',{group_id:'binding'});const kp=await b.store.apply('key_package',{});
  const rev=(await a.store.read()).revision;
  await reject(()=>a.store.apply('add',{group_id:'binding',key_packages:[kp.key_package],expected_devices:[ac.identity.device_id]},{outboxId:crypto.randomUUID()}),/PACKAGE_DEVICE_MISMATCH/);
  assert((await a.store.read()).revision===rev,'Wrong recipient changed crypto state');
  passed.push('Cryptographic package identity must match the explicitly selected device');
  a.close();b.close();fresh.close();
  for(const name of [db,db+'-restored'])await new Promise((ok,no)=>{const r=indexedDB.deleteDatabase(name);r.onsuccess=ok;r.onerror=no;});
  return passed;
}
