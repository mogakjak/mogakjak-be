import test from 'node:test';
import assert from 'node:assert/strict';
import { GroupChatRecovery, ChatTransportError, sequence } from './recovery.mjs';
import { bindChatSubscriptions, bindChatRecoveryTriggers } from './stomp-bindings.mjs';

export const id = n => `00000000-0000-0000-0000-${BigInt(n).toString(16).padStart(12, '0')}`;
const groupId = id(1), userId = id(2), peerId = id(3);
let nextId = 1000;
export const message = (position, sender = peerId) => ({ id: id(nextId++), groupId, sequence: String(position),
  clientMessageId: id(nextId++), content: `message ${position}`, sentAt: '2026-12-15T10:00:00+09:00',
  sender: { userId: sender, nickname: 'current', profileUrl: null, groupRole: 'MEMBER', isDeleted: false } });
const clone = value => structuredClone(value);
const deferred = () => { let resolve, reject; const promise = new Promise((a, b) => { resolve = a; reject = b; }); return { promise, resolve, reject }; };
class Clock {
  time = 100_000; next = 0; timers = new Map();
  now = () => this.time;
  schedule = (callback, delay) => { const key = ++this.next; this.timers.set(key, { callback, at: this.time + delay }); return key; };
  cancel = key => this.timers.delete(key);
  tick(ms) { this.time += ms; for (const [key, timer] of [...this.timers]) if (timer.at <= this.time && this.timers.delete(key)) timer.callback(); }
}
export function harness(rows = [], overrides = {}) {
  const clock = new Clock(), queries = [], sent = [], waits = [], changes = [], errors = [];
  const transport = {
    async page(query) {
      queries.push(clone(query)); const upper = query.snapshotSequence ?? rows.at(-1)?.sequence ?? '0';
      const matching = rows.filter(row => sequence(row.sequence) <= sequence(upper) && (query.afterSequence === undefined || sequence(row.sequence) > sequence(query.afterSequence)));
      const items = query.afterSequence === undefined ? matching.slice(-query.limit) : matching.slice(0, query.limit);
      const more = matching.length > items.length;
      return clone({ items, snapshotSequence: upper, hasMore: more, nextBeforeSequence: query.afterSequence === undefined && more ? items[0].sequence : null,
        nextAfterSequence: query.afterSequence !== undefined && more ? items.at(-1).sequence : null });
    },
    async send(body) { sent.push(clone(body)); const row = { ...message(rows.length + 1, userId), ...body }; rows.push(row); return clone(row); },
  };
  const session = new GroupChatRecovery({ groupId, userId, transport, now: clock.now, schedule: clock.schedule, cancel: clock.cancel,
    retryWait: async delay => waits.push(delay), random: () => 0.5, onChange: state => changes.push(state), onError: error => errors.push(error), ...overrides });
  let generation;
  const receive = (event, subscriptionId = 'g') => session.receive(event, { generation, subscriptionId });
  return { session, transport, rows, clock, queries, sent, waits, changes, errors, receive,
    begin() { generation = session.begin({ groupSubscriptionId: 'g', personalSubscriptionId: 'p' }); return generation; },
    async ready() { this.begin(); receive({ type: 'CHAT_SUBSCRIPTION_READY', subscriptionId: 'g' }); receive({ type: 'CHAT_SUBSCRIPTION_READY', subscriptionId: 'p' }, 'p'); await session.settled(); },
    live(row) { receive({ type: 'CHAT_MESSAGE_CREATED', message: row }); },
  };
}

