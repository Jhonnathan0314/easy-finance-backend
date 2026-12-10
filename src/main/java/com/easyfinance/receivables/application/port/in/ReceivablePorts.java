package com.easyfinance.receivables.application.port.in;

import com.easyfinance.receivables.application.command.ReceivableCommands;
import com.easyfinance.receivables.application.response.ReceivableResponses;
import com.easyfinance.receivables.domain.CounterpartyStatus;
import com.easyfinance.receivables.domain.ReceivableState;

import java.time.LocalDate;
import java.util.List;

/** Inbound ports of the receivables module (EF-06). */
public final class ReceivablePorts {

    private ReceivablePorts() {
    }

    public interface CounterpartiesPort {
        ReceivableResponses.CounterpartyResult create(ReceivableCommands.CreateCounterparty command);

        ReceivableResponses.CounterpartyView update(ReceivableCommands.UpdateCounterparty command);

        ReceivableResponses.CounterpartyResult deactivate(ReceivableCommands.ChangeCounterpartyStatus command);

        ReceivableResponses.CounterpartyResult reactivate(ReceivableCommands.ChangeCounterpartyStatus command);

        List<ReceivableResponses.CounterpartyView> list(Long accountId, CounterpartyStatus status);

        ReceivableResponses.CounterpartyView get(Long accountId, Long counterpartyId);
    }

    public interface ReceivablesPort {
        ReceivableResponses.ReceivableResult create(ReceivableCommands.CreateReceivable command);

        ReceivableResponses.ReceivableView get(Long accountId, Long receivableId);

        ReceivableResponses.PageResult<ReceivableResponses.ReceivableView> list(
                Long accountId, ReceivableState state, Long counterpartyId, String sort, boolean descending, Integer page, Integer size);

        ReceivableResponses.ReceivableView update(ReceivableCommands.UpdateReceivable command);

        ReceivableResponses.ReceivableResult cancel(ReceivableCommands.CancelReceivable command);
    }

    public interface ReceivableMovementsPort {
        ReceivableResponses.MovementResult register(ReceivableCommands.RegisterMovement command);

        ReceivableResponses.PreviewResult preview(ReceivableCommands.PreviewMovement command);

        ReceivableResponses.MovementResult cancel(ReceivableCommands.CancelMovement command);

        ReceivableResponses.MovementResult replace(ReceivableCommands.ReplaceMovement command);

        List<ReceivableResponses.MovementView> list(Long accountId, Long receivableId);
    }

    public interface ReceivableTermsPort {
        ReceivableResponses.TermsResult register(ReceivableCommands.RegisterTerms command);

        ReceivableResponses.TermsResult voidVersion(ReceivableCommands.VoidTerms command);

        List<ReceivableResponses.TermsView> list(Long accountId, Long receivableId);
    }

    public interface ReceivableSummaryPort {
        ReceivableResponses.SummaryResponse summary(Long accountId, LocalDate from, LocalDate to);
    }
}
