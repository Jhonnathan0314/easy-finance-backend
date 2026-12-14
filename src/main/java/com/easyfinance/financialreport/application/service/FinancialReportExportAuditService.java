package com.easyfinance.financialreport.application.service;

import com.easyfinance.liquidity.application.service.LiquidityContext;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import java.util.Map;

@Service
public class FinancialReportExportAuditService {
    private final LiquidityContext context;
    public FinancialReportExportAuditService(LiquidityContext context) { this.context = context; }
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void record(Long accountId, String format, String contractVersion) {
        context.audit("FINANCIAL_REPORT_EXPORTED", "FINANCIAL_REPORT", accountId, accountId,
                Map.of("format", format, "contractVersion", contractVersion), null, null);
    }
}
