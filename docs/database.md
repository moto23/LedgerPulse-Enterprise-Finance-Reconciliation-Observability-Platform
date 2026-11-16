# Database Model

```mermaid
erDiagram
    ORDERS {
        bigint id PK
        string order_id UK
        string customer_id
        timestamptz order_created_at
        numeric amount
        string currency
        date expected_settlement_date
    }

    PAYMENTS {
        bigint id PK
        string payment_id
        string order_id
        string provider
        timestamptz paid_at
        numeric amount
        string currency
        string settlement_id
    }

    REFUNDS {
        bigint id PK
        string refund_id
        string order_id
        string payment_id
        timestamptz refunded_at
        numeric amount
        string currency
    }

    PROVIDER_SETTLEMENTS {
        bigint id PK
        string settlement_id
        string payment_id
        string provider
        timestamptz settled_at
        numeric amount
        string currency
        date expected_settlement_date
    }

    IMPORT_JOBS {
        bigint id PK
        string import_type
        string status
        int rows_processed
        int error_count
        bigint duration_ms
    }

    IMPORT_ERRORS {
        bigint id PK
        bigint job_id FK
        bigint row_number
        string column_name
        string error_message
    }

    RECONCILIATION_RUNS {
        bigint id PK
        string status
        int matched_count
        int exception_count
        int result_count
        bigint duration_ms
    }

    RECONCILIATION_RESULTS {
        bigint id PK
        bigint run_id FK
        string status
        string order_id
        string payment_id
        numeric mismatch_amount
    }

    AUDIT_LOGS {
        bigint id PK
        string action
        string entity_type
        string entity_id
    }

    IMPORT_JOBS ||--o{ IMPORT_ERRORS : records
    RECONCILIATION_RUNS ||--o{ RECONCILIATION_RESULTS : produces
```
