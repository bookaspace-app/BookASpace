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

The GraalVM Community 25.0.2 native experiment used the tracing agent on
the selected paths, a flat classpath and runtime Netty initialization to
avoid capturing a Logback logger in the image heap. Both executables built
on Linux x86-64. The API measurement target was a test launcher, not the
production API. Its build took 2,738 CPU seconds and peaked at 5.8 GiB RSS.
The migrator build took 1,988 CPU seconds and peaked at 3.5 GiB RSS.

The native health probe could not initialize the test database. Flyway
reported an unsupported resource protocol for the hardcoded
`classpath:db/migration` location in Schema.kt, found no migrations and
the test failed on the missing tenants table. The trace already included
the SQL resource. Investigate explicit migration registration or a
filesystem location, and check the expected schema before comparing
performance. The first migrator diff failed on missing Kotlin built-ins
during reflection. No CPU or RSS numbers from failed probes count here.

## Oracle Ampere and Coolify

The Temurin 21 and Semeru OpenJ9 21 images have linux/arm64 variants. These
measurements were collected on x86-64. Repeat on an isolated Ampere host
before rollout. Build native executables on the target architecture and
keep memory-intensive builds separate from the database and live workloads.

The second experiment called the health test directly through HealthProbe
to remove JUnit discovery from the timed path. The test still starts the
application and checks the response against a live local TiDB. Each row
shows three-run medians with native compilation paused. Rotate the order
to reduce cache bias. CPU varied widely even with the compiler paused.

| Temurin profile | Direct health CPU s / peak MiB | Diff CPU s / peak MiB |
| --- | ---: | ---: |
| Two processors, Serial GC, tier 1 | 12.75 / 142.9 | 6.87 / 96.6 |
| One processor, smaller stack and heap | 10.66 / 141.5 | 7.31 / 96.2 |
| One processor, smaller initial heap and unpooled buffers | 10.46 / 131.6 | 7.54 / 94.3 |

In a separate single-run screen during builds, OpenJ9 0.63.1 with
`-Xshareclasses:none -Xquickstart -Xgcpolicy:gencon` used 132 MiB for the
direct health probe but took 24.59 CPU seconds. Without quickstart it used
147 MiB and 46.35 seconds. Temurin with default GC and JIT used 185 MiB and
22.96 seconds. G1 with tier 1 used 150 MiB and 12.51 seconds. GraalVM JVM
mode used 216 MiB and 32.20 seconds. All five used two reported processors
and 16–128 MiB heaps. These short trials cannot predict sustained throughput.

After the preparation steps above, compile the direct launcher with a JDK
supporting Java 21. Run from the repository root with a disposable database.

```bash
dir=docs/adr/spikes/graalvm
mkdir -p build/probe
javac --release 21 -proc:none -cp "$(cat build/health-classpath.txt)" -d build/probe "$dir/HealthProbe.java"
base=(-XX:+UseSerialGC -XX:TieredStopAtLevel=1)
for target in direct diff; do
  python3 "$dir/measure.py" "$target" "$TEMURIN" "${base[@]}" -Xms16m -Xmx128m
  python3 "$dir/measure.py" "$target" "$TEMURIN" "${base[@]}" -XX:ActiveProcessorCount=1 \
    -XX:CICompilerCount=1 -Xss512k -Xms16m -Xmx96m
  MALLOC_ARENA_MAX=2 python3 "$dir/measure.py" "$target" "$TEMURIN" "${base[@]}" \
    -XX:ActiveProcessorCount=1 -Xms8m -Xmx128m -XX:ReservedCodeCacheSize=32m \
    -XX:MaxHeapFreeRatio=30 -XX:MinHeapFreeRatio=10 -Dio.netty.allocator.type=unpooled
done
```

For a small Coolify staging instance start with the two-processor profile
for the migrator. For a low-traffic API evaluate the last row, keeping the
same database pool initially. Set MALLOC_ARENA_MAX separately from the Java
flags. Unpooled buffers can add allocation pressure, and a small code cache
can fill up. Check CPU per booking, p95 latency, pool waits, GC and code
cache usage under a realistic peak load. The smallest stack profile saved
little memory and carries stack overflow risk.

Use runtime JAVA_TOOL_OPTIONS scoped to the service under test. Explicit
-Xmx takes precedence over the Dockerfile's MaxRAMPercentage=75. Avoid
applying these settings to the importer or to a live migration without
testing representative data. Budget native allocations and rolling updates
when setting the Docker memory limit. ActiveProcessorCount is a JVM sizing
hint, not a CPU quota. Remove the added variables to restore defaults.

### Native migrator follow-up

A second build with quick compilation (`-Ob`) and Kotlin built-in resources
passed diff after setting `-Dcom.zaxxer.hikari.useWeakReferences=true`.
That selects HikariCP's ArrayList path and avoids a missing reflective
ConcurrentBag entry array registration. The JVM trace used a nested jar
loader, which differs from the native class loader. Treat this property
as a version-specific workaround. Recheck reachability metadata on upgrades.

| Schema check, median of three | CPU seconds | Peak RSS MiB | Elapsed seconds |
| --- | ---: | ---: | ---: |
| Temurin 21, Serial GC, tier 1, 16–128 MiB | 6.54 | 96.6 | 7.73 |
| Native, 128 MiB max | 0.665 | 73.8 | 6.50 |
| Native, 64 MiB max | 0.254 | 76.1 | 5.11 |

All nine checks ran against the same local TiDB and completed successfully.
The native executable was 85 MiB. The rebuild used 1,463 CPU seconds and
4.3 GiB peak RSS. Elapsed time varied with the database, and memory was
similar across native heap limits. For infrequent jobs the build cost can
outweigh the savings. Keep schema application on the JVM. A successful
read-only diff does not validate Flyway migration discovery.

To reproduce the native diff experiment after preparing the schema above,
set GRAAL and NATIVE_IMAGE to GraalVM Community 25.0.2 executables. Use a
Linux host with gcc and zlib development headers.

```sh
set -eu
jar=build/tasks/_migrator_executableJarJvm/migrator-jvm-executable.jar
out=$(mktemp -d "$PWD/build/native.XXXXXX")
export DATABASE_URL=jdbc:mysql://127.0.0.1:4000/graalbench DATABASE_USER=root
unset DATABASE_PASSWORD
"$GRAAL" "-agentlib:native-image-agent=config-output-dir=$out/meta" -jar "$jar" diff
unzip -q "$jar" 'BOOT-INF/*' -d "$out"
"$NATIVE_IMAGE" --no-fallback --parallelism=4 -J-Xmx14g -J-Xms4g -Ob \
  "-H:ConfigurationFileDirectories=$out/meta" --enable-url-protocols=https \
  '-H:IncludeResources=.*[.]kotlin_builtins$' \
  --exclude-config '.*netty-codec-http2?-.*[.]jar' 'META-INF/native-image/.*native-image[.]properties' \
  --initialize-at-run-time=io.netty -o "$out/migrator" \
  -cp "$out/BOOT-INF/classes:$out/BOOT-INF/lib/*" app.bookaspace.migrator.MainKt
"$out/migrator" -Xmx128m -Dcom.zaxxer.hikari.useWeakReferences=true diff
```
