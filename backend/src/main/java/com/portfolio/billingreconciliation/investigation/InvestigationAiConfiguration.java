package com.portfolio.billingreconciliation.investigation;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.observation.ObservationRegistry;
import org.springframework.ai.bedrock.converse.BedrockChatOptions;
import org.springframework.ai.bedrock.converse.BedrockProxyChatModel;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;
import software.amazon.awssdk.core.client.config.ClientOverrideConfiguration;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.retries.StandardRetryStrategy;
import software.amazon.awssdk.services.bedrockruntime.BedrockRuntimeAsyncClient;
import software.amazon.awssdk.services.bedrockruntime.BedrockRuntimeClient;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(InvestigationAiSettings.class)
class InvestigationAiConfiguration {
    @Bean
    ToolCallingManager investigationToolCallingManager() { return ToolCallingManager.builder().build(); }

    @Bean
    @ConditionalOnProperty(name = "app.investigation-ai.mode", havingValue = "offline")
    ChatModel offlineInvestigationModel(ObjectMapper json) { return new OfflineInvestigationModel(json); }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnProperty(name = "app.investigation-ai.mode", havingValue = "bedrock")
    static class Bedrock {
        @Bean(destroyMethod = "close")
        DefaultCredentialsProvider bedrockCredentials() { return DefaultCredentialsProvider.builder().build(); }

        @Bean(destroyMethod = "close")
        BedrockRuntimeClient bedrockClient(InvestigationAiSettings settings, DefaultCredentialsProvider credentials) {
            return BedrockRuntimeClient.builder().region(Region.of(settings.region())).credentialsProvider(credentials)
                    .overrideConfiguration(limits(settings)).build();
        }

        @Bean(destroyMethod = "close")
        BedrockRuntimeAsyncClient bedrockAsyncClient(InvestigationAiSettings settings, DefaultCredentialsProvider credentials) {
            return BedrockRuntimeAsyncClient.builder().region(Region.of(settings.region())).credentialsProvider(credentials)
                    .overrideConfiguration(limits(settings)).build();
        }

        private ClientOverrideConfiguration limits(InvestigationAiSettings settings) {
            return ClientOverrideConfiguration.builder().apiCallTimeout(settings.requestTimeout())
                    .retryStrategy(StandardRetryStrategy.builder().maxAttempts(1 + settings.retries()).build()).build();
        }

        @Bean
        ChatModel bedrockInvestigationModel(BedrockRuntimeClient client, BedrockRuntimeAsyncClient async,
                ToolCallingManager manager) {
            return new BedrockProxyChatModel(client, async, BedrockChatOptions.builder().build(), ObservationRegistry.NOOP,
                    manager, (options, response) -> false);
        }
    }
}
