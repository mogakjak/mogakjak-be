// Browser/Node ESM. No framework, credentials, storage or STOMP connection ownership.
import { UUID, sequence, ChatProtocolError, ChatTransportError, validMessage } from './protocol.mjs';
import { GroupChatReadState } from './read-state.mjs';
export { sequence, ChatProtocolError, ChatTransportError } from './protocol.mjs';
const copy = value => structuredClone(value);
const aborted = () => new DOMException('Chat operation cancelled', 'AbortError');
function failure(error) {
  return { status: Number.isInteger(error.status) ? error.status : 0,
    code: error instanceof ChatProtocolError ? error.code : typeof error.code === 'string' && /^CHAT_[A-Z_]+$/.test(error.code) ? error.code : 'CHAT_NETWORK_ERROR' };
}
function retryable(error) {
  return !(error instanceof ChatProtocolError) && [0, 500, 502, 503, 504].includes(error.status ?? 0);
}
function wait(delay, signal) {
  return new Promise((resolve, reject) => {
    if (signal.aborted) { reject(aborted()); return; }
    const cancel = () => { clearTimeout(timer); reject(aborted()); };
    const timer = setTimeout(() => { signal.removeEventListener('abort', cancel); resolve(); }, delay);
    signal.addEventListener('abort', cancel, { once: true });
  });
}

