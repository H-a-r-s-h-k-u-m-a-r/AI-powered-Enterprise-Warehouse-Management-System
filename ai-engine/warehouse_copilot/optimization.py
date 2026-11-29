"""Transparent estimates and bounded optimization over authorized feature rows."""

from math import sqrt
from statistics import fmean, median
from typing import Annotated
from datetime import date

from pydantic import AwareDatetime, BaseModel, ConfigDict, Field, model_validator

from .prediction import scores

Nonnegative = Annotated[float, Field(ge=0, le=1_000_000_000)]
PositiveRate = Annotated[float, Field(gt=0, le=1_000_000)]
Identifier = Annotated[str, Field(pattern=r"^[1-9][0-9]{0,18}$")]


class Input(BaseModel):
    model_config = ConfigDict(extra="forbid", allow_inf_nan=False)


class Workload(Input):
    orders: Nonnegative
    lines: Nonnegative
    units: Nonnegative
    tasks: Nonnegative
    replenishments: Nonnegative
    shortages: Nonnegative
    workers: int = Field(ge=1, le=100)
    units_per_hour: PositiveRate
    tasks_per_hour: PositiveRate


class WaveExample(Input):
    workload: Workload
    observed_at: AwareDatetime
    completed_at: AwareDatetime
    business_date: date
    completion_business_date: date

    @model_validator(mode="after")
    def ordered(self):
        if self.completed_at <= self.observed_at or self.completion_business_date < self.business_date:
            raise ValueError("Outcome must follow the feature observation")
        return self


class WaveTraining(Input):
    examples: list[WaveExample] = Field(max_length=500)
    cutoff: AwareDatetime


class RidgeArtifact(Input):
    means: list[float] = Field(min_length=9, max_length=9)
    scales: list[Annotated[float, Field(gt=0)]] = Field(min_length=9, max_length=9)
    weights: list[float] = Field(min_length=10, max_length=10)


class WaveInput(Input):
    workload: Workload
    available_minutes: float | None = Field(default=None, ge=-525600, le=525600)
    artifact: RidgeArtifact | None = None


class InventoryInput(Input):
    physical: Nonnegative
    available: Nonnegative
    reserved: Nonnegative
    held: Nonnegative
    receipts: Nonnegative
    forecast_demand: Nonnegative | None
    safety_stock: Nonnegative | None
    aging_units: Nonnegative
    replenishment_units: Nonnegative


class ShipmentInput(Input):
    available_minutes: float | None = Field(default=None, ge=-525600, le=525600)
    remaining_picks: Nonnegative | None
    remaining_packs: Nonnegative | None
    remaining_staging: Nonnegative | None
    verification: bool | None
    workers: int = Field(ge=1, le=100)
    tasks_per_hour: PositiveRate
    baseline_minutes: Nonnegative | None
    already_shipped: bool = False


class MonitorSeries(Input):
    metric: Annotated[str, Field(pattern=r"^[a-z][a-z0-9_]{0,47}$")]
    prior: list[Nonnegative | None] = Field(min_length=1, max_length=90)
    observed: Nonnegative | None


class MonitorInput(Input):
    metrics: list[MonitorSeries] = Field(min_length=1, max_length=12)


class Task(Input):
    id: Identifier
    zone: Identifier
    priority: int = Field(ge=1, le=999)
    minutes: float = Field(gt=0, le=10080)
    ready: bool
    assigned_to: Identifier | None = None


class Picker(Input):
    id: Identifier
    zones: list[Identifier] = Field(max_length=50)
    available_minutes: float = Field(gt=0, le=1440)


class LaborInput(Input):
    tasks: list[Task] = Field(min_length=1, max_length=100)
    pickers: list[Picker] = Field(min_length=1, max_length=20)

    @model_validator(mode="after")
    def distinct_entities(self):
        if len({task.id for task in self.tasks}) != len(self.tasks) or len({picker.id for picker in self.pickers}) != len(self.pickers):
            raise ValueError("Scenario entities must be distinct")
        return self


def capacity(workload):
    productive_minutes = 60 * max(workload.units / workload.units_per_hour, workload.tasks / workload.tasks_per_hour) / workload.workers
    return productive_minutes + 4 * workload.replenishments


def vector(workload: Workload):
    return [getattr(workload, name) for name in Workload.model_fields]


def project(artifact, workload):
    return max(0.0, artifact.weights[0] + sum(
        weight * (value - average) / scale
        for weight, value, average, scale in zip(artifact.weights[1:], vector(workload), artifact.means, artifact.scales)
    ))


