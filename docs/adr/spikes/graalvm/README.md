# JVM footprint on a small host

Keep the existing Java 21 Docker image. GraalVM Community ran the same
bytecode but increased peak memory in both experiments. Try Serial GC and
limited JIT compilation first on short-lived migrator jobs. Keep the API
on its current defaults until a sustained booking workload has been tested.

## What was measured

Linux x86-64, two processors reported to the JVM, local TiDB v8.5.8.
Each cell shows median process CPU seconds and peak RSS in MiB over three
fresh JVMs. CPU includes user and system time. TiDB ran separately and its
resources are excluded. Builds and other tests shared the machine.

| Java configuration | API health test (s / MiB) | Migrator diff (s / MiB) |
| --- | ---: | ---: |
| Temurin 21.0.13.1, 256m max | 9.15 / 220.7 | 6.27 / 254.8 |
| GraalVM Community 21.0.2, 256m max | 10.48 / 261.4 | 5.82 / 298.9 |
| Temurin, Serial GC, tier 1, 256m max | 5.13 / 226.6 | 3.47 / 169.4 |
| Temurin, Serial GC, tier 1, 16m initial, 128m max | 6.20 / 163.7 | 3.45 / 102.5 |

The first three configurations rotated order. The smaller heap ran last.
The GraalVM image resolved to an older patch release, so these numbers
compare available distributions and cannot isolate the compiler alone.

* **Health** includes JUnit, the test database setup, API startup, a real
  unauthenticated GET to /health that must return 200 and Healthy, and
  shutdown. The test factory substitutes Telegram and Google. This measures
  a short integration test, not steady-state API capacity.
* **Diff** runs the executable migrator jar against an up-to-date local
  schema. The process must exit successfully. Large migrations and the
  importer can have very different memory requirements.

The 128m cap applies to heap only. Leave room for native memory and threads.
Serial GC can lengthen pauses and limiting compilation can raise CPU per
request under sustained load. Before changing the API, compare idle CPU,
RSS, GC pauses, p95 booking latency and CPU per successful booking at equal
concurrency. Include background jobs and pool usage. Test
`DATABASE_MAX_POOL_SIZE` independently and check connection wait times.
Measure TiDB and Nuxt separately.

## Reproduce

Use Python 3 on Linux and a disposable local TiDB instance. Run from the
repository root. Set TEMURIN and GRAAL to absolute paths to the Java
executables from `eclipse-temurin:21-jre-noble` and
`ghcr.io/graalvm/jdk-community:21`. Check versions because tags move.

```sh
docker compose up -d --wait tidb
./kotlin package --format=executable-jar -m migrator
export BOOKASPACE_TEST_DB_URL=jdbc:mysql://127.0.0.1:4000
export BOOKASPACE_TEST_DB_USER=root
unset BOOKASPACE_TEST_DB_PASSWORD DATABASE_PASSWORD
DATABASE_URL=jdbc:mysql://127.0.0.1:4000/graalbench DATABASE_USER=root \
  "$TEMURIN" -jar build/tasks/_migrator_executableJarJvm/migrator-jvm-executable.jar apply --create-database
probe=docs/adr/spikes/graalvm/measure.py
python3 "$probe" prepare
for target in health diff; do
  python3 "$probe" "$target" "$TEMURIN" -Xmx256m
  python3 "$probe" "$target" "$GRAAL" -Xmx256m
  python3 "$probe" "$target" "$TEMURIN" -Xmx256m -XX:+UseSerialGC -XX:TieredStopAtLevel=1
  python3 "$probe" "$target" "$TEMURIN" -Xms16m -Xmx128m -XX:+UseSerialGC -XX:TieredStopAtLevel=1
done
```

The prepare step captures the test classpath from the Kotlin CLI 0.15.0
temporary argument file. Run it again after source or dependency changes.
The file format is internal to the toolchain and may change. Leave the
build JVM's proxy and memory options out of benchmark processes.

## Native Image would be a separate build

JVM mode keeps jar packaging. A production base image swap must preserve
user 1654, writable cookie keys, time zones, curl health checks and the
migrator and importer commands. Check patch support before choosing a JDK.

Native Image was not measured. It could reduce startup and memory but adds
an ahead-of-time compilation step per target platform with additional CI
CPU and memory. Start with the API only. Keep the two CLI jars and their
JRE available to deployment hooks. Test reachability metadata for Ktor
configuration, Netty, JDBC drivers, Exposed, service loaders, telemetry and
authentication. If compiling the migrator, include Flyway plugins and SQL
resources. Exercise those paths against the binary, including TLS and
cookie persistence. JVM tests alone cannot detect missing native metadata.
