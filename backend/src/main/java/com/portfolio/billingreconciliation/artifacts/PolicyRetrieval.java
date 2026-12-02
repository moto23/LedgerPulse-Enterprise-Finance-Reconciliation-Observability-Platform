package com.portfolio.billingreconciliation.artifacts;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.portfolio.billingreconciliation.domain.ReconciliationStatus;
import com.portfolio.billingreconciliation.workspace.WorkspaceContext;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;

@Service
public class PolicyRetrieval {
    private static final int MAX_BYTES = 1200;
    private static final int LIMIT = 3;
    private record PrivatePolicy(String workspace, String documentId, String version, String passageId,
            ReconciliationStatus classification, String objectVersion, String sha256) {}
    public record Passage(String documentId, String version, String passageId, String scope, String sha256, String text) {
        public String citation() { return documentId + "@" + version + "#" + passageId; }
    }
    public record Selection(List<Passage> passages, int unavailable) {}

    private final ArtifactStore store;
    private final ArtifactSettings settings;
    private final List<PrivatePolicy> privatePolicies;

    PolicyRetrieval(ArtifactStore store, ArtifactSettings settings, ObjectMapper json) throws IOException {
        this.store = store;
        this.settings = settings;
        if (settings.privatePolicyCatalog() == null || settings.privatePolicyCatalog().isBlank()) {
            privatePolicies = List.of();
        } else {
            try (var stream = Files.newInputStream(Path.of(settings.privatePolicyCatalog()))) {
                privatePolicies = List.of(json.readValue(ArtifactStore.bounded(stream, 64_000), PrivatePolicy[].class));
            }
            var ids = new HashSet<String>();
            for (var policy : privatePolicies) {
                if (!policy.workspace().matches("public|synthetic_training|demo_[a-f0-9]{32}")
                        || !segment(policy.documentId()) || !policy.documentId().startsWith("private-")
                        || !segment(policy.version()) || !segment(policy.passageId()) || policy.classification() == null
                        || !policy.sha256().matches("[a-f0-9]{64}") || !ids.add(policy.documentId())
                        || (settings.mode().equals("s3") && (policy.objectVersion() == null || policy.objectVersion().isBlank()
                        || policy.objectVersion().equals("null")))) throw new IllegalArgumentException("Invalid private policy catalog.");
            }
        }
    }

    public Selection retrieve(ReconciliationStatus classification) {
        String workspace = WorkspaceContext.schema();
        var selected = new ArrayList<Passage>();
        int unavailable = 0;
        var privateMatches = privatePolicies.stream().filter(row -> row.workspace().equals(workspace)
                && row.classification() == classification).sorted(Comparator.comparing(PrivatePolicy::documentId)).limit(1).toList();
        for (var policy : privateMatches) {
            String key = settings.policyPrefix() + "/private/" + workspace + "/" + policy.documentId() + "/"
                    + policy.version() + "/" + policy.passageId() + ".txt";
            var passage = load(key, policy.objectVersion(), policy.documentId(), policy.version(), policy.passageId(),
                    "WORKSPACE_PRIVATE", policy.sha256());
            if (passage.isPresent()) selected.add(passage.get()); else unavailable++;
        }
        var ranked = switch (classification) {
            case DUPLICATE_PAYMENT -> List.of("duplicate-payment", "authorization", "evidence-audit");
            case REFUND_MISMATCH -> List.of("excess-refund", "authorization", "unsafe-actions");
            case SETTLEMENT_DELAYED -> List.of("settlement-delay", "evidence-audit", "unsafe-actions");
            default -> List.of("evidence-audit", "authorization", "unsafe-actions");
        };
        for (String id : ranked.subList(0, LIMIT - selected.size())) {
            String path = id + "/v1/p1.txt";
            try (var input = new ClassPathResource("synthetic-policies/" + path).getInputStream()) {
                byte[] fixture = ArtifactStore.bounded(input, MAX_BYTES);
                var passage = settings.mode().equals("local")
                        ? Optional.of(passage(id, "v1", "p1", "SHARED_SYNTHETIC", fixture))
                        : load(settings.policyPrefix() + "/shared/" + path, null, id, "v1", "p1",
                                "SHARED_SYNTHETIC", ArtifactStore.digest(fixture));
                if (passage.isPresent()) selected.add(passage.get()); else unavailable++;
            } catch (IOException ex) {
                unavailable++;
            }
        }
        return new Selection(List.copyOf(selected), unavailable);
    }

    private Optional<Passage> load(String key, String objectVersion, String id, String version, String passageId,
            String scope, String digest) {
        try {
            byte[] bytes = store.read(key, objectVersion, MAX_BYTES);
            if (bytes.length == 0 || !ArtifactStore.digest(bytes).equals(digest)) return Optional.empty();
            return Optional.of(passage(id, version, passageId, scope, bytes));
        } catch (ArtifactStore.Unavailable ex) {
            return Optional.empty();
        }
    }

    private static Passage passage(String id, String version, String passageId, String scope, byte[] bytes) {
        return new Passage(id, version, passageId, scope, ArtifactStore.digest(bytes), new String(bytes, StandardCharsets.UTF_8).strip());
    }

    private static boolean segment(String value) { return value != null && value.matches("[a-z0-9_-]{1,64}"); }
}
