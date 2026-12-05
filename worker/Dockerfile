FROM python:3.12-slim
WORKDIR /app
ENV PYTHONDONTWRITEBYTECODE=1 PYTHONUNBUFFERED=1
COPY pyproject.toml ./
COPY agentrelay_worker ./agentrelay_worker
RUN pip install --no-cache-dir '.[telemetry,rabbit]' \
    && useradd --system --uid 10001 agentrelay \
    && mkdir -p /work \
    && chown agentrelay:agentrelay /work
USER 10001
ENTRYPOINT ["python", "-m", "agentrelay_worker.main"]
