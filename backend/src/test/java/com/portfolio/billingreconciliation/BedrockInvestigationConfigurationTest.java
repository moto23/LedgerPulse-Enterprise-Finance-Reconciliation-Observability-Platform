package com.portfolio.billingreconciliation;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.ai.bedrock.converse.BedrockProxyChatModel;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;
import software.amazon.awssdk.services.bedrockruntime.BedrockRuntimeClient;

class BedrockInvestigationConfigurationTest {
    @Test
    void bedrockClientAndModelAreOptInAndUseExternalSettings() throws Exception {
        var configuration = Class.forName("com.portfolio.billingreconciliation.investigation.InvestigationAiConfiguration");
        var context = new ApplicationContextRunner().withUserConfiguration(configuration);
        context.run(disabled -> {
            assertThat(disabled).doesNotHaveBean(ChatModel.class);
            assertThat(disabled).doesNotHaveBean(BedrockRuntimeClient.class);
        });
        context.withPropertyValues("app.investigation-ai.mode=bedrock", "app.investigation-ai.region=us-west-2",
                "app.investigation-ai.retries=0", "app.investigation-ai.request-timeout=5s").run(enabled -> {
            assertThat(enabled).hasSingleBean(DefaultCredentialsProvider.class);
            assertThat(enabled.getBean(ChatModel.class)).isInstanceOf(BedrockProxyChatModel.class);
            var runtime = enabled.getBean(BedrockRuntimeClient.class);
            assertThat(runtime.serviceClientConfiguration().region().id()).isEqualTo("us-west-2");
            assertThat(runtime.serviceClientConfiguration().overrideConfiguration().apiCallTimeout())
                    .hasValue(java.time.Duration.ofSeconds(5));
        });
    }
}