def fit(rows):
    # Ridge regression on standardized features. The intercept is unpenalized.
    inputs = [vector(row.workload) for row in rows]
    dimensions = len(inputs[0])
    means = [fmean(column) for column in zip(*inputs)]
    scales = [sqrt(fmean((value - average) ** 2 for value in column)) or 1
              for average, column in zip(means, zip(*inputs))]
    features = [[1.0] + [(value - average) / scale for value, average, scale in zip(row, means, scales)]
                for row in inputs]
    outcomes = [(row.completed_at - row.observed_at).total_seconds() / 60 for row in rows]
    width = dimensions + 1
    equations = [[sum(row[i] * row[j] for row in features) + (2.0 if i == j and i > 0 else 0.0)
                  for j in range(width)] + [sum(values[i] * label for values, label in zip(features, outcomes))]
                 for i in range(width)]
    for i in range(width):
        pivot = max(range(i, width), key=lambda index: abs(equations[index][i]))
        equations[i], equations[pivot] = equations[pivot], equations[i]
        divisor = equations[i][i]
        equations[i] = [value / divisor for value in equations[i]]
        for j in range(width):
            if j != i:
                factor = equations[j][i]
                equations[j] = [value - factor * other for value, other in zip(equations[j], equations[i])]
    return RidgeArtifact(means=means, scales=scales, weights=[row[-1] for row in equations])


