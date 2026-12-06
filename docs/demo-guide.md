# WarehouseOS reviewer guide

The hackathon demo contains fictional warehouse records. Use the public HTTPS URL and the separate restricted reviewer credential provided by the project owner. A Cloudflare Quick Tunnel link is tied to one demo process and stops when the Windows laptop disconnects, sleeps or closes the tunnel. Ask the owner for the current link if an older link stops responding.

The public acceptance run verified this link on 2026-12-06 IST. [Open WarehouseOS](https://grocery-nov-lens-tue.trycloudflare.com)

1. Open the current HTTPS link in Edge or another modern browser. Choose **Sign in with Keycloak**.
2. Enter the dedicated `demo-reviewer` username and the credential shared privately by the owner.
3. Open **Warehouses** and select the assigned demonstration warehouse. Review the synthetic item in **Master data**, the inbound order and ASN, outbound demand and waves, and shipment evidence where the viewer grant allows it.
4. Use the sign-out action when finished. The owner can revoke the grant or stop the demo to remove access.

The reviewer role can read the assigned warehouse. Administration, credentials, approval actions and other warehouses are protected separately by Spring Security and scoped IAM. Some operational and AI evidence requires an authorized operator walkthrough.

| Workspace | What WarehouseOS demonstrates |
| --- | --- |
| Catalog and master data | Scoped warehouses, zones, locations, items, item conversions, packaging and suppliers |
| Inbound and inventory | PO and ASN receiving, putaway, inventory movements, holds and reservations |
| Outbound, waves and execution | Demand intake, planning, allocation, reservation-backed work, picking, packing and staging |
| Shipping | Load verification, shipment confirmation and dispatch |
| Console and Integrator | Durable jobs, delivery attempts and recorded acknowledgements |
| AI workspaces | Governed Copilot navigation and actions, scoped read-only SQL, support evidence, approval-gated recovery and advisory predictions |
| Automation | Explicitly labeled device simulators, durable acknowledgements, sorter and print evidence |

The configured demo uses synthetic predictions, an internal loopback integration receiver, and automation simulators. Hardware certification, production throughput and production model accuracy require separate evidence. See the build and public verification results for the current release. [Development status](../DEVELOPMENT_STATUS.md) · [UAT backlog](uat-backlog.md)

## Owner handoff

Each successful Windows run writes a public URL and reviewer username to `public.json` in its protected run directory. It stores the generated reviewer password in `reviewer-password.dpapi` for the Windows account that started the demo. Use the current run's directory and turn off clipboard history and synchronization. The command copies the secret to the clipboard without printing it. Paste it into your private password-sharing tool, then clear the clipboard.

```powershell
$demoRun = '<current protected demo run directory>'
$secure = Get-Content -LiteralPath (Join-Path $demoRun 'reviewer-password.dpapi') | ConvertTo-SecureString
try {
  Set-Clipboard -Value ([System.Net.NetworkCredential]::new('', $secure).Password)
} finally {
  $secure.Dispose()
}
# Clear after sharing privately
Set-Clipboard -Value ''
```

## Verified screenshots

- [Restricted reviewer viewing a synthetic item](demo-screenshots/reviewer-item-master.png)
- [Restricted reviewer viewing synthetic open and received purchase orders](demo-screenshots/reviewer-purchase-orders.png)
