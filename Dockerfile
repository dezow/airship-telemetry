FROM eclipse-temurin:21-jdk-jammy AS build

WORKDIR /workspace
COPY src/TelemetryServer.java src/TelemetryServer.java
RUN mkdir -p build \
    && javac --add-modules jdk.httpserver -encoding UTF-8 -d build src/TelemetryServer.java

FROM eclipse-temurin:21-jre-jammy AS runtime

RUN groupadd --system telemetry \
    && useradd --system --gid telemetry --home-dir /app telemetry

WORKDIR /app
COPY --from=build /workspace/build ./build
COPY dashboard.html ./dashboard.html
RUN mkdir -p data && chown -R telemetry:telemetry /app

USER telemetry
ENV APP_ENV=production \
    PORT=3000 \
    BIND_ADDRESS=0.0.0.0

EXPOSE 3000
CMD ["java", "--add-modules", "jdk.httpserver", "-cp", "build", "TelemetryServer"]
