package com.mogakjak.mogakjak.global.config;

import com.mogakjak.mogakjak.global.auth.security.filter.AgreementGateFilter;
import com.mogakjak.mogakjak.domain.chat.security.GroupChatHttpFilter;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import com.mogakjak.mogakjak.global.auth.security.filter.JwtAuthenticationFilter;
import com.mogakjak.mogakjak.global.auth.security.filter.RedirectUriCookieFilter;
import com.mogakjak.mogakjak.global.auth.security.handler.OAuth2AuthenticationFailureHandler;
import com.mogakjak.mogakjak.global.auth.security.handler.OAuth2AuthenticationSuccessHandler;
import com.mogakjak.mogakjak.global.auth.service.CustomOAuth2UserService;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestRedirectFilter;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.cors.CorsConfigurationSource;

@Configuration
@EnableWebSecurity
@RequiredArgsConstructor
public class SecurityConfig {

    private final JwtAuthenticationFilter jwtAuthenticationFilter;
    private final CorsConfigurationSource corsConfigurationSource;
    private final CustomOAuth2UserService customOAuth2UserService;
    private final OAuth2AuthenticationSuccessHandler oAuth2AuthenticationSuccessHandler;
    private final OAuth2AuthenticationFailureHandler oAuth2AuthenticationFailureHandler;
    private final RedirectUriCookieFilter redirectUriCookieFilter;
    private final AgreementGateFilter agreementGateFilter;
    private final GroupChatHttpFilter groupChatHttpFilter;

    @Bean
    public FilterRegistrationBean<GroupChatHttpFilter> chatFilterRegistration(GroupChatHttpFilter filter) {
        var registration = new FilterRegistrationBean<>(filter);
        registration.setEnabled(false);
        return registration;
    }

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        http
                .csrf(AbstractHttpConfigurer::disable)
                .cors(cors -> cors.configurationSource(corsConfigurationSource))
                .sessionManagement(sm -> sm.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .exceptionHandling(ex -> ex.authenticationEntryPoint(new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED)))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(
                                "/auth/refresh",
                                "/oauth2/**",
                                "/login/oauth2/code/*",
                                "/swagger-ui/**",
                                "/swagger-ui.html",
                                "/v3/api-docs/**",
                                "/api/test/**",
                                "/connect/**",
                                "/member/create",
                                "/member/doLogin",
                                "/api/groups/meta/**"
                        ).permitAll()
                        .requestMatchers("/api/**").authenticated()
                        .anyRequest().permitAll()
                )
                .oauth2Login(oauth2 -> oauth2
                        .loginPage("/login")
                        .redirectionEndpoint(redirection -> redirection
                                .baseUri("/login/oauth2/code/*")
                        )
                        .userInfoEndpoint(userInfo -> userInfo
                                .userService(customOAuth2UserService)
                        )
                        .successHandler(oAuth2AuthenticationSuccessHandler)
                        .failureHandler(oAuth2AuthenticationFailureHandler)
                )
                .addFilterBefore(redirectUriCookieFilter, OAuth2AuthorizationRequestRedirectFilter.class)
                .addFilterBefore(jwtAuthenticationFilter, UsernamePasswordAuthenticationFilter.class)
                .addFilterBefore(groupChatHttpFilter, JwtAuthenticationFilter.class)
                .addFilterAfter(agreementGateFilter, JwtAuthenticationFilter.class);

        return http.build();
    }
}
