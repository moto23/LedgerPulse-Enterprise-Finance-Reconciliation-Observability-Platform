package com.portfolio.billingreconciliation.artifacts;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.portfolio.billingreconciliation.domain.ReconciliationStatus;
import com.portfolio.billingreconciliation.workspace.WorkspaceContext;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.*;

class PolicyStorageTest {
    @TempDir Path root;

    @Test
    void ranksWorkspacePrivateVersionsAndDisclosesMissingOrChangedObjects() throws Exception {
        var json = new ObjectMapper();
        byte[] content = "Synthetic private policy".getBytes(StandardCharsets.UTF_8);
        Path catalog = root.resolve("catalog.json");
        Files.writeString(catalog, json.writeValueAsString(java.util.List.of(Map.of("workspace", "synthetic_training",
                "documentId", "private-refund", "version", "v7", "passageId", "p2",
                "classification", "REFUND_MISMATCH", "objectVersion", "aws-version", "sha256", ArtifactStore.digest(content)))));
        var settings = new ArtifactSettings("s3", "us-east-1", "test-bucket", "policy", "reports/incoming",
                root.toString(), catalog.toString());
        var store = mock(ArtifactStore.class);
        when(store.read(anyString(), nullable(String.class), anyInt())).thenThrow(new ArtifactStore.Unavailable(null));
        String key = "policy/private/synthetic_training/private-refund/v7/p2.txt";
        doReturn(content).when(store).read(eq(key), eq("aws-version"), anyInt());
        var policies = new PolicyRetrieval(store, settings, json);
        var publicResult = policies.retrieve(ReconciliationStatus.REFUND_MISMATCH);
        assertThat(publicResult.passages()).isEmpty();
        assertThat(publicResult.unavailable()).isEqualTo(3);
        verify(store, never()).read(contains("/private/"), anyString(), anyInt());
        try (var scope = WorkspaceContext.open(WorkspaceContext.TRAINING)) {
            var selected = policies.retrieve(ReconciliationStatus.REFUND_MISMATCH);
            assertThat(selected.passages()).singleElement().satisfies(passage -> {
                assertThat(passage.citation()).isEqualTo("private-refund@v7#p2");
                assertThat(passage.scope()).isEqualTo("WORKSPACE_PRIVATE");
            });
            doReturn(new byte[]{1}).when(store).read(eq(key), eq("aws-version"), anyInt());
            assertThat(policies.retrieve(ReconciliationStatus.REFUND_MISMATCH).passages()).isEmpty();
        }
    }

    @Test
    void s3AdapterPinsVersionAndUsesConditionalEncryptedWrites() {
        var aws = mock(S3Client.class);
        var store = new S3ArtifactStore(aws, "private-test");
        doAnswer(call -> {
            Consumer<GetObjectRequest.Builder> options = call.getArgument(0);
            var builder = GetObjectRequest.builder();
            options.accept(builder);
            assertThat(builder.build().versionId()).isEqualTo("version-1");
            assertThat(builder.build().bucket()).isEqualTo("private-test");
            return new ResponseInputStream<>(GetObjectResponse.builder().build(), new ByteArrayInputStream(new byte[]{1}));
        }).when(aws).getObject(org.mockito.ArgumentMatchers.<Consumer<GetObjectRequest.Builder>>any());
        assertThat(store.read("policy/test", "version-1", 8)).containsExactly(1);
        var oversized = spy(new ResponseInputStream<>(GetObjectResponse.builder().build(),
                new ByteArrayInputStream(new byte[9])));
        doReturn(oversized).when(aws).getObject(org.mockito.ArgumentMatchers.<Consumer<GetObjectRequest.Builder>>any());
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> store.read("policy/test", "version-1", 8))
                .isInstanceOf(ArtifactStore.Unavailable.class);
        verify(oversized).abort();
        doAnswer(call -> {
            Consumer<PutObjectRequest.Builder> options = call.getArgument(0);
            var builder = PutObjectRequest.builder();
            options.accept(builder);
            assertThat(builder.build().ifNoneMatch()).isEqualTo("*");
            assertThat(builder.build().serverSideEncryptionAsString()).isEqualTo("AES256");
            return PutObjectResponse.builder().build();
        }).when(aws).putObject(org.mockito.ArgumentMatchers.<Consumer<PutObjectRequest.Builder>>any(), any(RequestBody.class));
        assertThat(store.create("reports/incoming/public/test.json", new byte[]{1})).isTrue();
    }
}
