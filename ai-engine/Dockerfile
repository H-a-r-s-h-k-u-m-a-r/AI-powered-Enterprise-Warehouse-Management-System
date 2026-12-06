# syntax=docker/dockerfile:1
FROM python:3.12.16-slim-bookworm@sha256:44cf1793efa7c7a476bb0f2cff81443f4a072c90c1cb127e2924933daa3e8c64
ENV PYTHONDONTWRITEBYTECODE=1 PYTHONUNBUFFERED=1
WORKDIR /app
COPY requirements.lock ./
RUN --mount=type=cache,target=/root/.cache/pip pip install -r requirements.lock && pip check
COPY warehouse_copilot ./warehouse_copilot
USER 10001:10001
HEALTHCHECK --interval=15s --timeout=4s --start-period=20s --retries=5 \
    CMD python -c 'import os, urllib.request; urllib.request.urlopen(urllib.request.Request("http://127.0.0.1:8093/internal/health", headers={"Authorization": "Bearer " + os.environ["WAREHOUSE_COPILOT_INTERNAL_TOKEN"]}), timeout=2)'
CMD ["python", "-m", "uvicorn", "warehouse_copilot.service:app_factory", "--factory", "--host", "127.0.0.1", "--port", "8093", "--no-access-log"]
