package com.portfolio.billingreconciliation.artifacts;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.portfolio.billingreconciliation.security.InvestigationTools;
import java.util.Arrays;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
public class ReportPublisher {
    private static final int MAX_BYTES = 32_768;
    private final InvestigationTools tools;
    private final ArtifactSettings settings;
    private final ArtifactStore store;
    private final ObjectMapper json;

    ReportPublisher(InvestigationTools tools, ArtifactSettings settings, ArtifactStore store, ObjectMapper json) {
        this.tools = tools;
        this.settings = settings;
        this.store = store;
        this.json = json;
    }

    public record Published(UUID reportId, String sha256, boolean created, String provider, int schemaVersion) {}

    public Published publish(UUID caseId, UUID resolutionId) {
        var report = tools.report(caseId, resolutionId);
        String key = settings.reportPrefix() + "/" + report.workspace() + "/" + resolutionId + ".json";
        try {
            byte[] data = json.writeValueAsBytes(report);
            if (data.length > MAX_BYTES) throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "REPORT_TOO_LARGE");
            boolean created = store.create(key, data);
            if (!created && !Arrays.equals(data, store.read(key, null, MAX_BYTES))) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "REPORT_CONTENT_MISMATCH");
            }
            return new Published(resolutionId, ArtifactStore.digest(data), created, settings.mode(), report.schemaVersion());
        } catch (ArtifactStore.Unavailable ex) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "REPORT_STORAGE_UNAVAILABLE");
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Could not serialize verified report.", ex);
        }
    }
}
