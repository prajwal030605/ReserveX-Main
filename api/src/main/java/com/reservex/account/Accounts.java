package com.reservex.account;

import java.util.List;
import java.util.Locale;
import java.util.UUID;

import com.reservex.http.ApiFailure;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class Accounts implements UserDetailsService {
    static final String DEMO_DOMAIN = "@demo.reservex.test";

    record Profile(UUID id, String email, String displayName, List<String> roles) {}

    private final JdbcTemplate db;
    private final boolean localDemo;
    private final boolean portfolio;

    Accounts(JdbcTemplate db, Environment environment) {
        this.db = db;
        this.localDemo = environment.matchesProfiles("local");
        this.portfolio = environment.matchesProfiles("portfolio");
    }

    static String normalize(String email) {
        return email.strip().toLowerCase(Locale.ROOT);
    }

    String registrationEmail(String input) {
        String email = normalize(input);
        if (email.endsWith(DEMO_DOMAIN)) {
            throw new ApiFailure(HttpStatus.BAD_REQUEST, "RESERVED_EMAIL", "Choose a different email address.");
        }
        if (portfolio && !email.endsWith("@example.test")) {
            throw new ApiFailure(HttpStatus.BAD_REQUEST, "DEMO_EMAIL_REQUIRED",
                    "Use a fictional address ending in @example.test for this demo.");
        }
        return email;
    }

    // A unique email and the associated roles must commit together.
    @Transactional
    public boolean create(String email, String name, String hash, List<String> roles) {
        var ids = db.query("""
                INSERT INTO users (email, display_name, password_hash) VALUES (?, ?, ?)
                ON CONFLICT (email) DO NOTHING RETURNING id
                """, (rs, row) -> rs.getObject("id", UUID.class), email, name, hash);
        if (ids.isEmpty()) return false;
        for (String role : roles) {
            db.update("INSERT INTO user_roles (user_id, role) VALUES (?, ?)", ids.getFirst(), role);
        }
        return true;
    }

    @Override
    public UserDetails loadUserByUsername(String email) {
        if (email.endsWith(DEMO_DOMAIN) && !localDemo) {
            throw new UsernameNotFoundException("Demo accounts disabled");
        }
        return db.query("SELECT password_hash, status FROM users WHERE email = ?",
                (rs, row) -> User.withUsername(email)
                        .password(rs.getString("password_hash"))
                        .disabled(!"ACTIVE".equals(rs.getString("status")))
                        .authorities("SIGNED_IN").build(), email)
                .stream().findFirst().orElseThrow(() -> new UsernameNotFoundException("Account unavailable"));
    }

    // Read current permissions from the signed-in identity, never a client-supplied user ID.
    Profile current(String email) {
        var profiles = db.query("""
                SELECT u.id, u.email, u.display_name, array_agg(r.role ORDER BY r.role) AS roles
                FROM users u JOIN user_roles r ON r.user_id = u.id
                WHERE u.email = ? AND u.status = 'ACTIVE'
                GROUP BY u.id
                """, (rs, row) -> new Profile(rs.getObject("id", UUID.class), rs.getString("email"),
                        rs.getString("display_name"), List.of((String[]) rs.getArray("roles").getArray())), email);
        if (profiles.isEmpty()) {
            throw new ApiFailure(HttpStatus.FORBIDDEN, "ACCOUNT_INACTIVE", "This account is no longer active.");
        }
        return profiles.getFirst();
    }

    public UUID requireActive(String email) {
        return current(email).id();
    }

    public UUID requireCustomer(String email) {
        return requireRole(email, "CUSTOMER");
    }

    public UUID requireOrganizer(String email) {
        return requireRole(email, "ORGANIZER");
    }

    public UUID requireAdmin(String email) {
        return requireRole(email, "ADMIN");
    }

    private UUID requireRole(String email, String role) {
        Profile profile = current(email);
        if (!profile.roles().contains(role)) {
            throw new ApiFailure(HttpStatus.FORBIDDEN, "WORKSPACE_FORBIDDEN",
                    "Your account does not have access to this workspace.");
        }
        return profile.id();
    }

    void recordLogin(UUID id) {
        db.update("UPDATE users SET last_login_at = now(), updated_at = now() WHERE id = ?", id);
    }
}
