package com.easyfinance.exports;

import com.easyfinance.bootstrap.EasyFinanceApplication;
import com.easyfinance.identity.application.response.AuthenticatedUserResponse;
import com.easyfinance.shared.application.BusinessClock;
import com.easyfinance.shared.infrastructure.security.JwtTokenService;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Set;

/** Soporte de los ITs de Exportaciones: contexto completo con JWT real, PostgreSQL 17 (Testcontainers) con todas las migraciones y reloj fijo en 2026-12-10. Solo datos sintéticos. */
@SpringBootTest(classes = {EasyFinanceApplication.class, ExportsITSupport.ClockConfig.class})
@ActiveProfiles("test")
public abstract class ExportsITSupport {

    static final String DB_PASSWORD = "S3cr3t-Pg-Pw-Xz9";
    static final org.testcontainers.containers.PostgreSQLContainer<?> POSTGRES = new org.testcontainers.containers.PostgreSQLContainer<>("postgres:17-alpine").withPassword(DB_PASSWORD);

    static {
        POSTGRES.start();
    }

    @Autowired protected org.springframework.web.context.WebApplicationContext context;
    @Autowired protected JdbcTemplate jdbc;
    @Autowired protected JwtTokenService jwt;
    protected MockMvc mvc;

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @BeforeEach
    void buildMvc() {
        mvc = org.springframework.test.web.servlet.setup.MockMvcBuilders.webAppContextSetup(context)
                .apply(org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity()).build();
    }

    public record Actor(long userId, long participantId, String email, String token) {
        public String bearer() {
            return "Bearer " + token;
        }
    }

    protected Actor actor(String tag, String... globalRoles) {
        String email = "exp" + tag + "-" + System.nanoTime() + "@example.com";
        long user = jdbc.queryForObject("INSERT INTO users (email, password_hash, full_name, status) VALUES (?,?,?,?) RETURNING id", Long.class, email, "hash-secreto-no-exportar", tag, "ACTIVE");
        long participant = jdbc.queryForObject("INSERT INTO participants (user_id, display_name, status) VALUES (?,?,?) RETURNING id", Long.class, user, tag, "ACTIVE");
        Set<String> roles = globalRoles.length == 0 ? Set.of("USER") : Set.of(globalRoles);
        for (String role : roles) {
            jdbc.update("INSERT INTO user_global_roles (user_id, global_role_id) SELECT ?, id FROM global_roles WHERE name = ?", user, role);
        }
        String token = jwt.issueToken(new AuthenticatedUserResponse(user, participant, email, tag, roles));
        return new Actor(user, participant, email, token);
    }

    protected long account(String name) {
        return jdbc.queryForObject("INSERT INTO accounts (name, status) VALUES (?, 'ACTIVE') RETURNING id", Long.class, name + " " + System.nanoTime());
    }

    protected void join(long accountId, Actor actor, String role) {
        jdbc.update("INSERT INTO account_participants (account_id, participant_id, role, status) VALUES (?,?,?, 'ACTIVE')", accountId, actor.participantId(), role);
    }

    protected MockHttpServletResponse get(String path, String bearer) throws Exception {
        MockHttpServletRequestBuilder b = MockMvcRequestBuilders.get(path);
        if (bearer != null) {
            b.header("Authorization", bearer);
        }
        return mvc.perform(b).andReturn().getResponse();
    }

    @TestConfiguration
    public static class ClockConfig {
        @Bean
        @Primary
        public BusinessClock fixedBusinessClock() {
            return new BusinessClock(new Clock() {
                @Override public ZoneId getZone() { return ZoneId.of("America/Bogota"); }
                @Override public Clock withZone(ZoneId zone) { return this; }
                @Override public Instant instant() { return LocalDate.of(2026, 12, 10).atTime(12, 0).atZone(getZone()).toInstant(); }
            });
        }
    }
}
