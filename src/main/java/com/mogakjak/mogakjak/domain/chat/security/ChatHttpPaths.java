package com.mogakjak.mogakjak.domain.chat.security;

import jakarta.servlet.http.HttpServletRequest;
import java.util.regex.Pattern;

public final class ChatHttpPaths {
    private static final Pattern CHAT = Pattern.compile("/api/groups/[^/]+/chat(?:/.*)?");
    private ChatHttpPaths() {}
    public static String path(HttpServletRequest request) {
        String path = request.getServletPath();
        return path == null || path.isEmpty() ? request.getRequestURI().substring(request.getContextPath().length()) : path;
    }
    public static boolean isChatApi(HttpServletRequest request) { return CHAT.matcher(path(request)).matches(); }
    public static boolean isLegacy(HttpServletRequest request) {
        String path = path(request);
        return path.equals("/chat") || path.startsWith("/chat/");
    }
    public static java.util.UUID groupId(HttpServletRequest request) { return ChatIdentity.parseUuid(path(request).split("/")[3]); }
}
