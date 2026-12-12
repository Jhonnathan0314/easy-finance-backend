package com.easyfinance.periods;

import com.easyfinance.bootstrap.EasyFinanceApplication;
import com.easyfinance.identity.application.response.AuthenticatedUserResponse;
import com.easyfinance.shared.application.BusinessClock;
import com.easyfinance.shared.infrastructure.security.JwtProperties;
import com.easyfinance.shared.infrastructure.security.JwtTokenService;
import com.nimbusds.jose.jwk.source.ImmutableSecret;
import org.junit.jupiter.api.AfterEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

/**
 * EF-07 closing ITs with REAL JWT: full Spring context (real security filter chain, real JwtTokenService, real SecurityCurrentUserProvider),
 * PostgreSQL 17 with all migrations, business clock fixed at 2026-12-10 (America/Bogota). Synthetic data only.
 */
@SpringBootTest(classes = {EasyFinanceApplication.class, PeriodsJwtITSupport.ClockConfig.class})
@ActiveProfiles("test")
public abstract class PeriodsJwtITSupport {

    static final org.testcontainers.containers.PostgreSQLContainer<?> POSTGRES = new org.testcontainers.containers.PostgreSQLContainer<>("postgres:17-alpine");

    static {
        POSTGRES.start();
    }

    @Autowired protected org.springframework.web.context.WebApplicationContext context;
    protected MockMvc mvc;
    @Autowired protected JdbcTemplate jdbc;
    @Autowired protected JwtTokenService jwt;
    @Autowired protected JwtProperties jwtProperties;
    @Autowired protected MutableClock clock;

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @org.junit.jupiter.api.BeforeEach
    void buildMvc() {
        mvc = org.springframework.test.web.servlet.setup.MockMvcBuilders.webAppContextSetup(context).apply(org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity()).build();
    }

    @AfterEach
    void resetClock() {
        clock.today.set(LocalDate.of(2026, 12, 10));
    }

    /** A user with its participant and a REAL signed token. */
    public record Actor(long userId, long participantId, String email, String token) {
        public String bearer() {
            return "Bearer " + token;
        }
    }

    public record Fx(long accountId, Actor admin, Actor member, Actor outsider, long otherAccountId) {
    }

    protected Actor actor(String tag) {
        long n = System.nanoTime();
        String email = "ef07jwt" + tag + "-" + n + "@example.com";
        long user = jdbc.queryForObject("INSERT INTO users (email, password_hash, full_name, status) VALUES (?,?,?,?) RETURNING id", Long.class, email, "hash", tag, "ACTIVE");
        long participant = jdbc.queryForObject("INSERT INTO participants (user_id, display_name, status) VALUES (?,?,?) RETURNING id", Long.class, user, tag, "ACTIVE");
        String token = jwt.issueToken(new AuthenticatedUserResponse(user, participant, email, tag, Set.of("USER")));
        return new Actor(user, participant, email, token);
    }

    protected long account(String name, String status) {
        return jdbc.queryForObject("INSERT INTO accounts (name, status) VALUES (?,?) RETURNING id", Long.class, name, status);
    }

    protected void join(long accountId, Actor actor, String role) {
        jdbc.update("INSERT INTO account_participants (account_id, participant_id, role, status) VALUES (?,?,?,?)", accountId, actor.participantId(), role, "ACTIVE");
    }

    /** Account A (admin + member) and account B (its own admin = outsider of A). */
    protected Fx fixture() {
        long n = System.nanoTime();
        Actor admin = actor("admin");
        Actor member = actor("member");
        Actor outsider = actor("outsider");
        long a = account("EF07 JWT A " + n, "ACTIVE");
        join(a, admin, "ACCOUNT_ADMIN");
        join(a, member, "ACCOUNT_MEMBER");
        long b = account("EF07 JWT B " + n, "ACTIVE");
        join(b, outsider, "ACCOUNT_ADMIN");
        return new Fx(a, admin, member, outsider, b);
    }

    /** Signed with the real secret but already expired (issued 2h ago, expired 1h ago). */
    protected String expiredToken(Actor actor) {
        return signed(actor, Instant.now().minusSeconds(7200), Instant.now().minusSeconds(3600), jwtProperties.secret());
    }

    /** Valid claims signed with a different secret. */
    protected String forgedToken(Actor actor) {
        return signed(actor, Instant.now(), Instant.now().plusSeconds(3600), "another-secret-another-secret-another-secret-0123");
    }

    private String signed(Actor actor, Instant iat, Instant exp, String secret) {
        var key = new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256");
        var encoder = new NimbusJwtEncoder(new ImmutableSecret<>(key));
        JwtClaimsSet claims = JwtClaimsSet.builder().issuer(jwtProperties.issuer()).subject(String.valueOf(actor.userId())).issuedAt(iat).expiresAt(exp)
                .claim("userId", actor.userId()).claim("participantId", actor.participantId()).claim("email", actor.email()).claim("globalRoles", Set.of("USER")).build();
        return encoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).type("JWT").build(), claims)).getTokenValue();
    }

    protected long category(long accountId, String type) {
        return jdbc.queryForObject("INSERT INTO categories (account_id, name, normalized_name, type, status) VALUES (?,?,?,?,?) RETURNING id", Long.class,
                accountId, type + System.nanoTime(), type.toLowerCase() + System.nanoTime(), type, "ACTIVE");
    }

    protected void income(long accountId, long categoryId, long participantId, int amount, String date) {
        jdbc.update("INSERT INTO incomes (account_id, category_id, participant_id, description, amount, currency, income_date, status) VALUES (?,?,?,?,?,?,?,?)",
                accountId, categoryId, participantId, "Income", amount, "COP", LocalDate.parse(date), "ACTIVE");
    }

    @TestConfiguration
    static class ClockConfig {
        @Bean
        @Primary
        MutableClock mutableClock() {
            return new MutableClock();
        }

        @Bean
        @Primary
        BusinessClock fixedBusinessClock(MutableClock clock) {
            return new BusinessClock(clock);
        }
    }

    public static class MutableClock extends Clock {
        public final AtomicReference<LocalDate> today = new AtomicReference<>(LocalDate.of(2026, 12, 10));

        @Override public ZoneId getZone() { return ZoneId.of("America/Bogota"); }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return today.get().atTime(12, 0).atZone(getZone()).toInstant(); }
    }
}
