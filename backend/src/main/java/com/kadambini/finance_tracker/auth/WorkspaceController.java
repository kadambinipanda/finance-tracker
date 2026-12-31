package com.kadambini.finance_tracker.auth;

import com.kadambini.finance_tracker.common.Api;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.JsonNode;

import java.security.Principal;

@RestController
@RequestMapping("/api/v1/workspace")
class WorkspaceController {
    private final WorkspaceService workspace;

    WorkspaceController(WorkspaceService workspace) { this.workspace = workspace; }

    record Deletion(@NotBlank @Size(max = 72) String password, @NotBlank String confirmation) {}

    @GetMapping("/export")
    JsonNode export(Principal principal) { return workspace.export(Api.user(principal)); }

    @PostMapping("/delete")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void delete(Principal principal, @Valid @RequestBody Deletion input) { workspace.delete(Api.user(principal), input); }
}
