package com.portfolio.billingreconciliation.artifacts;

import java.io.IOException;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.S3Exception;

record S3ArtifactStore(S3Client client, String bucket) implements ArtifactStore {
    @Override public byte[] read(String key, String objectVersion, int maxBytes) {
        try (var response = client.getObject(request -> request.bucket(bucket).key(key).versionId(objectVersion))) {
            try {
                return ArtifactStore.bounded(response, maxBytes);
            } catch (IOException ex) {
                response.abort();
                throw ex;
            }
        } catch (SdkException | IOException ex) {
            throw new Unavailable(ex);
        }
    }

    @Override public boolean create(String key, byte[] bytes) {
        try {
            client.putObject(request -> request.bucket(bucket).key(key).contentType("application/json")
                    .ifNoneMatch("*").serverSideEncryption("AES256"), RequestBody.fromBytes(bytes));
            return true;
        } catch (S3Exception ex) {
            if (ex.statusCode() == 412) return false;
            throw new Unavailable(ex);
        } catch (SdkException ex) {
            throw new Unavailable(ex);
        }
    }
}
