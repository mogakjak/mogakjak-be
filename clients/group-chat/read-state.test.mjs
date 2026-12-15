import test from 'node:test';
import assert from 'node:assert/strict';
import { GroupChatReadState } from './read-state.mjs';
import { ChatTransportError } from './recovery.mjs';
import { harness, id, message, deferred } from './recovery-fixtures.mjs';
const groupId = id(1), userId = id(2);
const state = (read, latest, other) => ({ groupId, lastReadSequence: String(read), latestSequence: String(latest), latestOtherSequence: String(other), hasNew: BigInt(other) > BigInt(read) });
const event = read => ({ type: 'CHAT_READ_STATE_UPDATED', groupId, lastReadSequence: String(read) });

test('before initial state arrives New is unknown; pre-join history does not flash New', () => {
  const model = new GroupChatReadState({ groupId, userId }); model.observe(message(10));
  assert.equal(model.snapshot().hasNew, null); model.mergeState(state(10, 10, 10)); assert.equal(model.snapshot().hasNew, false);
});
test('own messages never create New and a late read event cannot hide a newer peer message', () => {
  const model = new GroupChatReadState({ groupId, userId }); model.mergeState(state(40, 40, 40));
  model.observe(message(41, userId)); assert.equal(model.snapshot().hasNew, false);
  model.observe(message(42)); model.mergeEvent(event(41)); assert.equal(model.snapshot().hasNew, true);
  model.mergeEvent(event(42)); model.mergeEvent(event(40)); assert.equal(model.snapshot().lastReadSequence, '42'); assert.equal(model.snapshot().hasNew, false);
});
test('stale HTTP state and events merge max positions without overwriting newer local peer sequence', () => {
  const model = new GroupChatReadState({ groupId, userId }); model.mergeState(state(20, 20, 20)); model.observe(message(22));
  model.mergeState(state(21, 21, 21)); assert.equal(model.snapshot().hasNew, true);
  model.mergeEvent(event(22)); model.mergeState(state(19, 20, 20)); assert.equal(model.snapshot().hasNew, false); assert.equal(model.snapshot().lastReadSequence, '22');
});
test('different groups and read positions beyond actual received messages cannot be marked', () => {
  const model = new GroupChatReadState({ groupId, userId }); model.mergeState(state(0, 50, 50));
  assert.throws(() => model.markRendered('50'), RangeError); model.observe(message(49)); model.markRendered('49');
  model.mergeEvent({ ...event(50), groupId: id(99) }); assert.equal(model.snapshot().lastReadSequence, '0'); assert.equal(model.snapshot().renderedSequence, '49');
});
test('collapsed window never confirms; open waits for the UI rendered callback instead of acknowledging server head', async () => {
  const h = harness([message(1)]); const confirms = [];
  h.transport.state = async () => state(0, 2, 2);
  h.transport.confirm = async position => { confirms.push(position); return state(position, 2, 2); };
  await h.ready(); await h.session.markRendered('1'); assert.deepEqual(confirms, []);
  h.session.setOpen(true); await h.session.settled(); assert.deepEqual(confirms, []);
  await assert.rejects(h.session.markRendered('2'), RangeError);
  await h.session.markRendered('1'); assert.deepEqual(confirms, ['1']); assert.equal(h.session.snapshot().readState.hasNew, true);
  h.session.close();
});
test('two tabs share read event while preserving subsequent New; polling repairs a lost read event', async () => {
  const first = harness([message(1)]), second = harness([message(1)]); let read = '0';
  for (const h of [first, second]) {
    h.transport.state = async () => state(read, h.rows.at(-1)?.sequence ?? 0, h.rows.at(-1)?.sequence ?? 0);
    h.transport.confirm = async position => { read = position; return state(read, 1, 1); };
    await h.ready();
  }
  assert.equal(second.session.snapshot().readState.hasNew, true);
  first.session.setOpen(true); await first.session.settled(); await first.session.markRendered('1'); second.receive(event(1), 'p');
  assert.equal(second.session.snapshot().readState.hasNew, false);
  second.rows.push(message(2)); second.live(second.rows.at(-1)); second.receive(event(1), 'p'); assert.equal(second.session.snapshot().readState.hasNew, true);
  read = '2'; second.clock.tick(15_000); await second.session.settled(); assert.equal(second.session.snapshot().readState.hasNew, false);
  first.session.close(); second.session.close();
});
test('overlapping rendered callbacks serialize and merge to highest received position; closing stops follow-up PUT', async () => {
  const h = harness([message(1), message(2)]); const hold = deferred(); const confirmations = [];
  h.transport.state = async () => state(0, 2, 2);
  h.transport.confirm = async position => { confirmations.push(position); await hold.promise; return state(position, 2, 2); };
  await h.ready(); h.session.setOpen(true); await h.session.settled();
  const first = h.session.markRendered('1'); await Promise.resolve(); const second = h.session.markRendered('2'); assert.equal(first, second);
  h.session.setOpen(false); hold.resolve(); await first; assert.deepEqual(confirmations, ['1']); assert.equal(h.session.snapshot().readState.hasNew, true);
  h.session.close();
});
test('old confirmation response cannot modify a new connection generation', async () => {
  const h = harness([message(1)]); const hold = deferred(); h.transport.state = async () => state(0, 1, 1); h.transport.confirm = () => hold.promise;
  await h.ready(); h.session.setOpen(true); await h.session.settled(); const pending = h.session.markRendered('1'); await Promise.resolve();
  h.session.disconnect(); h.session.setOpen(false); await h.ready(); hold.resolve(state(1, 1, 1)); await assert.rejects(pending, { name: 'AbortError' });
  assert.equal(h.session.snapshot().readState.lastReadSequence, '0'); h.session.close();
});
test('a transient confirmation failure preserves New and retries only on later sync with the same rendered position', async () => {
  const h = harness([message(1)]); let fail = true, read = 0;
  h.transport.state = async () => state(read, 1, 1);
  h.transport.confirm = async position => { if (fail) throw new ChatTransportError(503); read = position; return state(read, 1, 1); };
  await h.ready(); h.session.setOpen(true); await h.session.settled(); await assert.rejects(h.session.markRendered('1')); assert.equal(h.session.snapshot().readState.hasNew, true);
  fail = false; await h.session.sync(); await h.session.markRendered('1'); assert.equal(h.session.snapshot().readState.hasNew, false); h.session.close();
});
test('large string watermarks stay precise and new membership instances discard the old baseline', () => {
  const model = new GroupChatReadState({ groupId, userId }); model.mergeState(state('9007199254740992', '9007199254740993', '9007199254740993'));
  assert.equal(model.snapshot().hasNew, true); model.mergeEvent(event('9007199254740993')); assert.equal(model.snapshot().hasNew, false);
  const rejoined = new GroupChatReadState({ groupId, userId }); rejoined.observe(message('9007199254740994'));
  assert.equal(rejoined.snapshot().hasNew, null); rejoined.mergeState(state('9007199254740994', '9007199254740994', '9007199254740994')); assert.equal(rejoined.snapshot().hasNew, false);
});
