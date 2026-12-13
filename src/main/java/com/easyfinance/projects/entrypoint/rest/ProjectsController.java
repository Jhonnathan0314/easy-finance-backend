package com.easyfinance.projects.entrypoint.rest;

import com.easyfinance.projects.application.usecase.ProjectUseCase;
import com.easyfinance.projects.application.usecase.ProjectUseCase.AssetLink;
import com.easyfinance.projects.application.usecase.ProjectUseCase.BudgetLine;
import com.easyfinance.projects.application.usecase.ProjectUseCase.Commitment;
import com.easyfinance.projects.application.usecase.ProjectUseCase.CreateProject;
import com.easyfinance.projects.application.usecase.ProjectUseCase.Financing;
import com.easyfinance.projects.application.usecase.ProjectUseCase.ProjectDetail;
import com.easyfinance.projects.application.usecase.ProjectUseCase.ProjectView;
import com.easyfinance.projects.application.usecase.ProjectUseCase.Allocation;
import com.easyfinance.projects.application.usecase.ProjectUseCase.Stage;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

@RestController
@RequestMapping("/api/v1/accounts/{accountId}/projects")
public class ProjectsController {
    private final ProjectUseCase projects;
    public ProjectsController(ProjectUseCase projects) { this.projects = projects; }

    public record CreateRequest(@NotBlank String name, String description, String state, String scope, Long ownerParticipantId, LocalDate plannedStartDate, LocalDate plannedEndDate, @NotBlank String idempotencyKey) {}
    public record BudgetRequest(@NotBlank String name, Long stageId, Long categoryId, String lineType, @NotNull BigDecimal plannedAmount, String reason, @NotBlank String idempotencyKey) {}
    public record StageRequest(@NotBlank String name, @NotNull Integer sequenceNumber, LocalDate plannedStartDate, LocalDate plannedEndDate, @NotBlank String idempotencyKey) {}
    public record AllocationRequest(Long stageId, Long budgetLineId, @NotNull Long expenseId, @NotNull BigDecimal amount, String reason, @NotBlank String idempotencyKey) {}
    public record CommitmentRequest(Long stageId, Long budgetLineId, @NotBlank String description, @NotNull BigDecimal expectedAmount, LocalDate expectedDate, @NotBlank String idempotencyKey) {}
    public record RealizeRequest(@NotNull Long expenseId, @NotNull BigDecimal amount, @NotBlank String idempotencyKey) {}
    public record ReversalRequest(@NotBlank String reason, @NotBlank String idempotencyKey) {}
    public record BudgetRevisionRequest(@NotNull BigDecimal plannedAmount, @NotBlank String reason, @NotBlank String idempotencyKey) {}
    public record FinancingRequest(@NotBlank String sourceKind, Long fundId, Long debtId, @NotNull BigDecimal plannedAmount, @NotBlank String idempotencyKey) {}
    public record FinancingAdjustmentRequest(@NotNull BigDecimal plannedAmount, @NotBlank String reason, @NotBlank String idempotencyKey) {}
    public record AssociationCancelRequest(@NotBlank String reason) {}
    public record AssetRequest(Long stageId, @NotNull Long assetId, @NotBlank String role, String reason, @NotBlank String idempotencyKey) {}
    public record TransitionRequest(String reason, Boolean confirm) {}

