import { ChatProtocolError, ChatTransportError } from './recovery.mjs';

// getAccessToken is called for each attempt, after the application's existing auth refresh flow.
export function createChatHttpTransport({ groupId, getAccessToken, apiBaseUrl = '', fetchImpl = globalThis.fetch, timeoutMs = 10_000 }) {
  if (!/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i.test(groupId) || !getAccessToken || !fetchImpl || !(timeoutMs > 0)) throw new TypeError('Chat HTTP configuration required');
  const abortable = (value, signal) => new Promise((resolve, reject) => {
    const abort = () => reject(new DOMException('Chat operation cancelled', 'AbortError'));
    if (signal.aborted) { abort(); return; }
    signal.addEventListener('abort', abort, { once: true });
    Promise.resolve(value).then(resolve, reject).finally(() => signal.removeEventListener('abort', abort));
  });
  groupId = groupId.toLowerCase();
  const base = `${apiBaseUrl.replace(/\/$/, '')}/api/groups/${groupId}/chat`;
  async function request(path, body, signal, method = body ? 'POST' : 'GET') {
    const controller = new AbortController();
    const abort = () => controller.abort();
    signal.addEventListener('abort', abort, { once: true });
    const timer = setTimeout(abort, timeoutMs);
    try {
      if (signal.aborted) throw new DOMException('Chat operation cancelled', 'AbortError');
      const token = await abortable(Promise.resolve().then(getAccessToken), controller.signal);
      if (controller.signal.aborted) throw new ChatTransportError();
      const headers = { Accept: 'application/json' };
      if (token) headers.Authorization = `Bearer ${token}`;
      if (body) headers['Content-Type'] = 'application/json';
      const response = await abortable(fetchImpl(base + path, { method, headers,
        ...(body ? { body: JSON.stringify(body) } : {}), signal: controller.signal, credentials: 'include', cache: 'no-store' }), controller.signal);
      let json;
      try { json = await abortable(response.json(), controller.signal); }
      catch { throw new ChatTransportError(response.ok ? 0 : response.status); }
      if (!response.ok) throw new ChatTransportError(response.status, json?.code);
      if (![200, 201].includes(response.status) || json?.statusCode !== response.status || !json?.data) throw new ChatProtocolError();
      return json.data;
    } catch (error) {
      if (signal.aborted) throw new DOMException('Chat operation cancelled', 'AbortError');
      if (error instanceof ChatProtocolError || error instanceof ChatTransportError) throw error;
      throw new ChatTransportError();
    } finally { clearTimeout(timer); signal.removeEventListener('abort', abort); }
  }
  return {
    page: (query, signal) => request(`/messages?${new URLSearchParams(query)}`, null, signal),
    send: (body, signal) => request('/messages', body, signal),
    state: signal => request('/state', null, signal),
    confirm: (position, signal) => request('/read-state', { lastReadSequence: position }, signal, 'PUT'),
    senders: (ids, signal) => request(`/senders?${new URLSearchParams({ userIds: ids.join(',') })}`, null, signal),
  };
}
