package com.easyfinance.automation.entrypoint;

import com.easyfinance.automation.application.AutomationReviewUseCase;
import com.easyfinance.automation.application.AutomationReviewUseCase.Action;
import com.easyfinance.automation.application.AutomationReviewUseCase.PendingResponse;
import com.easyfinance.automation.application.AutomationReviewUseCase.ResolveCommand;
import com.easyfinance.automation.application.AutomationReviewUseCase.ResolveResponse;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/accounts/{accountId}/automation")
public class AutomationReviewController {

    public record ResolveRequest(Action action, String description, String category, Boolean remember) {
    }

    private final AutomationReviewUseCase useCase;

    public AutomationReviewController(AutomationReviewUseCase useCase) {
        this.useCase = useCase;
    }

    @GetMapping("/pending")
    public PendingResponse pending(@PathVariable long accountId) {
        return useCase.pending(accountId);
    }

    @PostMapping("/pending/{messageId}/resolve")
    public ResolveResponse resolve(@PathVariable long accountId, @PathVariable String messageId, @RequestBody ResolveRequest request) {
        return useCase.resolve(accountId, messageId, new ResolveCommand(request.action(), request.description(), request.category(), Boolean.TRUE.equals(request.remember())));
    }
}
