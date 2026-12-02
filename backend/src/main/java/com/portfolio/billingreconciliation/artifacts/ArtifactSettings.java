package com.portfolio.billingreconciliation.artifacts;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("app.artifacts")
public record ArtifactSettings(@DefaultValue("local") String mode, @DefaultValue("us-east-1") String region,
        String bucket, @DefaultValue("policies") String policyPrefix, @DefaultValue("reports/incoming") String reportPrefix,
        @DefaultValue(".ledgerpulse-artifacts") String localDirectory, String privatePolicyCatalog) {
    public ArtifactSettings {
        if (!mode.equals("local") && !mode.equals("s3")) throw new IllegalArgumentException("Invalid artifact mode.");
        if (mode.equals("s3") && (bucket == null || bucket.isBlank())) throw new IllegalArgumentException("Artifact bucket is required.");
        for (String prefix : new String[]{policyPrefix, reportPrefix}) {
            if (!prefix.matches("[a-z0-9_-]+(?:/[a-z0-9_-]+)*")) throw new IllegalArgumentException("Invalid artifact prefix.");
        }
        if (policyPrefix.equals(reportPrefix) || policyPrefix.startsWith(reportPrefix + "/")
                || reportPrefix.startsWith(policyPrefix + "/")) throw new IllegalArgumentException("Artifact prefixes must be separate.");
    }
}