def train_wave(command: WaveTraining):
    rows = sorted(command.examples, key=lambda row: row.observed_at)
    if not rows or any(row.observed_at >= command.cutoff or row.completed_at > command.cutoff for row in rows):
        return {"status": "INSUFFICIENT_DATA", "reason": "OUTCOME_AFTER_CUTOFF"}
    if len(rows) < 45:
        return {"status": "INSUFFICIENT_DATA", "reason": "NEED_45_LABELED_WAVES"}

    # Hold out whole warehouse dates and embargo unfinished labels at each split.
    days = sorted({row.business_date for row in rows})
    if len(days) < 15:
        return {"status": "INSUFFICIENT_DATA", "reason": "NEED_15_DISTINCT_DATES"}
    validation_date, test_date = days[len(days) * 3 // 5], days[len(days) * 4 // 5]
    training = [row for row in rows if row.completion_business_date < validation_date]
    validation = [row for row in rows if validation_date <= row.business_date < test_date
                  and row.completion_business_date < test_date]
    testing = [row for row in rows if row.business_date >= test_date]
    if len(training) < 24 or len(validation) < 5 or len(testing) < 5:
        return {"status": "INSUFFICIENT_DATA", "reason": "TOO_FEW_NONOVERLAPPING_CASES"}
    artifact = fit(training)

    def measure(examples):
        actual = [(row.completed_at - row.observed_at).total_seconds() / 60 for row in examples]
        return {
            "WAVE_CAPACITY": scores(list(zip(actual, [capacity(row.workload) for row in examples]))),
            "WAVE_RIDGE": scores(list(zip(actual, [project(artifact, row.workload) for row in examples]))),
        }

    evaluation = measure(validation)
    qualifies = evaluation["WAVE_RIDGE"]["mae"] < evaluation["WAVE_CAPACITY"]["mae"]
    return {"status": "READY", "model": "WAVE_RIDGE", "revision": 1, "artifact": artifact.model_dump(),
            "training_rows": len(training), "validation_from": validation_date.isoformat(),
            "test_from": test_date.isoformat(), "validation": evaluation, "test": measure(testing),
            "validated": qualifies}


def wave(command: WaveInput):
    baseline = capacity(command.workload)
    estimate = project(command.artifact, command.workload) if command.artifact is not None else baseline
    return {"status": "READY", "kind": "TRAINED" if command.artifact is not None else "DETERMINISTIC",
            "model": "WAVE_RIDGE" if command.artifact is not None else "WAVE_CAPACITY",
            "minutes": estimate, "baseline_minutes": baseline,
            "deadline_risk": ("DEADLINE_MISSING" if command.available_minutes is None
                              else "AT_RISK" if estimate > command.available_minutes else "WITHIN_ESTIMATE"),
            "uncertainty": "POINT_ESTIMATE", "blocking_shortages": command.workload.shortages}


def inventory(command: InventoryInput):
    projected = (command.available + command.receipts - command.forecast_demand
                 if command.forecast_demand is not None else None)
    shortage = max(0, -projected) if projected is not None else None
    safety_gap = (max(0, command.safety_stock - projected)
                  if projected is not None and command.safety_stock is not None else None)
    return {"status": "READY" if shortage is not None else "INSUFFICIENT_DATA", "kind": "DETERMINISTIC",
            "projected_stock": projected, "shortage": shortage, "safety_gap": safety_gap,
            "stockout_risk": shortage is not None and shortage > 0, "aging_alert": command.aging_units > 0,
            "aging_units": command.aging_units, "recommended_review_quantity": (
                max(shortage, safety_gap or 0, command.replenishment_units) if shortage is not None else None),
            "expected_receipts_unconfirmed": command.receipts,
            "missing": [name for name in ("forecast_demand", "safety_stock") if getattr(command, name) is None]}


def shipment(command: ShipmentInput):
    if command.already_shipped:
        return {"status": "OBSERVED", "risk": "CONFIRMED_SHIPPED", "missing": []}
    missing = [name for name in ("available_minutes", "remaining_picks", "remaining_packs", "remaining_staging", "verification")
               if getattr(command, name) is None]
    observed = command.available_minutes is not None and command.available_minutes < 0
    if missing:
        return {"status": "OBSERVED" if observed else "INSUFFICIENT_DATA",
                "risk": "DEADLINE_PASSED" if observed else "UNKNOWN", "missing": missing}
    work_minutes = 60 * (command.remaining_picks + command.remaining_packs + command.remaining_staging) / (
        command.workers * command.tasks_per_hour)
    work_minutes += 15 if not command.verification else 0
    estimate = max(work_minutes, command.baseline_minutes or 0)
    return {"status": "OBSERVED" if observed else "READY", "kind": "DETERMINISTIC", "minutes": estimate,
            "risk": ("DEADLINE_PASSED" if observed else "PREDICTED_DELAY" if estimate > command.available_minutes
                     else "WITHIN_ESTIMATE"), "missing": [], "uncertainty": "ASSUMED_RATES_AND_REMAINING_WORK"}


def anomalies(command: MonitorInput):
    results = []
    for series in command.metrics:
        observed = series.observed
        prior = [value for value in series.prior if value is not None]
        result = {"metric": series.metric, "samples": len(prior), "observed": observed}
        if observed is None or len(prior) < 7:
            results.append({**result, "status": "INSUFFICIENT_DATA"})
            continue
        center = median(prior)
        spread = median(abs(value - center) for value in prior)
        noise_floor = .02 if series.metric == "job_failure_rate" else sqrt(max(center, 1))
        threshold = center + 3 * max(spread * 1.4826, noise_floor)
        results.append({**result, "median": center, "mad": spread, "threshold": threshold,
                        "status": "ANOMALY" if observed > threshold else "WITHIN_BASELINE"})
    return {"status": "READY", "results": results}


def distribute(command, balanced):
    pickers = sorted(command.pickers, key=lambda picker: int(picker.id))
    loads = {picker.id: 0.0 for picker in pickers}
    last_zones = {}
    assignments, exclusions = [], []
    pending = sorted(command.tasks, key=lambda task: (
        (task.priority, int(task.zone), -task.minutes, int(task.id)) if balanced else (int(task.id),)
    ))
    zones = {}
    for task in pending:
        if not task.ready:
            exclusions.append({"task": task.id, "reason": "DEPENDENCY_OR_RESERVATION"})
            continue
        eligible = [picker for picker in pickers if task.zone in picker.zones
                    and (task.assigned_to is None or task.assigned_to == picker.id)]
        feasible = [picker for picker in eligible if loads[picker.id] + task.minutes <= picker.available_minutes]
        if not feasible:
            exclusions.append({"task": task.id, "reason": "CAPACITY" if eligible else "NO_ELIGIBLE_PICKER"})
            continue
        picker = min(feasible, key=lambda person: ((loads[person.id] + task.minutes) / person.available_minutes,
                                                   last_zones.get(person.id) not in (None, task.zone), int(person.id))
                     ) if balanced else feasible[0]
        loads[picker.id] += task.minutes
        last_zones[picker.id] = task.zone
        zones[task.zone] = zones.get(task.zone, 0) + task.minutes
        assignments.append({"task": task.id, "picker": picker.id, "zone": task.zone, "minutes": task.minutes})
    return {"assignments": assignments, "exclusions": exclusions, "loads": loads, "zone_minutes": zones,
            "makespan_minutes": max(loads.values()), "labor_hours": sum(loads.values()) / 60}


def optimize(command: LaborInput):
    baseline = distribute(command, False)
    balanced = distribute(command, True)
    def objective(candidate):
        return (len(candidate["exclusions"]), candidate["makespan_minutes"])
    selected = min((baseline, balanced), key=objective)
    failed = any(row["reason"] != "DEPENDENCY_OR_RESERVATION" for row in selected["exclusions"])
    return {"status": "INFEASIBLE" if failed or not selected["assignments"] else
            "PARTIAL" if selected["exclusions"] else "FEASIBLE",
            "recommendations": [] if failed else selected["assignments"], "exclusions": selected["exclusions"],
            "baseline_exclusions": len(baseline["exclusions"]), "baseline_makespan_minutes": baseline["makespan_minutes"],
            "makespan_minutes": selected["makespan_minutes"], "labor_hours": selected["labor_hours"],
            "zone_minutes": selected["zone_minutes"], "loads": selected["loads"],
            "criteria": "MINIMIZE_UNASSIGNED_THEN_PEAK_MINUTES"}