test('queries only after both exact subscription READY frames; stale callbacks and selector-like mismatches do nothing', async () => {
  const h = harness(); const generation = h.begin();
  h.session.receive({ type: 'CHAT_SUBSCRIPTION_READY', subscriptionId: 'g' }, { generation: generation - 1, subscriptionId: 'g' });
  h.receive({ type: 'CHAT_SUBSCRIPTION_READY', subscriptionId: 'p' }, 'g'); assert.equal(h.queries.length, 0);
  h.receive({ type: 'CHAT_SUBSCRIPTION_READY', subscriptionId: 'g' }); assert.equal(h.queries.length, 0);
  h.receive({ type: 'CHAT_SUBSCRIPTION_READY', subscriptionId: 'p' }, 'p'); await h.session.settled();
  assert.deepEqual(h.queries, [{ limit: 50 }, { afterSequence: '0', limit: 100 }]); h.session.close();
});
test('missing READY times out without speculative history requests', () => {
  const h = harness(); h.begin(); h.clock.tick(10_000);
  assert.equal(h.session.snapshot().phase, 'offline'); assert.equal(h.errors[0].code, 'CHAT_SUBSCRIPTION_TIMEOUT'); assert.equal(h.queries.length, 0); h.session.close();
});
test('initial latest/subscribe race merges buffered live frame and immediate catch-up exactly once', async () => {
  const h = harness(); const original = h.transport.page;
  h.transport.page = async query => {
    const result = await original(query);
    if (query.afterSequence === undefined) { const row = message(1); h.rows.push(row); h.live(row); }
    return result;
  };
  await h.ready(); assert.equal(h.session.snapshot().messages.length, 1); assert.equal(h.session.snapshot().completedSequence, '1');
  assert.equal(h.session.snapshot().preview.sequence, '1'); h.session.close();
});
test('45 before 44 never skips after=43; overlap and delayed duplicate do not rewind preview', async () => {
  const h = harness(Array.from({ length: 43 }, (_, i) => message(i + 1))); await h.ready();
  h.rows.push(message(44), message(45)); h.live(h.rows.at(-1)); const expires = h.session.snapshot().preview.expiresAt;
  assert.equal(h.session.snapshot().completedSequence, '43'); await h.session.sync();
  assert.equal(h.queries.at(-1).afterSequence, '43'); assert.equal(h.session.snapshot().messages.length, 45);
  h.clock.tick(1000); h.live(h.rows.at(-2)); h.live(h.rows.at(-1));
  assert.equal(h.session.snapshot().preview.sequence, '45'); assert.equal(h.session.snapshot().preview.expiresAt, expires); h.session.close();
});
test('multi-page recovery freezes upper bound while higher live events arrive; next round catches the tail', async () => {
  const h = harness(); await h.ready(); h.rows.push(...Array.from({ length: 205 }, (_, i) => message(i + 1)));
  const page = h.transport.page;
  h.transport.page = async query => {
    if (query.afterSequence === '100') { h.rows.push(message(206)); h.live(h.rows.at(-1)); }
    return page(query);
  };
  await h.session.sync();
  assert.equal(h.session.snapshot().completedSequence, '205'); assert.equal(h.session.snapshot().highestObservedSequence, '206');
  assert.deepEqual(h.queries.slice(-3), [{ afterSequence: '0', limit: 100 }, { afterSequence: '100', limit: 100, snapshotSequence: '205' }, { afterSequence: '200', limit: 100, snapshotSequence: '205' }]);
  h.clock.tick(0); await h.session.settled(); assert.equal(h.session.snapshot().completedSequence, '206');
  assert.equal(h.session.snapshot().messages.length, 206); h.session.close();
});
test('failed second page retains old completed position; retry replays first page without duplicates or previews', async () => {
  const h = harness(); await h.ready(); h.rows.push(...Array.from({ length: 205 }, (_, i) => message(i + 1)));
  const page = h.transport.page; let fail = true;
  h.transport.page = query => query.afterSequence === '100' && fail ? Promise.reject(new ChatTransportError(503)) : page(query);
  await assert.rejects(h.session.sync()); assert.equal(h.session.snapshot().completedSequence, '0'); assert.equal(h.session.snapshot().messages.length, 100);
  fail = false; await h.session.sync(); assert.equal(h.session.snapshot().completedSequence, '205');
  assert.equal(h.session.snapshot().messages.length, 205); assert.equal(h.session.snapshot().preview, null); h.session.close();
});
test('response lost after save retries immutable id/body, merges socket echo, and creates one visible row', async () => {
  const h = harness(); await h.ready(); const sent = []; let saved;
  h.transport.send = async body => {
    sent.push(clone(body));
    if (!saved) { saved = { ...message(1, userId), ...body }; h.rows.push(saved); h.live(saved); throw new ChatTransportError(); }
    return clone(saved);
  };
  const request = h.session.createRequest(' \n😀 **original**\t', id(90)); await h.session.transmit(request);
  assert.deepEqual(sent, [{ clientMessageId: id(90), content: ' \n😀 **original**\t' }, { clientMessageId: id(90), content: ' \n😀 **original**\t' }]);
  assert.equal(h.session.snapshot().messages.length, 1); assert.equal(h.session.snapshot().requests[0].status, 'sent');
  assert.equal(h.session.snapshot().preview, null); h.session.close();
});
test('three transient attempts then manual retry keep the same request id and draft', async () => {
  const h = harness(); await h.ready(); let calls = 0; h.transport.send = async () => { calls++; throw new ChatTransportError(503); };
  const request = h.session.createRequest('draft', id(91)); await assert.rejects(h.session.transmit(request));
  assert.equal(calls, 3); assert.deepEqual(h.waits, [500, 1000]); assert.equal(h.session.snapshot().requests[0].content, 'draft');
  assert.throws(() => h.session.createRequest('edited', id(91)), { status: 409 });
  h.transport.send = async body => ({ ...message(1, userId), ...body }); await h.session.transmit(request);
  assert.equal(h.session.snapshot().requests[0].clientMessageId, request); assert.equal(h.session.snapshot().requests[0].attempts, 4); h.session.close();
});
for (const [status, phase] of [[400, 'ready'], [401, 'auth-required'], [403, 'ended'], [404, 'ended'], [409, 'ready']]) {
  test(`${status} stops this send; connection phase is ${phase}`, async () => {
    const h = harness(); await h.ready(); let calls = 0; h.transport.send = async () => { calls++; throw new ChatTransportError(status); };
    await assert.rejects(h.session.transmit(h.session.createRequest('keep', id(92))));
    assert.equal(calls, 1); assert.equal(h.session.snapshot().phase, phase); h.clock.tick(60_000);
    await h.session.settled(); assert.equal(calls, 1); if (phase !== 'ready') assert.equal(h.queries.length, 2);
    assert.equal(h.session.snapshot().requests[0].content, 'keep'); h.session.close();
  });
}
test('after auth refresh a new connection may resend original request, but access-ended requires a new session', async () => {
  const h = harness(); await h.ready(); const request = h.session.createRequest('same', id(93));
  h.transport.send = async () => { throw new ChatTransportError(401); }; await assert.rejects(h.session.transmit(request));
  h.transport.send = async body => ({ ...message(1, userId), ...body }); await h.ready(); await h.session.transmit(request);
  h.receive({ type: 'CHAT_ACCESS_REVOKED', groupId }, 'p'); assert.equal(h.session.snapshot().messages.length, 0);
  assert.throws(() => h.begin()); h.session.close();
});
test('old generation HTTP response and callbacks cannot populate a newly connected session', async () => {
  const h = harness(); const late = deferred(); const page = h.transport.page; let first = true;
  h.transport.page = query => { if (first) { first = false; return late.promise; } return page(query); };
  const oldGeneration = h.begin(); h.receive({ type: 'CHAT_SUBSCRIPTION_READY', subscriptionId: 'g' }); h.receive({ type: 'CHAT_SUBSCRIPTION_READY', subscriptionId: 'p' }, 'p');
  const old = h.session.settled(); h.session.disconnect(); await h.ready();
  const row = message(1); late.resolve({ items: [row], hasMore: false, nextAfterSequence: null, snapshotSequence: '1' });
  await assert.rejects(old, { name: 'AbortError' });
  h.session.receive({ type: 'CHAT_MESSAGE_CREATED', message: row }, { generation: oldGeneration, subscriptionId: 'g' });
  assert.equal(h.session.snapshot().completedSequence, '0'); assert.equal(h.session.snapshot().messages.length, 0); h.session.close();
});
test('preview expires at original receipt+30s even across disconnect; own/duplicate/history messages never restart it', async () => {
  const h = harness(); await h.ready(); const row = message(1); h.rows.push(row); h.live(row);
  const expiresAt = h.session.snapshot().preview.expiresAt; h.clock.tick(10_000); h.live(row);
  h.session.disconnect(); h.clock.tick(20_000);
  assert.equal(h.session.snapshot().preview, null); assert.equal(h.changes.at(-1).preview, null);
  await h.ready(); assert.equal(h.session.snapshot().preview, null); assert.equal(expiresAt, 130_000); h.session.close();
});
test('15s polling repairs dropped Redis event, with one recovery in flight and one coalesced follow-up', async () => {
  const h = harness(); await h.ready(); h.rows.push(message(1)); const hold = deferred(); const page = h.transport.page;
  let active = 0, maximum = 0, pause = true;
  h.transport.page = async query => { maximum = Math.max(maximum, ++active); if (pause) await hold.promise; const result = await page(query); active--; return result; };
  h.clock.tick(15_000); const one = h.session.settled(); assert.equal(h.session.sync(), one); assert.equal(h.session.sync(), one);
  pause = false; hold.resolve(); await one; assert.equal(maximum, 1); assert.equal(h.session.snapshot().messages.length, 1);
  assert.equal(h.session.snapshot().preview, null); h.clock.tick(0); await h.session.settled();
  const total = h.queries.length; h.session.close(); h.clock.tick(60_000); assert.equal(h.queries.length, total);
});
test('sender invalidation during refresh discards stale result and old history cannot overwrite current cache', async () => {
  const row = message(1); const h = harness([row]); let calls = 0;
  h.transport.senders = async ids => {
    calls++; if (calls === 1) { h.receive({ type: 'CHAT_SENDERS_INVALIDATED', groupId, userIds: ids }); return { items: [{ ...row.sender, nickname: 'stale' }] }; }
    return { items: [{ ...row.sender, nickname: 'latest', groupRole: 'HOST' }] };
  };
  await h.ready(); assert.equal(h.session.snapshot().messages[0].sender.nickname, 'latest'); assert.equal(calls, 2);
  h.live(row); assert.equal(h.session.snapshot().messages[0].sender.groupRole, 'HOST'); h.session.close();
});
test('sequence comparisons beyond 2^53 preserve integer order and fixed upper bound', async () => {
  const h = harness([message('9007199254740992')]); await h.ready();
  h.rows.push(message('9007199254740993'), message('9007199254740994')); h.live(h.rows.at(-1)); await h.session.sync();
  assert.equal(h.queries.at(-1).afterSequence, '9007199254740992');
  assert.deepEqual(h.session.snapshot().messages.map(row => row.sequence), ['9007199254740992', '9007199254740993', '9007199254740994']); h.session.close();
});
test('non-advancing cursor is rejected instead of looping or acknowledging missing messages', async () => {
  const h = harness(); await h.ready(); h.transport.page = async () => ({ items: [], snapshotSequence: '1', hasMore: true, nextAfterSequence: '0' });
  await assert.rejects(h.session.sync(), { code: 'CHAT_PROTOCOL_ERROR' }); assert.equal(h.session.snapshot().completedSequence, '0'); assert.equal(h.session.snapshot().phase, 'blocked'); h.session.close();
});
test('STOMP binding uses two exact ids, preserves unrelated subscriptions and provides immediate focus/online triggers', async () => {
  const h = harness(), subscriptions = []; let stops = 0;
  const binding = bindChatSubscriptions({ subscribe: (path, callback, headers) => { subscriptions.push({ path, callback, headers }); return { unsubscribe: () => stops++ }; } }, h.session);
  for (const subscription of subscriptions) subscription.callback({ body: JSON.stringify({ type: 'CHAT_SUBSCRIPTION_READY', subscriptionId: subscription.headers.id }) });
  await h.session.settled(); assert.equal(h.queries.length, 2);
  const window = new EventTarget(), document = new EventTarget(); document.visibilityState = 'visible';
  const unbind = bindChatRecoveryTriggers(h.session, { window, document }); h.rows.push(message(1)); window.dispatchEvent(new Event('online')); await h.session.settled();
  assert.equal(h.session.snapshot().completedSequence, '1'); unbind(); binding.disconnect(); assert.equal(stops, 2); h.session.close();
});

