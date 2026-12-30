package com.reservex.account;

import java.io.IOException;
import java.util.List;

import com.reservex.http.ApiErrors;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.ProviderManager;
import org.springframework.security.authentication.dao.DaoAuthenticationProvider;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.crypto.password.Pbkdf2PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.session.ChangeSessionIdAuthenticationStrategy;
import org.springframework.security.web.authentication.session.CompositeSessionAuthenticationStrategy;
import org.springframework.security.web.authentication.session.SessionAuthenticationStrategy;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.csrf.CsrfAuthenticationStrategy;
import org.springframework.security.web.csrf.CsrfException;
import org.springframework.security.web.csrf.CsrfFilter;
import org.springframework.security.web.csrf.HttpSessionCsrfTokenRepository;
import org.springframework.web.filter.OncePerRequestFilter;

@Configuration
class AccountSecurity {
    @Bean
    PasswordEncoder passwordEncoder() {
        return new Pbkdf2PasswordEncoder("", 16, 600_000,
                Pbkdf2PasswordEncoder.SecretKeyFactoryAlgorithm.PBKDF2WithHmacSHA256);
    }

    @Bean
    AuthenticationManager authenticationManager(Accounts accounts, PasswordEncoder encoder) {
        var provider = new DaoAuthenticationProvider(accounts);
        provider.setPasswordEncoder(encoder);
        return new ProviderManager(provider);
    }

    @Bean
    HttpSessionSecurityContextRepository contexts() {
        return new HttpSessionSecurityContextRepository();
    }

    @Bean
    HttpSessionCsrfTokenRepository csrfTokens() {
        return new HttpSessionCsrfTokenRepository();
    }

    @Bean
    SessionAuthenticationStrategy onLogin(HttpSessionCsrfTokenRepository tokens) {
        return new CompositeSessionAuthenticationStrategy(List.of(
                new ChangeSessionIdAuthenticationStrategy(), new CsrfAuthenticationStrategy(tokens)));
    }

    @Bean
    @ConditionalOnWebApplication
    SecurityFilterChain security(HttpSecurity http, HttpSessionSecurityContextRepository contexts,
            HttpSessionCsrfTokenRepository tokens, ApiErrors errors,
            @Value("${reservex.allowed-origins}") List<String> origins) throws Exception {
        return http
                .securityContext(context -> context.securityContextRepository(contexts))
                .requestCache(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .csrf(csrf -> csrf.csrfTokenRepository(tokens))
                .addFilterBefore(new OriginCheck(origins, errors), CsrfFilter.class)
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(HttpMethod.GET, "/api/v1/events", "/api/v1/events/{id}",
                                "/api/v1/shows/{id}/seats").permitAll()
                        .requestMatchers("/api/v1/health", "/api/v1/auth/csrf",
                                "/api/v1/auth/register", "/api/v1/auth/login").permitAll()
                        .requestMatchers("/api/v1/me", "/api/v1/auth/logout", "/api/v1/organizer/**",
                                "/api/v1/me/holds", "/api/v1/reservations", "/api/v1/reservations/{id}",
                                "/api/v1/payments", "/api/v1/payments/{id}",
                                "/api/v1/bookings", "/api/v1/bookings/{id}", "/api/v1/bookings/{id}/tickets",
                                "/api/v1/bookings/{id}/cancel", "/api/v1/tickets/{id}/print",
                                "/api/v1/notifications", "/api/v1/notifications/{id}",
                                "/api/v1/admin/**").authenticated()
                        .requestMatchers("/api/**").denyAll()
                        .anyRequest().permitAll())
                .exceptionHandling(errorsConfig -> errorsConfig
                        .authenticationEntryPoint((req, res, ex) -> errors.send(res, HttpStatus.UNAUTHORIZED,
                                "SIGN_IN_REQUIRED", "Sign in to continue."))
                        .accessDeniedHandler((req, res, ex) -> {
                            if (ex instanceof CsrfException) {
                                errors.send(res, HttpStatus.FORBIDDEN, "INVALID_CSRF", "Refresh the page and try again.");
                            } else {
                                errors.send(res, HttpStatus.FORBIDDEN, "FORBIDDEN", "Access denied.");
                            }
                        }))
                .build();
    }

    private static class OriginCheck extends OncePerRequestFilter {
        private final List<String> origins;
        private final ApiErrors errors;

        OriginCheck(List<String> origins, ApiErrors errors) {
            this.origins = origins;
            this.errors = errors;
        }

        @Override
        protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
                throws ServletException, IOException {
            if (CsrfFilter.DEFAULT_CSRF_MATCHER.matches(request)
                    && !origins.contains(request.getHeader("Origin"))) {
                errors.send(response, HttpStatus.FORBIDDEN, "INVALID_ORIGIN", "Use the ReserveX site to continue.");
                return;
            }
            chain.doFilter(request, response);
        }
    }
}
