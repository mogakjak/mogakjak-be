package com.mogakjak.mogakjak.domain.chat.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.UUID;

@Slf4j
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 20)
public class ChatRequestOutcomeFilter extends OncePerRequestFilter {
    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !ChatHttpPaths.isChatApi(request);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        String id = UUID.randomUUID().toString();
        String error = null;
        request.setAttribute("chatRequestId", id);
        response.setHeader("X-Chat-Request-Id", id);
        try {
            chain.doFilter(request, response);
        } catch (ServletException | IOException | RuntimeException e) {
            error = e.getClass().getSimpleName();
            throw e;
        } finally {
            if (response.getStatus() >= 500 || error != null) {
                // Deliberately excludes URI/query/header/body and exception text/cause.
                log.warn("Chat request failed: requestId={}, method={}, status={}, error={}",
                        id, request.getMethod(), response.getStatus(), error);
            }
        }
    }
}
