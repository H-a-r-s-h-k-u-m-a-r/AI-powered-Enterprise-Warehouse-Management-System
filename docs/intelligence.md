# AI Intelligence

The AI Intelligence workspace uses the existing Keycloak session and warehouse picker. Spring captures scoped feature snapshots and sends bounded, typed inputs to the existing FastAPI engine over loopback. PostgreSQL retains the dataset, model and result provenance. The Python process receives feature values through the internal gateway and has no database login. Predictive outputs are advisory. An operator can open a separate support incident without changing inventory, assigning tasks, confirming shipments or invoking recovery.

## Datasets and feature definitions

| Source or series | Measurement and time cut |
| --- | --- |
| Synthetic history | Per-date seed composed from the selected seed and ISO date. One to 366 closed dates per capture. Three labeled wave examples per day. Weekday and holiday-season effects, congestion, shortages, delayed shipments, failed jobs and integration anomalies are explicit assumptions. Synthetic records live only under prediction. |
| Warehouse demand | Count of original order creation events by warehouse-local date. The series measures gross authored demand, including drafts. |
| Item demand | Original ordered base quantities from line creation audit snapshots, matched to the original order event, item and correlation. Later edits, cancellations and splits do not retroactively revise captured quantities. |
| Inbound, inventory and outbound execution | Immutable event counts for completed receipts, inventory movement, orders, wave planning and release, shortage, completed replenishment, pick tasks, packing scans, staging, shipments and dispatch. Inventory snapshot position counts use the latest snapshot recorded that day. Position counts avoid summing mixed units. |
| Console and Integrator | Terminal attempt duration and failure rate, first-start queue wait, failed and retried message attempts, time to acknowledged delivery, delivery attempts, and persisted failed worker heartbeat checks. Backlogs use original enqueue and first successful attempt to reconstruct the number awaiting an initial successful outcome. Reopening an already successful record is outside that historical backlog definition. |
| Operational wave training | Initial release-time demand, allocations, pick tasks, shortages and replenishment requirements, linked by release and correlation. A completed label requires all initial pick tasks to have a recorded completion before the extraction cutoff. The estimate describes initial pick completion. It excludes later corrections and travel-distance estimates. |

The capture pins the warehouse policy time zone and revision, observation timestamp, feature revision, date range, provenance and SHA-256 fingerprint. The extraction includes only closed business dates and data available at the captured cutoff. Operational rows before known coverage and snapshots without measured history retain null values. A covered day with no relevant event can have zero counts. Late-arriving or corrected source data requires a new dataset capture. Features that rely on a latest snapshot carry the scope and summarization context.

## Methods and evaluation

- Demand uses a last-value baseline, seasonal naive and a seasonal-position mean over up to six past seasons. Seven-day seasonality gives a weekday effect. The user can choose a 2–31-day season and a 1–31-day forecast. Candidate selection uses validation MAE at the same rolling one-day evaluation dates. Chronological train, validation and held-out test partitions use 60%, 20% and 20% of the reading window. Each evaluation date uses only its earlier values. Reported MAE, RMSE and WAPE include both baselines. A zero observed total leaves WAPE unavailable. The empirical absolute-residual interval is for the first forecast day and needs at least 20 validation residuals. Held-out coverage is reported when available.
- Inventory coverage subtracts scoped projected demand from currently allocatable stock plus expected open-PO quantities. Current physical stock, reservations, holds, receipt expectations, aging threshold, item warehouse minimum and scoped replenishment requirements are included as evidence. The shortage and safety-stock gap are deterministic. Expected receipts can arrive late. The aggregate horizon can miss a temporary shortage within the horizon. An explicit user scenario assumption is labeled separately from a stored operational forecast. Synthetic forecasts cannot feed an operational item assessment.
- Wave capacity uses the larger of unit time and task time given available workers, plus four minutes per replenishment dependency. The planned order deadline uses the end of the earliest linked late-ship business date. Ridge regression uses standardized release-time features and a fixed penalty of 2.0. Whole local dates form the chronological partitions and labels unfinished at a split are embargoed. At least 45 labeled waves are required, with at least 24 train and five observations in each evaluation split. The local validation MAE gate must beat the capacity baseline before model review. Operational training uses documented capacity assumptions where staffing history is absent. Serving an active model requires a compatible capacity scenario. The capacity estimate remains available if an approved model or the engine is unavailable.
- Shipment risk combines remaining pick, pack and stage evidence with verification and the requested capacity scenario. The terminal milestone is shipment confirmation. The shipment window supplies the deadline. A passed deadline is an observed delay. Future risk is an estimate. The historical floor uses the median of up to 100 prior confirmed shipments when at least five are available. Missing remaining-work or verification evidence is explicit. It never substitutes a successful verification result.
- System monitoring compares the most recent closed daily observation to a bounded 7–90-day window. The high-side threshold is the rolling median plus three times the larger of scaled median absolute deviation or a metric-specific noise floor. Ranges, sample size, threshold and observed values are visible. At least seven prior observed samples are needed. A statistical signal is an investigation lead.
- Labor uses current ready pick tasks, inventory reservations and valid predecessor statuses. It holds existing task assignments and uses actual source zones and eligible signed operators with explicit capacity assumptions. Baseline allocation chooses the first eligible picker with sufficient minutes. The comparison sorts by task priority and zone and chooses the feasible picker with the lowest projected capacity utilization. It reports unassigned tasks, peak estimated minutes, zone workloads and labor hours. It chooses the result with fewer exclusions and then smaller peak minutes. The bounded heuristic can miss a globally feasible assignment and does not estimate physical travel distance. Infeasible workloads do not provide task assignment recommendations.

