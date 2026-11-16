# Reconciliation Rules

Rules are intentionally ordered so each exception has a clear operational owner.

| Priority | Status | Trigger | Operational Meaning |
| --- | --- | --- | --- |
| 1 | `UNMATCHED_ORDER` | An order has no payment rows. | Internal order ledger captured demand, but the provider did not confirm payment. |
| 2 | `DUPLICATE_PAYMENT` | More than one payment references the same order. | Provider ledger may have duplicate capture or retry side effects. |
| 3 | `REFUND_MISMATCH` | Refund exceeds payment amount, references another payment, has unknown order/payment, or uses a different currency. | Refund operations need investigation before financial close. |
| 4 | `AMOUNT_MISMATCH` | Payment amount or payment currency does not match the order. | Payment provider and order ledger disagree on financial value. |
| 5 | `SETTLEMENT_DELAYED` | Settlement is missing after expected date or arrived late. | Cash movement did not settle on the expected business date. |
| 6 | `MATCHED` | Order, payment, refund, and settlement records align. | No operational exception for the run. |
| Orphan scan | `ORPHAN_PAYMENT` | Payment references no known order. | Provider shows money movement for a transaction not present in the order ledger. |

The orphan scan runs after order-level rules because orphan payments are provider-led records rather than order-led records.
