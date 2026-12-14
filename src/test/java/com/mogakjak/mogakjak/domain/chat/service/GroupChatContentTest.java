package com.mogakjak.mogakjak.domain.chat.service;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static com.mogakjak.mogakjak.domain.chat.service.GroupChatStorageException.Reason.*;

class GroupChatContentTest {
    @Test
    void countsUnicodeCodePointsAndPreservesWhitespaceInValidContent() {
        assertDoesNotThrow(() -> GroupChatStorageService.validateContent("😀".repeat(2000)));
        assertDoesNotThrow(() -> GroupChatStorageService.validateContent(" \r\n **가** e\u0301 😀 \t"));
        assertEquals(CONTENT_TOO_LONG, assertThrows(GroupChatStorageException.class,
                () -> GroupChatStorageService.validateContent("😀".repeat(2001))).getReason());
    }

    @Test
    void rejectsBlankUnicodeAndMalformedSurrogates() {
        for (String content : new String[]{null, "", " \t\r\n", "\u0085\u00a0\u1680\u2000\u202f\u205f\u3000\u200b\ufeff"}) {
            assertEquals(EMPTY_CONTENT, assertThrows(GroupChatStorageException.class,
                    () -> GroupChatStorageService.validateContent(content)).getReason());
        }
        for (String content : new String[]{"\uD800", "x\uDC00", "\uD800x"}) {
            assertEquals(INVALID_CONTENT, assertThrows(GroupChatStorageException.class,
                    () -> GroupChatStorageService.validateContent(content)).getReason());
        }
    }
}
