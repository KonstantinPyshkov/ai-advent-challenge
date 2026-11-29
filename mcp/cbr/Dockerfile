# MCP-сервер курсов ЦБ РФ. Ставится только внутрь образа, на хост не попадает.
FROM python:3.12-slim

ENV PYTHONUNBUFFERED=1 \
    PYTHONDONTWRITEBYTECODE=1 \
    PIP_NO_CACHE_DIR=1 \
    MCP_CBR_LOG_LEVEL=ERROR \
    FASTMCP_LOG_LEVEL=ERROR

# Все версии, включая транзитивные, зафиксированы lock-файлом.
COPY requirements.lock /tmp/requirements.lock
RUN pip install --no-cache-dir -r /tmp/requirements.lock

RUN useradd --uid 10001 --create-home mcp
USER 10001
WORKDIR /app

ENTRYPOINT ["atomno-mcp-cbr-rates"]