export class GroupChatRecovery {
  constructor({ groupId, userId, transport, now = Date.now, random = Math.random,
      schedule = (callback, delay) => globalThis.setTimeout(callback, delay), cancel = handle => globalThis.clearTimeout(handle), retryWait = wait, onChange = () => {}, onError = () => {},
      onAuthRequired = () => {}, onAccessEnded = () => {}, onControl = () => {} }) {
    if (!UUID.test(groupId) || !UUID.test(userId) || !transport?.page || !transport?.send) throw new TypeError('Chat configuration required');
    groupId = groupId.toLowerCase(); userId = userId.toLowerCase();
    Object.assign(this, { groupId, userId, transport, now, random, schedule, cancel, retryWait, onChange, onError, onAuthRequired, onAccessEnded, onControl });
    this.generation = 0; this.phase = 'offline'; this.completed = null; this.highest = 0n;
    this.messages = new Map(); this.positions = new Map(); this.senders = new Map(); this.buffer = new Map();
    this.requests = new Map(); this.sends = new Map(); this.senderRevision = 0;
    this.olderCursor = null; this.olderTask = null;
    this.active = null; this.preview = null; this.lastError = null;
    this.readState = new GroupChatReadState({ groupId, userId }); this.isChatOpen = false; this.readTask = null; this.readBlocked = false;
  }
  // The caller binds each STOMP callback to this returned generation and its actual subscription id.
  begin({ groupSubscriptionId, personalSubscriptionId }) {
    if (this.phase === 'ended') throw new Error('Create a new chat session after access or membership changes');
    if (!groupSubscriptionId || !personalSubscriptionId || groupSubscriptionId === personalSubscriptionId) throw new TypeError('Two distinct subscription ids required');
    this._stop('subscribing'); this.controller = new AbortController();
    this.expected = new Set([groupSubscriptionId, personalSubscriptionId]); this.ready = new Set();
    const generation = this.generation;
    this.readyTimer = this.schedule(() => {
      if (this.generation !== generation || this.phase !== 'subscribing') return;
      this.lastError = { status: 0, code: 'CHAT_SUBSCRIPTION_TIMEOUT' }; this._stop('offline'); this.onError(copy(this.lastError)); this._emit();
    }, 10_000);
    this._emit(); return generation;
  }
  disconnect() { if (this.phase !== 'ended') { this._stop('offline'); this._emit(); } }
  close() { this._end({ status: 0, code: 'CHAT_SESSION_CLOSED' }, false); }
  connectionFailed(error = new ChatTransportError(0, 'CHAT_CONNECTION_ERROR')) {
    if (this.phase === 'ended') return;
    if ([401, 403, 404].includes(error.status) || error instanceof ChatProtocolError) this._handle(error);
    else { this.lastError = failure(error); this._stop('offline'); this.onError(copy(this.lastError)); }
    this._emit();
  }
  receive(event, { generation, subscriptionId }) {
    if (generation !== this.generation || !this.expected?.has(subscriptionId) || !['subscribing', 'ready'].includes(this.phase)) return;
    try {
      if (event.type === 'CHAT_SUBSCRIPTION_READY') {
        if (event.subscriptionId !== subscriptionId) return;
        this.ready.add(subscriptionId);
        if (this.phase === 'subscribing' && this.ready.size === 2) {
          this.cancel(this.readyTimer); this.phase = 'ready'; this._emit(); void this.sync().catch(() => {});
        }
      } else if (event.type === 'CHAT_MESSAGE_CREATED') {
        if (event.message?.groupId !== this.groupId) return;
        this._accept(event.message, 'live', this.now()); this._emit();
      } else if (event.type === 'CHAT_READ_STATE_UPDATED' && event.groupId === this.groupId) {
        this.readState.mergeEvent(event); this._emit();
      } else if (event.type === 'CHAT_ACCESS_REVOKED' && event.groupId === this.groupId) {
        this._end({ status: 403, code: 'CHAT_ACCESS_DENIED' });
      } else if (event.type === 'CHAT_SENDERS_INVALIDATED' && event.groupId === this.groupId) {
        this.senderRevision++; if (this.phase === 'ready') void this.sync().catch(() => {});
      } else { this.onControl(copy(event)); }
    } catch (error) { this._handle(error); this._emit(); }
  }
  snapshot() {
    return { phase: this.phase, generation: this.generation, completedSequence: this.completed,
      highestObservedSequence: this.highest.toString(), lastError: copy(this.lastError),
      readState: this.readState.snapshot(), isChatOpen: this.isChatOpen,
      hasOlder: this.olderCursor !== null, loadingOlder: this.olderTask !== null,
      messages: [...this.messages.values()].sort((a, b) => sequence(a.sequence) < sequence(b.sequence) ? -1 : 1)
        .map(message => copy({ ...message, sender: this.senders.get(message.sender.userId) ?? message.sender })),
      requests: [...this.requests.values()].map(copy),
      preview: this.preview && this.preview.expiresAt > this.now() ? copy(this.preview) : null };
  }
  settled() { return this.active ?? Promise.resolve(); }
  loadOlder() {
    if (this.olderTask) return this.olderTask;
    if (this.phase !== 'ready' || this.olderCursor === null) return Promise.resolve();
    const generation = this.generation, before = this.olderCursor;
    const task = Promise.resolve().then(async () => {
      const page = await this._page({ beforeSequence: before, limit: 50 }, generation);
      this._validatePage(page, null, null, 50);
      if (page.items.some(message => sequence(message.sequence) >= sequence(before))
          || (page.hasMore && (!page.items.length || page.nextBeforeSequence !== page.items[0].sequence))) throw new ChatProtocolError();
      for (const message of page.items) this._accept(message, 'history');
      this.olderCursor = page.hasMore ? page.nextBeforeSequence : null;
      void this.sync().catch(() => {});
    }).catch(error => {
      if (generation === this.generation && error.name !== 'AbortError') this._handle(error);
      throw error;
    }).finally(() => {
      if (this.olderTask === task) { this.olderTask = null; this._emit(); }
    });
    this.olderTask = task; this._emit(); return task;
  }
  setOpen(open) {
    this.isChatOpen = Boolean(open); this._emit();
    if (this.isChatOpen) void this.sync().catch(() => {});
  }
  markRendered(position) {
    if (!this.isChatOpen || this.phase !== 'ready') return Promise.resolve();
    try { if (this.readState.markRendered(position)) this.readBlocked = false; }
    catch (error) { return Promise.reject(error); }
    return this._confirmRendered();
  }
  _confirmRendered() {
    if (this.readTask) return this.readTask;
    if (!this.transport.confirm || !this.isChatOpen || this.phase !== 'ready' || this.readBlocked || !this.readState.loaded) return Promise.resolve();
    const generation = this.generation, signal = this.controller.signal;
    const task = Promise.resolve().then(async () => {
      while (this.isChatOpen && this.readState.rendered > this.readState.lastRead) {
        this._current(generation);
        const position = this.readState.rendered.toString();
        const state = await this.transport.confirm(position, signal); this._current(generation);
        if (sequence(state.lastReadSequence) < sequence(position)) throw new ChatProtocolError();
        this.readState.mergeState(state); this._emit();
      }
    }).catch(error => {
      if (generation === this.generation && error.name !== 'AbortError') {
        this.readBlocked = error.status === 400 || error instanceof ChatProtocolError;
        this._handle(error, true); this._emit();
      }
      throw error;
    }).finally(() => { if (this.readTask === task) this.readTask = null; });
    this.readTask = task; return task;
  }
  // Calls during an active recovery coalesce into one trailing round; they never overlap.
  sync() {
    if (this.phase !== 'ready') return Promise.resolve();
    if (this.active) { this.trailing = true; return this.active; }
    const generation = this.generation;
    this.cancel(this.pollTimer); this.trailing = false;
    const task = this._synchronize(generation).catch(error => {
      if (generation === this.generation && error.name !== 'AbortError') { this._handle(error); this._emit(); }
      throw error;
    }).finally(() => {
      if (generation !== this.generation) return;
      this.active = null;
      if (this.phase === 'ready') {
        const delay = this.trailing ? 0 : 15_000;
        this.pollTimer = this.schedule(() => { void this.sync().catch(() => {}); }, delay);
      }
    });
    this.active = task; return task;
  }
  async _synchronize(generation) {
    if (this.completed === null) {
      const page = await this._page({ limit: 50 }, generation);
      this._validatePage(page, null, null, 50);
      for (const message of page.items) this._accept(message, 'history');
      if (page.hasMore && (!page.items.length || page.nextBeforeSequence !== page.items[0].sequence)) throw new ChatProtocolError();
      this.olderCursor = page.hasMore ? page.nextBeforeSequence : null;
      this.completed = page.snapshotSequence;
      this.highest = this.highest > sequence(this.completed) ? this.highest : sequence(this.completed);
      const buffered = [...this.buffer.values()].sort((a, b) => sequence(a.message.sequence) < sequence(b.message.sequence) ? -1 : 1);
      this.buffer.clear();
      for (const { message, receivedAt } of buffered) this._accept(message, 'live', receivedAt);
    }
    // Immediately catches the gap after the initial latest window. Each round freezes its own upper bound.
    await this._round(generation);
    await this._refreshSenders(generation);
    if (this.transport.state) {
      const state = await this.transport.state(this.controller.signal); this._current(generation);
      this.readState.mergeState(state);
    }
    void this._confirmRendered().catch(() => {});
    this.lastError = null; this._emit();
  }
  async _round(generation) {
    let cursor = this.completed, upper = null;
    for (;;) {
      const query = { afterSequence: cursor, limit: 100 };
      if (upper !== null) query.snapshotSequence = upper;
      const page = await this._page(query, generation);
      this._validatePage(page, cursor, upper, 100); upper = page.snapshotSequence;
      for (const message of page.items) this._accept(message, 'history');
      if (!page.hasMore) {
        this.completed = upper;
        if (this.highest > sequence(upper)) this.trailing = true;
        return;
      }
      cursor = page.nextAfterSequence;
    }
  }
  async _page(query, generation) {
    const page = await this.transport.page(query, this.controller.signal);
    this._current(generation); return page;
  }
  _validatePage(page, cursor, upper, limit) {
    if (!page || !Array.isArray(page.items) || page.items.length > limit || typeof page.hasMore !== 'boolean') throw new ChatProtocolError();
    const head = sequence(page.snapshotSequence);
    if (upper !== null && upper !== page.snapshotSequence) throw new ChatProtocolError();
    let previous = cursor === null ? 0n : sequence(cursor);
    if (head < previous) throw new ChatProtocolError();
    const ids = new Set();
    for (const message of page.items) {
      validMessage(message, this.groupId);
      const position = sequence(message.sequence);
      if (position <= previous || position > head || ids.has(message.id)) throw new ChatProtocolError();
      previous = position; ids.add(message.id);
    }
    if (cursor !== null && (page.hasMore ? !page.items.length || page.nextAfterSequence !== previous.toString() : page.nextAfterSequence !== null)) throw new ChatProtocolError();
  }
  _accept(message, source, receivedAt = this.now()) {
    validMessage(message, this.groupId);
    if (source === 'live' && this.completed === null) {
      if (!this.buffer.has(message.id)) this.buffer.set(message.id, { message: copy(message), receivedAt });
      return;
    }
    const previous = this.messages.get(message.id), position = sequence(message.sequence);
    if (previous) {
      for (const field of ['sequence', 'groupId', 'clientMessageId', 'content', 'sentAt']) if (previous[field] !== message[field]) throw new ChatProtocolError();
      return;
    }
    if (this.positions.has(message.sequence)) throw new ChatProtocolError();
    if (source === 'live' && message.sender.userId !== this.userId && position > this.highest) {
      this.preview = { messageId: message.id, sequence: message.sequence, content: message.content, expiresAt: receivedAt + 30_000 };
      this.cancel(this.previewTimer);
      this.previewTimer = this.schedule(() => this._emit(), Math.max(0, this.preview.expiresAt - this.now()));
    }
    this.highest = position > this.highest ? position : this.highest;
    this.positions.set(message.sequence, message.id); this.messages.set(message.id, copy(message));
    this.readState.observe(message);
    if (!this.senders.has(message.sender.userId)) this.senders.set(message.sender.userId, copy(message.sender));
  }
  async _refreshSenders(generation) {
    if (!this.transport.senders) return;
    const ids = [...new Set([...this.messages.values()].map(message => message.sender.userId))];
    for (let attempt = 0; attempt < 2; attempt++) {
      const revision = this.senderRevision, updates = [];
      for (let i = 0; i < ids.length; i += 100) {
        const batch = ids.slice(i, i + 100);
        const response = await this.transport.senders(batch, this.controller.signal); this._current(generation);
        if (!Array.isArray(response.items) || response.items.length !== batch.length || new Set(response.items.map(sender => sender.userId)).size !== batch.length
            || response.items.some(sender => !batch.includes(sender.userId))) throw new ChatProtocolError();
        updates.push(...response.items);
      }
      if (revision !== this.senderRevision) { this.trailing = true; continue; }
      for (const sender of updates) this.senders.set(sender.userId, copy(sender));
      return;
    }
  }
  createRequest(content, clientMessageId = globalThis.crypto?.randomUUID()) {
    if (!UUID.test(clientMessageId) || typeof content !== 'string') throw new TypeError('Message text and UUID required');
    clientMessageId = clientMessageId.toLowerCase();
    if (this.requests.has(clientMessageId)) {
      if (this.requests.get(clientMessageId).content !== content) throw new ChatTransportError(409, 'CHAT_IDEMPOTENCY_CONFLICT');
      return clientMessageId;
    }
    this.requests.set(clientMessageId, { clientMessageId, content, status: 'pending', attempts: 0, error: null });
    this._emit(); return clientMessageId;
  }
  transmit(clientMessageId) {
    if (this.phase !== 'ready' || this.completed === null) return Promise.reject(new Error('Chat subscription and initial sync required'));
    if (this.sends.has(clientMessageId)) return this.sends.get(clientMessageId);
    const request = this.requests.get(clientMessageId);
    if (!request) return Promise.reject(new TypeError('Unknown chat request'));
    const generation = this.generation, signal = this.controller.signal;
    const task = this._transmit(request, generation, signal).finally(() => { if (this.sends.get(clientMessageId) === task) this.sends.delete(clientMessageId); });
    this.sends.set(clientMessageId, task); return task;
  }
  async _transmit(request, generation, signal) {
    const body = Object.freeze({ clientMessageId: request.clientMessageId, content: request.content });
    for (let attempt = 0; attempt < 3; attempt++) {
      this._current(generation); request.status = 'sending'; request.attempts++; this._emit();
      try {
        const message = await this.transport.send(body, signal); this._current(generation);
        if (message.clientMessageId !== request.clientMessageId || message.content !== request.content || message.sender?.userId !== this.userId) throw new ChatProtocolError();
        this._accept(message, 'send'); request.status = 'sent'; request.error = null; this._emit(); return copy(message);
      } catch (error) {
        if (generation !== this.generation || signal.aborted) throw aborted();
        request.status = 'failed'; request.error = failure(error); this._handle(error, true); this._emit();
        if (this.phase !== 'ready' || !retryable(error) || attempt === 2) throw error;
        const delay = Math.min(5_000, 500 * 2 ** attempt) * (0.5 + this.random());
        await this.retryWait(delay, signal);
      }
    }
  }
  _handle(error, requestFailure = false) {
    this.lastError = failure(error);
    if (requestFailure && [400, 409].includes(error.status)) { this.onError(copy(this.lastError)); return; }
    if (error.status === 401) { this._stop('auth-required'); this.onAuthRequired(copy(this.lastError)); }
    else if ([403, 404].includes(error.status)) this._end(this.lastError);
    else if (!retryable(error)) { this._stop('blocked'); this.onError(copy(this.lastError)); }
    else this.onError(copy(this.lastError));
  }
  _current(generation) { if (generation !== this.generation || this.controller.signal.aborted) throw aborted(); }
  _stop(phase) {
    this.controller?.abort(); this.generation++; this.phase = phase;
    for (const timer of [this.pollTimer, this.readyTimer, this.previewTimer]) this.cancel(timer);
    for (const request of this.requests.values()) if (request.status === 'sending') request.status = 'failed';
    this.sends.clear(); this.active = null; this.olderTask = null; this.readTask = null; this.buffer.clear(); this.expected = null;
    if (phase !== 'ended' && this.preview?.expiresAt > this.now()) {
      this.previewTimer = this.schedule(() => this._emit(), this.preview.expiresAt - this.now());
    }
  }
  _end(error, notify = true) {
    this._stop('ended'); this.messages.clear(); this.positions.clear(); this.senders.clear(); this.preview = null;
    this.completed = null; this.highest = 0n; this.olderCursor = null; this.lastError = error;
    this.readState = new GroupChatReadState({ groupId: this.groupId, userId: this.userId }); this.isChatOpen = false;
    if (notify) this.onAccessEnded(copy(error)); this._emit();
  }
  _emit() { this.onChange(this.snapshot()); }
}
