package com.easyfinance.mcp.infrastructure;

import com.easyfinance.shared.infrastructure.security.RestSecurityExceptionHandler;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.mockito.Mockito.*;

class McpDelegationFilterTest {
    @Test
    void blocksDelegationOutsideTheReadOnlyFinancialReportEndpoint() throws Exception {
        var properties = new McpDelegationProperties(); properties.setEnabled(true); properties.setMtlsRequired(false);
        var errors = mock(RestSecurityExceptionHandler.class);
        var filter = new McpDelegationFilter(properties, mock(McpDelegationValidator.class), errors);
        var request = new MockHttpServletRequest("GET", "/api/v1/accounts/1/expenses"); request.addHeader("X-EF-MCP-Delegation", "token");
        var response = new MockHttpServletResponse(); var chain = mock(FilterChain.class);
        filter.doFilter(request, response, chain);
        verify(errors).handle(eq(request), eq(response), any());
        verifyNoInteractions(chain);
    }
}
