import { ChatProtocolError } from './recovery.mjs';
let connection = 0;

// Invoke after every authenticated STOMP onConnect. Owns only these two subscriptions.
export function bindChatSubscriptions(client, recovery) {
  const suffix = ++connection;
  const groupSubscriptionId = `chat-group-${suffix}`, personalSubscriptionId = `chat-personal-${suffix}`;
  const generation = recovery.begin({ groupSubscriptionId, personalSubscriptionId });
  const subscriptions = [];
  const receive = subscriptionId => frame => {
    if (recovery.generation !== generation) return;
    try { recovery.receive(JSON.parse(frame.body), { generation, subscriptionId }); }
    catch { recovery.connectionFailed(new ChatProtocolError()); }
  };
  try {
    subscriptions.push(client.subscribe(`/topic/group/${recovery.groupId}/chat`, receive(groupSubscriptionId), { id: groupSubscriptionId }));
    subscriptions.push(client.subscribe(`/topic/user/${recovery.userId}/chat`, receive(personalSubscriptionId), { id: personalSubscriptionId }));
  } catch (error) {
    for (const subscription of subscriptions) subscription.unsubscribe();
    recovery.connectionFailed(); throw error;
  }
  const unsubscribe = () => { for (const subscription of subscriptions.splice(0)) subscription.unsubscribe(); };
  return {
    unsubscribe,
    disconnect() { unsubscribe(); if (recovery.generation === generation) recovery.disconnect(); },
    close() { unsubscribe(); if (recovery.generation === generation) recovery.close(); },
  };
}

// The 15s poll belongs to recovery; these are immediate sync triggers while this group is mounted.
export function bindChatRecoveryTriggers(recovery, { window, document }) {
  const sync = () => { if (!document || document.visibilityState === 'visible') void recovery.sync().catch(() => {}); };
  window.addEventListener('focus', sync); window.addEventListener('online', sync);
  document?.addEventListener('visibilitychange', sync);
  return () => {
    window.removeEventListener('focus', sync); window.removeEventListener('online', sync);
    document?.removeEventListener('visibilitychange', sync);
  };
}
