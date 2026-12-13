package com.easyfinance.savings.entrypoint.rest;

import com.easyfinance.funds.domain.DatePrecision;
import com.easyfinance.funds.domain.FundKind;
import com.easyfinance.funds.domain.FundScope;
import com.easyfinance.funds.application.response.FundViews.FundView;
import com.easyfinance.savings.application.response.SavingsGoalViews.GoalHistoryView;
import com.easyfinance.savings.application.response.SavingsGoalViews.SavingsGoalView;
import com.easyfinance.savings.application.usecase.SavingsGoalUseCase;
import com.easyfinance.savings.application.usecase.SavingsGoalUseCase.AttachGoal;
import com.easyfinance.savings.application.usecase.SavingsGoalUseCase.CreateGoal;
import com.easyfinance.savings.application.usecase.SavingsGoalUseCase.UpdateGoal;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

@RestController
@RequestMapping("/api/v1/accounts/{accountId}/savings-goals")
public class SavingsGoalsController {
    private final SavingsGoalUseCase goals;
    public SavingsGoalsController(SavingsGoalUseCase goals) { this.goals = goals; }
    public record CreateRequest(@NotBlank String name, String purpose, FundKind kind, FundScope scope, Long ownerParticipantId, Long heldFinancialAccountId, BigDecimal targetAmount, LocalDate targetDate, DatePrecision targetDatePrecision, String priority, @NotBlank String idempotencyKey) {}
    public record AttachRequest(String purpose, String priority, @NotBlank String idempotencyKey) {}
    public record UpdateRequest(Long version, Long fundVersion, String purpose, String priority, BigDecimal targetAmount, LocalDate targetDate, DatePrecision targetDatePrecision, Boolean clearTarget, String reason, @NotBlank String idempotencyKey) {}
    public record TransitionRequest(String reason, Boolean releaseFundBalance, @NotBlank String idempotencyKey) {}
    @PostMapping public ResponseEntity<SavingsGoalView> create(@PathVariable long accountId, @Valid @RequestBody CreateRequest r) { SavingsGoalView v = goals.create(accountId, new CreateGoal(r.name(),r.purpose(),r.kind(),r.scope(),r.ownerParticipantId(),r.heldFinancialAccountId(),r.targetAmount(),r.targetDate(),r.targetDatePrecision(),r.priority(),r.idempotencyKey())); return ResponseEntity.status(v.replayed()?HttpStatus.OK:HttpStatus.CREATED).body(v); }
    @PostMapping("/from-fund/{fundId}") public ResponseEntity<SavingsGoalView> attach(@PathVariable long accountId,@PathVariable long fundId,@Valid @RequestBody AttachRequest r) { SavingsGoalView v=goals.attach(accountId,fundId,new AttachGoal(r.purpose(),r.priority(),r.idempotencyKey())); return ResponseEntity.status(v.replayed()?HttpStatus.OK:HttpStatus.CREATED).body(v); }
    @GetMapping public List<SavingsGoalView> list(@PathVariable long accountId,@RequestParam(required=false) String state,@RequestParam(required=false) String priority) { return goals.list(accountId,state,priority); }
    @GetMapping("/{goalId}") public SavingsGoalView get(@PathVariable long accountId,@PathVariable long goalId) { return goals.get(accountId,goalId); }
    @GetMapping("/{goalId}/fund") public FundView fund(@PathVariable long accountId,@PathVariable long goalId) { return goals.fund(accountId, goalId); }
    @GetMapping("/{goalId}/history") public List<GoalHistoryView> history(@PathVariable long accountId,@PathVariable long goalId) { return goals.history(accountId,goalId); }
    @PatchMapping("/{goalId}") public SavingsGoalView update(@PathVariable long accountId,@PathVariable long goalId,@Valid @RequestBody UpdateRequest r) { return goals.update(accountId,goalId,new UpdateGoal(r.version(),r.fundVersion(),r.purpose(),r.priority(),r.targetAmount(),r.targetDate(),r.targetDatePrecision(),r.clearTarget(),r.reason(),r.idempotencyKey())); }
    @PostMapping("/{goalId}/pause") public SavingsGoalView pause(@PathVariable long accountId,@PathVariable long goalId,@Valid @RequestBody TransitionRequest r) { return goals.transition(accountId,goalId,"PAUSE",r.reason(),false,r.idempotencyKey()); }
    @PostMapping("/{goalId}/resume") public SavingsGoalView resume(@PathVariable long accountId,@PathVariable long goalId,@Valid @RequestBody TransitionRequest r) { return goals.transition(accountId,goalId,"RESUME",r.reason(),false,r.idempotencyKey()); }
    @PostMapping("/{goalId}/achieve") public SavingsGoalView achieve(@PathVariable long accountId,@PathVariable long goalId,@Valid @RequestBody TransitionRequest r) { return goals.transition(accountId,goalId,"ACHIEVE",r.reason(),false,r.idempotencyKey()); }
    @PostMapping("/{goalId}/close") public SavingsGoalView close(@PathVariable long accountId,@PathVariable long goalId,@Valid @RequestBody TransitionRequest r) { return goals.transition(accountId,goalId,"CLOSE",r.reason(),Boolean.TRUE.equals(r.releaseFundBalance()),r.idempotencyKey()); }
    @PostMapping("/{goalId}/reopen") public SavingsGoalView reopen(@PathVariable long accountId,@PathVariable long goalId,@Valid @RequestBody TransitionRequest r) { return goals.transition(accountId,goalId,"REOPEN",r.reason(),false,r.idempotencyKey()); }
}
