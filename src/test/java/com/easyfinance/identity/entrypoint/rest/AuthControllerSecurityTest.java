package com.easyfinance.identity.entrypoint.rest;

import com.easyfinance.identity.application.port.in.GetCurrentUserPort;
import com.easyfinance.identity.application.port.in.LoginPort;
import com.easyfinance.identity.application.port.in.LogoutPort;
import com.easyfinance.identity.application.port.in.RefreshSessionPort;
import com.easyfinance.identity.application.port.in.RegisterUserPort;
import com.easyfinance.identity.application.port.in.UpdateProfilePort;
import com.easyfinance.identity.application.response.AuthSessionResult;
import com.easyfinance.identity.application.response.AuthTokenResponse;
import com.easyfinance.identity.application.response.AuthenticatedUserResponse;
import com.easyfinance.shared.infrastructure.security.JwtAuthenticationException;
import com.easyfinance.shared.infrastructure.security.JwtAuthenticationFilter;
import com.easyfinance.shared.infrastructure.security.JwtTokenService;
import com.easyfinance.shared.infrastructure.security.RefreshTokenProperties;
import com.easyfinance.shared.infrastructure.security.RestSecurityExceptionHandler;
import com.easyfinance.shared.infrastructure.security.SecurityConfig;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.test.context.junit.jupiter.web.SpringJUnitWebConfig;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

import java.time.Duration;
import java.time.Instant;
import java.util.Set;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringJUnitWebConfig(classes = AuthControllerSecurityTest.TestConfig.class)
class AuthControllerSecurityTest {

    @Autowired
    private WebApplicationContext webApplicationContext;

    @Autowired
    private RegisterUserPort registerUserPort;

    @Autowired
    private LoginPort loginPort;

    @Autowired
    private GetCurrentUserPort getCurrentUserPort;

    @Autowired
    private UpdateProfilePort updateProfilePort;

    @Autowired
    private RefreshSessionPort refreshSessionPort;

    @Autowired
    private LogoutPort logoutPort;

