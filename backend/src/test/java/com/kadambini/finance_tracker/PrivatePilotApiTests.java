package com.kadambini.finance_tracker;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.json.JsonMapper;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@Import(TestcontainersConfiguration.class)
@SpringBootTest(properties = {"app.registration.invite-only=true", "app.registration.owner-email=pilot@example.test"})
@AutoConfigureMockMvc
class PrivatePilotApiTests {
    @Autowired MockMvc mvc;
    @Autowired JdbcClient db;
    @Autowired JsonMapper json;
    @Autowired PasswordEncoder passwords;

    @Test
    void gatesRegistrationAndKeepsDeletedAccountsOutOfTheWorkspace() throws Exception {
        String password = "private-pilot-test";
        assertEquals(0, db.sql("SELECT count(*) FROM users").query(Integer.class).single());
        db.sql("INSERT INTO users(email, password_hash) VALUES (:email, :hash)")
                .param("email", "pilot@example.test").param("hash", passwords.encode(password)).update();
        var result = mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("email", "pilot@example.test", "password", password))))
                .andExpect(status().isOk()).andReturn();
        String owner = json.readTree(result.getResponse().getContentAsByteArray()).get("token").asText();
        mvc.perform(get("/api/v1/auth/registration")).andExpect(jsonPath("$.inviteOnly").value(true));
        var credentials = Map.of("email", "tester@example.test", "password", password);
        mvc.perform(post("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(credentials)))
                .andExpect(status().isBadRequest());
        assertEquals(1, db.sql("SELECT count(*) FROM users").query(Integer.class).single());
        var invite = mvc.perform(post("/api/v1/auth/invites").header("Authorization", "Bearer " + owner).contentType(MediaType.APPLICATION_JSON)
                .content("{\"email\":\"tester@example.test\"}")).andExpect(status().isCreated()).andReturn();
        String code = json.readTree(invite.getResponse().getContentAsByteArray()).get("code").asText();
        String registration = json.writeValueAsString(Map.of("email", "tester@example.test", "password", password, "inviteCode", code));
        mvc.perform(post("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON).content(registration)).andExpect(status().isCreated());
        mvc.perform(post("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON).content(registration)).andExpect(status().isBadRequest());
        long testerId = db.sql("SELECT id FROM users WHERE email = 'tester@example.test'").query(Long.class).single();
        var login = mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(credentials)))
                .andExpect(status().isOk()).andReturn();
        String tester = json.readTree(login.getResponse().getContentAsByteArray()).get("token").asText();
        db.sql("INSERT INTO accounts(user_id, name, type, opening_balance) VALUES (:user, 'Fixture bank', 'BANK', 0)")
                .param("user", testerId).update();
        assertEquals(1, db.sql("SELECT count(*) FROM accounts WHERE user_id = :user").param("user", testerId).query(Integer.class).single());
        mvc.perform(get("/api/v1/workspace/export").header("Authorization", "Bearer " + owner)).andExpect(jsonPath("$.accounts").isEmpty());
        mvc.perform(get("/api/v1/workspace/export").header("Authorization", "Bearer " + tester))
                .andExpect(jsonPath("$.accounts[0].name").value("Fixture bank"));
        mvc.perform(post("/api/v1/workspace/delete").header("Authorization", "Bearer " + tester).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of("password", password, "confirmation", "DELETE")))).andExpect(status().isNoContent());
        assertEquals(0, db.sql("SELECT count(*) FROM accounts WHERE user_id = :user").param("user", testerId).query(Integer.class).single());
        assertEquals(0, db.sql("SELECT count(*) FROM users WHERE id = :user").param("user", testerId).query(Integer.class).single());
        mvc.perform(get("/api/v1/accounts").header("Authorization", "Bearer " + tester)).andExpect(status().isUnauthorized());
    }
}
