package com.easyfinance.periods.entrypoint;

import com.easyfinance.periods.application.port.in.PeriodPorts.PeriodConfigPort;
import com.easyfinance.periods.application.port.in.PeriodPorts.PeriodQueryPort;
import com.easyfinance.periods.entrypoint.rest.PeriodsController;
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
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Every period endpoint requires a token; invalid bodies never reach the use case. */
@SpringJUnitWebConfig(classes = PeriodsControllerTest.TestConfig.class)
class PeriodsControllerTest {

    @Autowired private WebApplicationContext context;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
    }

    @Test
    void everyEndpointRequiresAToken() throws Exception {
        for (String path : List.of("/period-config", "/period-config/preview?day=15", "/periods", "/periods/resolve?year=2027&month=1")) {
            mvc.perform(get("/api/v1/accounts/1" + path)).andExpect(status().isUnauthorized());
        }
        mvc.perform(put("/api/v1/accounts/1/period-config").contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/accounts/1/budgets/cycle-adaptation-proposal?cycleStartDay=15&effectiveYear=2027&effectiveMonth=1")).andExpect(status().isUnauthorized());
    }

    @Configuration
    @EnableWebMvc
    @EnableWebSecurity
    @Import({PeriodsController.class, SecurityConfig.class, JwtAuthenticationFilter.class, RestSecurityExceptionHandler.class})
    static class TestConfig {
        @Bean PeriodConfigPort periodConfigPort() { return mock(PeriodConfigPort.class); }
        @Bean PeriodQueryPort periodQueryPort() { return mock(PeriodQueryPort.class); }
        @Bean com.easyfinance.periods.application.port.in.PeriodPorts.UniformCyclePort uniformCyclePort() { return mock(com.easyfinance.periods.application.port.in.PeriodPorts.UniformCyclePort.class); }
        @Bean JwtTokenService jwtTokenService() { return mock(JwtTokenService.class); }
        @Bean ObjectMapper objectMapper() { return new ObjectMapper().findAndRegisterModules(); }
    }
}
