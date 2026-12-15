import type { Message, ChatState, LocalReadState, ChatEvent } from './recovery.mjs';
export class GroupChatReadState {
  constructor(identities: { groupId: string; userId: string });
  readonly groupId: string; readonly userId: string; readonly lastRead: bigint; readonly latest: bigint;
  readonly other: bigint; readonly rendered: bigint; readonly loaded: boolean;
  observe(message: Message): void; mergeState(state: ChatState): void; mergeEvent(event: ChatEvent): void;
  markRendered(position: string): boolean; snapshot(): LocalReadState;
}
