package com.reservex;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class PortfolioConfigurationTests {
    // Read the packaged configuration with no local credentials, database or network.
    private final ApplicationContextRunner portfolio = new ApplicationContextRunner()
            .withInitializer(new ConfigDataApplicationContextInitializer())
            .withUserConfiguration(PortfolioConfiguration.class)
            .withPropertyValues(
                    "spring.profiles.active=portfolio", "user.home=/nonexistent/reservex-test",
                    "PORT=9001", "reservex.allowed-origins=https://example.vercel.app",
                    "RESERVEX_DB_HOST=aws-0-ap-southeast-1.pooler.supabase.com",
                    "RESERVEX_PROJECT_REF=abcdefghijklmnopqrst",
                    "spring.datasource.password=" + UUID.randomUUID(),
                    "reservex.tickets.signing-key=" + UUID.randomUUID().toString().replace("-", "").repeat(2));

    @Test
    void usesOnlyTheRuntimeLoginAndABoundedVerifiedSessionPool() {
        portfolio.run(context -> {
            assertThat(context).hasNotFailed();
            var env = context.getEnvironment();
            assertThat(env.getProperty("server.address")).isEqualTo("0.0.0.0");
            assertThat(env.getProperty("server.port")).isEqualTo("9001");
            assertThat(env.getProperty("spring.datasource.username")).isEqualTo("reservex_app.abcdefghijklmnopqrst");
            assertThat(env.getProperty("spring.datasource.url")).isEqualTo(
                    "jdbc:postgresql://aws-0-ap-southeast-1.pooler.supabase.com:5432/postgres"
                    + "?sslmode=verify-full&sslrootcert=/app/supabase-ca.crt");
            assertThat(env.getProperty("spring.datasource.hikari.maximum-pool-size")).isEqualTo("4");
            assertThat(env.getProperty("spring.datasource.hikari.schema")).isEqualTo("reservex");
            assertThat(env.getProperty("spring.flyway.enabled")).isEqualTo("false");
            assertThat(env.getProperty("spring.flyway.user")).isNull();
            assertThat(env.getProperty("spring.flyway.password")).isNull();
            assertThat(env.getProperty("server.servlet.session.cookie.http-only")).isEqualTo("true");
            assertThat(env.getProperty("server.servlet.session.cookie.secure")).isEqualTo("true");
            assertThat(env.getProperty("server.servlet.session.cookie.path")).isEqualTo("/");
            assertThat(env.getProperty("server.servlet.session.cookie.same-site")).isEqualTo("lax");
            assertThat(env.getProperty("server.servlet.session.cookie.domain")).isNull();
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "spring.profiles.active=portfolio,local",
            "spring.profiles.active=monitoring,portfolio",
            "reservex.allowed-origins=http://localhost:5173",
            "reservex.allowed-origins=https://*.vercel.app",
            "reservex.allowed-origins=https://example.vercel.app/path",
            "reservex.allowed-origins=https://one.vercel.app,https://two.vercel.app",
            "server.servlet.session.cookie.secure=false",
            "server.servlet.session.cookie.domain=vercel.app",
            "spring.flyway.enabled=true",
            "spring.flyway.password=unexpected",
            "spring.datasource.username=postgres",
            "spring.datasource.password=",
            "spring.datasource.url=jdbc:postgresql://localhost:5432/postgres",
            "RESERVEX_DB_HOST=anything.pooler.supabase.com.example.test",
            "RESERVEX_PROJECT_REF=",
            "reservex.tickets.signing-key=invalid"
    })
    void rejectsUnsafeStartupWithoutEchoingConfiguration(String setting) {
        portfolio.withPropertyValues(setting).run(context -> {
            assertThat(context).hasFailed();
            assertThat(context.getStartupFailure()).isInstanceOf(IllegalStateException.class)
                    .hasMessageStartingWith("Portfolio requires ").hasMessageNotContaining("unexpected");
        });
    }
}
