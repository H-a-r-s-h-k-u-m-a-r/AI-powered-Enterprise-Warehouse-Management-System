from datetime import date, datetime, timezone

import httpx
import pytest
from fastapi.testclient import TestClient

from warehouse_copilot import optimization as ops, prediction as model
from warehouse_copilot.contracts import PlanInput, Route, Tool
from warehouse_copilot.routing import classify
from warehouse_copilot.service import FLASH_LITE, Gemini, create_app

FIRST = date(2025, 7, 1)
TOKEN = "local-synthetic-prediction-regression-token"


def test_reproducible_synthetic_history_across_chunks():
    dataset = model.synthetic(model.SyntheticInput(days=120, seed=406, first_date=FIRST))["rows"]
    portion = model.synthetic(model.SyntheticInput(days=5, seed=406, first_date=date(2025, 7, 25)))["rows"]
    assert dataset[24:29] == portion
    assert len(dataset) == 120 and sum(len(row["wave_examples"]) for row in dataset) == 360
    assert sum(row["jobs_failed"] for row in dataset) > 0
    assert any(row["shortage_lines"] for row in dataset)
    assert {row["order_volume"] for row in dataset[:7]} != {row["order_volume"] for row in dataset[-7:]}


def test_chronological_selection_cannot_see_held_out_demand():
    values = [12, 7, 3, 15, 20, 1, 4] * 18
    first = model.forecast(model.ForecastInput(first_date=FIRST, values=values, horizon=7, season=7, series="ORDER_VOLUME"))
    altered = model.forecast(model.ForecastInput(first_date=FIRST, values=values[:100] + [500] * 26,
                                                horizon=7, season=7, series="ORDER_VOLUME"))
    assert first["model"] == altered["model"] == "SEASONAL_NAIVE"
    assert first["validation"] == altered["validation"]
    assert first["test"]["SEASONAL_NAIVE"]["mae"] == 0
    assert first["test"]["NAIVE"]["mae"] > 0
    assert first["test"]["SEASONAL_NAIVE"]["rmse"] == 0
    assert first["points"][0]["lower"] == first["points"][0]["value"]
    assert all(point["lower"] is None for point in first["points"][1:])


def test_zero_is_observed_and_positive_error_is_defined_with_zero_scale():
    zeros = model.forecast(model.ForecastInput(first_date=FIRST, values=[0.0] * 120, horizon=2, season=7, series="ITEM_DEMAND"))
    missing = model.forecast(model.ForecastInput(first_date=FIRST, values=[None] * 120, horizon=2, season=7, series="ITEM_DEMAND"))
    assert zeros["points"][0]["value"] == 0 and zeros["test"]["NAIVE"]["wape"] is None
    assert missing == {"status": "INSUFFICIENT_DATA", "reason": "HISTORY_OR_COVERAGE", "observations": 0}


def test_known_inventory_units_and_nullable_safety_stock():
    report = ops.inventory(ops.InventoryInput(physical=24, available=10, reserved=9, held=5,
        receipts=2, forecast_demand=18, safety_stock=4, aging_units=8, replenishment_units=3))
    assert report["projected_stock"] == -6 and report["shortage"] == 6 and report["safety_gap"] == 10
    assert report["recommended_review_quantity"] == 10 and report["aging_alert"]


def test_wave_holdout_and_capacity_fallback():
    rows = model.synthetic(model.SyntheticInput(days=45, seed=406, first_date=FIRST))["rows"]
    examples = [example for row in rows for example in row["wave_examples"]]
    cutoff = datetime(2025, 9, 1, tzinfo=timezone.utc)
    report = ops.train_wave(ops.WaveTraining.model_validate({"cutoff": cutoff, "examples": examples}))
    under = ops.train_wave(ops.WaveTraining.model_validate({"cutoff": "2025-07-02T00:00:00Z", "examples": examples}))
    assert report["status"] == "READY" and report["test"]["WAVE_RIDGE"]["observations"] == 27
    assert under["reason"] == "OUTCOME_AFTER_CUTOFF"
    sample = ops.WaveExample.model_validate(examples[0]).workload
    baseline = ops.wave(ops.WaveInput(workload=sample, available_minutes=1))
    expected = 60 * max(sample.units / 45, sample.tasks / 28) / sample.workers + sample.replenishments * 4
    assert baseline["minutes"] == baseline["baseline_minutes"] == expected
    assert baseline["deadline_risk"] == "AT_RISK"
    fitted = ops.wave(ops.WaveInput(workload=sample, artifact=ops.RidgeArtifact.model_validate(report["artifact"])))
    assert fitted["kind"] == "TRAINED"


