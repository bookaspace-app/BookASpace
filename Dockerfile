# syntax=docker/dockerfile:1
# The API, the database migrator and the importer, in one image. Build from the repository root:
#   docker build -t bookaspace .
FROM eclipse-temurin:21-jdk-noble AS build
WORKDIR /src
# The wrapper comes first, so that the Kotlin Toolchain is downloaded once while only the sources change
COPY kotlin ./
ENV KOTLIN_CLI_NO_WELCOME_BANNER=1
RUN --mount=type=cache,target=/root/.cache ./kotlin --version
COPY project.yaml common.module-template.yaml libs.versions.toml ./
COPY api ./api
COPY api-test-fixtures ./api-test-fixtures
COPY migrator ./migrator
COPY importer ./importer
# Three executable jars, each with its libraries inside
RUN --mount=type=cache,target=/root/.cache \
    ./kotlin package --format=executable-jar -m api -m migrator -m importer \
    && mkdir /app \
    && cp build/tasks/_api_executableJarJvm/api-jvm-executable.jar /app/api.jar \
    && cp build/tasks/_migrator_executableJarJvm/migrator-jvm-executable.jar /app/migrator.jar \
    && cp build/tasks/_importer_executableJarJvm/importer-jvm-executable.jar /app/importer.jar \
    # Created here so it can be copied below, owned by the app user
    && mkdir /app/keys

FROM eclipse-temurin:21-jre-noble AS final
# Hosts like Coolify run the container health check with curl inside the container, and time zones
# other than UTC need tzdata
RUN apt-get update \
    && apt-get install -y --no-install-recommends curl tzdata \
    && rm -rf /var/lib/apt/lists/*
# Always user 1654, so a volume that was mounted for the keys before stays writable
RUN groupadd --system --gid 1654 app \
    && useradd --system --uid 1654 --gid app --no-create-home --shell /usr/sbin/nologin app
WORKDIR /app
COPY --from=build --chown=1654:1654 /app .
USER app
EXPOSE 8080
# The API listens on every address, on port 8080 (PORT changes it)
ENV PORT=8080
# Emit JDBC operation metrics alongside sanitized statement spans.
ENV OTEL_SEMCONV_STABILITY_OPT_IN=database
# Where the key of the login cookie is kept. Mount a persistent volume here to keep users logged in
# across redeploys. Owned by the app user so a new volume mounted over it is writable too.
ENV COOKIE_KEYS_PATH=/app/keys
# The API is the default command, with the heap sized from the container's memory. The migrator is in the same image, and what a
# hook that runs in the container uses to apply the schema:
#   java -jar /app/migrator.jar apply [--create-database]
#   java -jar /app/migrator.jar diff | list-tenants | suspend --tenant <slug> | purge-tenants ...
# with DATABASE_URL, DATABASE_USER and DATABASE_PASSWORD in the environment, as for the API.
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "/app/api.jar"]
