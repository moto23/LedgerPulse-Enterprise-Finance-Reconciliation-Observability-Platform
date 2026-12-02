# Policy retrieval and investigation reports

The six bundled documents under `backend/src/main/resources/synthetic-policies` are synthetic LedgerPulse guidance. Each has a stable document ID, immutable application version and passage ID. Deterministic ranking by reconciliation classification puts the most relevant shared passage first, followed by audit or authorization guidance. An optional matching workspace-private passage ranks first. The packet includes up to three passages of 1,200 bytes each, their SHA-256 digests and citations in `document@version#passage` format.

Spring AI receives these passages as untrusted evidence. `searchResolutionPolicy` is available through Spring AI and MCP with empty arguments and a server-bound case. Refreshing the packet before validation detects changed selections, digests or availability. The validator accepts only exact citations from the authorized passages included in that version. A resolved citation alone does not establish semantic support. Missing, oversized or digest-mismatched objects are omitted with an explicit limitation. Corrective recommendations still depend on the deterministic simulator.

## Storage configuration

Set the following Spring properties with command-line arguments or `SPRING_APPLICATION_JSON`.

| Property under `app.artifacts` | Default and behavior |
| --- | --- |
| `mode` | `local` reads bundled shared policies and serves optional private files and reports from local storage. Set `s3` explicitly for AWS. |
| `local-directory` | `.ledgerpulse-artifacts`, a private directory on a filesystem that supports hard links for atomic report creation. |
| `region`, `bucket` | Region defaults to `us-east-1`. An explicit private bucket is required in S3 mode. |
| `policy-prefix` | `policies`. Shared objects go under `policies/shared/<document>/<version>/<passage>.txt`. S3 serves an object only as policy evidence when its bytes match the bundled fixture for that application version. |
| `report-prefix` | `reports/incoming`. Must equal the SAM `InputPrefix` parameter for S3 event delivery. |
| `private-policy-catalog` | Optional path to a trusted operations-managed JSON array, read at startup. |

A private catalog entry has `workspace`, globally unique `documentId` beginning with `private-`, `version`, `passageId`, `classification`, `sha256`, and `objectVersion` (required in S3 mode). The service reads `<policy-prefix>/private/<workspace>/<documentId>/<version>/<passageId>.txt`. Register a new application version when content changes and record the S3 VersionId and hash of the exact uploaded bytes. Serve the catalog and artifact directory only to the application operator. The workspace derives from the authenticated principal and keys derive from the catalog. The model supplies neither.

The app uses AWS SDK for Java S3 2.36.3 and the default credential provider chain. Its role needs `s3:GetObject` for the shared policy prefix, `s3:GetObjectVersion` for configured private policy prefixes, and `s3:PutObject` plus `s3:GetObject` on the report input prefix for create and retry verification. Scope resources to the exact bucket and authorized prefixes. Cloud permissions do not replace the application's schema isolation. Separate the operator role used to upload policies. Bedrock Converse requires `bedrock:InvokeModel` on the selected model or inference profile. [Converse IAM requirements](https://docs.aws.amazon.com/bedrock/latest/userguide/conversation-inference.html)

## Report publication and processing

`POST /api/cases/{caseId}/resolutions/{resolutionId}/report` requires an authenticated workspace member and CSRF token. It reads the original finding and the persisted verified correction, including evidence IDs, the approved simulation, verified monetary state and audit decision metadata. It writes at most 32 KiB under `<report-prefix>/<workspace>/<resolutionId>.json` after the read transaction closes. The API returns `{reportId, sha256, created, provider, schemaVersion}`. The additive `provider` is `local` or `s3`. `schemaVersion` identifies the report format. Repeated requests for the same correction verify the stored bytes. A foreign, unaffiliated or unverified correction returns 404. An unavailable store returns 503, and different existing bytes return 409. The user can request an export with Kafka and AI disabled. Approval and execution remain independent of export. The receipt carries no download URL, object version or Lambda manifest status.

`aws/template.yaml` defines a private, encrypted and versioned bucket and a Python 3.13 Lambda. It accepts object-created puts under the input prefix ending in `.json`. The function checks the bucket and key, reads the exact version, validates schema and verification fields, and writes a checksum manifest under `report-manifests/<workspace>/<resolutionId>/<version-hash>.json`. A conditional put makes repeated notifications for the same version idempotent. The output prefix is outside the trigger. The role can read input object versions and write manifests. It has no database or Bedrock access. [S3 notification and loop prevention](https://docs.aws.amazon.com/lambda/latest/dg/with-s3.html) · [S3 conditional writes](https://docs.aws.amazon.com/AmazonS3/latest/userguide/conditional-writes.html)

## Manual cloud verification

After explicit approval, provision a uniquely named synthetic-only bucket in the chosen region with SAM. From the repository root, use `sam validate --lint --template-file aws/template.yaml`, `sam build --template-file aws/template.yaml` and `sam deploy --guided`. Choose a dedicated stack name such as `ledgerpulse-synthetic-reports`, an approved artifact bucket, region and the intended input prefix. Upload the six fixture files byte-for-byte to the shared prefix. Set the application properties and role, use an authorized synthetic case to export one verified report, and check the versioned input and corresponding manifest. Invoke live Bedrock separately only if approved. [SAM S3 event configuration](https://docs.aws.amazon.com/serverless-application-model/latest/developerguide/sam-property-function-s3.html)

Use the [bounded AWS smoke workflow](aws-investigation-smoke.md) for verification criteria, expected usage and teardown commands.

The template limits Lambda memory to 128 MiB, timeout to 15 seconds, concurrency to two and async retries to one. Report and manifest versions expire under 30-day current and 7-day noncurrent lifecycle rules. Preserve pinned policy versions for citation reproducibility. The bucket is retained on stack deletion. Review retention, then explicitly remove synthetic object versions and delete markers, the retained bucket, and test log groups at teardown. Estimate regional S3 requests/storage, Lambda invocations/GB-seconds, logging and Bedrock tokens and set an approved cap before deployment. Local mode requires zero AWS usage. [S3 pricing](https://aws.amazon.com/s3/pricing/) · [Lambda pricing](https://aws.amazon.com/lambda/pricing/) · [Bedrock pricing](https://aws.amazon.com/bedrock/pricing/)

Run `python -B -m unittest discover -s aws/investigation-report -p test_handler.py` and `mvn "-Dtest=PolicyStorageTest,InvestigationAiIntegrationTest" test` from their respective repository and backend directories. Local tests exercise the Java SDK request contract at a mocked client boundary, the filesystem export, and the Lambda handler against representative notifications with a fake S3 client. Hosted S3 access, SAM deployment, Lambda invocation and live Bedrock inference remain pending.
