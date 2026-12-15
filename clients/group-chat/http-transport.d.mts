import type { Transport } from './recovery.mjs';
export function createChatHttpTransport(options: { groupId: string; getAccessToken(): string | null | Promise<string | null>;
  apiBaseUrl?: string; fetchImpl?: typeof fetch; timeoutMs?: number }): Required<Transport>;
