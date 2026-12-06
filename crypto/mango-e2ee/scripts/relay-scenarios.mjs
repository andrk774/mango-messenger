import {MlsStore} from '../web/durable-store.mjs';
import {MlsRelaySession} from '../web/relay-session.mjs';

// Real WASM/IndexedDB with deterministic fault-injecting delivery transport.
// This is not a test of the production HTTP server.
export async function deliveryScenarios(transition) {
  const passed = [];
  const assert = (test, message) => {if (!test) throw Error(message);};
  const reject = async (action, pattern) => {
    try {await action();} catch(e) {assert(pattern.test(e.message), e.message);return;}
    throw Error('Expected failure: ' + pattern);
  };
  const name = `delivery-${crypto.randomUUID()}`;
  let a = await MlsStore.open('alice', transition, name);
  let b = await MlsStore.open('bob', transition, name);
  await a.initialize();await b.initialize();
  const ai = await a.apply('identity', {}), bi = await b.apply('identity', {});
  await a.apply('trust_device', {identity: bi.identity, confirmed_fingerprint: bi.fingerprint});
  await b.apply('trust_device', {identity: ai.identity, confirmed_fingerprint: ai.fingerprint});
  await a.apply('create', {group_id: 'chat'});
  const kp = await b.apply('key_package', {});
  await a.apply('add', {group_id: 'chat', key_packages: [kp.key_package]}, {outboxId: 'add-bob'});

  let seq = 0, epoch = 0, loseResponse = true, invalidReceipt = false, corrupt = false, wrongKind = false, reverse = false;
  const accepted = new Map(), deliveries = new Map([[ai.identity.device_id, []], [bi.identity.device_id, []]]);
  const attempts = [];
  let members = [ai.identity.device_id];
  const request = async (account, path, body, method) => {
    if (method === 'POST') {
      assert(!('plaintext' in body) && !('state' in body) && !JSON.stringify(body).includes(btoa('private-delivery-text')), 'plaintext reached transport');
      assert(body.deviceId === (account === 'alice' ? ai : bi).identity.device_id, 'account/device swapped');
      attempts.push(JSON.stringify(body));
      const key = body.deviceId + ':' + body.operationId;
      let receipt;
      if (accepted.has(key)) {
        assert(accepted.get(key).wire === JSON.stringify(body), 'retry wire changed');
        receipt = accepted.get(key).receipt;
      } else {
        if (body.epoch !== epoch) throw Error('HTTP 409 stale epoch');
        const next = body.members || members;
        for (const device of new Set([...members, ...next])) {
          if (device === body.deviceId) continue;
          const welcome = !members.includes(device);
          deliveries.get(device).push({eventId: crypto.randomUUID(), sequence: seq + 1,
            kind: welcome ? 'WELCOME' : body.kind, ciphertext: welcome ? body.welcome : body.ciphertext});
        }
        members = next;seq++;if (body.kind === 'COMMIT') epoch++;
        receipt = {sequence: seq, epoch};accepted.set(key, {wire: JSON.stringify(body), receipt});
      }
      if (loseResponse) {loseResponse = false;throw Error('Connection lost after server accepted');}
      return invalidReceipt ? {...receipt, epoch: receipt.epoch + 9} : receipt;
    }
    const url = new URL(path, 'https://relay.invalid');
    const device = url.searchParams.get('deviceId'), after = Number(url.searchParams.get('after'));
    let items = deliveries.get(device).filter(e => e.sequence > after).slice(0, 100).map(e => ({...e}));
    if (wrongKind && items.length) items[0].kind = 'COMMIT';
    if (corrupt && items.length) items[0].ciphertext = btoa('tampered MLS');
    if (reverse) items.reverse();
    return {items};
  };
  let sa = new MlsRelaySession(a, request), sb = new MlsRelaySession(b, request);
  await reject(() => sa.flush(), /Connection lost/);
  assert((await a.queued()).length === 1, 'lost commit acknowledgement discarded the operation');
  a.close();a = await MlsStore.open('alice', transition, name);sa = new MlsRelaySession(a, request);
  await sa.flush();await sb.pull('chat');
  assert(attempts[0] === attempts[1] && epoch === 1 && await b.cursor('chat') === 1, 'commit retried incorrectly');
  passed.push('Membership acknowledgement lost after acceptance survives reopening and retries exact ciphertext');

  await a.apply('send', {group_id: 'chat', plaintext: btoa('private-delivery-text')}, {outboxId: 'sent-once'});
  loseResponse = true;await reject(() => sa.flush(), /Connection lost/);
  const pending = await a.pending('sent-once');
  await sa.flush();assert(!await a.pending('sent-once') && pending, 'delivery acknowledgement lost queue/history');
  assert(await a.cursor('chat') === 0, 'sending receipt skipped unread peer events');
  await sb.pull('chat');
  const event = deliveries.get(bi.identity.device_id).at(-1);
  assert(atob((await b.history(event.eventId)).plaintext) === 'private-delivery-text', 'message not decrypted');
  assert(deliveries.get(bi.identity.device_id).length === 2, 'retry created duplicate delivery');
  passed.push('Lost message response retries bytes without duplicate delivery or advancing incoming cursor');

  for (let i = 0; i < 2; i++) await a.apply('send', {group_id: 'chat', plaintext: btoa('ordered-' + i)}, {outboxId: 'ordered-' + i});
  await sa.flush();
  let revision = (await b.read()).revision, cursor = await b.cursor('chat');
  reverse = true;await reject(() => sb.pull('chat'), /delivery order/);reverse = false;
  assert((await b.read()).revision === revision && await b.cursor('chat') === cursor, 'unsorted batch advanced state');
  wrongKind = true;await reject(() => sb.pull('chat'), /kind conflict/);wrongKind = false;
  assert((await b.read()).revision === revision && await b.cursor('chat') === cursor, 'untrusted event kind advanced state');
  corrupt = true;await reject(() => sb.pull('chat'), /INVALID_WIRE|AUTHENTICATION/);corrupt = false;
  assert((await b.read()).revision === revision && await b.cursor('chat') === cursor, 'tamper consumed receiving state');
  passed.push('Unsorted, mislabeled and tampered relay events cannot advance receiving state or cursor');

  const originalPut = IDBObjectStore.prototype.put;
  IDBObjectStore.prototype.put = function(...args) {
    if (this.name === 'cursors') {this.transaction.abort();throw new DOMException('cursor write failed', 'QuotaExceededError');}
    return originalPut.apply(this, args);
  };
  try {await reject(() => sb.pull('chat'), /cursor write|abort/i);} finally {IDBObjectStore.prototype.put = originalPut;}
  assert((await b.read()).revision === revision && await b.cursor('chat') === cursor, 'partial receive transaction');
  b.close();b = await MlsStore.open('bob', transition, name);sb = new MlsRelaySession(b, request);
  assert(await sb.pull('chat') === 2 && await b.cursor('chat') === seq, 'receive not recoverable');
  passed.push('Cursor write failure rolls back message, ratchet and replay marker; reopen resumes delivery');

  const latest = deliveries.get(bi.identity.device_id).at(-1);
  await reject(() => b.apply('receive', {group_id: 'chat', ciphertext: latest.ciphertext},
    {inboxId: latest.eventId, sequence: latest.sequence + 100, expectedKind: 'message'}), /sequence conflict/);
  await reject(() => b.apply('receive', {group_id: 'chat', ciphertext: latest.ciphertext},
    {inboxId: latest.eventId, sequence: latest.sequence, expectedKind: 'commit'}), /kind conflict/);
  passed.push('An event ID cannot be rebound to another sequence or relay kind');

  await a.apply('send', {group_id: 'chat', plaintext: btoa('invalid-receipt')}, {outboxId: 'invalid-receipt'});
  invalidReceipt = true;await reject(() => sa.flush(), /Invalid relay acknowledgement/);invalidReceipt = false;
  assert(await a.pending('invalid-receipt'), 'invalid acknowledgement dropped ciphertext');
  await sa.flush();
  passed.push('Malformed acknowledgement retains the exact outbound operation');

  await a.apply('send', {group_id: 'chat', plaintext: btoa('two-tabs')}, {outboxId: 'two-tabs'});
  const secondTab = await MlsStore.open('alice', transition, name);
  const beforeAttempts = attempts.length;
  await Promise.all([sa.flush(), new MlsRelaySession(secondTab, request).flush()]);
  assert(attempts.length === beforeAttempts + 1, 'tabs sent concurrently');
  secondTab.close();
  passed.push('Web Locks serialize delivery from two browser tabs');

  const c = await MlsStore.open('carol', transition, name);await c.initialize();
  const ci = await c.apply('identity', {});
  for (const store of [a, b]) await store.apply('trust_device', {identity: ci.identity, confirmed_fingerprint: ci.fingerprint});
  for (const peer of [ai, bi]) await c.apply('trust_device', {identity: peer.identity, confirmed_fingerprint: peer.fingerprint});
  deliveries.set(ci.identity.device_id, []);
  await b.apply('send', {group_id: 'chat', plaintext: btoa('before-add-carol')}, {outboxId: 'before-add-carol'});
  await sb.flush();
  const earlierPeerEvent = deliveries.get(ai.identity.device_id).at(-1);
  const ck = await c.apply('key_package', {});
  await a.apply('add', {group_id: 'chat', key_packages: [ck.key_package]}, {outboxId: 'add-carol'});
  await sa.flush();
  assert(atob((await a.history(earlierPeerEvent.eventId)).plaintext) === 'before-add-carol', 'pending commit lost an earlier peer message');
  await sb.pull('chat');await new MlsRelaySession(c, request).pull('chat');
  c.close();
  passed.push('Earlier peer messages are durably received before acknowledging a membership epoch change');

  await a.apply('send', {group_id: 'chat', plaintext: btoa('conflict')}, {outboxId: 'conflict'});
  epoch++;await reject(() => sa.flush(), /409/);
  assert(await a.pending('conflict'), 'epoch conflict silently discarded or downgraded encrypted operation');
  passed.push('Epoch conflict retains ciphertext and never retries as plaintext');
  a.close();b.close();
  await new Promise((resolve, reject) => {const r = indexedDB.deleteDatabase(name);r.onsuccess = resolve;r.onerror = () => reject(r.error);});
  return passed;
}
