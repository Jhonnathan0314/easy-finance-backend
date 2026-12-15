package com.easyfinance.periods.application.service;

import com.easyfinance.shared.domain.ConflictException;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.support.PropertySourcesPlaceholderConfigurer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** CICLOS-01 R1: closed unless the configuration (property or env var) opens it; the default of the application is closed. */
class UniformApplyGateTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withBean(PropertySourcesPlaceholderConfigurer.class, PropertySourcesPlaceholderConfigurer::new)
            .withBean(UniformApplyGate.class);

    @Test
    void isDisabledByDefaultWhenNothingIsConfigured() {
        runner.run(context -> {
            UniformApplyGate gate = context.getBean(UniformApplyGate.class);
            assertThat(gate.enabled()).isFalse();
            assertThatThrownBy(gate::requireEnabled).isInstanceOf(ConflictException.class).hasMessageContaining("not enabled");
        });
    }

    @Test
    void opensOnlyWithTheExplicitProperty() {
        runner.withPropertyValues("easyfinance.periods.uniform-apply-enabled=true").run(context -> {
            UniformApplyGate gate = context.getBean(UniformApplyGate.class);
            assertThat(gate.enabled()).isTrue();
            gate.requireEnabled();
        });
        runner.withPropertyValues("easyfinance.periods.uniform-apply-enabled=false").run(context ->
                assertThat(context.getBean(UniformApplyGate.class).enabled()).isFalse());
    }

    @Test
    void theEnvironmentVariableOfTheComposeMapsToTheSameProperty() {
        // Spring relaxed binding: EASYFINANCE_PERIODS_UNIFORM_APPLY_ENABLED -> easyfinance.periods.uniform-apply-enabled
        new ApplicationContextRunner()
                .withBean(PropertySourcesPlaceholderConfigurer.class, PropertySourcesPlaceholderConfigurer::new)
                .withBean(UniformApplyGate.class)
                .withInitializer(ctx -> ctx.getEnvironment().getPropertySources().addFirst(
                        new org.springframework.core.env.SystemEnvironmentPropertySource("environment", java.util.Map.of("EASYFINANCE_PERIODS_UNIFORM_APPLY_ENABLED", "true"))))
                .run(context -> assertThat(context.getBean(UniformApplyGate.class).enabled()).isTrue());
    }
}
