package com.kadambini.finance_tracker.auth;

import com.kadambini.finance_tracker.TestcontainersConfiguration;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.context.annotation.Import;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import(TestcontainersConfiguration.class)
class UserRepositoryTest {
    @Autowired UserRepository users;

    @Test
    void looksUpThePersistedEmail() {
        String email = UUID.randomUUID() + "@example.test";
        assertFalse(users.existsByEmail(email));

        var user = new User();
        user.setEmail(email);
        user.setPasswordHash("fixture-hash");
        var saved = users.saveAndFlush(user);
        assertEquals(saved.getId(), users.findByEmail(email).orElseThrow().getId());
    }
}
