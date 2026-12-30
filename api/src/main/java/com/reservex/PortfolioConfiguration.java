package com.reservex;

import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;

@Configuration(proxyBeanMethods = false)
@Profile("portfolio")
class PortfolioConfiguration {
    // Validate the effective settings before any database, migration or demo beans can start.
    @Bean
    static BeanFactoryPostProcessor checkPortfolioSettings(Environment env) {
        return factory -> {
            require(env.getActiveProfiles().length == 1, "the portfolio profile alone");
            require(env.getProperty("reservex.allowed-origins", "")
                    .matches("https://[a-z0-9][a-z0-9-]*\\.(vercel\\.app|onrender\\.com)"),
                    "one HTTPS frontend origin in RESERVEX_ALLOWED_ORIGINS");
            require("true".equals(env.getProperty("server.servlet.session.cookie.secure"))
                    && "true".equals(env.getProperty("server.servlet.session.cookie.http-only"))
                    && "lax".equalsIgnoreCase(env.getProperty("server.servlet.session.cookie.same-site"))
                    && "/".equals(env.getProperty("server.servlet.session.cookie.path"))
                    && !env.containsProperty("server.servlet.session.cookie.domain"),
                    "secure host-only session cookies");
            require("false".equals(env.getProperty("spring.flyway.enabled"))
                    && !env.containsProperty("spring.flyway.password"), "a separate Flyway process");
            require(env.getProperty("spring.datasource.username", "").matches("reservex_app\\.[a-z0-9]{20}")
                    && !env.containsProperty("spring.datasource.hikari.username")
                    && "reservex".equals(env.getProperty("spring.datasource.hikari.schema")),
                    "the restricted reservex_app login and RESERVEX_PROJECT_REF");
            require(env.getProperty("spring.datasource.url", "").matches(
                    "jdbc:postgresql://[a-z0-9-]+\\.pooler\\.supabase\\.com:5432/postgres"
                    + "\\?sslmode=verify-full&sslrootcert=/app/supabase-ca\\.crt")
                    && !env.containsProperty("spring.datasource.hikari.jdbc-url"),
                    "the verified session pooler in RESERVEX_DB_HOST");
            require(!env.getProperty("spring.datasource.password", "").isBlank(),
                    "SPRING_DATASOURCE_PASSWORD");
            require(env.getProperty("reservex.tickets.signing-key", "").matches("[0-9a-fA-F]{64}"),
                    "a 64-hex-character RESERVEX_TICKETS_SIGNING_KEY");
        };
    }

    private static void require(boolean valid, String requirement) {
        if (!valid) throw new IllegalStateException("Portfolio requires " + requirement);
    }
}
