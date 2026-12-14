package com.mogakjak.mogakjak.domain.chat.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mogakjak.mogakjak.domain.user.repository.UserRepository;
import com.mogakjak.mogakjak.global.auth.security.CustomUserDetails;
import jakarta.servlet.*;
import jakarta.servlet.http.*;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataAccessException;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.cors.CorsUtils;
import org.springframework.web.filter.OncePerRequestFilter;
import java.io.IOException;

@Component
@RequiredArgsConstructor
public class GroupChatHttpFilter extends OncePerRequestFilter {
    private final ChatTokenAuthenticator tokens;
    private final GroupChatAccessPolicy access;
    private final UserRepository users;
    private final ObjectMapper mapper;

    @Override protected boolean shouldNotFilter(HttpServletRequest request) {
        return CorsUtils.isPreFlightRequest(request) || (!ChatHttpPaths.isChatApi(request) && !ChatHttpPaths.isLegacy(request));
    }
    @Override protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        SecurityContextHolder.clearContext();
        try {
            if (ChatHttpPaths.isLegacy(request)) throw ChatAccessException.forbidden();
            String header = request.getHeader("Authorization");
            if (header == null || !header.startsWith("Bearer ")) throw ChatAccessException.unauthenticated();
            var principal = tokens.authenticate(header.substring(7).trim());
            access.requireAccess(principal.userId(), ChatHttpPaths.groupId(request));
            var user = users.findById(principal.userId()).filter(u -> !Boolean.TRUE.equals(u.getIsDeleted()))
                    .orElseThrow(ChatAccessException::unauthenticated);
            var details = CustomUserDetails.of(user);
            SecurityContextHolder.getContext().setAuthentication(
                    new UsernamePasswordAuthenticationToken(details, null, details.getAuthorities()));
        } catch (ChatAccessException e) {
            reject(response, e); return;
        } catch (DataAccessException e) {
            reject(response, ChatAccessException.unavailable()); return;
        }
        chain.doFilter(request, response);
    }
    private void reject(HttpServletResponse response, ChatAccessException e) throws IOException {
        SecurityContextHolder.clearContext();
        response.setStatus(e.getStatus().value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding("UTF-8");
        mapper.writeValue(response.getWriter(), e.toBody());
    }
}
