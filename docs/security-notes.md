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

This project has no authentication because it is a local portfolio demo. A production version would add:

- authentication and authorization for admin APIs;
- role checks for import and reconciliation actions;
- rate limits for uploads and exports;
- object storage scanning for uploaded files;
- tenant scoping if used in a multi-tenant environment.

The current scope focuses on reconciliation correctness, operational traceability, and local reproducibility.