test('an invalid old STOMP frame and old disconnect cannot stop the newer connection', async () => {
  const h = harness(), subscriptions = [];
  const client = { subscribe(path, callback, headers) { subscriptions.push({ path, callback, headers }); return { unsubscribe() {} }; } };
  const old = bindChatSubscriptions(client, h.session); const oldFrames = subscriptions.slice();
  const current = bindChatSubscriptions(client, h.session);
  for (const subscription of subscriptions.slice(2)) subscription.callback({ body: JSON.stringify({ type: 'CHAT_SUBSCRIPTION_READY', subscriptionId: subscription.headers.id }) });
  await h.session.settled(); oldFrames[0].callback({ body: 'malformed stale frame' }); old.disconnect();
  assert.equal(h.session.snapshot().phase, 'ready'); current.close();
});
test('input failure leaves live chat usable and concurrent manual send calls share one in-flight request', async () => {
  const h = harness(); await h.ready();
  h.transport.send = async () => { throw new ChatTransportError(400, 'CHAT_EMPTY_CONTENT'); };
  await assert.rejects(h.session.transmit(h.session.createRequest('', id(94)))); assert.equal(h.session.snapshot().phase, 'ready');
  const hold = deferred(); let calls = 0;
  h.transport.send = async body => { calls++; await hold.promise; return { ...message(1, userId), ...body }; };
  const request = h.session.createRequest('corrected', id(95)); const first = h.session.transmit(request), duplicate = h.session.transmit(request);
  assert.equal(first, duplicate); assert.equal(calls, 1); hold.resolve(); await first;
  assert.equal(h.session.snapshot().requests.at(-1).status, 'sent'); h.session.close();
});
test('sender revalidation batches at most one hundred identities and runs after missing messages are recovered', async () => {
  const h = harness(); await h.ready();
  for (let i = 1; i <= 205; i++) h.rows.push(message(i, id(100_000 + i)));
  const sizes = []; h.transport.senders = async ids => { sizes.push(ids.length); return { items: ids.map(userId => ({ userId, nickname: 'latest', profileUrl: null, groupRole: null, isDeleted: false })) }; };
  await h.session.sync(); assert.deepEqual(sizes, [100, 100, 5]);
  assert.equal(h.session.snapshot().messages[0].sender.nickname, 'latest'); h.session.close();
});

test('valid uppercase UUID inputs use the server canonical UUID spelling without changing message text', async () => {
  const group = id(0xaaaa), user = id(0xbbbb), request = id(0xcccc);
  const h = harness([], { groupId: group.toUpperCase(), userId: user.toUpperCase() }); await h.ready();
  let body;
  h.transport.send = async value => { body = clone(value); return { ...message(1, user), groupId: group, ...value }; };
  const actual = h.session.createRequest('e\u0301 😀 ', request.toUpperCase()); assert.equal(actual, request);
  await h.session.transmit(actual); assert.deepEqual(body, { clientMessageId: request, content: 'e\u0301 😀 ' });
  assert.equal(h.session.snapshot().messages[0].groupId, group); h.session.close();
});
