package com.easyfinance.funds.entrypoint.rest;

import com.easyfinance.funds.application.response.FundViews.FundExpenseCoverageView;
import com.easyfinance.funds.application.usecase.FundQueryUseCase;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "Funds (EF-10)")
@RestController
@RequestMapping("/api/v1/accounts/{accountId}/expenses/{expenseId}/fund-coverage")
public class ExpenseFundCoverageController {

    private final FundQueryUseCase queries;

    public ExpenseFundCoverageController(FundQueryUseCase queries) {
        this.queries = queries;
    }

    @GetMapping
    @Operation(summary = "Lectura: cuanto del gasto esta cubierto por utilizaciones de fondos (el gasto conserva su consumo, categoria y caja). Los fondos individuales ajenos solo suman en hiddenCovered")
    public FundExpenseCoverageView coverage(@PathVariable Long accountId, @PathVariable Long expenseId) {
        return queries.expenseCoverage(accountId, expenseId);
    }
}
