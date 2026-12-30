package com.reservex.account;

import java.security.Principal;
import java.util.List;
import java.util.Map;

import com.reservex.http.ApiFailure;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.AccountStatusException;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.authentication.logout.CookieClearingLogoutHandler;
import org.springframework.security.web.authentication.logout.SecurityContextLogoutHandler;
import org.springframework.security.web.authentication.session.SessionAuthenticationStrategy;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
class AccountController {
    record Registration(
            @NotBlank @Email @Size(max = 254) @Pattern(regexp = ".+@.+[.].+") String email,
            @NotBlank @Size(max = 80) @Pattern(regexp = "[^\\p{Cntrl}]+") String displayName,
            @NotBlank @Size(min = 15, max = 128) String password) {}
    record Login(@NotBlank @Email @Size(max = 254) String email,
                 @NotBlank @Size(max = 128) String password) {}

    private final Accounts accounts;
    private final PasswordEncoder encoder;
    private final AuthenticationManager authentication;
    private final SessionAuthenticationStrategy onLogin;
    private final HttpSessionSecurityContextRepository contexts;
    private final LoginLimits limits;
    private final CookieClearingLogoutHandler clearSession;

    AccountController(Accounts accounts, PasswordEncoder encoder, AuthenticationManager authentication,
            SessionAuthenticationStrategy onLogin, HttpSessionSecurityContextRepository contexts, LoginLimits limits,
            @Value("${server.servlet.session.cookie.name:JSESSIONID}") String sessionCookie) {
        this.clearSession = new CookieClearingLogoutHandler(sessionCookie);
        this.accounts = accounts;
        this.encoder = encoder;
        this.authentication = authentication;
        this.onLogin = onLogin;
        this.contexts = contexts;
        this.limits = limits;
    }

    @GetMapping("/auth/csrf")
    Map<String, String> csrf(CsrfToken token) {
        return Map.of("token", token.getToken(), "headerName", token.getHeaderName());
    }

    @PostMapping("/auth/register")
    @ResponseStatus(HttpStatus.CREATED)
    void register(@Valid @RequestBody Registration input) {
        String email = Accounts.normalize(input.email());
        if (email.endsWith(Accounts.DEMO_DOMAIN)) {
            throw new ApiFailure(HttpStatus.BAD_REQUEST, "RESERVED_EMAIL", "Choose a different email address.");
        }
        if (!accounts.create(email, input.displayName().strip(), encoder.encode(input.password()), List.of("CUSTOMER"))) {
            throw new ApiFailure(HttpStatus.CONFLICT, "EMAIL_IN_USE", "This email is already registered. Sign in instead.");
        }
    }

    @PostMapping("/auth/login")
    Accounts.Profile login(@Valid @RequestBody Login input, HttpServletRequest request, HttpServletResponse response) {
        String email = Accounts.normalize(input.email());
        limits.attempt(email, request.getRemoteAddr());
        Authentication verified;
        try {
            verified = authentication.authenticate(
                    UsernamePasswordAuthenticationToken.unauthenticated(email, input.password()));
        } catch (BadCredentialsException | AccountStatusException failure) {
            throw new ApiFailure(HttpStatus.UNAUTHORIZED, "BAD_CREDENTIALS", "Email or password is incorrect.");
        }
        Accounts.Profile profile = accounts.current(verified.getName());
        accounts.recordLogin(profile.id());
        limits.success(email);
        onLogin.onAuthentication(verified, request, response);
        var context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(verified);
        SecurityContextHolder.setContext(context);
        contexts.saveContext(context, request, response);
        return profile;
    }

    @GetMapping("/me")
    Accounts.Profile me(Principal principal, @RequestParam(required = false) String workspace,
            HttpServletRequest request, HttpServletResponse response) {
        Accounts.Profile profile;
        try {
            profile = accounts.current(principal.getName());
        } catch (ApiFailure inactive) {
            endSession(request, response);
            throw inactive;
        }
        if (workspace != null && !profile.roles().contains(workspace)) {
            throw new ApiFailure(HttpStatus.FORBIDDEN, "WORKSPACE_FORBIDDEN",
                    "Your account does not have access to this workspace.");
        }
        return profile;
    }

    @PostMapping("/auth/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void logout(HttpServletRequest request, HttpServletResponse response) {
        endSession(request, response);
    }

    private void endSession(HttpServletRequest request, HttpServletResponse response) {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        new SecurityContextLogoutHandler().logout(request, response, auth);
        clearSession.logout(request, response, auth);
    }
}
