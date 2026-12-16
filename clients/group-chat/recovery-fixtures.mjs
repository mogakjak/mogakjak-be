import { GroupChatRecovery, ChatTransportError, sequence } from './recovery.mjs';
import { bindChatSubscriptions, bindChatRecoveryTriggers } from './stomp-bindings.mjs';

export const id = n => `00000000-0000-0000-0000-${BigInt(n).toString(16).padStart(12, '0')}`;
export const groupId = id(1), userId = id(2), peerId = id(3);
let nextId = 1000;
export const message = (position, sender = peerId) => ({ id: id(nextId++), groupId, sequence: String(position),
  clientMessageId: id(nextId++), content: `message ${position}`, sentAt: '2026-12-15T10:00:00+09:00',
  sender: { userId: sender, nickname: 'current', profileUrl: null, groupRole: 'MEMBER', isDeleted: false } });
export const clone = value => structuredClone(value);
export const deferred = () => { let resolve, reject; const promise = new Promise((a, b) => { resolve = a; reject = b; }); return { promise, resolve, reject }; };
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
      const matching = rows.filter(row => sequence(row.sequence) <= sequence(upper) && (query.afterSequence === undefined || sequence(row.sequence) > sequence(query.afterSequence)) && (query.beforeSequence === undefined || sequence(row.sequence) < sequence(query.beforeSequence)));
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

