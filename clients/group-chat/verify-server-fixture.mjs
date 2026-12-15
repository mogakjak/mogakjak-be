// Executed by GroupChatRecoveryMysqlTest with real serialized HTTP controller responses.
import { readFileSync } from 'node:fs';
import assert from 'node:assert/strict';
import { GroupChatRecovery } from './recovery.mjs';
const fixture = JSON.parse(readFileSync(process.argv[2], 'utf8'));
let generation, injected = false;
const queries = [];
const recovery = new GroupChatRecovery({ groupId: fixture.groupId, userId: fixture.userId,
  transport: {
    async page(query) {
      queries.push(query);
      if (query.afterSequence === undefined) return fixture.initial;
      if (query.afterSequence === '1') {
        if (!injected) {
          injected = true;
          recovery.receive({ type: 'CHAT_MESSAGE_CREATED', message: fixture.live }, { generation, subscriptionId: 'g' });
        }
        return fixture.first;
      }
      if (query.afterSequence === '101') return fixture.second;
      if (query.afterSequence === '201') return fixture.last;
      if (query.afterSequence === '236') return fixture.tail;
      throw new Error('Unexpected recovery cursor');
    },
    async send() { throw new Error('No send expected'); },
  },
});
try {
  generation = recovery.begin({ groupSubscriptionId: 'g', personalSubscriptionId: 'p' });
  for (const subscriptionId of ['g', 'p']) recovery.receive({ type: 'CHAT_SUBSCRIPTION_READY', subscriptionId }, { generation, subscriptionId });
  await recovery.settled(); await recovery.sync();
  const state = recovery.snapshot();
  assert.equal(state.completedSequence, '237');
  assert.equal(state.messages.length, 237);
  assert.equal(new Set(state.messages.map(row => row.id)).size, 237);
  assert.deepEqual(state.messages.map(row => row.sequence), Array.from({ length: 237 }, (_, i) => String(i + 1)));
  assert.equal(state.preview, null); // The simulated socket echo is the authenticated sender's own message.
  assert.equal(queries.find(query => query.afterSequence === '101').snapshotSequence, '236');
  assert.equal(queries.find(query => query.afterSequence === '201').snapshotSequence, '236');
  process.stdout.write('Actual HTTP DTO recovery verified: 237 distinct messages\n');
} finally { recovery.close(); }
