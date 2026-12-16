export interface Sender { userId: string; nickname: string; profileUrl: string | null; groupRole: 'HOST' | 'MEMBER' | null; isDeleted: boolean }
export interface Message { id: string; groupId: string; sequence: string; clientMessageId: string; content: string; sentAt: string; sender: Sender }
export interface Page { items: Message[]; hasMore: boolean; nextBeforeSequence: string | null; nextAfterSequence: string | null; snapshotSequence: string }
export interface PageQuery { limit: number; afterSequence?: string; beforeSequence?: string; snapshotSequence?: string }
export interface SendBody { readonly clientMessageId: string; readonly content: string }
export interface Failure { status: number; code: string }
export interface RequestState extends SendBody { status: 'pending' | 'sending' | 'failed' | 'sent'; attempts: number; error: Failure | null }
export interface ChatState { groupId: string; lastReadSequence: string; latestSequence: string; latestOtherSequence: string; hasNew: boolean }
export interface LocalReadState extends Omit<ChatState, 'hasNew'> { hasNew: boolean | null; loaded: boolean; renderedSequence: string }
export interface Transport {
  page(query: PageQuery, signal: AbortSignal): Promise<Page>;
  send(body: SendBody, signal: AbortSignal): Promise<Message>;
  state?(signal: AbortSignal): Promise<ChatState>;
  confirm?(position: string, signal: AbortSignal): Promise<ChatState>;
  senders?(userIds: string[], signal: AbortSignal): Promise<{ items: Sender[] }>;
}
export interface RecoverySnapshot {
  phase: 'offline' | 'subscribing' | 'ready' | 'auth-required' | 'blocked' | 'ended';
  generation: number; completedSequence: string | null; highestObservedSequence: string;
  hasOlder: boolean; loadingOlder: boolean;
  readState: LocalReadState; isChatOpen: boolean;
  lastError: Failure | null; messages: Message[]; requests: RequestState[];
  preview: { messageId: string; sequence: string; content: string; expiresAt: number } | null;
}
export type ChatEvent = { type: 'CHAT_MESSAGE_CREATED'; message: Message }
  | { type: 'CHAT_SUBSCRIPTION_READY'; subscriptionId: string }
  | { type: 'CHAT_ACCESS_REVOKED'; groupId: string; reason: string }
  | { type: 'CHAT_SENDERS_INVALIDATED'; groupId: string; userIds: string[] }
  | { type: 'CHAT_READ_STATE_UPDATED'; groupId: string; lastReadSequence: string };
export interface RecoveryOptions {
  groupId: string; userId: string; transport: Transport;
  now?(): number; random?(): number; schedule?(callback: () => void, delay: number): unknown; cancel?(handle: unknown): void;
  retryWait?(delay: number, signal: AbortSignal): Promise<unknown>;
  onChange?(snapshot: RecoverySnapshot): void; onError?(failure: Failure): void;
  onAuthRequired?(failure: Failure): void; onAccessEnded?(failure: Failure): void; onControl?(event: ChatEvent): void;
}
export class ChatProtocolError extends Error { readonly code: 'CHAT_PROTOCOL_ERROR' }
export class ChatTransportError extends Error { constructor(status?: number, code?: string); readonly status: number; readonly code: string }
export function sequence(value: string): bigint;
export class GroupChatRecovery {
  constructor(options: RecoveryOptions);
  readonly groupId: string; readonly userId: string; readonly generation: number;
  begin(ids: { groupSubscriptionId: string; personalSubscriptionId: string }): number;
  receive(event: ChatEvent, context: { generation: number; subscriptionId: string }): void;
  disconnect(): void; close(): void; connectionFailed(error?: Error): void;
  loadOlder(): Promise<void>;
  setOpen(open: boolean): void; markRendered(position: string): Promise<void>;
  snapshot(): RecoverySnapshot; settled(): Promise<void>; sync(): Promise<void>;
  createRequest(content: string, clientMessageId?: string): string;
  transmit(clientMessageId: string): Promise<Message>;
}
