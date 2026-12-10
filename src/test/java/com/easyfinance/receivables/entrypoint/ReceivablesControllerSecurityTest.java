package com.easyfinance.receivables.entrypoint;

import com.easyfinance.receivables.application.port.in.ReceivablePorts.*;
import com.easyfinance.receivables.entrypoint.rest.ReceivablesController;
import com.easyfinance.shared.infrastructure.security.JwtAuthenticationException;
import com.easyfinance.shared.infrastructure.security.JwtAuthenticationFilter;
import com.easyfinance.shared.infrastructure.security.JwtTokenService;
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

import java.util.List;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Every receivables endpoint requires a valid token (no anonymous access, no bypass through odd verbs or paths). */
@SpringJUnitWebConfig(classes = ReceivablesControllerSecurityTest.TestConfig.class)
class ReceivablesControllerSecurityTest {

    @Autowired private WebApplicationContext context;
    @Autowired private JwtTokenService jwtTokenService;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
    }

    @Test
    void everyEndpointRequiresAToken() throws Exception {
        List<String> gets = List.of("/counterparties", "/counterparties/1", "/receivables", "/receivables/summary", "/receivables/1", "/receivables/1/movements", "/receivables/1/terms");
        for (String path : gets) {
            mvc.perform(get("/api/v1/accounts/1" + path)).andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
        }
        List<String> posts = List.of("/counterparties", "/counterparties/1/deactivate", "/counterparties/1/reactivate", "/receivables", "/receivables/1/cancel",
                "/receivables/1/movements", "/receivables/1/movements/preview", "/receivables/1/movements/2/cancel", "/receivables/1/movements/2/replace",
                "/receivables/1/movements/2/replace/preview", "/receivables/1/terms", "/receivables/1/terms/2/void");
        for (String path : posts) {
            mvc.perform(post("/api/v1/accounts/1" + path).contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isUnauthorized());
        }
        mvc.perform(patch("/api/v1/accounts/1/receivables/1").contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isUnauthorized());
        mvc.perform(patch("/api/v1/accounts/1/counterparties/1").contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isUnauthorized());
    }

    @Test
    void invalidTokenIsRejected() throws Exception {
        when(jwtTokenService.validate("bad-token")).thenThrow(new JwtAuthenticationException("INVALID_TOKEN", "Invalid token."));
        mvc.perform(get("/api/v1/accounts/1/receivables").header("Authorization", "Bearer bad-token"))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("INVALID_TOKEN"));
    }

    @Configuration
    @EnableWebMvc
    @EnableWebSecurity
    @Import({ReceivablesController.class, SecurityConfig.class, JwtAuthenticationFilter.class, RestSecurityExceptionHandler.class})
    static class TestConfig {
        @Bean CounterpartiesPort counterpartiesPort() { return mock(CounterpartiesPort.class); }
        @Bean ReceivablesPort receivablesPort() { return mock(ReceivablesPort.class); }
        @Bean ReceivableMovementsPort movementsPort() { return mock(ReceivableMovementsPort.class); }
        @Bean ReceivableTermsPort termsPort() { return mock(ReceivableTermsPort.class); }
        @Bean ReceivableSummaryPort summaryPort() { return mock(ReceivableSummaryPort.class); }
        @Bean JwtTokenService jwtTokenService() { return mock(JwtTokenService.class); }
        @Bean ObjectMapper objectMapper() { return new ObjectMapper().findAndRegisterModules(); }
    }
}
