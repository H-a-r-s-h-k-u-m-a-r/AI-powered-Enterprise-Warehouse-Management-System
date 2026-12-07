# WarehouseOS reviewer guide

The hackathon demo contains fictional warehouse records. The public landing page shows the disposable reviewer credentials after the operator verifies the account. A private demo uses a reviewer credential provided separately by the project owner. The demo is reachable while the Windows laptop and its services are online. An assigned ngrok Free hostname remains the same after a restart once the operator has configured it. [Windows deployment guide](deployment.md#set-up-the-ngrok-free-domain)

The canonical release demo uses its assigned ngrok Free hostname. The landing page displays the dedicated `GFG_user` reviewer credentials. [Open WarehouseOS](https://cilantro-apple-cardinal.ngrok-free.dev)

1. Open the current HTTPS link in Edge or another modern browser. If ngrok shows its first-visit notice, choose **Visit Site**. Choose **Sign in with Keycloak** on the WarehouseOS landing page.
2. Use the reviewer credentials displayed on the demo landing page or shared privately for a private run.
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

Use the public demo PowerShell scripts to start the demo, check service state, retrieve the active HTTPS link and stop the demo. [Windows restart commands](deployment.md#restart-the-public-reviewer-demo-on-this-laptop)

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

- [Warehouse overview with live scoped counts](../frontend/public/screenshots/workspace.png)
- [Item Master in the refreshed workspace](../frontend/public/screenshots/item-master.png)
- [Light-themed Keycloak sign-in](demo-screenshots/keycloak-login.png)
- [Restricted reviewer viewing a synthetic item](demo-screenshots/reviewer-item-master.png)
- [Restricted reviewer viewing synthetic open and received purchase orders](demo-screenshots/reviewer-purchase-orders.png)
