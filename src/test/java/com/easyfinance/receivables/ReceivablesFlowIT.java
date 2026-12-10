package com.easyfinance.receivables;

import com.easyfinance.receivables.application.command.ReceivableCommands.*;
import com.easyfinance.receivables.domain.*;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ReceivablesFlowIT extends ReceivablesITSupport {

    @Test
    void openingCollectionsCancelAndReplaceKeepAggregatesConsistent() {
        Fx fx = fixture();
        long cp = counterparty(fx, "Hermana sintética");
        var rec = createReceivable(fx, cp, "Préstamo A", openingDated("1000000.00", day("2025-01-15"), DatePrecision.EXACT));
        assertThat(rec.state()).isEqualTo(ReceivableState.ACTIVE);
        assertThat(rec.amounts().outstandingPrincipal()).isEqualByComparingTo("1000000");
        assertInvariants(rec.id());

        var c1 = register(fx, rec.id(), collection("300000.00", "20000.00", day("2025-03-01"), DatePrecision.EXACT));
        assertThat(c1.receivable().amounts().outstandingPrincipal()).isEqualByComparingTo("700000");
        assertThat(c1.receivable().amounts().interestCollectedRegistered()).isEqualByComparingTo("20000");
        assertInvariants(rec.id());

        currentUser.set(fx.partA());
        var replaced = movements.replace(new ReplaceMovement(fx.accountId(), rec.id(), c1.movement().id(), key(),
                collection("400000.00", "10000.00", day("2025-03-01"), DatePrecision.EXACT), "Corrección de monto", null));
        assertThat(replaced.receivable().amounts().outstandingPrincipal()).isEqualByComparingTo("600000");
        assertThat(replaced.replaced().status()).isEqualTo(MovementStatus.CANCELLED);
        assertInvariants(rec.id());

        var cancelled = movements.cancel(new CancelMovement(fx.accountId(), rec.id(), replaced.movement().id(), key(), "Registrado por error"));
        assertThat(cancelled.receivable().amounts().outstandingPrincipal()).isEqualByComparingTo("1000000");
        assertInvariants(rec.id());

        var paid = register(fx, rec.id(), collection("1000000.00", "0.00", day("2025-06-01"), DatePrecision.EXACT));
        assertThat(paid.receivable().state()).isEqualTo(ReceivableState.PAID);
        assertInvariants(rec.id());
        assertCode(() -> register(fx, rec.id(), collection("1.00", "0.00", day("2025-06-02"), DatePrecision.EXACT)), "COLLECTION_EXCEEDS_OUTSTANDING");
    }

    @Test
    void idempotentReplayReturnsSameResourceAndConflictOnDifferentContent() {
        Fx fx = fixture();
        long cp = counterparty(fx, "Padre sintético");
        var rec = createReceivable(fx, cp, "Préstamo B", opening("500000.00"));
        currentUser.set(fx.partA());
        String k = key();
        var first = movements.register(new RegisterMovement(fx.accountId(), rec.id(), k, collection("100000.00", "0.00", day("2025-02-01"), DatePrecision.EXACT), null));
        var replay = movements.register(new RegisterMovement(fx.accountId(), rec.id(), k, collection("100000.00", "0.00", day("2025-02-01"), DatePrecision.EXACT), null));
        assertThat(replay.replayed()).isTrue();
        assertThat(replay.movement().id()).isEqualTo(first.movement().id());
        assertCode(() -> movements.register(new RegisterMovement(fx.accountId(), rec.id(), k, collection("200000.00", "0.00", day("2025-02-01"), DatePrecision.EXACT), null)),
                "IDEMPOTENCY_KEY_CONFLICT");
        assertThat(count("receivable_movements WHERE receivable_id = " + rec.id())).isEqualTo(2);
        assertInvariants(rec.id());
    }
}
