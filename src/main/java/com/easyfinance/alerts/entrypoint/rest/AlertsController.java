package com.easyfinance.alerts.entrypoint.rest;

import com.easyfinance.alerts.application.response.AlertViews;
import com.easyfinance.alerts.application.usecase.AlertUseCase;
import com.easyfinance.alerts.application.usecase.AlertUseCase.CreateRule;
import com.easyfinance.alerts.application.usecase.AlertUseCase.Preferences;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import com.easyfinance.shared.application.IdempotencyOutcomeContext;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

@RestController
@RequestMapping("/api/v1/accounts/{accountId}")
public class AlertsController {
    private final AlertUseCase useCase;
    public AlertsController(AlertUseCase useCase) { this.useCase = useCase; }

    public record RecurrenceRequest(String kind, String description, BigDecimal amount, Long participantId, Long categoryId,
                                    Long paymentMethodId, Long financialAccountId, String frequency, String daySpec,
                                    LocalDate startOn, LocalDate endOn, String idempotencyKey) {}
    public record PreferenceRequest(Boolean enabled, Integer dueDaysBefore, BigDecimal budgetThresholdPercent,
                                    BigDecimal budgetThresholdAmount, String digestFrequency) {}

    @GetMapping("/alerts")
    public AlertViews.Page<AlertViews.AlertView> alerts(@PathVariable long accountId, @RequestParam(required=false) String state,
                                                        @RequestParam(defaultValue="0") int page, @RequestParam(defaultValue="25") int size) {
        return useCase.alerts(accountId,state,page,size);
    }
    @PostMapping("/alerts/refresh")
    public List<AlertViews.AlertView> refresh(@PathVariable long accountId) { return useCase.refresh(accountId); }
    @PostMapping("/alerts/{alertId}/{action}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void change(@PathVariable long accountId,@PathVariable long alertId,@PathVariable String action) { useCase.changeAlert(accountId,alertId,action.toUpperCase()); }

    @GetMapping("/recurrence-rules")
    public List<AlertViews.RecurrenceRuleView> rules(@PathVariable long accountId) { return useCase.rules(accountId); }
    @GetMapping("/recurrence-occurrences")
    public List<AlertViews.OccurrenceView> occurrences(@PathVariable long accountId) { return useCase.occurrences(accountId); }
    @PostMapping("/recurrence-rules/{ruleId}/{state}")
    public AlertViews.RecurrenceRuleView changeRuleState(@PathVariable long accountId,@PathVariable long ruleId,@PathVariable String state) { return useCase.changeRuleState(accountId,ruleId,state.toUpperCase()); }
    @PostMapping("/recurrence-rules")
    public ResponseEntity<AlertViews.RecurrenceRuleView> createRule(@PathVariable long accountId,@RequestBody RecurrenceRequest r) {
        IdempotencyOutcomeContext.clear();
        AlertViews.RecurrenceRuleView view=useCase.createRule(accountId,new CreateRule(r.kind(),r.description(),r.amount(),r.participantId(),r.categoryId(),r.paymentMethodId(),r.financialAccountId(),r.frequency(),r.daySpec(),r.startOn(),r.endOn(),r.idempotencyKey()));
        return ResponseEntity.status(IdempotencyOutcomeContext.replay()?HttpStatus.OK:HttpStatus.CREATED).body(view);
    }
    @PostMapping("/recurrence-occurrences/{occurrenceId}/confirm")
    public Long confirm(@PathVariable long accountId,@PathVariable long occurrenceId,@RequestHeader("Idempotency-Key") String key) { return useCase.confirm(accountId,occurrenceId,key); }
    @GetMapping("/alert-preferences")
    public AlertViews.AlertPreferencesView preferences(@PathVariable long accountId) { return useCase.preferences(accountId); }
    @PutMapping("/alert-preferences")
    public AlertViews.AlertPreferencesView preferences(@PathVariable long accountId,@RequestBody PreferenceRequest p) { return useCase.savePreferences(accountId,new Preferences(p.enabled()==null||p.enabled(),p.dueDaysBefore(),p.budgetThresholdPercent(),p.budgetThresholdAmount(),p.digestFrequency())); }
}
