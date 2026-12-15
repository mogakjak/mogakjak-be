import { UUID, sequence, validMessage, ChatProtocolError } from './protocol.mjs';
const max = (a, b) => a > b ? a : b;

// Only per-group watermarks; never derives unread from an event's boolean flag.
export class GroupChatReadState {
  constructor({ groupId, userId }) {
    if (!UUID.test(groupId) || !UUID.test(userId)) throw new TypeError('Chat identities required');
    this.groupId = groupId.toLowerCase(); this.userId = userId.toLowerCase();
    this.lastRead = 0n; this.latest = 0n; this.other = 0n; this.rendered = 0n; this.loaded = false; this.received = new Set();
  }
  observe(message) {
    validMessage(message, this.groupId);
    const position = sequence(message.sequence);
    this.received.add(message.sequence); this.latest = max(this.latest, position);
    if (message.sender.userId !== this.userId) this.other = max(this.other, position);
  }
  mergeState(state) {
    if (state.groupId !== this.groupId) throw new ChatProtocolError();
    const read = sequence(state.lastReadSequence), latest = sequence(state.latestSequence), other = sequence(state.latestOtherSequence);
    if (read > latest || other > latest || state.hasNew !== (other > read)) throw new ChatProtocolError();
    this.lastRead = max(this.lastRead, read); this.latest = max(this.latest, latest); this.other = max(this.other, other);
    this.latest = max(this.latest, this.lastRead); this.loaded = true;
  }
  mergeEvent(event) {
    if (event.type !== 'CHAT_READ_STATE_UPDATED' || event.groupId !== this.groupId) return;
    this.lastRead = max(this.lastRead, sequence(event.lastReadSequence)); this.latest = max(this.latest, this.lastRead);
  }
  markRendered(position) {
    const value = sequence(position);
    if (value !== 0n && !this.received.has(position)) throw new RangeError('Only a received message may be confirmed');
    const changed = value > this.rendered; this.rendered = max(this.rendered, value); return changed;
  }
  snapshot() {
    return { groupId: this.groupId, lastReadSequence: this.lastRead.toString(), latestSequence: this.latest.toString(),
      latestOtherSequence: this.other.toString(), hasNew: this.loaded ? this.other > this.lastRead : null,
      loaded: this.loaded, renderedSequence: this.rendered.toString() };
  }
}