Synthetic measurements are useful for reproducibility, split correctness and baseline comparison. They do not establish production accuracy. Operational order volume and quantities are separate measurement units. The warehouse can inspect model availability, latency, missing-feature counts and reported actual errors. Held-out comparisons for degradation need 20 comparable operational outcomes, and wave feature mean comparisons need 20 observations in each adjacent 14-day window. Both comparisons use a 25% review threshold. Actuals entered through the workspace are operator-reported. Differences are review signals without automatic retraining.

### Dependency evaluation

- NumPy supplies numerical array operations and scales larger bounded computations. Current daily transforms and the ten-column ridge system fit the standard library implementation. [NumPy guide](https://numpy.org/doc/stable/user/whatisnumpy)
- Pandas supports tabular and missing-value operations. Scoped PostgreSQL projections and short typed arrays already supply the data shape. [Pandas scaling guide](https://pandas.pydata.org/docs/user_guide/scale.html)
- Scikit-learn supports chronological time-series splitting and would be a candidate for a larger held-out study, including Isolation Forest for multivariate anomalies. The present comparison uses auditable chronological partitions and rolling thresholds. [TimeSeriesSplit reference](https://scikit-learn.org/stable/modules/generated/sklearn.model_selection.TimeSeriesSplit.html)
- Statsmodels supports state-space forecasting and is a candidate when longer comparable warehouse histories exist. [Statsmodels forecasting notes](https://www.statsmodels.org/stable/examples/notebooks/generated/statespace_forecasting.html)
- OR-Tools CP-SAT supports stricter capacity and assignment optimization with suitable measured constraint data. Initial scenarios contain up to 100 tasks and 20 pickers and use the deterministic comparison above. [OR-Tools CP-SAT guide](https://developers.google.com/optimization/cp/cp_solver)

## Model lifecycle, scope and provider

V65 adds immutable datasets, features, algorithm registry, evaluations, predictions, forecast observations, scenarios and feedback. V66 adds trained candidate artifacts, state transitions, serving observations, actual outcome evidence and incident linkage. V67 adds registered Copilot reads. All persisted business evidence has composite tenant and warehouse relationships where it references a scoped record. The runtime app can append evidence and lifecycle history. The model registry is migration-owned.

A wave training run creates a candidate with a locally generated numeric JSON ridge artifact and canonical checksum. Authorized model managers can validate a qualified candidate, approve it, activate a compatible operational candidate and retire it. At most one active operational version per warehouse and family is allowed. The runtime checks the stored checksum, lifecycle state, age and capacity compatibility before serving. Synthetic candidates can be reviewed and retired. The gateway accepts no artifact uploads or executable serialization.

Every call uses the selected warehouse's predictive grants and the applicable current domain grants. The Python engine accepts bounded feature sets and fixed operations. Provider failures return a status or an explicitly labeled local calculation. Serving a deterministic estimate requires no external model. Gemini explanations are optional and require the existing warehouse provider opt-in. Gemini selects one permitted caveat from fixed labels. Spring attaches the original stored metrics, point estimates and uncertainty. Neither raw warehouse history nor prediction values are sent to the external model.

A prediction can open a standard Phase 15 incident through the existing support permissions. The link preserves the immutable prediction and model reference. The incident still needs signed investigation, source evidence and separate closure verification. Phase 16 recovery still requires its own current and explicit approval. Prediction evidence never becomes a registry execution command.

## API and navigation

Base path: /api/v1/prediction/tenants/{tenant}/warehouses/{warehouse}.

| Resource | Operation |
| --- | --- |
| GET /api/v1/prediction/warehouses | Warehouse selection |
| GET, POST /datasets and GET /datasets/{id} | List, capture and inspect dated feature snapshots |
| POST /datasets/{id}/forecast | Select series, daily horizon and season |
| POST /datasets/{id}/train-wave | Fit an evaluated wave candidate |
| GET /datasets/{id}/runs and GET /runs/{id} | Training configuration and separate validation and test metrics |
| GET /model-catalog, /models and /models/{id} | Immutable definitions and scoped model review history |
| POST /models/{id}/decision | Conditional lifecycle transition with current If-Match, state and reason |
| POST /inventory, /waves/{id}, /shipments/{id}, /anomalies | Calculate and persist evidence-backed assessments |
| GET /labor-options, GET and POST /scenarios, GET /scenarios/{id} | Select real pickers and zones, compare and review workload scenarios |
| GET /results and /results/{id} | Prediction history, points, features and evidence |
| POST /results/{id}/feedback, /explain and /incident | Record an outcome, explain evidence, or open an authorized incident |
| GET /monitoring and /limitations | Availability, latency, error, feature changes and limits |

AI_INTELLIGENCE uses /intelligence with tenant, warehouse and optional record. INTELLIGENCE_LABOR and INTELLIGENCE_MODELS open the corresponding route. Copilot reads forecast, inventory risk, wave estimate, shipping risk, system anomalies and workload comparison results, and model limitations. Results populate the React workspace from real endpoints. See the development ledger for verification and remaining operational limits.
