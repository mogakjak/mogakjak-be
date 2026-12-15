import test from 'node:test';
import assert from 'node:assert/strict';
import http from 'node:http';
import { once } from 'node:events';
import { createChatHttpTransport } from './http-transport.mjs';
import { ChatTransportError, GroupChatRecovery } from './recovery.mjs';

const groupId = '00000000-0000-0000-0000-000000000001', userId = '00000000-0000-0000-0000-000000000002';
const requestId = '00000000-0000-0000-0000-000000000003';
const dto = { id: '00000000-0000-0000-0000-000000000004', groupId, clientMessageId: requestId, sequence: '1',
  content: ' \r\n😀 original ', sentAt: '2026-12-15T10:00:00.123456+09:00',
  sender: { userId, nickname: 'user', profileUrl: null, groupRole: 'MEMBER', isDeleted: false } };
const response = (status, data) => new Response(JSON.stringify({ statusCode: status, data }), { status, headers: { 'Content-Type': 'application/json' } });

test('HTTP adapter encodes decimal string cursors and reads fresh access token for every attempt', async () => {
  const calls = []; let token = 'first';
  const transport = createChatHttpTransport({ groupId, getAccessToken: () => token, fetchImpl: async (url, init) => { calls.push({ url, init }); return response(200, dto); } });
  const signal = new AbortController().signal;
  await transport.page({ afterSequence: '9007199254740993', snapshotSequence: '9007199254740995', limit: 100 }, signal);
  token = 'refreshed'; await transport.send({ clientMessageId: requestId, content: dto.content }, signal);
  assert.equal(calls[0].init.cache, 'no-store');
  const url = new URL(calls[0].url, 'https://example.com'); assert.equal(url.searchParams.get('afterSequence'), '9007199254740993');
  assert.equal(calls[0].init.headers.Authorization, 'Bearer first'); assert.equal(calls[1].init.headers.Authorization, 'Bearer refreshed');
  assert.equal(calls[1].init.body, JSON.stringify({ clientMessageId: requestId, content: dto.content })); assert.equal(calls[1].init.method, 'POST');
});
test('HTTP status is retained without retaining arbitrary error text', async () => {
  const transport = createChatHttpTransport({ groupId, getAccessToken: () => 'secret', fetchImpl: async () => new Response(JSON.stringify({ code: 'CHAT_ACCESS_DENIED', message: 'private details' }), { status: 403 }) });
  await assert.rejects(transport.page({ limit: 50 }, new AbortController().signal), error => error.status === 403 && error.code === 'CHAT_ACCESS_DENIED' && !error.message.includes('private'));
});
test('HTTP timeout is an ambiguous result; explicit group cancellation is not a retryable network error', async () => {
  const fetchImpl = async (_url, { signal }) => new Promise((_, reject) => signal.addEventListener('abort', () => reject(new DOMException('aborted', 'AbortError')), { once: true }));
  const transport = createChatHttpTransport({ groupId, getAccessToken: () => 'token', fetchImpl, timeoutMs: 5 });
  await assert.rejects(transport.send({ clientMessageId: requestId, content: dto.content }, new AbortController().signal), error => error instanceof ChatTransportError && error.status === 0);
  const controller = new AbortController(); controller.abort();
  await assert.rejects(transport.page({ limit: 50 }, controller.signal), { name: 'AbortError' });
});
test('real loopback HTTP response loss retries the same body and receives a single stored message', async () => {
  const bodies = [], store = new Map(); let drops = 0;
  const server = http.createServer(async (request, reply) => {
    if (request.method === 'GET') {
      const query = new URL(request.url, 'http://localhost').searchParams;
      reply.setHeader('Content-Type', 'application/json'); reply.end(JSON.stringify({ statusCode: 200, data: {
        items: [...store.values()].filter(row => query.get('afterSequence') === null || BigInt(row.sequence) > BigInt(query.get('afterSequence'))),
        hasMore: false, snapshotSequence: store.size ? '1' : '0', nextAfterSequence: null, nextBeforeSequence: null } })); return;
    }
    let body = ''; for await (const chunk of request) body += chunk;
    bodies.push(JSON.parse(body)); const saved = { ...dto, ...bodies.at(-1) };
    if (!store.has(saved.clientMessageId)) store.set(saved.clientMessageId, saved);
    if (drops++ === 0) { reply.destroy(); return; }
    reply.setHeader('Content-Type', 'application/json'); reply.end(JSON.stringify({ statusCode: 200, data: store.get(saved.clientMessageId) }));
  });
  server.listen(0, '127.0.0.1'); await once(server, 'listening');
  let recovery;
  try {
    const transport = createChatHttpTransport({ groupId, getAccessToken: () => 'local-test-token', apiBaseUrl: `http://127.0.0.1:${server.address().port}` });
    // Sender refresh is covered separately; this HTTP fixture exposes only messages.
    delete transport.senders; delete transport.state; delete transport.confirm;
    recovery = new GroupChatRecovery({ groupId, userId, transport, retryWait: async () => {} });
    const generation = recovery.begin({ groupSubscriptionId: 'g', personalSubscriptionId: 'p' });
    for (const subscriptionId of ['g', 'p']) recovery.receive({ type: 'CHAT_SUBSCRIPTION_READY', subscriptionId }, { generation, subscriptionId });
    await recovery.settled(); const id = recovery.createRequest(dto.content, requestId); const result = await recovery.transmit(id);
    assert.equal(result.id, dto.id); assert.equal(store.size, 1); assert.equal(bodies.length, 2); assert.deepEqual(bodies[0], bodies[1]);
    await recovery.sync(); assert.equal(recovery.snapshot().messages.length, 1); assert.equal(recovery.snapshot().completedSequence, '1');
    assert.equal(recovery.snapshot().preview, null);
  } finally { recovery?.close(); server.closeAllConnections(); await new Promise(resolve => server.close(resolve)); }
});

