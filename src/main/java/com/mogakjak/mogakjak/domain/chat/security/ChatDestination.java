package com.mogakjak.mogakjak.domain.chat.security;

import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

public record ChatDestination(String path, UUID groupId, UUID userId, boolean chat) {
    private static final Pattern GROUP = Pattern.compile("^/topic/group/([^/]+)/(chat|member-status|timer|notification)$");
    private static final Pattern USER = Pattern.compile("^/topic/user/([^/]+)/(chat|focus-notification|timer-completion|poke|cheer|invitation|invitation-response)$");
    private static final Set<String> GLOBAL = Set.of("/topic/lounge/presence", "/topic/mates/active-status");
    public static ChatDestination parse(String path) {
        if (path == null) throw ChatAccessException.forbidden();
        var group = GROUP.matcher(path);
        if (group.matches()) return new ChatDestination(path, ChatIdentity.parseUuid(group.group(1)), null, group.group(2).equals("chat"));
        var user = USER.matcher(path);
        if (user.matches()) return new ChatDestination(path, null, ChatIdentity.parseUuid(user.group(1)), user.group(2).equals("chat"));
        if (GLOBAL.contains(path)) return new ChatDestination(path, null, null, false);
        throw ChatAccessException.forbidden();
    }
    public void authorize(ChatSocketPrincipal principal, GroupChatAccessPolicy access) {
        if (userId != null && !userId.equals(principal.userId())) throw ChatAccessException.forbidden();
        if (groupId != null) access.requireAccess(principal.userId(), groupId);
        else access.requireAccount(principal.userId(), chat);
    }
}
