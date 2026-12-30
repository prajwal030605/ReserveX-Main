package com.reservex.account;

import java.util.List;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.core.annotation.Order;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

@Component
@Profile("local")
@Order(1)
class LocalAccounts implements ApplicationRunner {
    private final Accounts accounts;
    private final PasswordEncoder encoder;
    private final String password;

    LocalAccounts(Accounts accounts, PasswordEncoder encoder, @Value("${reservex.demo.password:}") String password) {
        this.accounts = accounts;
        this.encoder = encoder;
        this.password = password;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (password.isBlank() || password.length() < 15 || password.length() > 128) {
            throw new IllegalStateException("Set a private RESERVEX_DEMO_PASSWORD of 15 to 128 characters.");
        }
        seed("customer.one", "Asha Demo", "CUSTOMER");
        seed("customer.two", "Vik Demo", "CUSTOMER");
        seed("organizer.one", "Tara Demo", "CUSTOMER", "ORGANIZER");
        seed("organizer.two", "Kabir Demo", "CUSTOMER", "ORGANIZER");
        seed("admin", "Mira Demo", "ADMIN");
    }

    private void seed(String login, String name, String... roles) {
        // Existing users never receive a role or password change during startup.
        accounts.create(login + Accounts.DEMO_DOMAIN, name, encoder.encode(password), List.of(roles));
    }
}
