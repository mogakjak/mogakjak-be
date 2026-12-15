const MAX_SEQUENCE = 9223372036854775807n;
export const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;
export class ChatProtocolError extends Error {
  constructor() { super('Invalid chat response'); this.code = 'CHAT_PROTOCOL_ERROR'; }
}
export class ChatTransportError extends Error {
  constructor(status = 0, code = 'CHAT_NETWORK_ERROR') { super('Chat request failed'); this.status = status; this.code = code; }
}
export function sequence(value) {
  if (typeof value !== 'string' || !/^(0|[1-9][0-9]{0,18})$/.test(value)) throw new ChatProtocolError();
  const result = BigInt(value);
  if (result > MAX_SEQUENCE) throw new ChatProtocolError();
  return result;
}
export function validMessage(message, groupId) {
  if (!message || !UUID.test(message.id) || message.groupId !== groupId || !UUID.test(message.clientMessageId)
      || typeof message.content !== 'string' || !message.sentAt || !UUID.test(message.sender?.userId)
      || sequence(message.sequence) === 0n) throw new ChatProtocolError();
}
