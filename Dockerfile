# syntax=docker/dockerfile:1
# The API and the database migrator, in one image. Build from the repository root:
#   docker build -t bookaspace .
FROM eclipse-temurin:21-jdk-noble AS build
WORKDIR /src
# The Gradle wrapper and the build scripts come first, so that the downloads are kept while only the sources change
COPY gradlew settings.gradle.kts build.gradle.kts gradle.properties ./
COPY gradle ./gradle
COPY api/build.gradle.kts ./api/
COPY migrator/build.gradle.kts ./migrator/
COPY importer/build.gradle.kts ./importer/
RUN --mount=type=cache,target=/root/.gradle ./gradlew --no-daemon --version
COPY api ./api
COPY migrator ./migrator
COPY importer ./importer
# Three start scripts, bin/api, bin/migrator and bin/bookaspace-import. The libraries of the last two are the API's and their own jar, so they go into one lib folder
RUN --mount=type=cache,target=/root/.gradle \
    ./gradlew --no-daemon :api:installDist :migrator:installDist :importer:installDist \
    && mkdir /app \
    && cp -r api/build/install/api/. /app/ \
    && cp -r migrator/build/install/migrator/lib/. /app/lib/ \
    && cp migrator/build/install/migrator/bin/migrator /app/bin/migrator \
    && cp -r importer/build/install/bookaspace-import/lib/. /app/lib/ \
    && cp importer/build/install/bookaspace-import/bin/bookaspace-import /app/bin/bookaspace-import \
    # Created here so it can be copied below, owned by the app user
    && mkdir /app/keys

FROM eclipse-temurin:21-jre-noble AS final
# Hosts like Coolify run the container health check with curl inside the container, and time zones
# other than UTC need tzdata
RUN apt-get update \
    && apt-get install -y --no-install-recommends curl tzdata \
    && rm -rf /var/lib/apt/lists/*
# The user the previous (.NET) image ran as (1654), so a volume that was mounted for the keys before is still writable
RUN groupadd --system --gid 1654 app \
    && useradd --system --uid 1654 --gid app --no-create-home --shell /usr/sbin/nologin app
WORKDIR /app
COPY --from=build --chown=1654:1654 /app .
USER app
EXPOSE 8080
# The API listens on every address, on port 8080
ENV ASPNETCORE_HTTP_PORTS=8080
# Data Protection key ring (see the cookie key in the API). Mount a persistent volume here to keep users logged in
# across redeploys. Owned by the app user so a new volume mounted over it is writable too.
ENV DataProtection__KeysPath=/app/keys
# The API is the default command. The migrator is in the same image, and what a hook that runs in the container uses to apply the
# schema:
#   /app/bin/migrator apply [--create-database] [--allow-destructive]
#   /app/bin/migrator diff | list-tenants | suspend --tenant <slug> | purge-tenants ...
# with ConnectionStrings__db in the environment, as for the API.
ENTRYPOINT ["/app/bin/api"]