    @PostMapping
    public ResponseEntity<ProjectView> create(@PathVariable long accountId, @Valid @RequestBody CreateRequest r) {
        ProjectView p=projects.create(accountId,new CreateProject(r.name(),r.description(),r.state(),r.scope(),r.ownerParticipantId(),r.plannedStartDate(),r.plannedEndDate(),r.idempotencyKey()));
        return ResponseEntity.status(HttpStatus.CREATED).body(p);
    }
    @GetMapping
    public List<ProjectView> list(@PathVariable long accountId,@RequestParam(required=false) String state) { return projects.list(accountId,state); }
    @GetMapping("/{projectId}")
    public ProjectDetail get(@PathVariable long accountId,@PathVariable long projectId) { return projects.get(accountId,projectId); }
    @GetMapping("/{projectId}/stages")
    public List<java.util.Map<String,Object>> stages(@PathVariable long accountId,@PathVariable long projectId) { return projects.stages(accountId,projectId); }
    @GetMapping("/{projectId}/budget-lines")
    public List<java.util.Map<String,Object>> budgetLines(@PathVariable long accountId,@PathVariable long projectId) { return projects.budgetLines(accountId,projectId); }
    @GetMapping("/{projectId}/budget-lines/{lineId}/revisions")
    public List<java.util.Map<String,Object>> revisions(@PathVariable long accountId,@PathVariable long projectId,@PathVariable long lineId) { return projects.budgetRevisions(accountId,projectId,lineId); }
    @GetMapping("/{projectId}/expense-allocations")
    public List<java.util.Map<String,Object>> allocations(@PathVariable long accountId,@PathVariable long projectId) { return projects.allocations(accountId,projectId); }
    @GetMapping("/{projectId}/commitments")
    public List<java.util.Map<String,Object>> commitments(@PathVariable long accountId,@PathVariable long projectId) { return projects.commitments(accountId,projectId); }
    @GetMapping("/{projectId}/financing-plans")
    public List<java.util.Map<String,Object>> financingPlans(@PathVariable long accountId,@PathVariable long projectId) { return projects.financing(accountId,projectId); }
    @GetMapping("/{projectId}/asset-links")
    public List<java.util.Map<String,Object>> assetLinks(@PathVariable long accountId,@PathVariable long projectId) { return projects.assets(accountId,projectId); }
    @GetMapping("/{projectId}/deviations")
    public List<java.util.Map<String,Object>> deviations(@PathVariable long accountId,@PathVariable long projectId) { return projects.deviations(accountId,projectId); }
    @PostMapping("/{projectId}/budget-lines")
    public ResponseEntity<Void> budget(@PathVariable long accountId,@PathVariable long projectId,@Valid @RequestBody BudgetRequest r) { projects.addBudgetLine(accountId,projectId,new BudgetLine(r.name(),r.stageId(),r.categoryId(),r.lineType(),r.plannedAmount(),r.reason(),r.idempotencyKey())); return ResponseEntity.status(HttpStatus.CREATED).build(); }
    @PostMapping("/{projectId}/budget-lines/{lineId}/revisions")
    public ResponseEntity<Void> reviseBudget(@PathVariable long accountId,@PathVariable long projectId,@PathVariable long lineId,@Valid @RequestBody BudgetRevisionRequest r) { projects.reviseBudgetLine(accountId,projectId,lineId,r.plannedAmount(),r.reason(),r.idempotencyKey()); return ResponseEntity.status(HttpStatus.CREATED).build(); }
    @PostMapping("/{projectId}/stages")
    public ResponseEntity<Void> stage(@PathVariable long accountId,@PathVariable long projectId,@Valid @RequestBody StageRequest r) { projects.addStage(accountId,projectId,new Stage(r.name(),r.sequenceNumber(),r.plannedStartDate(),r.plannedEndDate(),r.idempotencyKey())); return ResponseEntity.status(HttpStatus.CREATED).build(); }
    @PostMapping("/{projectId}/expense-allocations")
    public ResponseEntity<Void> allocation(@PathVariable long accountId,@PathVariable long projectId,@Valid @RequestBody AllocationRequest r) { projects.allocate(accountId,projectId,new Allocation(r.stageId(),r.budgetLineId(),r.expenseId(),r.amount(),r.reason(),r.idempotencyKey())); return ResponseEntity.status(HttpStatus.CREATED).build(); }
    @PostMapping("/{projectId}/expense-allocations/{allocationId}/cancel")
    public ResponseEntity<Void> cancelAllocation(@PathVariable long accountId,@PathVariable long projectId,@PathVariable long allocationId,@Valid @RequestBody AssociationCancelRequest r) { projects.cancelAllocation(accountId,projectId,allocationId,r.reason()); return ResponseEntity.noContent().build(); }
    @PostMapping("/{projectId}/expense-allocations/{allocationId}/replace")
    public ResponseEntity<Void> replaceAllocation(@PathVariable long accountId,@PathVariable long projectId,@PathVariable long allocationId,@Valid @RequestBody AllocationRequest r) { projects.replaceAllocation(accountId,projectId,allocationId,new Allocation(r.stageId(),r.budgetLineId(),r.expenseId(),r.amount(),r.reason(),r.idempotencyKey())); return ResponseEntity.status(HttpStatus.CREATED).build(); }
    @PostMapping("/{projectId}/commitments")
    public ResponseEntity<Void> commitment(@PathVariable long accountId,@PathVariable long projectId,@Valid @RequestBody CommitmentRequest r) { projects.addCommitment(accountId,projectId,new Commitment(r.stageId(),r.budgetLineId(),r.description(),r.expectedAmount(),r.expectedDate(),r.idempotencyKey())); return ResponseEntity.status(HttpStatus.CREATED).build(); }
    @PostMapping("/{projectId}/commitments/{commitmentId}/realize")
    public ResponseEntity<Void> realize(@PathVariable long accountId,@PathVariable long projectId,@PathVariable long commitmentId,@Valid @RequestBody RealizeRequest r) { projects.realize(accountId,projectId,commitmentId,r.expenseId(),r.amount(),r.idempotencyKey()); return ResponseEntity.noContent().build(); }
    @PostMapping("/{projectId}/commitment-allocations/{commitmentAllocationId}/reverse")
    public ResponseEntity<Void> reverseRealization(@PathVariable long accountId,@PathVariable long projectId,@PathVariable long commitmentAllocationId,@Valid @RequestBody ReversalRequest r) { projects.reverseRealization(accountId,projectId,commitmentAllocationId,r.reason(),r.idempotencyKey()); return ResponseEntity.noContent().build(); }
    @PostMapping("/{projectId}/financing-plans")
    public ResponseEntity<Void> financing(@PathVariable long accountId,@PathVariable long projectId,@Valid @RequestBody FinancingRequest r) { projects.addFinancing(accountId,projectId,new Financing(r.sourceKind(),r.fundId(),r.debtId(),r.plannedAmount(),r.idempotencyKey())); return ResponseEntity.status(HttpStatus.CREATED).build(); }
    @PostMapping("/{projectId}/financing-plans/{planId}/adjust")
    public ResponseEntity<Void> adjustFinancing(@PathVariable long accountId,@PathVariable long projectId,@PathVariable long planId,@Valid @RequestBody FinancingAdjustmentRequest r) { projects.adjustFinancing(accountId,projectId,planId,r.plannedAmount(),r.reason(),r.idempotencyKey()); return ResponseEntity.noContent().build(); }
    @PostMapping("/{projectId}/asset-links")
    public ResponseEntity<Void> asset(@PathVariable long accountId,@PathVariable long projectId,@Valid @RequestBody AssetRequest r) { projects.linkAsset(accountId,projectId,new AssetLink(r.stageId(),r.assetId(),r.role(),r.reason(),r.idempotencyKey())); return ResponseEntity.status(HttpStatus.CREATED).build(); }
    @PostMapping("/{projectId}/close")
    public ProjectView close(@PathVariable long accountId,@PathVariable long projectId,@RequestBody(required=false) TransitionRequest r) { return projects.close(accountId,projectId,r==null?null:r.reason(),r!=null&&Boolean.TRUE.equals(r.confirm())); }
    @PostMapping("/{projectId}/reopen")
    public ProjectView reopen(@PathVariable long accountId,@PathVariable long projectId,@RequestBody(required=false) TransitionRequest r) { return projects.reopen(accountId,projectId,r==null?null:r.reason()); }
    @GetMapping("/{projectId}/summary")
    public ProjectUseCase.ProjectSummary summary(@PathVariable long accountId,@PathVariable long projectId) { return projects.summary(accountId,projectId); }
}
