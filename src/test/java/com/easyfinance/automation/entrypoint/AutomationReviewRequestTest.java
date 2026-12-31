package com.easyfinance.automation.entrypoint;

import static org.assertj.core.api.Assertions.assertThat;

import com.easyfinance.automation.application.AutomationReviewUseCase.Action;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

class AutomationReviewRequestTest {

    @Test
    void aBodyWithoutRememberIsValidAndMeansFalse() throws Exception {
        var request = new ObjectMapper().readValue("{\"action\":\"DISMISS\"}", AutomationReviewController.ResolveRequest.class);

        assertThat(request.action()).isEqualTo(Action.DISMISS);
        assertThat(Boolean.TRUE.equals(request.remember())).isFalse();
    }
}
