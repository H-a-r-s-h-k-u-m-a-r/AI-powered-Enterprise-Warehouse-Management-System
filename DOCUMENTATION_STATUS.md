# WarehouseOS documentation verification

The 12 December 2026 IST edition covers 18 operational manuals and a linked index across 136 pages. It adds 13 technical PDFs across 61 pages, two demo PDFs, a demonstration script, eight architecture and ER diagrams with editable versions, and a 20-slide presentation. [Submission index](output/SUBMISSION_INDEX.md)

## New application evidence

| Capture | Isolated verification | Manual |
| --- | --- | --- |
| Shipment before confirmation | The signed training operator created the synthetic shipment and the Shipment Planner showed **PLANNED** before loading and confirmation. [Capture](output/screenshots/shipment-planned.png) | [Shipping and Dispatch](output/pdf/Shipping_and_Dispatch.pdf) |
| Executed Workbench results | The authorized diagnostic query returned one synthetic shipment and its confirmed status. The UI recorded 206 ms and the request reference. [Capture](output/screenshots/workbench-result.png) | [AI SQL Workbench](output/pdf/AI_SQL_Workbench.pdf) |
| Populated AI forecast | A signed run evaluated a seeded synthetic dataset. Prediction 1 displayed **Ready**, a seasonal-mean baseline, synthetic provenance and its seven-day horizon. [Capture](output/screenshots/intelligence-forecast.png) | [AI Intelligence](output/pdf/AI_Intelligence.pdf) |

The three captures came from a fresh loopback-only V79 cluster with separate PostgreSQL and Keycloak instances and no public tunnel. The signed receiving-to-dispatch test passed in 1.4 minutes. Git-backed earlier synthetic captures supply additional context. No production data or externally generated Gemini content was used. Each illustrated procedure has sequentially numbered figures. Text-only exception and escalation steps link to a related procedure where applicable.

## Coverage matrix

| Manual | Operational responsibility | Evidence and conditional steps |
| --- | --- | --- |
| [SOP-001 Administration](output/pdf/Admin.pdf) | Tenant, company, warehouse, IAM, role provisioning, zones, locations and controlled configuration | Catalog and role screens. Separate Keycloak realm access. |
| [SOP-002 Master Data](output/pdf/Master_Data.pdf) | Item, UOM, packaging, warehouse-item rules and trading partners | Signed packaging checks cover UAT-007 and UAT-008. Tracking flags depend on item policy. |
| [SOP-003 Inbound](output/pdf/Inbound_Operations.pdf) | PO, ASN, dock, receipt, quality inspection and putaway | PO and receipt screens. Appointment and inspection requirements depend on policy. |
| [SOP-004 Inventory](output/pdf/Inventory_Management.pdf) | Availability, ledger, reservations, holds, transfers, counting and exceptions | Balance screen and ledger behavior. Physical counts and adjustments require scoped permission. |
| [SOP-005 Outbound](output/pdf/Outbound_Operations.pdf) | Order, validation, eligibility and controlled import | Existing order workflow and scope checks. Exception replay requires separate permission. |
| [SOP-006 Wave Planning](output/pdf/Wave_Planning.pdf) | Demand planning, allocation, release, shortages and monitoring | Signed preview and release. Replan or replenish only if supply requires it. |
| [SOP-007 Picking and Packing](output/pdf/Picking_and_Packing.pdf) | Reservation-backed RF work, replenishment, carton packing and staging | Signed execution. Replenishment resolves workload dependency when configured. |
| [SOP-008 Shipping and Dispatch](output/pdf/Shipping_and_Dispatch.pdf) | Shipments, loading, trailer closure, confirmation and dispatch | Planned and confirmed shipment captures. Shipment confirmation deducts physical stock. |
| [SOP-009 Console](output/pdf/Console_Operations.pdf) | Job configuration, execution, failure and drain | Synthetic job execution history. Retry limits and ambiguous outcomes require review. |
| [SOP-010 Integrator](output/pdf/Integrator_Operations.pdf) | Event delivery, processing, acknowledgements, rejection and replay | Signed synthetic case with controlled receiver. |
| [SOP-011 Automation](output/pdf/Automation_Operations.pdf) | Devices, station commands, status, timeouts and simulation | Actual simulator console, with no physical certification. |
| [SOP-012 AI Copilot](output/pdf/AI_Copilot.pdf) | Permission-aware navigation, reads and knowledge | Actual scoped navigation response. Public Gemini generation is disabled. |
| [SOP-013 SQL Workbench](output/pdf/AI_SQL_Workbench.pdf) | Diagnostic views, query validation, bounded execution and review | Executed result capture. A proposed SQL read still requires validation and scope. |
| [SOP-014 Support and Recovery](output/pdf/AI_Support_and_Recovery.pdf) | Evidence gathering, review, approval, execution and verification | Signed synthetic evidence. Recommendations require a registered action and separate acceptance. |
| [SOP-015 AI Intelligence](output/pdf/AI_Intelligence.pdf) | Forecasts, model limitations, risk, feedback and optimization | Populated synthetic forecast. All operational recommendations remain advisory. |
| [SOP-016 Support Runbook](output/pdf/Application_Support_Runbook.pdf) | Health, service status, safe restart, backup and recovery | Live-readiness evidence and isolated restores. Natural Windows sign-in remains pending. |
| [SOP-017 End to End](output/pdf/End_to_End_Warehouse_Operations.pdf) | Setup and full receiving-to-dispatch lifecycle with reconciliation | Signed V79 training workflow and scope/quantity checks. |
| [SOP-018 Role and Permission Matrix](output/pdf/Role_and_Permission_Matrix.pdf) | Scoped grants, separation of duties and negative access checks | Signed reviewer and operator roles. Combined grants determine access. |

## Editable sources and quality

The operational sources are in [docs/operational-manuals](docs/operational-manuals). The [technical source folder](output/technical/sources) has one Markdown file per technical PDF. The [demo source folder](output/demo/sources) has the two demo PDFs' source files. ReportLab builds A4 pages with searchable text, page numbers, outlines, figures and section links. The A4 output checks confirm each companion index link, page geometry and text extraction. Poppler renders every generated PDF page. The presentation PDF preserves the rendered slides and the editable PPTX contains presenter notes.
