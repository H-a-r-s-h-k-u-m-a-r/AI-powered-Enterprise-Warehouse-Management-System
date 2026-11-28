# WarehouseOS Copilot intent service

Use the Python 3.12 virtual environment alongside the existing Java 21, PostgreSQL and Keycloak services. The intent service runs as one local process with no database or Keycloak credentials. Spring owns warehouse authorization, retrieval and audit.

From the repository root in PowerShell, set the internal bearer before launching Spring in the same environment or a child process. Enter the same value in the intent service environment. Keep it in a process environment or the ignored local configuration.

```powershell
$env:WAREHOUSE_COPILOT_INTERNAL_TOKEN = [guid]::NewGuid().ToString('N') + [guid]::NewGuid().ToString('N')
$env:WAREHOUSE_COPILOT_ENGINE_PORT = '8093'
Set-Location ai-engine
py -3.12 -m venv .venv
& .\.venv\Scripts\python.exe -m pip install -r requirements.lock
& .\.venv\Scripts\python.exe -m pip check
& .\.venv\Scripts\python.exe -m pytest -q
& .\.venv\Scripts\python.exe -m uvicorn warehouse_copilot.service:app_factory --factory --host 127.0.0.1 --port $env:WAREHOUSE_COPILOT_ENGINE_PORT --no-access-log
```

`requirements.lock` pins runtime and test dependencies together. The two input files identify the direct dependencies. Use an authenticated GET to `http://127.0.0.1:8093/internal/health` to confirm the engine and prompt version.

The default engine uses local rules. Its optional Gemini adapter requires a project-authorized sandbox key in `WAREHOUSE_COPILOT_GEMINI_KEY`, a selected model in `WAREHOUSE_COPILOT_GEMINI_MODEL` and `WAREHOUSE_COPILOT_GEMINI_ENABLED=true` in the Python process. The selected warehouse must also enable external classification and the operator must opt in for the turn. Consult the [Copilot operating and security contract](../docs/copilot.md#model-selection-and-provider-verification).
