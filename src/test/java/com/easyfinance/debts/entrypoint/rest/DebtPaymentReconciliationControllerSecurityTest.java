package com.easyfinance.debts.entrypoint.rest;

import com.easyfinance.debts.application.port.in.DebtPaymentReconciliationPort;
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
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

import static org.mockito.Mockito.mock;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringJUnitWebConfig(classes = DebtPaymentReconciliationControllerSecurityTest.TestConfig.class)
class DebtPaymentReconciliationControllerSecurityTest {

    @Autowired
    private WebApplicationContext webApplicationContext;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.webAppContextSetup(webApplicationContext).apply(springSecurity()).build();
    }

    @Test
    void everyReconciliationEndpointRequiresAToken() throws Exception {
        String base = "/api/v1/accounts/1/debts/5/payments";
        MockHttpServletRequestBuilder[] requests = {
                get(base + "/7/reconciliation-candidates"),
                get(base + "/reconciliation-candidates?paymentDate=2026-05-22&capitalAmount=1"),
                post(base + "/7/reconciliation-preview").contentType(MediaType.APPLICATION_JSON).content("{}"),
                post(base + "/reconciliation-preview").contentType(MediaType.APPLICATION_JSON).content("{}"),
                get(base + "/duplicate-check?paymentDate=2026-05-22&amount=1"),
                put(base + "/7/reconciled-expense").contentType(MediaType.APPLICATION_JSON).content("{}"),
                get(base + "/7/reconciled-expense"),
                post(base + "/7/reconciled-expense/unlink").contentType(MediaType.APPLICATION_JSON).content("{}")
        };
        for (MockHttpServletRequestBuilder request : requests) {
            mockMvc.perform(request).andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
        }
    }

    @Configuration
    @EnableWebMvc
    @EnableWebSecurity
    @Import({DebtPaymentReconciliationController.class, SecurityConfig.class, JwtAuthenticationFilter.class, RestSecurityExceptionHandler.class})
    static class TestConfig {
        @Bean DebtPaymentReconciliationPort debtPaymentReconciliationPort() { return mock(DebtPaymentReconciliationPort.class); }
        @Bean JwtTokenService jwtTokenService() { return mock(JwtTokenService.class); }
        @Bean ObjectMapper objectMapper() { return new ObjectMapper().findAndRegisterModules(); }
    }
}
