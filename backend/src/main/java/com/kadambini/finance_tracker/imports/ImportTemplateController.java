package com.kadambini.finance_tracker.imports;

import com.kadambini.finance_tracker.common.Api;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.security.Principal;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/v1/imports/templates")
class ImportTemplateController {
    enum Source { EXCEL, GENERIC, ZERODHA, GROWW }
    record Input(@NotNull Source source, @NotBlank @Size(max = 100) String name,
                 @NotEmpty @Size(max = 128) List<@NotNull @Size(max = 255) String> headers,
                 @NotEmpty @Size(max = 20) Map<@NotBlank @Size(max = 30) String, @NotBlank @Size(max = 255) String> mapping) {}

    private final JdbcClient db;
    private final JsonMapper json;

    ImportTemplateController(JdbcClient db, JsonMapper json) { this.db = db; this.json = json; }

    @GetMapping
    JsonNode list(Principal principal, @RequestParam Source source) {
        var data = db.sql("""
                SELECT COALESCE(jsonb_agg(jsonb_build_object('id', id, 'name', name, 'headers', headers, 'mapping', mapping)
                    ORDER BY name, id), '[]')::text FROM import_templates WHERE user_id = :user AND source = :source
                """).param("user", Api.user(principal)).param("source", source.name()).query(String.class).single();
        return json.readTree(data);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void save(Principal principal, @Valid @RequestBody Input input) {
        db.sql("""
                INSERT INTO import_templates (user_id, source, name, headers, mapping)
                VALUES (:user, :source, :name, CAST(:headers AS jsonb), CAST(:mapping AS jsonb))
                ON CONFLICT (user_id, source, name) DO UPDATE SET headers = EXCLUDED.headers, mapping = EXCLUDED.mapping
                """).param("user", Api.user(principal)).param("source", input.source().name()).param("name", input.name().strip())
                .param("headers", json.writeValueAsString(input.headers())).param("mapping", json.writeValueAsString(input.mapping())).update();
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void delete(Principal principal, @PathVariable long id) {
        if (db.sql("DELETE FROM import_templates WHERE user_id = :user AND id = :id")
                .param("user", Api.user(principal)).param("id", id).update() == 0) throw Api.missing("Import template");
    }
}
