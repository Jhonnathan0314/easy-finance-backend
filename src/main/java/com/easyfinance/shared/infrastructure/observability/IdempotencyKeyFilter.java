package com.easyfinance.shared.infrastructure.observability;

import com.easyfinance.shared.application.RequestIdempotencyContext;
import com.easyfinance.shared.application.IdempotencyOutcomeContext;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

@Component
public class IdempotencyKeyFilter extends OncePerRequestFilter {
    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        try {
            RequestIdempotencyContext.set(request.getHeader("Idempotency-Key"));
            chain.doFilter(request, response);
        } finally {
            RequestIdempotencyContext.clear();
            IdempotencyOutcomeContext.clear();
        }
    }
}