    @Autowired
    private JwtTokenService jwtTokenService;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.webAppContextSetup(webApplicationContext)
                .apply(springSecurity())
                .build();
    }

    @Test
    void meWithoutTokenReturnsUnauthorized() throws Exception {
        mockMvc.perform(get("/api/v1/auth/me"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
    }

    @Test
    void meWithInvalidTokenReturnsUnauthorized() throws Exception {
        when(jwtTokenService.validate("bad-token")).thenThrow(new JwtAuthenticationException("INVALID_TOKEN", "Invalid token."));

        mockMvc.perform(get("/api/v1/auth/me").header("Authorization", "Bearer bad-token"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_TOKEN"));
    }

    @Test
    void updateProfileWithoutTokenReturnsUnauthorized() throws Exception {
        mockMvc.perform(put("/api/v1/auth/me")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"fullName":"Jane Smith"}
                                """))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
    }

    @Test
    void registerRemainsPublic() throws Exception {
        when(registerUserPort.register(any())).thenReturn(sessionResult());

        mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"jane@example.com","password":"abc12345","fullName":"Jane Doe"}
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.accessToken").value("token"));
    }

    @Test
    void loginRemainsPublic() throws Exception {
        when(loginPort.login(any())).thenReturn(sessionResult());

        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"jane@example.com","password":"abc12345"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accessToken").value("token"));
    }

    @Test
    void corsPreflightFromAngularLocalhostIsAllowed() throws Exception {
        mockMvc.perform(options("/api/v1/auth/me")
                        .header("Origin", "http://localhost:4200")
                        .header("Access-Control-Request-Method", "GET")
                        .header("Access-Control-Request-Headers", "Authorization,Content-Type,Idempotency-Key"))
                .andExpect(status().isOk())
                .andExpect(header().string("Access-Control-Allow-Origin", "http://localhost:4200"))
                .andExpect(header().string("Access-Control-Allow-Credentials", "true"));
    }

    /**
     * TEC-02: the compose default and the .env example must allow every header the application allows by default
     * (the app's CorsProperties is the single source of truth). A missing Idempotency-Key there made the browser preflight
     * reject idempotent writes in production, because compose always injects CORS_ALLOWED_HEADERS into the container.
     */
    @Test
    void deploymentConfigurationAllowsTheSameCorsHeadersAsTheApplication() throws Exception {
        java.util.List<String> required = new com.easyfinance.shared.infrastructure.security.CorsProperties().getAllowedHeaders();
        org.junit.jupiter.api.Assertions.assertTrue(required.contains("Idempotency-Key"));

        String compose = java.nio.file.Files.readString(java.nio.file.Path.of("docker-compose.yml"));
        java.util.regex.Matcher composeValue = java.util.regex.Pattern.compile("CORS_ALLOWED_HEADERS: \\$\\{CORS_ALLOWED_HEADERS:-([^}]*)}").matcher(compose);
        org.junit.jupiter.api.Assertions.assertTrue(composeValue.find(), "docker-compose.yml must define the CORS_ALLOWED_HEADERS default");
        String env = java.nio.file.Files.readString(java.nio.file.Path.of(".env.example"));
        java.util.regex.Matcher envValue = java.util.regex.Pattern.compile("(?m)^CORS_ALLOWED_HEADERS=(.*)$").matcher(env);
        org.junit.jupiter.api.Assertions.assertTrue(envValue.find(), ".env.example must define CORS_ALLOWED_HEADERS");

        for (String declared : java.util.List.of(composeValue.group(1), envValue.group(1))) {
            java.util.Set<String> headers = new java.util.HashSet<>();
            for (String header : declared.split(",")) headers.add(header.trim().toLowerCase());
            for (String header : required) {
                org.junit.jupiter.api.Assertions.assertTrue(headers.contains(header.toLowerCase()), "missing CORS header in deployment config: " + header + " (declared: " + declared + ")");
            }
        }
    }

    @Test
    void refreshRemainsPublic() throws Exception {
        when(refreshSessionPort.refreshSession(any())).thenReturn(sessionResult());

        mockMvc.perform(post("/api/v1/auth/refresh")
                        .cookie(new jakarta.servlet.http.Cookie("refreshToken", "raw-refresh-token")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accessToken").value("token"));
    }

    @Test
    void logoutRemainsPublic() throws Exception {
        mockMvc.perform(post("/api/v1/auth/logout"))
                .andExpect(status().isNoContent());
    }

    private static AuthSessionResult sessionResult() {
        return new AuthSessionResult(tokenResponse(), "raw-refresh-token", Instant.now().plusSeconds(2592000));
    }

    private static AuthTokenResponse tokenResponse() {
        return new AuthTokenResponse(
                "token",
                "Bearer",
                3600L,
                new AuthenticatedUserResponse(1L, 10L, "jane@example.com", "Jane Doe", Set.of("USER"))
        );
    }

    @Configuration
    @EnableWebMvc
    @EnableWebSecurity
    @Import({AuthController.class, SecurityConfig.class, JwtAuthenticationFilter.class, RestSecurityExceptionHandler.class})
    static class TestConfig {

        @Bean
        RegisterUserPort registerUserPort() {
            return mock(RegisterUserPort.class);
        }

        @Bean
        LoginPort loginPort() {
            return mock(LoginPort.class);
        }

        @Bean
        GetCurrentUserPort getCurrentUserPort() {
            return mock(GetCurrentUserPort.class);
        }

        @Bean
        UpdateProfilePort updateProfilePort() {
            return mock(UpdateProfilePort.class);
        }

        @Bean
        RefreshSessionPort refreshSessionPort() {
            return mock(RefreshSessionPort.class);
        }

        @Bean
        LogoutPort logoutPort() {
            return mock(LogoutPort.class);
        }

        @Bean
        RefreshTokenProperties refreshTokenProperties() {
            return new RefreshTokenProperties(Duration.ofDays(30), true);
        }

        @Bean
        JwtTokenService jwtTokenService() {
            return mock(JwtTokenService.class);
        }

        @Bean
        ObjectMapper objectMapper() {
            return new ObjectMapper().findAndRegisterModules();
        }
    }
}
