# syntax=docker/dockerfile:1
# Image of the OFF Catalogue (OFC). Build stage: the runnable JAR from off-catalogue-server.
# Runtime stage: Eclipse Temurin 21 JRE, non-root. Default command "ofc serve"; "ofc migrate"
# runs from the same image (override the command).

FROM eclipse-temurin:21-jdk-noble AS build
WORKDIR /src
COPY .mvn/ .mvn/
COPY mvnw pom.xml .java-version LICENSE ./
COPY off-catalogue-core/ off-catalogue-core/
COPY off-catalogue-server/ off-catalogue-server/
COPY off-catalogue-examples/pom.xml off-catalogue-examples/pom.xml
COPY off-catalogue-e2e/pom.xml off-catalogue-e2e/pom.xml
COPY off-catalogue-preview/pom.xml off-catalogue-preview/pom.xml
# Tests and quality gates run in CI before the image is built; here only compile and package
RUN --mount=type=cache,target=/root/.m2 \
    ./mvnw -B -q -DskipTests -pl off-catalogue-server -am package \
    && cp off-catalogue-server/target/ofc.jar /ofc.jar

FROM eclipse-temurin:21-jre-noble
RUN groupadd --system --gid 10001 ofc \
    && useradd --system --uid 10001 --gid ofc --home-dir /nonexistent --no-create-home --shell /usr/sbin/nologin ofc
ARG GIT_COMMIT=unknown
ARG APP_VERSION=0.0.0
LABEL org.opencontainers.image.title="OFF Catalogue" \
      org.opencontainers.image.description="Repository and discovery service of the Open Fitness Framework" \
      org.opencontainers.image.licenses="Apache-2.0" \
      org.opencontainers.image.revision="${GIT_COMMIT}" \
      org.opencontainers.image.version="${APP_VERSION}"
# Idle memory (PROJ-10, AC-17): G1 with a periodic collection every 30 s and tight free-heap ratios
# returns unused heap to the system when idle; MALLOC_ARENA_MAX=2 bounds native memory of the request threads.
ENV OFC_GIT_COMMIT="${GIT_COMMIT}" \
    OFC_VERSION="${APP_VERSION}" \
    PORT=8080 \
    MALLOC_ARENA_MAX=2 \
    JAVA_OPTS="-XX:MaxRAMPercentage=60 -XX:+ExitOnOutOfMemoryError -XX:+UseG1GC -XX:G1PeriodicGCInterval=30000 -XX:MinHeapFreeRatio=10 -XX:MaxHeapFreeRatio=30"
COPY --from=build /ofc.jar /opt/ofc/ofc.jar
COPY --chmod=0755 off-catalogue-server/src/main/docker/ofc /usr/local/bin/ofc
USER 10001:10001
EXPOSE 8080
CMD ["ofc", "serve"]
