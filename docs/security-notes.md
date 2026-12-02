# Security Notes

## CSV Upload Boundaries

- Uploads are limited to `.csv` files.
- Multipart size is capped in Spring configuration.
- Required headers and values are validated server-side.
- Import errors are truncated before storage to avoid oversized raw payloads.
- Database writes use Spring Data JPA and parameterized queries.

## CSV Export Hardening

Exception exports sanitize spreadsheet formulas. Values starting with `=`, `+`, `@`, tab, carriage return, or non-numeric `-` are prefixed with a single quote before CSV escaping.

This protects operators who open exception reports in spreadsheet tools.

## Public Demo Scope

LedgerPulse enforces session authentication, analyst and manager permissions, and isolated demo workspaces. The user journeys, role matrix and hosting requirements are documented with the authentication API. [Authentication and workspace API](security.md)
