import type { GroupChatRecovery } from './recovery.mjs';
export interface StompClient { subscribe(path: string, callback: (frame: { body: string }) => void, headers: { id: string }): { unsubscribe(): void } }
export interface ChatSubscriptions { unsubscribe(): void; disconnect(): void; close(): void }
export function bindChatSubscriptions(client: StompClient, recovery: GroupChatRecovery): ChatSubscriptions;
export function bindChatRecoveryTriggers(recovery: GroupChatRecovery, target: { window: Pick<Window, 'addEventListener' | 'removeEventListener'>;
  document?: Pick<Document, 'visibilityState' | 'addEventListener' | 'removeEventListener'> }): () => void;
