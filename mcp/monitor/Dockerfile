# MCP-сервер мониторинга котировок: свой сервер, только в контейнере.
# Jar собирается Maven-модулем mcp/monitor и копируется в образ.
FROM eclipse-temurin:21-jre

RUN groupadd --gid 10001 mcp \
    && useradd --uid 10001 --gid 10001 --create-home --shell /usr/sbin/nologin mcp \
    && mkdir -p /data/tmp && chown -R 10001:10001 /data

WORKDIR /app
COPY target/huginn-mcp-monitor-1.0.0.jar /app/server.jar

USER 10001

# /data — named volume: SQLite и его native-библиотека (tmpfs /tmp без exec).
ENTRYPOINT ["java", "-Djava.io.tmpdir=/data", "-Duser.home=/tmp", \
            "-XX:MaxRAMPercentage=50", "-jar", "/app/server.jar"]
