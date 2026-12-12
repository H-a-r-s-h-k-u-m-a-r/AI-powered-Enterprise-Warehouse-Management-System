# Submission verification evidence

All timestamps in the release narrative are IST.

- [Hosted CI run 48964595541](https://github.com/H-a-r-s-h-k-u-m-a-r/AI-powered-Enterprise-Warehouse-Management-System/actions/runs/48964595541), application commit `c9fa1a4`. Hosted regression passed 101 Java tests, the isolated seeded V2–V79 upgrade, 133 Python tests, the frontend build and nine authenticated Edge tests. The image job passed five builds and Compose smoke before the six HIGH findings blocked the strict gate. The hosted history scan covered 42 commits and reported zero leaks.
- [Trivy baseline](https://github.com/H-a-r-s-h-k-u-m-a-r/AI-powered-Enterprise-Warehouse-Management-System/actions/runs/48935412317/job/150507422443) and [Trivy rerun](https://github.com/H-a-r-s-h-k-u-m-a-r/AI-powered-Enterprise-Warehouse-Management-System/actions/runs/48941581759/job/150532344531).
- Signed Edge training workflow on 12 December 2026. One end-to-end receiving-to-dispatch scenario passed in 1.4 minutes in a new loopback-only V79 cluster. See the verified planned shipment, executed Workbench result and populated synthetic forecast in the screenshots folder.
- Public readiness on 12 December 2026. ngrok and Caddy served the original HTTPS hostname after the isolated checkpoint restore. Signed reviewer login, logout and negative authorization checks passed. A fresh Edge context without a bypass header continued through the ngrok interstitial to the branded landing and documentation link. The natural Windows sign-in trigger was not observed.
- Original development protection on 12 December 2026. The post-test read-only V79 query had 19 protected table fingerprints and zero differences.

The submission preserves outcome summaries and reviewed synthetic material. Private runtime logs and database archives stay outside the package.