def test_shipment_observed_and_predicted_lateness():
    inputs = dict(remaining_picks=5, remaining_packs=2, remaining_staging=1, verification=False,
                  workers=2, tasks_per_hour=30, baseline_minutes=5)
    predicted = ops.shipment(ops.ShipmentInput(available_minutes=14, **inputs))
    observed = ops.shipment(ops.ShipmentInput(available_minutes=-1, **inputs))
    insufficient = ops.shipment(ops.ShipmentInput(available_minutes=40, **{**inputs, "verification": None}))
    assert predicted["minutes"] == 23 and predicted["risk"] == "PREDICTED_DELAY"
    assert observed["status"] == "OBSERVED" and observed["risk"] == "DEADLINE_PASSED"
    assert insufficient["status"] == "INSUFFICIENT_DATA" and "verification" in insufficient["missing"]


def test_rolling_job_duration_and_backlog_use_independent_thresholds():
    results = ops.anomalies(ops.MonitorInput(metrics=[
        ops.MonitorSeries(metric="job_duration_seconds", prior=[4] * 10, observed=11),
        ops.MonitorSeries(metric="integration_backlog", prior=[0] * 10, observed=4),
        ops.MonitorSeries(metric="heartbeat_failures", prior=[None] * 12, observed=0),
    ]))["results"]
    assert [(r["status"], r.get("threshold")) for r in results] == [
        ("ANOMALY", 10), ("ANOMALY", 3), ("INSUFFICIENT_DATA", None)
    ]


def test_optimization_balances_or_reports_infeasible_without_work_assignments():
    tasks = [ops.Task(id=str(id), zone="12", priority=1, minutes=10, ready=True) for id in range(1, 5)]
    pickers = [ops.Picker(id=str(id), zones=["12"], available_minutes=45) for id in (7, 8)]
    result = ops.optimize(ops.LaborInput(tasks=tasks, pickers=pickers))
    assert result["makespan_minutes"] == 20 and result["baseline_makespan_minutes"] == 40
    assert result["status"] == "FEASIBLE" and len(result["recommendations"]) == 4
    impossible = ops.optimize(ops.LaborInput(tasks=tasks, pickers=[ops.Picker(id="7", zones=["9"], available_minutes=45)]))
    assert impossible["status"] == "INFEASIBLE" and impossible["recommendations"] == []
    blocked = tasks[0].model_copy(update={"ready": False})
    remaining = ops.optimize(ops.LaborInput(tasks=[blocked, *tasks[1:]], pickers=pickers))
    assert remaining["status"] == "PARTIAL" and all(row["task"] != "1" for row in remaining["recommendations"])


@pytest.mark.parametrize("text,code", [
    ('{"primary_caveat":"SYNTHETIC_DATA"}', 200),
    ('{"primary_caveat":"ASSUMED_CAPACITY"}', 502),
    ('{"primary_caveat":"SYNTHETIC_DATA","forecast":500}', 502),
])
def test_provider_returns_only_a_grounded_caveat(text, code):
    provider = Gemini("synthetic-test-value", FLASH_LITE, httpx.MockTransport(
        lambda _: httpx.Response(200, json={"candidates": [{"content": {"parts": [{"text": text}]}}]})))
    with TestClient(create_app(TOKEN, provider)) as client:
        response = client.post("/internal/prediction/explain", headers={"Authorization": "Bearer " + TOKEN},
                               json={"metric": "DAILY_FORECAST", "caveats": ["SYNTHETIC_DATA", "REVIEW_ONLY"]})
    assert response.status_code == code


def test_typed_engine_auth_and_input_bounds():
    with TestClient(create_app(TOKEN)) as client:
        path = "/internal/prediction/forecast"
        assert client.post(path, json={}).status_code == 401
        headers = {"Authorization": "Bearer " + TOKEN}
        assert client.post(path, headers=headers, json={"shell": "synthetic"}).status_code == 422
        assert client.post(path, headers=headers, content="0" * 32769).status_code == 413


def test_intelligence_copilot_uses_registered_reads_and_refuses_actions():
    cases = {
        "Demand forecast #42": Tool.DEMAND_FORECASTS,
        "Explain inventory shortage risk": Tool.INVENTORY_RISKS,
        "Wave completion estimate #14": Tool.WAVE_ESTIMATES,
        "Shipment delay risk": Tool.SHIPMENT_RISKS,
        "Operational anomalies": Tool.OPERATIONAL_ANOMALIES,
        "Compare optimization scenarios": Tool.OPTIMIZATION_SCENARIOS,
        "Explain model limitations": Tool.MODEL_LIMITATIONS,
    }
    for message, tool in cases.items():
        plan = classify(PlanInput(message=message))
        assert plan.tool.tool is tool and plan.proposal is None
    assert classify(PlanInput(message="Open AI Intelligence")).navigation.route is Route.AI_INTELLIGENCE
    assert classify(PlanInput(message="Activate predictive model #21")).intent == "REFUSE"
