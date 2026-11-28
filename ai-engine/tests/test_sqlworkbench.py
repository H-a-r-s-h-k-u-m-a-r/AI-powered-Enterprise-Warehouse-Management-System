import json

import httpx
import pytest
from fastapi.testclient import TestClient

from warehouse_copilot.service import FLASH_LITE, Gemini, create_app
from warehouse_copilot.sqlworkbench import UnsupportedSql, parse_select


SECRET = "warehouse-diagnostics-fixture-secret-safe"
HEADERS = {"Authorization": "Bearer " + SECRET}


def test_postgres_plan_with_bound_filters_and_ordering():
    plan = parse_select(
        "SELECT id, status FROM diagnostics.job_executions "
        "WHERE id >= :min_id AND status = :status ORDER BY id DESC LIMIT 12"
    )
    assert plan.columns == ["id", "status"]
    assert plan.relation == "job_executions"
    assert plan.filters[0].model_dump() == {"column": "id", "operation": "GTE", "parameter": "min_id"}
    assert plan.filters[1].column == "status"
    assert plan.order[0].descending
    assert plan.limit == 12
    assert parse_select("SELECT COUNT(*) FROM diagnostics.shipment_progress").count


@pytest.mark.parametrize("sql", [
    "INSERT INTO diagnostics.job_executions VALUES (1)",
    "UPDATE diagnostics.job_executions SET status = 'FAILED'",
    "DELETE FROM diagnostics.job_executions",
    "MERGE INTO diagnostics.job_executions USING diagnostics.job_executions ON true WHEN MATCHED THEN DO NOTHING",
    "CREATE TABLE example (id int)",
    "SELECT id FROM diagnostics.job_executions; SELECT id FROM diagnostics.job_executions",
    "WITH updated AS (DELETE FROM diagnostics.job_executions RETURNING id) SELECT id FROM updated",
    "SELECT id INTO example FROM diagnostics.job_executions",
    "SELECT id FROM diagnostics.job_executions FOR UPDATE",
    "COPY diagnostics.job_executions TO STDOUT",
    "CALL diagnostics.example()",
    "DO $$ BEGIN NULL; END $$",
    "BEGIN",
    "SET search_path = diagnostics",
    "SELECT pg_sleep(1) FROM diagnostics.job_executions",
    "SELECT oid FROM pg_catalog.pg_class",
    "SELECT id FROM scheduler.job_execution",
    "SELECT * FROM diagnostics.job_executions",
    "SELECT id FROM diagnostics.job_executions WHERE status = 'FAILED'",
    "SELECT id FROM diagnostics.job_executions WHERE id = :id OR id > :id",
    "SELECT id FROM diagnostics.job_executions WHERE id IN (SELECT id FROM diagnostics.job_executions)",
    "SELECT a.id FROM diagnostics.job_executions a JOIN diagnostics.job_executions b ON a.id=b.id",
    "WITH RECURSIVE nested AS (SELECT id FROM diagnostics.job_executions) SELECT id FROM nested",
    "SELECT id FROM diagnostics.job_executions LIMIT 51",
    "SELECT id FROM diagnostics.job_executions LIMIT 10 OFFSET 1",
    "SELECT id FROM diagnostics.job_executions ORDER BY id NULLS FIRST",
    "SELECT id FROM diagnostics.job_executions -- comment",
    "SELECT id FROM diagnostics.job_executions WHERE id=:a AND id=:b AND id=:c AND id=:d AND id=:e",
])
def test_refuses_unsupported_sql(sql):
    with pytest.raises(UnsupportedSql):
        parse_select(sql)


def test_authenticated_engine_proposal_uses_structured_metadata():
    def response(request):
        data = json.loads(request.content)
        prompt = json.loads(data["contents"][0]["parts"][0]["text"])
        assert prompt["question"] == "show failed jobs"
        assert prompt["relations"][0]["columns"] == ["id", "status"]
        assert "diagnostics.job_executions" in data["systemInstruction"]["parts"][0]["text"]
        assert "WHERE status = :value" in data["systemInstruction"]["parts"][0]["text"]
        draft = {"sql": "SELECT id FROM diagnostics.job_executions WHERE status = :value LIMIT 10",
                 "interpretation": "Show failed jobs", "explanation": "Read the current projection", "assumptions": []}
        return httpx.Response(200, json={"candidates": [{"content": {"parts": [{"text": json.dumps(draft)}]}}]})

    provider = Gemini("synthetic-test-key", FLASH_LITE, httpx.MockTransport(response))
    with TestClient(create_app(SECRET, provider)) as client:
        assert client.post("/internal/sql/validate", json={"sql": "SELECT 1"}).status_code == 401
        proposal = client.post("/internal/sql/propose", headers=HEADERS, json={
            "question": "show failed jobs", "relations": [{"name": "job_executions", "columns": ["id", "status"],
                                                          "description": "Job lifecycle evidence"}], "parameter": "value", "filter_column": "status"
        })
        assert proposal.status_code == 200
        validation = client.post("/internal/sql/validate", headers=HEADERS, json={"sql": proposal.json()["draft"]["sql"]})
        assert validation.json()["relation"] == "job_executions"
