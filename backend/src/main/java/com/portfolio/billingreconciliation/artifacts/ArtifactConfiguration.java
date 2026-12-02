package com.portfolio.billingreconciliation.artifacts;

import java.io.IOException;
import java.nio.file.*;
import java.time.Duration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.retries.StandardRetryStrategy;
import software.amazon.awssdk.services.s3.S3Client;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(ArtifactSettings.class)
class ArtifactConfiguration {
    @Bean
    @ConditionalOnProperty(name="app.artifacts.mode", havingValue="local", matchIfMissing=true)
    ArtifactStore localArtifacts(ArtifactSettings settings) {
        var root = Path.of(settings.localDirectory()).toAbsolutePath().normalize();
        return new ArtifactStore() {
            private Path file(String key) {
                Path result = root.resolve(key).normalize();
                if (!result.startsWith(root)) throw new IllegalArgumentException("Invalid local artifact path.");
                return result;
            }

            @Override public byte[] read(String key, String objectVersion, int maxBytes) {
                try (var stream = Files.newInputStream(file(key))) {
                    return ArtifactStore.bounded(stream, maxBytes);
                } catch (IOException ex) {
                    throw new Unavailable(ex);
                }
            }

            @Override public boolean create(String key, byte[] bytes) {
                var target = file(key);
                try {
                    Files.createDirectories(target.getParent());
                    var staging = Files.createTempFile(target.getParent(), "artifact-", ".tmp");
                    try {
                        Files.write(staging, bytes);
                        Files.createLink(target, staging);
                        return true;
                    } catch (FileAlreadyExistsException ex) {
                        return false;
                    } finally {
                        Files.deleteIfExists(staging);
                    }
                } catch (IOException ex) {
                    throw new Unavailable(ex);
                }
            }
        };
    }

    @Bean(destroyMethod="close")
    @ConditionalOnProperty(name="app.artifacts.mode", havingValue="s3")
    S3Client artifactS3Client(ArtifactSettings settings) {
        return S3Client.builder().region(Region.of(settings.region())).credentialsProvider(DefaultCredentialsProvider.create())
                .overrideConfiguration(options -> options.apiCallTimeout(Duration.ofSeconds(3))
                        .apiCallAttemptTimeout(Duration.ofSeconds(2))
                        .retryStrategy(StandardRetryStrategy.builder().maxAttempts(2).build())).build();
    }

    @Bean
    @ConditionalOnProperty(name="app.artifacts.mode", havingValue="s3")
    ArtifactStore s3Artifacts(S3Client client, ArtifactSettings settings) {
        return new S3ArtifactStore(client, settings.bucket());
    }
}
