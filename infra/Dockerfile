FROM python:3.11-slim AS base
WORKDIR /app
COPY worker-engine/worker_engine /app/worker_engine
RUN useradd -u 10001 --no-create-home appuser
USER 10001
ENV PYTHONDONTWRITEBYTECODE=1 PYTHONUNBUFFERED=1 DEV_MOCK=false
CMD ["python","-m","worker_engine"]

FROM base AS personal
USER root
COPY worker-engine/requirements.txt worker-engine/requirements-personal.txt /tmp/dependencies/
RUN pip install --no-cache-dir -r /tmp/dependencies/requirements-personal.txt \
    && python -c "from telethon import TelegramClient; import cryptography; assert callable(TelegramClient.send_file)" \
    && rm -rf /tmp/dependencies
USER 10001

# Preserve the dependency-light default worker image for mock/Bot API operation.
FROM base AS standard
