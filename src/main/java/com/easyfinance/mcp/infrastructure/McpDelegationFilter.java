package com.easyfinance.mcp.infrastructure;

import com.easyfinance.shared.infrastructure.security.AuthenticatedUserPrincipal;
import com.easyfinance.shared.infrastructure.security.JwtAccessDeniedException;
import com.easyfinance.shared.infrastructure.security.JwtAuthenticationException;
import com.easyfinance.shared.infrastructure.security.RestSecurityExceptionHandler;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.Set;
import java.security.cert.X509Certificate;

@Component
public class McpDelegationFilter extends OncePerRequestFilter {
    private static final String HEADER = "X-EF-MCP-Delegation";
    private final McpDelegationProperties properties;
    private final McpDelegationValidator validator;
    private final RestSecurityExceptionHandler errors;

    public McpDelegationFilter(McpDelegationProperties properties, McpDelegationValidator validator, RestSecurityExceptionHandler errors) {
        this.properties = properties; this.validator = validator; this.errors = errors;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain) throws ServletException, IOException {
        String token = request.getHeader(HEADER);
        if (token == null) { chain.doFilter(request, response); return; }
        if (!properties.isEnabled() || !"GET".equalsIgnoreCase(request.getMethod()) || !request.getRequestURI().matches("/api/v1/accounts/\\d+/reports/financial")) {
            errors.handle(request, response, new JwtAccessDeniedException("MCP_DELEGATION_PATH_FORBIDDEN", "MCP delegation is restricted to financial report reads.")); return;
        }
        if (request.getHeader("Authorization") != null) {
            errors.commence(request, response, new JwtAuthenticationException("MCP_AUTHENTICATION_AMBIGUOUS", "Bearer and MCP delegation cannot be combined.")); return;
        }
        try {
            verifyClientCertificate(request);
            Long accountId = Long.valueOf(request.getRequestURI().replaceFirst(".*/accounts/(\\d+)/reports/financial$", "$1"));
            var identity = validator.validate(token, accountId);
            var principal = new AuthenticatedUserPrincipal(identity.userId(), identity.participantId(), identity.email(), Set.of("MCP_READ"));
            var authentication = new UsernamePasswordAuthenticationToken(principal, null, Set.of(new SimpleGrantedAuthority("ROLE_MCP_READ")));
            SecurityContextHolder.getContext().setAuthentication(authentication);
            chain.doFilter(request, response);
        } catch (JwtAuthenticationException ex) { SecurityContextHolder.clearContext(); errors.commence(request, response, ex);
        } catch (JwtAccessDeniedException ex) { SecurityContextHolder.clearContext(); errors.handle(request, response, ex);
        } finally { SecurityContextHolder.clearContext(); }
    }

    private void verifyClientCertificate(HttpServletRequest request) {
        if (!properties.isMtlsRequired()) return;
        Object raw = request.getAttribute("jakarta.servlet.request.X509Certificate");
        if (!(raw instanceof X509Certificate[] certificates) || certificates.length == 0) throw new JwtAuthenticationException("MCP_MTLS_REQUIRED", "Client certificate is required.");
        String allowed = properties.getAllowedClientSubjectDn();
        if (allowed == null || allowed.isBlank() || !allowed.equals(certificates[0].getSubjectX500Principal().getName())) throw new JwtAuthenticationException("MCP_MTLS_CLIENT_REJECTED", "Client certificate is not authorized.");
    }
}
