# MCP-сервер погоды: наш собственный сервер, запускается только в контейнере.
# Jar собирается Maven-модулем mcp/weather и копируется в образ.
FROM eclipse-temurin:21-jre

RUN groupadd --gid 10001 mcp \
    && useradd --uid 10001 --gid 10001 --create-home --shell /usr/sbin/nologin mcp

WORKDIR /app
COPY target/huginn-mcp-weather-1.0.0.jar /app/server.jar

USER 10001

# /tmp — tmpfs, поэтому домашний каталог и временные файлы JVM направлены туда.
ENTRYPOINT ["java", "-Djava.io.tmpdir=/tmp", "-Duser.home=/tmp", \
            "-XX:MaxRAMPercentage=50", "-jar", "/app/server.jar"]
