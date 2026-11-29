"""Bounded daily forecasting and synthetic training data for the local engine."""

from datetime import date, datetime, time, timedelta, timezone
from math import ceil, sqrt
from random import Random
from statistics import fmean
from typing import Literal

from pydantic import BaseModel, ConfigDict, Field, model_validator


class ForecastInput(BaseModel):
    model_config = ConfigDict(extra="forbid", allow_inf_nan=False)
    first_date: date
    values: list[float | None] = Field(min_length=1, max_length=366)
    horizon: int = Field(ge=1, le=31)
    season: int = Field(ge=2, le=31)
    series: Literal["ORDER_VOLUME", "ITEM_DEMAND"]

    @model_validator(mode="after")
    def sensible_values(self):
        if any(value is not None and not 0 <= value <= 10**12 for value in self.values):
            raise ValueError("Demand must be finite and nonnegative")
        return self


class SyntheticInput(BaseModel):
    model_config = ConfigDict(extra="forbid")
    days: int = Field(ge=1, le=366)
    seed: int = Field(ge=0, le=2**31 - 1)
    first_date: date


Caveat = Literal["SYNTHETIC_DATA", "ASSUMED_CAPACITY", "ONE_DAY_INTERVAL", "MISSING_INPUTS", "REVIEW_ONLY"]


class ExplanationInput(BaseModel):
    model_config = ConfigDict(extra="forbid")
    metric: Literal["DAILY_FORECAST", "INVENTORY_RISK", "WAVE_ESTIMATE", "SHIPMENT_RISK", "SYSTEM_ANOMALIES"]
    caveats: list[Caveat] = Field(min_length=1, max_length=5)


class Explanation(BaseModel):
    model_config = ConfigDict(extra="forbid")
    primary_caveat: Caveat


EXPLANATION_PROMPT = (
    "Identify the most relevant limitation for an operator reading the prediction. "
    "Return exactly one primary_caveat copied from the supplied caveats. "
    "Do not generate prose, prediction numbers, features, actions, confidence intervals, or metrics. "
    "Prefer SYNTHETIC_DATA whenever that caveat is present."
)


def validate_explanation(item, explanation):
    if explanation.primary_caveat not in item.caveats:
        raise ValueError("An explanation must reference provided evidence")
    return explanation


MODELS = ("NAIVE", "SEASONAL_NAIVE", "SEASONAL_MEAN")
MODEL_REVISION = 1
GENERATOR_REVISION = 1


def estimate(model, past, season):
    if model == "NAIVE":
        return past[-1]
    if len(past) < season:
        return None
    if model == "SEASONAL_NAIVE":
        return past[-season]
    matched = [value for value in past[-season::-season][:6] if value is not None]
    return fmean(matched) if len(matched) >= 2 else None


def scores(pairs):
    if not pairs:
        return None
    absolute = [abs(actual - expected) for actual, expected in pairs]
    scale = sum(actual for actual, _ in pairs)
    return {
        "observations": len(pairs),
        "mae": fmean(absolute),
        "rmse": sqrt(fmean(error * error for error in absolute)),
        "wape": sum(absolute) / scale if scale else None,
    }


