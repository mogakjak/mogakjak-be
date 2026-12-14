package com.mogakjak.mogakjak.domain.chat.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mogakjak.mogakjak.domain.user.entity.User;
import com.mogakjak.mogakjak.domain.user.repository.UserRepository;
import com.mogakjak.mogakjak.global.auth.security.filter.*;
import com.mogakjak.mogakjak.global.auth.security.handler.*;
import com.mogakjak.mogakjak.global.auth.security.util.JwtUtil;
import com.mogakjak.mogakjak.global.auth.service.CustomOAuth2UserService;
import com.mogakjak.mogakjak.global.config.SecurityConfig;
import org.springframework.boot.test.context.TestConfiguration;
import org.junit.jupiter.api.*;
import org.springframework.context.annotation.*;
import org.springframework.mock.web.MockServletContext;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.oauth2.client.registration.*;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.*;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.context.support.AnnotationConfigWebApplicationContext;
import org.springframework.web.cors.*;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import java.time.*;
import java.util.*;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class ChatHttpSecurityChainTest {
    private AnnotationConfigWebApplicationContext context;
    private MockMvc mvc;
    private GroupChatAccessPolicy policy;
    private final String path = "/api/groups/11111111-1111-4111-8111-111111111111/chat/messages";
    @BeforeEach void setup() {
        context = new AnnotationConfigWebApplicationContext(); context.setServletContext(new MockServletContext());
        context.register(Config.class); context.refresh();
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        policy = context.getBean(GroupChatAccessPolicy.class);
        User user = User.create("user@example.com", "member"); user.agreeTerms(); user.agreePrivacy();
        ReflectionTestUtils.setField(user, "id", ChatTokenAuthenticatorTest.USER);
        when(context.getBean(UserRepository.class).findById(user.getId())).thenReturn(Optional.of(user));
    }
    @AfterEach void close() { context.close(); }
    private String token(String type) {
        return "Bearer " + ChatTokenAuthenticatorTest.token(type, "issue114", ChatTokenAuthenticatorTest.NOW.plusSeconds(60), ChatTokenAuthenticatorTest.USER.toString());
    }
    @Test void normalRequestUsesValidatedIdentityNotSuppliedUserHeaders() throws Exception {
        mvc.perform(get(path).header("Authorization", token("access")).header("X-User-ID", UUID.randomUUID().toString()))
                .andExpect(status().isOk()).andExpect(content().string(ChatTokenAuthenticatorTest.USER.toString()));
    }
    @Test void missingMalformedAndRefreshTokensAreReal401Responses() throws Exception {
        mvc.perform(get(path)).andExpect(status().isUnauthorized()).andExpect(jsonPath("$.statusCode").value(401));
        mvc.perform(get(path).header("Authorization", "Bearer broken")).andExpect(status().isUnauthorized());
        mvc.perform(get(path).header("Authorization", token("refresh"))).andExpect(status().isUnauthorized());
    }
    @Test void preservesForbiddenNotFoundAndUnavailableStatusAndCode() throws Exception {
        for (var error : List.of(ChatAccessException.forbidden(), ChatAccessException.groupNotFound(), ChatAccessException.unavailable())) {
            doThrow(error).when(policy).requireAccess(any(), any());
            mvc.perform(get(path).header("Authorization", token("access")))
                    .andExpect(status().is(error.getStatus().value())).andExpect(jsonPath("$.code").value(error.getCode()));
        }
    }
    @Test void invalidGroupAndLegacyChatPathsAreBlocked() throws Exception {
        mvc.perform(get("/api/groups/1-1-1-1-1/chat/messages").header("Authorization", token("access"))).andExpect(status().isBadRequest());
        mvc.perform(get("/chat/room/group/list")).andExpect(status().isForbidden());
    }
    @Test void nonChatPublicRouteIsUnchanged() throws Exception {
        mvc.perform(get("/ping")).andExpect(status().isOk()).andExpect(content().string("ok"));
    }

    @TestConfiguration(proxyBeanMethods = true) @EnableWebMvc @EnableWebSecurity
    static class Config {
        @Bean ObjectMapper mapper() { return new ObjectMapper(); }
        @Bean UserRepository users() { return mock(UserRepository.class); }
        @Bean GroupChatAccessPolicy policy() { return mock(GroupChatAccessPolicy.class); }
        @Bean ChatTokenAuthenticator tokens() { return new ChatTokenAuthenticator(ChatTokenAuthenticatorTest.config(), Clock.fixed(ChatTokenAuthenticatorTest.NOW, ZoneOffset.UTC)); }
        @Bean GroupChatHttpFilter chatFilter() { return new GroupChatHttpFilter(tokens(), policy(), users(), mapper()); }
        @Bean ClientRegistrationRepository registrations() {
            var registration = ClientRegistration.withRegistrationId("test").clientId("test").clientSecret("test")
                    .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE).redirectUri("{baseUrl}/login/oauth2/code/{registrationId}")
                    .authorizationUri("https://id.example.invalid/auth").tokenUri("https://id.example.invalid/token")
                    .userInfoUri("https://id.example.invalid/user").userNameAttributeName("sub").build();
            return new InMemoryClientRegistrationRepository(registration);
        }
        @Bean SecurityFilterChain chain(HttpSecurity http) throws Exception {
            CorsConfigurationSource cors = request -> new CorsConfiguration().applyPermitDefaultValues();
            var config = new SecurityConfig(new JwtAuthenticationFilter(mock(JwtUtil.class), mock(UserDetailsService.class)), cors,
                    mock(CustomOAuth2UserService.class), mock(OAuth2AuthenticationSuccessHandler.class), mock(OAuth2AuthenticationFailureHandler.class),
                    new RedirectUriCookieFilter(), new AgreementGateFilter(mapper()), chatFilter());
            return config.securityFilterChain(http);
        }
        @Bean Endpoints endpoints() { return new Endpoints(); }
    }
    @RestController static class Endpoints {
        @GetMapping("/api/groups/{groupId}/chat/messages") String identity(Authentication user) { return user.getName(); }
        @GetMapping("/ping") String ping() { return "ok"; }
    }
}
