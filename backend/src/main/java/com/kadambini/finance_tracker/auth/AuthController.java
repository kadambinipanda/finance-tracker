package com.kadambini.finance_tracker.auth;

import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import com.kadambini.finance_tracker.common.Api;
import java.security.Principal;

@RestController
@RequestMapping("/api/v1/auth")
@SecurityRequirements
class AuthController {
    private final AuthService service;
    private final PrivateAccess access;

    AuthController(AuthService service, PrivateAccess access) {
        this.service = service;
        this.access = access;
    }

    record Credentials(@NotBlank @Email @Size(max = 255) String email, @NotNull @Size(max = 72) String password,
                       @Size(max = 100) String inviteCode) {
        Credentials {
            if (email != null) {
                email = email.strip();
            }
        }
    }

    record Registered(String email) {}

    record Session(String token, long expiresIn, String email) {}
    record Registration(boolean inviteOnly) {}
    record Sharing(boolean canInvite) {}
    record InviteRequest(@NotBlank @Email @Size(max = 255) String email) {}

    @GetMapping("/registration")
    Registration registration() {
        return new Registration(access.inviteOnly());
    }

    @GetMapping("/sharing")
    Sharing sharing(Principal principal) {
        return new Sharing(access.canInvite(Api.user(principal)));
    }

    @PostMapping("/invites")
    @ResponseStatus(HttpStatus.CREATED)
    PrivateAccess.Invite invite(Principal principal, @Valid @RequestBody InviteRequest input) {
        return access.invite(Api.user(principal), input.email());
    }

    @PostMapping("/register")
    @ResponseStatus(HttpStatus.CREATED)
    Registered register(@Valid @RequestBody Credentials credentials) {
        return service.register(credentials);
    }

    @PostMapping("/login")
    Session login(@Valid @RequestBody Credentials credentials, HttpServletRequest request) {
        var email = credentials.email().toLowerCase(java.util.Locale.ROOT);
        access.checkLogin(email, request.getRemoteAddr());
        var session = service.login(credentials);
        access.loginSucceeded(email);
        return session;
    }
}
