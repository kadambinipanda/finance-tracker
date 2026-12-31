package com.kadambini.finance_tracker.auth;

import com.kadambini.finance_tracker.common.Api;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Locale;

@Service
class AuthService {
    private static final long TOKEN_SECONDS = 900;

    private final UserRepository users;
    private final PasswordEncoder passwords;
    private final JwtEncoder tokens;
    private final String unusedHash;
    private final PrivateAccess access;

    AuthService(UserRepository users, PasswordEncoder passwords, JwtEncoder tokens, PrivateAccess access) {
        this.users = users;
        this.passwords = passwords;
        this.tokens = tokens;
        this.access = access;
        this.unusedHash = passwords.encode("unused-account-password");
    }

    @Transactional
    public AuthController.Registered register(AuthController.Credentials input) {
        var email = input.email().toLowerCase(Locale.ROOT);
        var password = input.password();
        if (password.codePointCount(0, password.length()) < 8 || password.getBytes(StandardCharsets.UTF_8).length > 72) {
            throw Api.invalid("Use at least 8 characters and at most 72 UTF-8 bytes for the password.");
        }
        access.redeem(email, input.inviteCode());
        if (users.existsByEmail(email)) {
            throw Api.conflict("An account already uses this email.");
        }
        var user = new User();
        user.setEmail(email);
        user.setPasswordHash(passwords.encode(password));
        try {
            users.saveAndFlush(user);
        } catch (DataIntegrityViolationException exception) {
            throw Api.conflict("An account already uses this email.");
        }
        return new AuthController.Registered(email);
    }

    AuthController.Session login(AuthController.Credentials input) {
        var email = input.email().toLowerCase(Locale.ROOT);
        var user = users.findByEmail(email);
        if (input.password().getBytes(StandardCharsets.UTF_8).length > 72
                || !passwords.matches(input.password(), user.map(User::getPasswordHash).orElse(unusedHash))
                || user.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Email or password is incorrect.");
        }
        var now = Instant.now();
        var claims = JwtClaimsSet.builder().issuer(SecurityConfig.ISSUER).subject(user.get().getId().toString())
                .issuedAt(now).expiresAt(now.plusSeconds(TOKEN_SECONDS)).build();
        var header = JwsHeader.with(MacAlgorithm.HS256).build();
        return new AuthController.Session(tokens.encode(JwtEncoderParameters.from(header, claims)).getTokenValue(),
                TOKEN_SECONDS, email);
    }
}
