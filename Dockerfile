# Sovereign: multi-stage build.
#
# The same image runs locally, in CI and in the cloud. Nothing about the build depends on the
# machine it happens on, which is the only way the determinism claim survives deployment.

# --- stage 1: the read-only console -----------------------------------------------------------
#
# Built first and separately: it is a static bundle with no runtime of its own, so it ends up as
# files inside the service's own jar and is served same-origin. That is why there is no CORS
# configuration anywhere in Sovereign — there is no second origin to allow.
FROM node:22-alpine AS console

WORKDIR /console
COPY sovereign-console/package.json sovereign-console/package-lock.json ./
RUN npm ci --no-audit --no-fund

COPY sovereign-console/tsconfig.json sovereign-console/vite.config.ts sovereign-console/index.html ./
COPY sovereign-console/src src
RUN npm run build

# --- stage 2: build ---------------------------------------------------------------------------
FROM maven:3.9-eclipse-temurin-21 AS build

WORKDIR /build

# Dependencies first, so a source-only change does not re-download the world.
COPY pom.xml .
COPY sovereign-domain/pom.xml sovereign-domain/
COPY sovereign-sim/pom.xml sovereign-sim/
COPY sovereign-app/pom.xml sovereign-app/
RUN mvn -B -q dependency:go-offline -DskipTests || true

COPY sovereign-domain/src sovereign-domain/src
COPY sovereign-sim/src sovereign-sim/src
COPY sovereign-app/src sovereign-app/src
COPY golden golden

# The console lands in the service's static resources, so Spring serves it at / and the API at the
# paths it already owns.
COPY --from=console /console/dist sovereign-app/src/main/resources/static/console

# Tests run in CI, not here: an image build that needs a Postgres container to succeed is an image
# build that fails on a developer's laptop for reasons nothing to do with the image.
ARG GIT_COMMIT=dev
RUN printf 'git.commit=%s\n' "$GIT_COMMIT" > sovereign-app/src/main/resources/engine-version.properties \
    && mvn -B -q package -DskipTests -Djacoco.skip=true

# --- stage 3: runtime -------------------------------------------------------------------------
FROM eclipse-temurin:21-jre-alpine AS runtime

# A non-root user, because nothing in here needs to be root and a container that runs as root is
# one container escape away from being a host problem.
RUN addgroup -S sovereign && adduser -S -G sovereign sovereign

WORKDIR /app
COPY --from=build /build/sovereign-app/target/sovereign-app-*.jar /app/sovereign.jar
RUN chown -R sovereign:sovereign /app

USER sovereign
EXPOSE 8080

ENV JAVA_OPTS="-XX:MaxRAMPercentage=75 -XX:+UseSerialGC -XX:TieredStopAtLevel=1"

HEALTHCHECK --interval=15s --timeout=3s --start-period=40s --retries=5 \
    CMD wget -q -O- http://localhost:8080/actuator/health/readiness || exit 1

ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar /app/sovereign.jar"]
