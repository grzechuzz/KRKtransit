FROM maven:3.10.0-eclipse-temurin-25@sha256:84bd96155bf37d1be2858433aee89320f487c2d21faf06406640e7dc2b82d686 AS build
ARG SERVICE
WORKDIR /repo
COPY pom.xml ./
COPY schedule-core schedule-core
COPY schedule-contracts schedule-contracts
COPY schedule-service schedule-service
COPY realtime-contracts realtime-contracts
COPY realtime-ingestion-service realtime-ingestion-service
COPY stop-events-contracts stop-events-contracts
COPY stop-events-service stop-events-service
COPY live-vehicles-contracts live-vehicles-contracts
COPY live-vehicles-service live-vehicles-service
COPY prediction-contracts prediction-contracts
COPY public-api-service public-api-service
COPY journey-planner-contracts journey-planner-contracts
COPY journey-planner-service journey-planner-service
ARG IMAGE_REBUILD_EPOCH=0
RUN --mount=type=cache,id=krktransit-maven,target=/root/.m2,sharing=locked \
    test -n "$IMAGE_REBUILD_EPOCH" && \
    mvn --batch-mode --no-transfer-progress -Dmaven.test.skip=true \
        --projects "$SERVICE" --also-make package
RUN java -Djarmode=tools -jar "$SERVICE/target/$SERVICE-0.1.0.jar" extract --layers \
        --application-filename app.jar --destination "/layers/$SERVICE" && \
    mkdir -p "/layers/$SERVICE/dependencies" "/layers/$SERVICE/spring-boot-loader" \
        "/layers/$SERVICE/snapshot-dependencies" "/layers/$SERVICE/application"

FROM eclipse-temurin:25.0.5.1_2-jre@sha256:daac5882d913911e9e6a8636545b89fa774963a97a2f18f57825d288246ff15a
ARG SERVICE
RUN groupadd --gid 10001 app && useradd --uid 10001 --gid app --no-create-home --shell /usr/sbin/nologin app \
    && install -d -o app -g app /data
WORKDIR /app
COPY --from=build /layers/${SERVICE}/dependencies/ ./
COPY --from=build /layers/${SERVICE}/spring-boot-loader/ ./
COPY --from=build /layers/${SERVICE}/snapshot-dependencies/ ./
COPY --from=build /layers/${SERVICE}/application/ ./
USER app
ENTRYPOINT ["java", "-XX:+UseG1GC", "-XX:MaxRAMPercentage=75", "-XX:+ExitOnOutOfMemoryError", "-jar", "/app/app.jar"]
