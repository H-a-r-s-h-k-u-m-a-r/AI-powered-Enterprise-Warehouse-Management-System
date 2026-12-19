# WarehouseOS final release report

**WarehouseOS — AI-powered Enterprise Warehouse Management System**, prepared by Harsh Kumar. Checked 19 December 2026 IST. Verified coverage **23 of 24 capabilities (95.83%)**. Capability 24 remains partial pending evidence of unattended startup after Windows sign-out and sign-in.

## Release identity

| Item | Recorded value |
| --- | --- |
| Canonical Windows checkout | `C:\Users\HARSH\OneDrive\Pictures\Documents\ChatGPT\Wms  Manager` |
| Local branch | `codex/consolidated-release` |
| Latest hosted application verification | `85465fd6649e6336610926d3b98e79379e898cb4` on `main` and tag `v0.1.1`. Windows checks used checkout `030786f` with the existing native deployment. |
| Publication branch | Public GitHub `main`. The release package accompanies the source on this branch. |
| Database | V79 in original development, isolated training and public demonstration |
| Budget | ₹0. Free standard hosted verification, native tools and ngrok free hostname. |
| Public application | [WarehouseOS reviewer demo](https://cilantro-apple-cardinal.ngrok-free.dev) |
| Source and current commit | [Public GitHub repository](https://github.com/H-a-r-s-h-k-u-m-a-r/AI-powered-Enterprise-Warehouse-Management-System) |
| Hosted evidence | [Passing main CI](https://github.com/H-a-r-s-h-k-u-m-a-r/AI-powered-Enterprise-Warehouse-Management-System/actions/runs/50309294147) and [successful release run](https://github.com/H-a-r-s-h-k-u-m-a-r/AI-powered-Enterprise-Warehouse-Management-System/actions/runs/50309302049) |
| Registry | Five images published to GHCR. [Release, deployment bundle and digest manifest](https://github.com/H-a-r-s-h-k-u-m-a-r/AI-powered-Enterprise-Warehouse-Management-System/releases/tag/v0.1.1) |

## Windows acceptance on 19 December

The public demo was already running. At 12:18 IST, the last owner sign-in in the Windows System log was 6 December at 10:42:24. The scheduled task last ran on 7 December at 17:19:59. The active supervisor started manually on 12 December at 15:48:50. The enabled, limited interactive logon task was idle (`Ready`). Scheduler Operational history was disabled and there was no protected scheduled startup log. No task or service was manually launched during this check.

| Check | Result |
| --- | --- |
| Live stack | One controller-owned supervisor tree (virtual environment launcher and Python interpreter), one child ngrok agent and five loopback listeners. Caddy/React served the landing page, Spring returned `UP`, Keycloak discovery and signing keys passed, the AI listener was present and PostgreSQL accepted connections. |
| Reviewer | Clean Edge continued through the ngrok warning. Keycloak PKCE sign-in returned HTTP 200 from the authenticated identity endpoint with the isolated database flag. All 19 grants were scoped to the assigned tenant and warehouse. Item and purchase order reads passed. Logout returned to the same origin. |
| Restrictions | IAM, another warehouse, another tenant and item creation returned 403. Anonymous identity returned 401. Keycloak administration, master realm, internal health, metrics and private configuration returned 404. |
| Preservation | Read-only comparison matched all 19 protected development fingerprints against the 12 December baseline. V79 had no failed migrations. The synthetic restore archive and agent matched their recorded checksums. |
| Outstanding | No new Windows logoff/logon pair or corresponding automatic task launch. [Sign-in acceptance procedure](docs/deployment.md#verify-a-real-windows-sign-in) |

## Earlier release verification

| Check | Actual outcome |
| --- | --- |
| Java and seeded PostgreSQL | 101 passed, 0 failures, 0 errors, 0 skipped. Seeded Flyway V2 to V79 and PostgreSQL regressions passed. |
| Python | 133 passed. Dependency check passed. One previously recorded AnyIO deprecation warning. |
| React build and signed Edge | Production build passed. Nine authenticated scenarios passed in 1.1 minutes. |
| Images and Compose | The published revision built all five images and passed Compose smoke. The earlier transient Maven download failure cleared on rerun. |
| Trivy | All five images passed the strict HIGH/CRITICAL gate for `v0.1.1` with zero findings at either severity. [Finding review](docs/container-security.md) |
| Secret screening | The published hosted scan and its pre-publication history scan each reported zero Gitleaks findings over 42 commits. A separate scan of 37 protected and verification logs found zero configured reviewer or ngrok credential and JWT matches. |
| Public restart | A manual owned-stack restart restored the same HTTPS hostname and the verified synthetic checkpoint. One ngrok agent and all five application listeners were observed. |
| Public browser | A fresh signed Edge session verified restricted `GFG_user` warehouse access, administration and scope denials and logout to the same origin. A clean Edge context with ordinary browser headers displayed the ngrok first-visit warning, continued to the branded landing and verified its documentation link. |
| HTTP isolation | Public issuer and JWKS returned HTTP 200. The identity admin path, master realm, internal AI health, metrics, actuator environment and dot-env probes returned HTTP 404. PostgreSQL remained on loopback. |
| Warehouse execution | The independent loopback training workflow passed in 1.4 minutes through receiving, allocation, picking, packing, shipment confirmation and dispatch. |
| Data protection | Post-test read-only comparison matched all 19 protected original V79 table fingerprints. |
| Backup and restore | The accepted synthetic checkpoint was checksum-verified and restored into a new isolated demo cluster. Prior paired backup/restore acceptance and limitations are in the operating documentation. |
| Startup diagnostics | PowerShell 7 and Windows PowerShell 5.1 tests with separate temporary profiles verified the scheduled log for missing and invalid ngrok configuration. |
| Live AI provider | Public and training use deterministic scoped AI and synthetic predictions. Gemini generation is disabled in the public demo. Fresh generation in the original environment is unverified under the ₹0 constraint. |

The demo requires the laptop to stay awake, powered on and connected. The assigned ngrok hostname persists across restarts. The free browser interstitial can appear on first visit.

## Operational and project documentation

The operational library has 18 manuals and one linked index, totaling 136 pages. The submission includes 13 technical PDFs across 61 pages, two demo PDFs, 19 reviewed synthetic application screenshots, nine diagrams with editable versions and 20 presentation slides.

- [Operational library and document coverage](DOCUMENTATION_STATUS.md)
- [Technical PDFs, diagrams and editable sources](output/SUBMISSION_INDEX.md)
- [Final project report](output/technical/Final_Project_Report.pdf)
- [Editable hackathon presentation](output/presentation/WarehouseOS_Hackathon_Presentation.pptx) and [PDF](output/presentation/WarehouseOS_Hackathon_Presentation.pdf)
- [Judge quick start](output/demo/Judge_Quick_Start_Guide.pdf) and [demo narration](output/demo/Demo_Presentation_Script.md)
- [Sanitized submission ZIP](output/WarehouseOS_Hackathon_Submission.zip)

## Open acceptance items

UAT-020 remains open until a genuine owner sign-in starts a fresh, healthy demo stack without intervention. Repeat the public reviewer and data protection checks on that run. Laptop power and connectivity still determine availability. UAT-007 and UAT-008 are verified fixes. UAT-018 is a deferred scoped warehouse picker. UAT-019 is a configuration finding with limited current provider evidence. [UAT backlog](docs/uat-backlog.md)

## Windows commands

Run from the canonical checkout in PowerShell using the Windows account that owns the protected demo profile.

```powershell
.\infrastructure\deployment\start-public-demo.ps1 -WaitSeconds 660
.\infrastructure\deployment\get-public-demo-status.ps1
.\infrastructure\deployment\get-public-demo-url.ps1
.\infrastructure\deployment\stop-public-demo.ps1 -WaitSeconds 120
.\infrastructure\deployment\register-public-demo-startup.ps1
```

The training and demo procedures use isolated records. Production hardware certification, predictive accuracy, throughput capacity and independent hosting availability remain outside the verified results. [Deployment instructions](docs/deployment.md)
