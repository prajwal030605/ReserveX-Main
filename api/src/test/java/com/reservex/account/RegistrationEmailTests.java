package com.reservex.account;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.reservex.http.ApiFailure;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.env.MockEnvironment;

class RegistrationEmailTests {
    private Accounts accounts(String profile) {
        var env = new MockEnvironment();
        env.setActiveProfiles(profile);
        return new Accounts(new JdbcTemplate(), env);
    }

    @Test
    void portfolioAllowsFictionalCustomersAndPreservesLocalRegistration() {
        assertThat(accounts("portfolio").registrationEmail(" Buyer@EXAMPLE.TEST ")).isEqualTo("buyer@example.test");
        assertThat(accounts("local").registrationEmail("Buyer@OTHER.TEST")).isEqualTo("buyer@other.test");
    }

    @ParameterizedTest
    @ValueSource(strings = {"buyer@other.test", "buyer@sub.example.test", "buyer@example.test.other"})
    void portfolioRequiresTheExactDemoDomain(String email) {
        assertThatThrownBy(() -> accounts("portfolio").registrationEmail(email))
                .isInstanceOf(ApiFailure.class).hasMessageContaining("@example.test");
    }
}