test('a stalled token provider is bounded by the same HTTP timeout', async () => {
  const transport = createChatHttpTransport({ groupId, getAccessToken: () => new Promise(() => {}), timeoutMs: 5, fetchImpl: () => assert.fail('must not send without token resolution') });
  await assert.rejects(transport.page({ limit: 50 }, new AbortController().signal), error => error instanceof ChatTransportError && error.status === 0);
});
test('a 401 with null JSON still requires auth, and malformed success envelope fails the protocol', async () => {
  const unauthorized = createChatHttpTransport({ groupId, getAccessToken: () => '', fetchImpl: async () => new Response('null', { status: 401 }) });
  await assert.rejects(unauthorized.page({ limit: 50 }, new AbortController().signal), { status: 401 });
  const malformed = createChatHttpTransport({ groupId, getAccessToken: () => '', fetchImpl: async () => response(200, null) });
  await assert.rejects(malformed.page({ limit: 50 }, new AbortController().signal), { code: 'CHAT_PROTOCOL_ERROR' });
});

test('state and confirmation use authenticated GET/PUT with a decimal string body and no cache', async () => {
  const calls = [], current = { groupId, lastReadSequence: '1', latestSequence: '1', latestOtherSequence: '1', hasNew: false };
  const transport = createChatHttpTransport({ groupId, getAccessToken: () => 'token', fetchImpl: async (url, init) => { calls.push({ url, init }); return response(200, current); } });
  const signal = new AbortController().signal;
  assert.deepEqual(await transport.state(signal), current); await transport.confirm('1', signal);
  assert.equal(calls[0].url.endsWith('/state'), true); assert.equal(calls[1].init.method, 'PUT');
  assert.equal(calls[1].init.body, '{"lastReadSequence":"1"}'); assert.equal(calls[0].init.cache, 'no-store');
});
