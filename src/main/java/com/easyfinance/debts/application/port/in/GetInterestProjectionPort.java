package com.easyfinance.debts.application.port.in;

import com.easyfinance.debts.application.response.InterestProjectionResponse;

import java.math.BigDecimal;

public interface GetInterestProjectionPort {

    InterestProjectionResponse getInterestProjection(Long accountId, Long debtId, BigDecimal extraCapital);
}
