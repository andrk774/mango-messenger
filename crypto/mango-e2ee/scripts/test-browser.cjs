// Run after build.sh web. Requires Playwright/Chromium (PLAYWRIGHT_MODULE/CHROME_PATH optional).
const {chromium} = require(process.env.PLAYWRIGHT_MODULE || 'playwright');
const http = require('node:http');
const fs = require('node:fs/promises');
const path = require('node:path');
const root = path.resolve(__dirname, '..');
const server = http.createServer(async (req, res) => {
  if (req.url === '/') {res.setHeader('Content-Type', 'text/html');res.end('<!doctype html><title>Local E2EE transaction tests</title>');return;}
  try {
    const url = new URL(req.url, 'http://localhost');
    const file = path.resolve(root, '.' + url.pathname);
    if (!file.startsWith(root + path.sep)) throw Error('path');
    res.setHeader('Content-Type', file.endsWith('.wasm') ? 'application/wasm' : 'text/javascript');
    res.end(await fs.readFile(file));
  } catch {res.writeHead(404);res.end();}
});
(async () => {
  await new Promise(resolve => server.listen(0, '127.0.0.1', resolve));
  const browser = await chromium.launch({headless: true, ...(process.env.CHROME_PATH ? {executablePath: process.env.CHROME_PATH} : {})});
  try {
    const page = await browser.newPage();
    await page.goto(`http://127.0.0.1:${server.address().port}`);
    const results = await page.evaluate(async () => {
      const {default: init, transition} = await import('/build/web/mango_e2ee.js');
      const {MlsStore} = await import('/web/durable-store.mjs');
      await init();
      const passed = [];
      const assert = (condition, message) => {if (!condition) throw Error(message);};
      const reject = async (fn, pattern) => {try {await fn();} catch(e) {assert(pattern.test(e.message), e.message);return;} throw Error('Expected rejection: ' + pattern);};
      const dbName = `test-${crypto.randomUUID()}`;
      const a = await MlsStore.open('alice', transition, dbName);
      let b = await MlsStore.open('bob', transition, dbName);
      await a.initialize(); await b.initialize();
      const ai = await a.apply('identity', {}), bi = await b.apply('identity', {});
      const challenge=btoa(String.fromCharCode(...crypto.getRandomValues(new Uint8Array(32))));
      const session=crypto.randomUUID();
      const proof=await a.apply('session_proof',{session_id:session,challenge});
      const bytes=s=>Uint8Array.from(atob(s),c=>c.charCodeAt(0));
      const publicKey=await crypto.subtle.importKey('raw',bytes(ai.identity.signing_key),'Ed25519',false,['verify']);
      const signature=bytes(proof.signature);
      const binding=`mango-e2ee-session-v1\nalice\n${session}\n${ai.identity.device_id}\n${challenge}`;
      assert(await crypto.subtle.verify('Ed25519',publicKey,signature,new TextEncoder().encode(binding)),'Invalid Rust session signature');
      assert(!await crypto.subtle.verify('Ed25519',publicKey,signature,new TextEncoder().encode(binding.replace(session,crypto.randomUUID()))),'Signature accepted another session');
      await reject(()=>a.apply('session_proof',{session_id:session,challenge:'AA=='}),/INVALID_CHALLENGE/);
      passed.push('Real WASM session proof verified independently by browser Ed25519; changed session rejected');
      await a.apply('trust_device', {identity: bi.identity, confirmed_fingerprint: bi.fingerprint});
      await b.apply('trust_device', {identity: ai.identity, confirmed_fingerprint: ai.fingerprint});
      await a.apply('create', {group_id: 'chat'});
      const kp = await b.apply('key_package', {});
      const change = await a.apply('add', {group_id: 'chat', key_packages: [kp.key_package]}, {outboxId: 'membership-1'});
      await reject(() => a.acknowledge('membership-1'), /commit_accepted/);
      await a.apply('commit_accepted', {group_id: 'chat'}, {acknowledgeId: 'membership-1'});
      await b.apply('join', {group_id: 'chat', welcome: change.welcome}, {inboxId: 'welcome-1'});
      passed.push('WASM group enrollment with explicitly verified device keys');
      await reject(() => a.apply('send', {group_id: 'chat', plaintext: btoa('blocked')}), /durable outbox/);
      const sent = await a.apply('send', {group_id: 'chat', plaintext: btoa('private-message-one')}, {outboxId: 'message-1'});
      const retry = await a.apply('send', {group_id: 'chat', plaintext: btoa('private-message-one')}, {outboxId: 'message-1'});
      assert(retry.alreadyQueued && sent.ciphertext === retry.ciphertext, 'retry changed ciphertext');
      const queued = await a.pending('message-1');
      await reject(() => a.apply('send',{group_id:'chat',plaintext:btoa('changed-content')},{outboxId:'message-1'}),/different content/);
      assert(!JSON.stringify(queued).includes(btoa('private-message-one')), 'plaintext leaked to outbox');
      passed.push('Durable outbound ciphertext reused exactly on retry');
      await a.acknowledge('message-1');
      const sentRevision=(await a.read()).revision;
      const accepted=await a.apply('send',{group_id:'chat',plaintext:btoa('private-message-one')},{outboxId:'message-1'});
      assert(accepted.alreadyAccepted && accepted.ciphertext===sent.ciphertext && (await a.read()).revision===sentRevision && !await a.pending('message-1'),'acknowledged retry reused the ratchet');
      passed.push('Acknowledged operation cannot be encrypted or queued again');
      const received = await b.apply('receive', {group_id: 'chat', ciphertext: sent.ciphertext}, {inboxId: 'event-1'});
      assert(atob(received.plaintext) === 'private-message-one', 'message differs');
      b.close(); b = await MlsStore.open('bob', transition, dbName);
      assert(atob((await b.history('event-1')).plaintext) === 'private-message-one', 'history lost after restart');
      const revision = (await b.read()).revision;
      const replay = await b.apply('receive', {group_id: 'chat', ciphertext: sent.ciphertext}, {inboxId: 'event-1'});
      assert(replay.alreadyReceived && (await b.read()).revision === revision, 'replay advanced ratchet');
      await reject(() => b.apply('receive', {group_id: 'chat', ciphertext: btoa('altered')}, {inboxId: 'event-1'}), /different content/);
      passed.push('Received history and ratchet survive reopening; relay replay is idempotent');
      const bad = await a.apply('send', {group_id: 'chat', plaintext: btoa('next')}, {outboxId: 'message-2'});
      const tampered = atob(bad.ciphertext).split(''); tampered[tampered.length-1] = String.fromCharCode(tampered.at(-1).charCodeAt(0)^1);
      await reject(() => b.apply('receive', {group_id: 'chat', ciphertext: btoa(tampered.join(''))}, {inboxId: 'event-2'}), /AUTHENTICATION_FAILED/);
      assert((await b.read()).revision === revision, 'failed decrypt changed state');
      await b.apply('receive', {group_id: 'chat', ciphertext: bad.ciphertext}, {inboxId: 'event-2'});
      passed.push('Tampered ciphertext never advances persistent receiving state');
      const secondTab = await MlsStore.open('alice', transition, dbName);
      const race = await Promise.allSettled([
        a.apply('send', {group_id: 'chat', plaintext: btoa('tab-a')}, {outboxId: 'race-a'}),
        secondTab.apply('send', {group_id: 'chat', plaintext: btoa('tab-b')}, {outboxId: 'race-b'}),
      ]);
      assert(race.filter(r => r.status === 'fulfilled').length === 1, 'concurrent sending reused state');
      const loser = race[0].status === 'rejected' ? 'race-a' : 'race-b';
      assert(!await a.pending(loser), 'losing transaction left an outbox item');
      passed.push('Concurrent tabs cannot consume the same sending state');
      // Force an IDB quota/write error after the crypto engine already created a message.
      const beforeAbort = (await a.read()).revision;
      const originalAdd = IDBObjectStore.prototype.add;
      IDBObjectStore.prototype.add = function(...args) {
        if (this.name === 'outbox') { this.transaction.abort(); throw new DOMException('Simulated quota failure', 'QuotaExceededError'); }
        return originalAdd.apply(this, args);
      };
      // A rejected completed(tx) promise is observed by the implementation even for synchronous IDB errors.
      try {await reject(() => a.apply('send', {group_id: 'chat', plaintext: btoa('not committed')}, {outboxId: 'aborted'}), /quota|abort/i);}
      finally {IDBObjectStore.prototype.add = originalAdd;}
      assert((await a.read()).revision === beforeAbort && !await a.pending('aborted'), 'aborted transaction persisted partial state');
      passed.push('Aborted persistence cannot expose a queued message or advance the ratchet');
      const stored = await new Promise((resolve, reject) => {
        const req = a.db.transaction('history').objectStore('history').get('alice:message-1');req.onsuccess=()=>resolve(req.result);req.onerror=()=>reject(req.error);
      });
      assert(stored.ciphertext instanceof ArrayBuffer && !('plaintext' in stored), 'history not encrypted');
      assert(!(await a.readKey()).extractable, 'local key extractable');
      passed.push('Local history encrypted; WebCrypto storage key non-extractable');
      a.close();b.close();secondTab.close();await new Promise(resolve => {const r=indexedDB.deleteDatabase(dbName);r.onsuccess=resolve;r.onerror=resolve;});
      const {deliveryScenarios} = await import('/scripts/relay-scenarios.mjs');
      passed.push(...await deliveryScenarios(transition));
      const {chatScenarios} = await import('/scripts/chat-scenarios.mjs');
      passed.push(...await chatScenarios(transition));
      return passed;
    });
    console.log(JSON.stringify({passed: results.length, checks: results}, null, 2));
  } finally {await browser.close();server.close();}
})().catch(error => {console.error(error);server.close();process.exitCode=1;});
