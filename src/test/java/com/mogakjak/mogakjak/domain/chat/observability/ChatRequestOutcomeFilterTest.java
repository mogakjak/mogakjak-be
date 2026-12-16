package com.mogakjak.mogakjak.domain.chat.observability;

import com.mogakjak.mogakjak.domain.chat.security.ChatRequestOutcomeFilter;
import com.mogakjak.mogakjak.global.exception.GlobalExceptionHandler;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.*;
import org.slf4j.LoggerFactory;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

class ChatRequestOutcomeFilterTest {
    @Test void errorsCarryServerGeneratedRequestIdAndNeverLogPayloadOrThrowable() throws Exception {
        var logger = (Logger)LoggerFactory.getLogger(ChatRequestOutcomeFilter.class); var capture = new ListAppender<ILoggingEvent>(); capture.start(); logger.addAppender(capture);
        var exceptionLogger = (Logger)LoggerFactory.getLogger(GlobalExceptionHandler.class); exceptionLogger.addAppender(capture);
        try {
            var request = new MockHttpServletRequest("POST", "/api/groups/"+UUID.randomUUID()+"/chat/messages");
            request.setContent("private message".getBytes()); request.addHeader("Authorization", "Bearer private-token"); request.addHeader("X-Chat-Request-Id", "untrusted");
            var response = new MockHttpServletResponse();
            new ChatRequestOutcomeFilter().doFilter(request, response, (incoming, outgoing) -> {
                var error = new IllegalStateException("private message private-token");
                var handled = new GlobalExceptionHandler().handleException(error, request); response.setStatus(handled.getStatusCode().value());
            });
            assertEquals(500, response.getStatus()); UUID.fromString(response.getHeader("X-Chat-Request-Id"));
            assertEquals(response.getHeader("X-Chat-Request-Id"), request.getAttribute("chatRequestId")); assertEquals(2, capture.list.size());
            for (var event : capture.list) { assertFalse(event.getFormattedMessage().contains("private")); assertNull(event.getThrowableProxy()); }
        } finally { logger.detachAppender(capture); exceptionLogger.detachAppender(capture); capture.stop(); }
    }
}