def forecast(command: ForecastInput):
    values, season = command.values, command.season
    length = len(values)
    train_end = length * 3 // 5
    validation_end = length * 4 // 5
    observed = sum(value is not None for value in values)
    if train_end < season * 2 or observed < ceil(length * .85):
        return {"status": "INSUFFICIENT_DATA", "reason": "HISTORY_OR_COVERAGE", "observations": observed}

    # Every comparison uses the same dates so missing values cannot favor a model.
    validation = {model: [] for model in MODELS}
    test = {model: [] for model in MODELS}
    for index in range(train_end, length):
        observed_value = values[index]
        if observed_value is None:
            continue
        past = values[:index]
        estimates = [estimate(model, past, season) for model in MODELS]
        if any(expected is None for expected in estimates):
            continue
        split = validation if index < validation_end else test
        for model, expected in zip(MODELS, estimates):
            split[model].append((observed_value, expected))
    if len(validation["NAIVE"]) < 5 or len(test["NAIVE"]) < 5 or values[-1] is None:
        return {"status": "INSUFFICIENT_DATA", "reason": "GAPS_IN_RECENT_HISTORY", "observations": observed}

    validation_metrics = {model: scores(validation[model]) for model in MODELS}
    selected = min(MODELS, key=lambda name: validation_metrics[name]["mae"])
    test_metrics = {model: scores(test[model]) for model in MODELS}

    residuals = sorted(abs(actual - expected) for actual, expected in validation[selected])
    rank = ceil((len(residuals) + 1) * 0.9)
    radius = residuals[rank - 1] if 20 <= len(residuals) and rank <= len(residuals) else None
    history = values.copy()
    points = []
    for lead in range(1, command.horizon + 1):
        prediction = estimate(selected, history, season)
        if prediction is None:
            return {"status": "INSUFFICIENT_DATA", "reason": "GAPS_IN_FORECAST_LAGS", "observations": observed}
        history.append(prediction)
        bound = radius if lead == 1 else None
        points.append({
            "date": (command.first_date + timedelta(days=length - 1 + lead)).isoformat(),
            "value": prediction,
            "lower": max(0.0, prediction - bound) if bound is not None else None,
            "upper": prediction + bound if bound is not None else None,
        })

    return {
        "status": "READY", "model": selected, "revision": MODEL_REVISION, "points": points,
        "validation": validation_metrics, "test": test_metrics, "observations": observed,
        "interval": "EMPIRICAL_90_ONE_DAY" if radius is not None else None,
        "interval_test_coverage": (
            fmean(abs(actual - expected) <= radius for actual, expected in test[selected])
            if radius is not None else None
        ),
        "train_through": (command.first_date + timedelta(days=train_end - 1)).isoformat(),
        "validation_through": (command.first_date + timedelta(days=validation_end - 1)).isoformat(),
        "test_through": (command.first_date + timedelta(days=length - 1)).isoformat(),
    }


def synthetic(command: SyntheticInput):
    rows = []
    for index in range(command.days):
        business_date = command.first_date + timedelta(days=index)
        random = Random(f"{command.seed}:{business_date.isoformat()}")
        peak = business_date.month in (11, 12)
        congestion = random.randrange(12) == 0
        interruption = random.randrange(17) == 0
        orders = max(0, (95 if business_date.weekday() < 5 else 43) + (32 if peak else 0) + random.randint(-15, 15))
        shortage = max(0, orders - random.randint(85, 150))
        shipments = max(0, orders - (19 if congestion else 0) - min(shortage, 8))
        rows.append({
            "date": business_date.isoformat(), "order_volume": orders,
            "item_demand": sum(random.randint(0, 3) for _ in range(orders)),
            "receipts": random.randint(32, 80), "inventory_movements": orders * 2,
            "inventory_on_hand": max(0, 340 - shortage * 2 + random.randint(-15, 15)),
            "wave_plans": ceil(orders / 22), "wave_releases": max(0, ceil(orders / 22) - (1 if congestion else 0)),
            "shortage_lines": shortage, "replenishments": ceil(shortage / 3),
            "pick_tasks": orders * 2, "cartons_packed": orders, "cartons_staged": shipments,
            "shipments": shipments, "dispatches": shipments, "delayed_shipments": orders - shipments,
            "jobs_failed": int(interruption), "integration_failures": random.randint(2, 5) if interruption else 0,
            "delivery_attempts": shipments + random.randint(0, 4),
            "wave_examples": synthetic_waves(business_date, congestion, random),
        })
    return {"revision": GENERATOR_REVISION, "rows": rows}


def synthetic_waves(day, congestion, random):
    result = []
    for hour in (7, 11, 15):
        workers = random.randint(2, 8)
        orders = random.randint(8, 44)
        lines = orders + random.randint(8, 54)
        units = lines + random.randint(2, 260)
        replenishments = random.randint(0, 8)
        shortages = int(congestion) * random.randint(2, 8)
        tasks = lines + replenishments
        duration = 12 + units * .22 + tasks * .35 + replenishments * 5 + shortages * 3 - workers * 1.5 + random.gauss(0, 5)
        start = datetime.combine(day, time(hour), timezone.utc)
        completed = start + timedelta(minutes=max(10, duration))
        result.append({
            "workload": {"orders": orders, "lines": lines, "units": units, "tasks": tasks,
                         "replenishments": replenishments, "shortages": shortages, "workers": workers,
                         "units_per_hour": 45, "tasks_per_hour": 28},
            "observed_at": start.isoformat(), "completed_at": completed.isoformat(),
            "business_date": day.isoformat(), "completion_business_date": completed.date().isoformat(),
        })
    return result
