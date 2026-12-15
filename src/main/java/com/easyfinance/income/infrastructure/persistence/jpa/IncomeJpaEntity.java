package com.easyfinance.income.infrastructure.persistence.jpa;

import com.easyfinance.shared.infrastructure.audit.AuditableJpaEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.math.BigDecimal;
import java.time.LocalDate;

@Entity
@Table(name = "incomes")
public class IncomeJpaEntity extends AuditableJpaEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "account_id", nullable = false)
    private Long accountId;

    @Column(name = "category_id", nullable = false)
    private Long categoryId;

    @Column(name = "participant_id", nullable = false)
    private Long participantId;

    @Column(name = "description", nullable = false, length = 500)
    private String description;

    @Column(name = "amount", nullable = false, precision = 19, scale = 2)
    private BigDecimal amount;

    @Column(name = "currency", nullable = false, length = 3)
    private String currency;

    @Column(name = "income_date", nullable = false)
    private LocalDate incomeDate;

    @Column(name = "financial_account_id")
    private Long financialAccountId;

    @Column(name = "assigned_period_year")
    private Short assignedPeriodYear;

    @Column(name = "assigned_period_month")
    private Short assignedPeriodMonth;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    private IncomeStatusJpa status;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getAccountId() { return accountId; }
    public void setAccountId(Long accountId) { this.accountId = accountId; }
    public Long getCategoryId() { return categoryId; }
    public void setCategoryId(Long categoryId) { this.categoryId = categoryId; }
    public Long getParticipantId() { return participantId; }
    public void setParticipantId(Long participantId) { this.participantId = participantId; }
    public String getDescription() { return description; }
    public void setDescription(String description) { this.description = description; }
    public BigDecimal getAmount() { return amount; }
    public void setAmount(BigDecimal amount) { this.amount = amount; }
    public String getCurrency() { return currency; }
    public void setCurrency(String currency) { this.currency = currency; }
    public LocalDate getIncomeDate() { return incomeDate; }
    public void setIncomeDate(LocalDate incomeDate) { this.incomeDate = incomeDate; }
    public Long getFinancialAccountId() { return financialAccountId; }
    public void setFinancialAccountId(Long financialAccountId) { this.financialAccountId = financialAccountId; }
    public Short getAssignedPeriodYear() { return assignedPeriodYear; }
    public void setAssignedPeriodYear(Short assignedPeriodYear) { this.assignedPeriodYear = assignedPeriodYear; }
    public Short getAssignedPeriodMonth() { return assignedPeriodMonth; }
    public void setAssignedPeriodMonth(Short assignedPeriodMonth) { this.assignedPeriodMonth = assignedPeriodMonth; }
    public IncomeStatusJpa getStatus() { return status; }
    public void setStatus(IncomeStatusJpa status) { this.status = status; }
}
