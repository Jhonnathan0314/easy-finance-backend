package com.easyfinance.debts.infrastructure.persistence.jpa;

import com.easyfinance.shared.infrastructure.audit.AuditableJpaEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.math.BigDecimal;
import java.time.LocalDate;

@Entity
@Table(name = "debt_capital_movements")
public class DebtCapitalMovementJpaEntity extends AuditableJpaEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "account_id", nullable = false)
    private Long accountId;

    @Column(name = "debt_id", nullable = false)
    private Long debtId;

    @Column(name = "movement_type", nullable = false, length = 30)
    private String movementType;

    @Column(name = "amount", nullable = false, precision = 19, scale = 2)
    private BigDecimal amount;

    @Column(name = "currency", nullable = false, length = 3)
    private String currency;

    @Column(name = "movement_date")
    private LocalDate movementDate;

    @Column(name = "date_precision", nullable = false, length = 20)
    private String datePrecision;

    @Column(name = "cash_effect", nullable = false, length = 20)
    private String cashEffect;

    @Column(name = "status", nullable = false, length = 20)
    private String status;

    @Column(name = "notes", length = 1000)
    private String notes;

    @Column(name = "idempotency_key", length = 100)
    private String idempotencyKey;

    @Column(name = "payment_method_id")
    private Long paymentMethodId;

    @Column(name = "participant_id")
    private Long participantId;

    @Column(name = "cash_none_reason", length = 30)
    private String cashNoneReason;

    @Column(name = "cash_reference_kind", length = 20)
    private String cashReferenceKind;

    @Column(name = "cash_reference_id")
    private Long cashReferenceId;

    public Long getPaymentMethodId() { return paymentMethodId; }
    public void setPaymentMethodId(Long paymentMethodId) { this.paymentMethodId = paymentMethodId; }
    public Long getParticipantId() { return participantId; }
    public void setParticipantId(Long participantId) { this.participantId = participantId; }
    public String getCashNoneReason() { return cashNoneReason; }
    public void setCashNoneReason(String cashNoneReason) { this.cashNoneReason = cashNoneReason; }
    public String getCashReferenceKind() { return cashReferenceKind; }
    public void setCashReferenceKind(String cashReferenceKind) { this.cashReferenceKind = cashReferenceKind; }
    public Long getCashReferenceId() { return cashReferenceId; }
    public void setCashReferenceId(Long cashReferenceId) { this.cashReferenceId = cashReferenceId; }
    public String getIdempotencyKey() { return idempotencyKey; }
    public void setIdempotencyKey(String idempotencyKey) { this.idempotencyKey = idempotencyKey; }
    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getAccountId() { return accountId; }
    public void setAccountId(Long accountId) { this.accountId = accountId; }
    public Long getDebtId() { return debtId; }
    public void setDebtId(Long debtId) { this.debtId = debtId; }
    public String getMovementType() { return movementType; }
    public void setMovementType(String movementType) { this.movementType = movementType; }
    public BigDecimal getAmount() { return amount; }
    public void setAmount(BigDecimal amount) { this.amount = amount; }
    public String getCurrency() { return currency; }
    public void setCurrency(String currency) { this.currency = currency; }
    public LocalDate getMovementDate() { return movementDate; }
    public void setMovementDate(LocalDate movementDate) { this.movementDate = movementDate; }
    public String getDatePrecision() { return datePrecision; }
    public void setDatePrecision(String datePrecision) { this.datePrecision = datePrecision; }
    public String getCashEffect() { return cashEffect; }
    public void setCashEffect(String cashEffect) { this.cashEffect = cashEffect; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public String getNotes() { return notes; }
    public void setNotes(String notes) { this.notes = notes; }
}
