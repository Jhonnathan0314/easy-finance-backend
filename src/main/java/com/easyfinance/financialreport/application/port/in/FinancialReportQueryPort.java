package com.easyfinance.financialreport.application.port.in;

import com.easyfinance.financialreport.application.query.FinancialReportQuery;
import com.easyfinance.financialreport.application.response.FinancialReportView;

/** Stable, read-only contract shared by the REST API, exports and EF-20. */
public interface FinancialReportQueryPort {
    FinancialReportView query(FinancialReportQuery request);
}
