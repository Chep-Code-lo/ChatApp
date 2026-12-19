package com.example.chatapp.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.web.util.matcher.IpAddressMatcher;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

import com.example.chatapp.common.security.AccessTokenFilter;
import com.example.chatapp.common.security.AccessTokenVerifier;
import com.example.chatapp.common.security.RestAccessDeniedHandler;
import com.example.chatapp.common.security.RestAuthenticationEntryPoint;

import lombok.RequiredArgsConstructor;

@Configuration
@RequiredArgsConstructor
public class SecurityConfig {
    private static final IpAddressMatcher IPV4_LOCAL = new IpAddressMatcher("127.0.0.1");
    private static final IpAddressMatcher IPV6_LOCAL = new IpAddressMatcher("::1");

    private final RestAuthenticationEntryPoint authenticationEntryPoint;
    private final RestAccessDeniedHandler accessDeniedHandler;

    @Bean
    public SecurityFilterChain securityFilterChain(
            HttpSecurity http,
            AccessTokenVerifier verifier) throws Exception {

        http
                .addFilterBefore(
                        new AccessTokenFilter(verifier, authenticationEntryPoint),
                        UsernamePasswordAuthenticationFilter.class)
                .csrf(AbstractHttpConfigurer::disable)
                .formLogin(AbstractHttpConfigurer::disable)
                .httpBasic(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .requestCache(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session
                        .sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .exceptionHandling(exception -> exception
                        .authenticationEntryPoint(authenticationEntryPoint)
                        .accessDeniedHandler(accessDeniedHandler))
                .authorizeHttpRequests(authorize -> authorize
                        .requestMatchers(HttpMethod.GET, "/internal/health")
                        .access((auth, context) -> new AuthorizationDecision(
                                IPV4_LOCAL.matches(context.getRequest()) || IPV6_LOCAL.matches(context.getRequest())))
                        .requestMatchers(AccessTokenFilter.NO_ACCESS_TOKEN_REQUIRED)
                        .permitAll()
                        .anyRequest()
                        .authenticated());

        return http.build();
    }
}
