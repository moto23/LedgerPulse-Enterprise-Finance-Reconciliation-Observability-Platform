# Verified correction events

Verified corrections write a `financial.correction.executed` outbox row in their workspace. With Kafka enabled, an investigation activity projection consumes the event. Authorized users can read the projection at `GET /api/cases/{id}/activity?page=0&size=20` (maximum size 100). Each entry contains the event ID, resolution ID, action and occurrence time. Unknown and foreign case IDs return 404. Activity can lag execution. The resolution request remains the authoritative financial outcome.

The studio presents these persisted consumer entries alongside the separate resolution request history. Actors, reasons and linked evidence come from the authorized request. An empty page exposes no outbox progress, broker mode or reason for absence. The UI offers manual refresh and up to three timed rechecks on the first page when a verified correction has no matching projection.

## Wire contract

The Kafka key is `<workspace>:<correlationId>`. The correlation ID is the investigation case UUID. The aggregate ID is the approved resolution request UUID. The timestamp is the UTC event creation time inside the financial transaction. Example identifiers below are illustrative.

```json
{
  "eventId": "f5f34d09-fde7-4fff-82a7-428937f5b7f6",
  "eventType": "financial.correction.executed",
  "schemaVersion": 1,
  "workspace": "synthetic_training",
  "aggregateId": "23e9412c-3cd3-49a9-a316-91646e02d343",
  "correlationId": "295dd399-7e18-4406-9943-c36a1fc3327e",
  "occurredAt": "2026-12-01T10:00:00.123456Z",
  "payload": {"action": "REVERSE_DUPLICATE_REFUND"}
}
```

Case events with the same key map to the same Kafka partition for a fixed partition count. Kafka orders records by broker offset within a partition. Concurrent publishers and retries can change publication order relative to financial occurrence time. Historical reads sort by occurrence time and event ID. The payload carries the synthetic action code. Financial evidence, actor details and approval notes stay in PostgreSQL.

## Transactions and failure handling

1. **Execute.** V13 adds a JPA-backed outbox in each workspace. Its unique `(event_type, aggregate_id)` constraint and the existing execution lock bind one event to each successful correction. The reversal, verified case, audit, request transition and outbox row commit together. A rolled-back execution emits nothing. Retrying a committed request returns its existing outcome. V13 starts recording new executions from migration onward.
2. **Publish.** A dedicated poller visits active catalog schemas, claims one due row per workspace per poll with `FOR UPDATE SKIP LOCKED`, and holds the row lock through a bounded send. The broker must acknowledge with `acks=all` before the transaction marks the row published. Process or database failure after broker acknowledgement leaves the row eligible to send again with the original event ID. Publisher interruption releases the lock via rollback.
3. **Retry.** Failed sends schedule delays of 1, 2, 4 and 8 seconds, then park the fifth failure in `FAILED`. The row retains the failure class and count. Once the transport is healthy, an operator can requeue a specific failed event in its originating schema by resetting its status to `PENDING`, failures to zero and next attempt to the current time, guarded by event ID and `status='FAILED'`. Preserve the event ID and payload.
4. **Consume.** The listener binds the validated schema name before starting a fresh transaction. It checks current schema, catalog membership and expiry, takes the local event row lock, and requires the key and complete envelope to match the committed source. A workspace-scoped activity row keyed by event ID serves as both receipt and business effect. The listener returns after commit, then the container commits the record offset. Redelivery after either acknowledgement window has one projection effect. The consumer has no execution path to the financial ledger.
5. **Quarantine.** Malformed or unsupported envelopes and inactive workspaces go to quarantine. Other processing failures get two retries at 500 ms intervals before quarantine. A bad workspace name can take the bounded retry path. The recoverer stores only topic, partition, offset and failure time in `public.correction_event_quarantine`. Its unique key tolerates a restart before offset commit. A quarantine database failure propagates so the offset can be retried. After diagnosing a parked record, use its coordinates within topic retention to inspect or replay it into the same projection. Scope a deployment's database and quarantine coordinates to one Kafka cluster. Keep the outbox and activity receipts for the full replay horizon.

## Configuration and operations

- **Default mode.** `APP_EVENTS_ENABLED=false` (also the default when omitted). The financial transaction still writes `PENDING` rows. No publisher or Kafka listener starts. An empty activity list can therefore accompany a verified resolution.
- **Broker mode.** Set `APP_EVENTS_ENABLED=true`. The default topic is `ledgerpulse.corrections.v1`, consumer group `investigation-activity-v1` and polling interval 1,000 ms. Configure `app.events.topic`, `app.events.group` or `app.events.poll-ms` as needed. Supply the broker address with Spring Boot configuration, for example `SPRING_APPLICATION_JSON={"spring":{"kafka":{"bootstrap-servers":"127.0.0.1:9092"}}}`. A Testcontainers integration can set `spring.kafka.bootstrap-servers` from the container's bootstrap address. Use an existing topic or create it during authorized broker setup.
- **Managed broker.** Set the provider's bootstrap address, TLS protocol, truststore and client keystore or supplied SASL settings through deployment secrets and Spring Kafka client properties. Use scoped topic write/read and consumer-group permissions. Aiven's Java setup describes the certificate-based configuration. Hosted connectivity, plan eligibility, retention and costs require deployment-specific verification. [Aiven Java connection guide](https://aiven.io/docs/products/kafka/howto/connect-with-java)
- **Metrics.** Manager-protected Actuator/Micrometer exposes `ledgerpulse.outbox.rows` tagged `state=PENDING|FAILED`, summed across active schemas. Counters under `ledgerpulse.events.` include `published`, `publication.failures`, `publication.retries.scheduled`, `processed`, `duplicates`, `consumer.failures` and `quarantined`. Counters are per process. Database rows survive restarts. Inactive demo schemas drop out of polling and backlog metrics. The transaction rechecks eligibility before claiming or projecting an event.

## Reproduce the replay

From `backend` with Java 21 and Maven:

```sh
mvn "-Dkafka.replay=true" "-Dtest=KafkaReplayTest" "-Dreplay.unique=10" "-Dreplay.deliveries=10000" test
mvn "-Dkafka.replay=true" "-Dtest=KafkaRedeliveryTest" test
```

These opt-in tests start a real temporary single-broker KRaft cluster. The test profile defaults to H2. To reproduce the PostgreSQL run, point Spring's test datasource at a **new disposable PostgreSQL database**, using the PostgreSQL JDBC driver and Hibernate dialect. Let Flyway create its schemas. Each benchmark run needs its own isolated database and topic history.

The benchmark creates independent approved refund corrections through the API, waits for their original Kafka publications and projections, restarts the listener group, and republishes the original envelopes. It verifies database effects, counter deltas, a separate malformed record's quarantine row, and the final broker group offset. `replayMs` covers sending duplicate records after listener restart through observing the duplicate counter. Correction setup, the separate poison record and final offset inspection are outside that timer.

| Local run | Measured result |
| --- | ---: |
| Unique correction events | 10 |
| Valid Kafka deliveries | 10,000 |
| Duplicate deliveries ignored | 9,990 |
| Committed investigation activity rows | 10 |
| Original financial reversal postings | 10 |
| Additional financial postings during replay | 0 |
| Additional poison records quarantined | 1 |
| Duplicate replay interval | 40,715 ms |

Measured on Windows, Java 21, PostgreSQL 16.16, Spring Kafka 3.2.4 and Kafka 3.7.1, using one topic partition. This measures duplicate replay across ten independent corrections. Managed-broker performance, multi-broker failover and throughput for 10,000 distinct corrections remain unmeasured.
