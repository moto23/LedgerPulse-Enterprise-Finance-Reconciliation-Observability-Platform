package com.portfolio.billingreconciliation.investigation;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("app.investigation-ai")
public record InvestigationAiSettings(@DefaultValue("disabled") Mode mode,
        @DefaultValue("us-east-1") String region, @DefaultValue("amazon.nova-lite-v1:0") String model,
        @DefaultValue("0.1") double temperature, @DefaultValue("1200") int maxOutputTokens,
        @DefaultValue("5") int maxToolCalls, @DefaultValue("20s") Duration requestTimeout,
        @DefaultValue("1") int retries, @DefaultValue("2") int concurrentRequests) {
    public enum Mode { DISABLED, OFFLINE, BEDROCK }

    public InvestigationAiSettings {
        if (maxOutputTokens < 1 || maxOutputTokens > 4096 || maxToolCalls < 0 || maxToolCalls > 10
                || requestTimeout.isNegative() || requestTimeout.isZero() || requestTimeout.compareTo(Duration.ofMinutes(1)) > 0
                || retries < 0 || retries > 2 || concurrentRequests < 1 || concurrentRequests > 8
                || !Double.isFinite(temperature) || temperature < 0 || temperature > 1 || model.isBlank() || region.isBlank()) {
            throw new IllegalArgumentException("Invalid investigation AI configuration.");
        }
    }
}
