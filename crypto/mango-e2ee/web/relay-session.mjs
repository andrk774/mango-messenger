// Delivery only. `request` must be bound to store.accountId for the whole call;
// never substitute another user's session during a refresh or account switch.
// It receives only public IDs and ciphertext, and must throw on non-2xx responses.
const validId = value => typeof value === 'string' && /^[a-zA-Z0-9-]{1,128}$/.test(value);
const integer = value => Number.isSafeInteger(value) && value >= 0;

export class MlsRelaySession {
  constructor(store, request) {
    this.store = store;
    this.request = request;
  }

  async locked(action) {
    if (!navigator.locks) throw Error('This browser cannot coordinate encrypted delivery between tabs');
    return navigator.locks.request(`mango-mls-delivery:${this.store.db.name}:${this.store.accountId}`, action);
  }

  async identity() {
    const {state} = await this.store.read();
    if (!state || state.identity.account_id !== this.store.accountId) throw Error('E2EE device not initialized');
    return state.identity;
  }

  groupPath(group) {
    if (!validId(group)) throw Error('Invalid conversation');
    return `/e2ee/conversations/${encodeURIComponent(group)}`;
  }

  async flush() { return this.locked(() => this.flushLocked()); }

  async flushLocked(membershipOnly=false) {
    const identity = await this.identity();
    let sent = 0;
    // Rotate compromised keys before releasing queued application messages.
    const queue=(await this.store.queued()).filter(o=>!membershipOnly||o.command!=='send')
      .sort((a,b)=>Number(a.command==='send')-Number(b.command==='send'));
    for (let operation of queue.slice(0, 100)) {
      for(let attempt=0;attempt<3;attempt++) {
      const commit = ['add', 'remove', 'set_controllers'].includes(operation.command);
      if (!commit && operation.command !== 'send') throw Error('Unsupported encrypted operation');
      const w = operation.wire;
      if (!integer(w.epoch)) throw Error('Invalid encrypted epoch');
      // Explicit whitelist; no local history, source text or private state is serialized.
      const body = {deviceId: identity.device_id, operationId: w.deliveryId || operation.id, epoch: w.epoch,
        kind: commit ? 'COMMIT' : 'MESSAGE', ciphertext: commit ? w.commit : w.ciphertext,
        ...(commit ? {welcome: w.welcome ?? null, members: w.members} : {})};
      let receipt;
      try { receipt = await this.request(this.store.accountId, this.groupPath(operation.groupId) + '/events', body, 'POST'); }
      catch(error) {
        if(error.status!==409 || attempt===2)throw error;
        // Retry exact ciphertext first: an accepted operation with a lost receipt
        // must be acknowledged, not encrypted and delivered a second time.
        await this.pullLocked(operation.groupId,undefined,commit);
        const history=await this.store.history(operation.id);
        await this.store.apply(operation.command,history.request,{outboxId:operation.id,rebase:true});
        operation=await this.store.pending(operation.id);
        if(!operation){sent++;break;}
        continue;
      }
      if (!receipt || !integer(receipt.sequence) || receipt.sequence < 1 || receipt.epoch !== w.epoch + (commit ? 1 : 0)) {
        throw Error('Invalid relay acknowledgement; encrypted operation retained');
      }
      if (commit) {
        // Earlier peer messages belong to the previous epoch. Consume them before
        // merging our commit; never skip them by setting the cursor to the receipt.
        await this.pullLocked(operation.groupId, receipt.sequence);
        await this.store.apply('commit_accepted', {group_id: operation.groupId}, {acknowledgeId: operation.id});
      }
      else await this.store.acknowledge(operation.id);
      // Do not advance the incoming cursor to this receipt: earlier peer events may still be unread.
      sent++;
      break;
      }
    }
    return sent;
  }

  async pull(group) { return this.locked(() => this.pullLocked(group)); }

  async pullLocked(group, beforeSequence, reconcilePending=false) {
    const identity = await this.identity();
    let received = 0;
    for (let page = 0; page < 10; page++) {
      const cursor = await this.store.cursor(group);
      const result = await this.request(this.store.accountId, this.groupPath(group) +
        `/events?deviceId=${encodeURIComponent(identity.device_id)}&after=${cursor}`, undefined, 'GET');
      if (!result || !Array.isArray(result.items) || result.items.length > 100) throw Error('Invalid encrypted delivery page');
      let prior = cursor;
      const ids = new Set();
      for (const event of result.items) {
        if (!validId(event.eventId) || ids.has(event.eventId) || !integer(event.sequence) || event.sequence <= prior ||
            !['WELCOME', 'COMMIT', 'MESSAGE'].includes(event.kind) || typeof event.ciphertext !== 'string' || event.ciphertext.length > 2_796_204) {
          throw Error('Invalid encrypted delivery order or envelope');
        }
        ids.add(event.eventId); prior = event.sequence;
      }
      for (const event of result.items) {
        if (beforeSequence !== undefined && event.sequence >= beforeSequence) return received;
        const welcome = event.kind === 'WELCOME';
        await this.store.apply(welcome ? 'join' : 'receive', {group_id: group,
          [welcome ? 'welcome' : 'ciphertext']: event.ciphertext,
          ...(!welcome&&reconcilePending?{reconcile_pending:true}:{})}, {inboxId: event.eventId,
          sequence: event.sequence, ...(welcome ? {} : {expectedKind: event.kind.toLowerCase()})});
        received++;
      }
      if (result.items.length < 100) return received;
    }
    if (beforeSequence !== undefined) throw Error('Earlier messages still pending; membership operation retained for retry');
    return received;
  }

  async sync(groups) {
    return this.locked(async () => {
      const sent = await this.flushLocked();
      let received = 0;
      for (const group of new Set(groups)) received += await this.pullLocked(group);
      return {sent, received};
    });
  }
}
