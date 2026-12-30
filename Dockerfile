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
# Each program is packaged as one jar with its libraries inside. That is unpacked here into a small jar for each, which names its libraries, and the libraries next to
# them, once for all three. The JVM loads classes from these a lot quicker, and can only keep an archive of them (see below) when they are not jars inside a jar
RUN --mount=type=cache,target=/root/.cache \
    ./kotlin package --format=executable-jar -m api -m migrator -m importer \
    && mkdir -p /app/lib \
    && for name in api migrator importer; do \
        mkdir "/tmp/$name" && cd "/tmp/$name" \
        && jar xf "/src/build/tasks/_${name}_executableJarJvm/$name-jvm-executable.jar" \
        && cp -n BOOT-INF/lib/*.jar /app/lib/ \
        && { sed -n 's/^Start-Class/Main-Class/p' META-INF/MANIFEST.MF; echo 'Class-Path: '; sed 's|^- "BOOT-INF/\(.*\)"$|  \1|' BOOT-INF/classpath.idx; } > manifest \
        && jar cfm "/app/$name.jar" manifest \
        || exit 1; \
    done \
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
# Starts the API once, with no database and settings that go nowhere, to write down the classes it loads: with them it starts in less than half the time and
# takes less memory (see ClassArchive.kt). It has to be this JVM and these jars. If they are ever not, the JVM says so and starts the slower way
RUN DATABASE_URL=jdbc:mysql://127.0.0.1:1/none DATABASE_CONNECTION_TIMEOUT=PT0.25S VALIDATE_DATABASE_SCHEMA=false PORT=0 \
    TELEGRAM_TOKEN=none TELEGRAM_WEBHOOK_URL=http://127.0.0.1/bot TELEGRAM_WEBHOOK_SECRET=only-to-start-while-building GOOGLE_SERVICE_ACCOUNT_JSON_BASE64=none \
    CLERK_ISSUER=https://127.0.0.1 CLERK_AUTHORIZED_PARTIES=http://localhost:3000 \
    java -XX:ArchiveClassesAtExit=/app/api.jsa -XX:+UseSerialGC -cp /app/api.jar app.bookaspace.app.ClassArchiveKt > /tmp/archive.log 2>&1 \
    && test -s /app/api.jsa && rm /tmp/archive.log || { cat /tmp/archive.log; exit 1; }
USER app
EXPOSE 8080
# The API listens on every address, on port 8080 (PORT changes it)
ENV PORT=8080
# Where the key of the login cookie is kept. Mount a persistent volume here to keep users logged in
# across redeploys. Owned by the app user so a new volume mounted over it is writable too.
ENV COOKIE_KEYS_PATH=/app/keys
# The API is the default command, with the heap sized from the container's memory. The migrator is in the same image, and what a
# hook that runs in the container uses to apply the schema:
#   java -jar /app/migrator.jar apply [--create-database]
#   java -jar /app/migrator.jar diff | list-tenants | suspend --tenant <slug> | purge-tenants ...
# with DATABASE_URL, DATABASE_USER and DATABASE_PASSWORD in the environment, as for the API.
# The serial collector is named because on a machine with more memory the JVM would choose G1, which took nearly twice the memory for the same requests
ENTRYPOINT ["java", "-XX:SharedArchiveFile=/app/api.jsa", "-XX:+UseSerialGC", "-XX:MaxRAMPercentage=75", "-jar", "/app/api.jar"]
