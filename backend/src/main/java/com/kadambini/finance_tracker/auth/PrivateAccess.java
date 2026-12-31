package com.kadambini.finance_tracker.auth;

import com.kadambini.finance_tracker.common.Api;
import com.kadambini.finance_tracker.common.Fingerprint;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.Locale;
import java.util.UUID;

@Service
class PrivateAccess {
    record Invite(String email, String code, Instant expiresAt) {}

    private final JdbcClient db;
    private final UserRepository users;
    private final boolean inviteOnly;
    private final String ownerEmail;

    PrivateAccess(JdbcClient db, UserRepository users, @Value("${app.registration.invite-only:false}") boolean inviteOnly,
                  @Value("${app.registration.owner-email:}") String ownerEmail) {
        this.db = db;
        this.users = users;
        this.inviteOnly = inviteOnly;
        this.ownerEmail = ownerEmail.strip().toLowerCase(Locale.ROOT);
    }

    boolean inviteOnly() {
        return inviteOnly;
    }

    boolean canInvite(long user) {
        return inviteOnly && !ownerEmail.isBlank() && users.findById(user).map(User::getEmail).filter(ownerEmail::equals).isPresent();
    }

    Invite invite(long user, String email) {
        if (!canInvite(user)) throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Only the workspace owner can create invitations.");
        var normalized = email.strip().toLowerCase(Locale.ROOT);
        var code = UUID.randomUUID().toString();
        var expires = Instant.now().plusSeconds(7 * 86400L);
        db.sql("INSERT INTO registration_invites (fingerprint, owner_id, email, expires_at) VALUES (:hash, :user, :email, :expiry)")
                .param("hash", Fingerprint.of(code)).param("user", user).param("email", normalized)
                .param("expiry", java.time.OffsetDateTime.ofInstant(expires, java.time.ZoneOffset.UTC)).update();
        return new Invite(normalized, code, expires);
    }

    void redeem(String email, String code) {
        if (!inviteOnly) return;
        if (code == null || code.isBlank() || db.sql("""
                UPDATE registration_invites SET used_at = now()
                WHERE fingerprint = :hash AND email = :email AND used_at IS NULL AND expires_at > now()
                """).param("hash", Fingerprint.of(code.strip())).param("email", email).update() != 1) {
            throw Api.invalid("Enter a valid invitation for this email address.");
        }
    }

    void checkLogin(String email, String address) {
        count("address", address, 120);
        count("email", email, 8);
    }

    void loginSucceeded(String email) {
        db.sql("DELETE FROM login_attempts WHERE scope = :scope")
                .param("scope", Fingerprint.of("email", email)).update();
    }

    private void count(String kind, String value, int threshold) {
        int attempts = db.sql("""
                INSERT INTO login_attempts (scope, attempts, expires_at) VALUES (:scope, 1, now() + interval '10 minutes')
                ON CONFLICT (scope) DO UPDATE SET
                    attempts = CASE WHEN login_attempts.expires_at <= now() THEN 1 ELSE login_attempts.attempts + 1 END,
                    expires_at = CASE WHEN login_attempts.expires_at <= now() THEN EXCLUDED.expires_at ELSE login_attempts.expires_at END
                RETURNING attempts
                """).param("scope", Fingerprint.of(kind, value)).query(Integer.class).single();
        if (attempts > threshold) throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Too many sign-in attempts. Try again in a few minutes.");
    }

    @Scheduled(fixedDelay = 3600000)
    void cleanup() {
        db.sql("DELETE FROM login_attempts WHERE expires_at < now()").update();
        db.sql("DELETE FROM registration_invites WHERE expires_at < now() OR used_at < now() - interval '7 days'").update();
    }
}
