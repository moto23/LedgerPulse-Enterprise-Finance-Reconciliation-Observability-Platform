package com.portfolio.billingreconciliation.artifacts;

import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

public interface ArtifactStore {
    byte[] read(String key, String objectVersion, int maxBytes);
    boolean create(String key, byte[] bytes);

    static byte[] bounded(InputStream stream, int maxBytes) throws IOException {
        byte[] data = stream.readNBytes(maxBytes + 1);
        if (data.length > maxBytes) throw new IOException("Artifact exceeds size limit.");
        return data;
    }

    static String digest(byte[] data) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    class Unavailable extends RuntimeException {
        Unavailable(Throwable cause) { super("Artifact storage is unavailable.", cause); }
    }
}
