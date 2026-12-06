# Release candidate UAT backlog

The 17 findings below come from the consolidated manual UAT report. The report used a V70 development system. This review uses the Phase 20 release source and synthetic verification records. The development UAT records stay in their original environment.

| ID | Finding | Release-candidate review and disposition |
| --- | --- | --- |
| UAT-001 | Operational location types | Inbound Operating Locations configures Dock, Receiving and Storage. Picking and putaway use pick-face and location eligibility settings. Execution and Shipping handle packing, staging and dispatch. Quarantine is an inventory disposition. The signed workflow and PostgreSQL regression exercise these separate controls. Keep a post-submission navigation and terminology improvement. |
| UAT-002 | Automatic SKU | Item Master requires a supplied SKU. Defer configurable sequence generation and concurrent collision tests. |
| UAT-003 | Category label | General Information renders the stored category ID. Defer resolving the scoped name and inactive reference handling. |
| UAT-004 | Central UOM vocabulary | Item Master accepts a base code and item-specific conversion codes. Defer a tenant vocabulary and migration of existing references. Preserve item-specific factors. |
| UAT-005 | Automatic external item ID | Item Master accepts an optional supplied external ID. Defer configurable generation and external source collision rules. |
| UAT-006 | Automatic storage-rule code | Storage Rules accepts a supplied code with separate zone and handling fields. Defer derivation rules and variant handling. |
| UAT-007 | Implicit base UOM in packaging | The EACH editor explicitly shows the item base unit and clears a conversion selected for another tier. It saves the canonical null conversion reference, which means factor 1. Alternate conversions and existing CASE and PALLET relationships retain their current representation. |
| UAT-008 | Packaging UOM labels | EACH displays the implicit base unit. CASE and PALLET resolve scoped UOM codes and names through the item API, with an unavailable-reference state and an inactive marker. |
| UAT-009 | Automatic supplier code | Supplier creation requires a code. Defer scoped generation with collision protection. |
| UAT-010 | Create missing references inline | The current reference selectors search saved records. Defer permission-aware inline creation and retention of unsaved parent form fields. |
| UAT-011 | Automatic PO number | Manual purchase orders use an entered code. Defer configurable numbering and concurrency verification. |
| UAT-012 | Automatic external PO ID | The PO form accepts a separate optional external ID. Defer source-aware derivation. |
| UAT-013 | PO line UOM selector | The PO form accepts a typed UOM. The backend validates and converts item units into base quantities. Defer a filtered item-specific selector. |
| UAT-014 | Automatic ASN number | Manual ASNs use an entered code. Defer configurable numbering and concurrency verification. |
| UAT-015 | Automatic external ASN ID | The ASN form accepts a separate optional external ID. Defer source-aware derivation and idempotency changes. |
| UAT-016 | ASN line UOM selector | ASN lines accept a typed UOM and a purchase-order line. The backend validates quantities against the associated demand. Defer a scoped selector. |
| UAT-017 | Generate pallet and carton identifiers | The ASN form accepts operator-provided package identifiers and associations. Defer optional generation, collision verification and any external identifier scheme. |

Recheck UAT-007 and UAT-008 with an EA base, CS = 20 EA and PLT = 500 EA. Verify that the conversions list contains only CS and PLT, an invalid ratio is rejected, and the valid hierarchy clears the packaging finding. The independent receiving-to-dispatch scenario checks stock, reservations, fulfillment and delivery acknowledgements. [Browser tests](../frontend/e2e/foundation.spec.mjs) · [PostgreSQL regressions](../backend/src/test/java/com/warehouseos/EnterpriseFoundationTest.java)
