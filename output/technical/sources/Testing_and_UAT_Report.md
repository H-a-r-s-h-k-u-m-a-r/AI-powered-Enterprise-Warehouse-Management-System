# Testing and UAT Report

## Regression methods
GitHub Actions runs Java Maven verification, Python pytest, the React build and authenticated Edge tests. PostgreSQL isolation supports a seeded Flyway V2 to V79 upgrade. The browser suite checks a real Keycloak issuer, scoped routes and authenticated warehouse commands.

## Recorded results
Hosted regression for 5737d36 passed 101 Java tests, 133 Python tests and nine authenticated Edge scenarios. The first image job failed during the Maven wrapper download. The rerun built five images and passed Compose smoke. Trivy reduced the HIGH finding count from 11 to six, with zero CRITICAL findings. The image gate still blocks registry delivery. FINAL_RELEASE_REPORT.md links the actual hosted jobs.

## Representative workflow
The signed receiving-to-dispatch scenario verifies accepted receipt, putaway, reserved outbound demand, pick, pack, staging and shipment confirmation. Additional tests exercise scoped reviewer reads, restricted mutation, SQL controls, recovery approval and integration ownership. Demo backups and restore reconciliation use isolated data.
@figure shipment-confirmed | A verified confirmation from the synthetic shipping workflow.

## UAT
UAT-007 and UAT-008 have accepted fixes with PostgreSQL and signed browser coverage, including implicit base EA in packaging and the packaging quality presentation. UAT-018 is the searchable warehouse grant UI enhancement. UAT-019 tracks original local provider configuration and fresh generation evidence. UAT-020 tracks natural Windows sign-in recovery. See docs/uat-backlog.md for all 20 findings.

## Synthetic benchmarks
The V77 signed read benchmark sampled 210 requests at 70.06 requests per second with 26.60 ms median and 45.65 ms P95, with zero errors. The 400-write same-balance reservation run held stock and ledger invariants and observed at most one sampled lock wait. These are bounded synthetic tests. See docs/production-operations.md for resource and sampling limits.
