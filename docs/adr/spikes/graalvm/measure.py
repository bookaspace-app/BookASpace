"""Measure a fresh JVM on Linux, using the local TiDB instance."""
import os
from pathlib import Path
import resource
import subprocess
import sys
import time

classpath = Path("build/health-classpath.txt")
if sys.argv[1:] == ["prepare"]:
    # The Kotlin CLI deletes the JVM argument file as soon as JUnit exits.
    # Keep just its classpath. Never replay the original test report options.
    folder = Path("build/temp")
    previous = set(folder.glob("java-args-*.txt"))
    cp = None
    with subprocess.Popen(["./kotlin", "test", "-m", "api",
                           "--include-classes=app.bookaspace.platform.HealthTests"]) as test:
        while test.poll() is None and not cp:
            for path in set(folder.glob("java-args-*.txt")) - previous:
                try:
                    lines = path.read_text().splitlines()
                except FileNotFoundError:
                    continue
                if len(lines) >= 2 and lines[0] == "-cp" and "/apijvmTest/" in lines[1]:
                    cp = lines[1]
                    break
            time.sleep(0.1)
        if test.wait() or not cp:
            sys.exit("Could not capture the API test classpath")
    classpath.write_text(cp)
    sys.exit(0)


target, java, *flags = sys.argv[1:]
cmd = [str(Path(java).resolve()), "-XX:ActiveProcessorCount=2", *flags]
env = dict(os.environ)
cwd = "."
if target == "diff":
    env.update(DATABASE_URL="jdbc:mysql://127.0.0.1:4000/graalbench", DATABASE_USER="root")
    env.pop("DATABASE_PASSWORD", None)
    cmd.extend(["-jar", "build/tasks/_migrator_executableJarJvm/migrator-jvm-executable.jar", "diff"])
elif target in ("health", "direct"):
    cp = classpath.read_text()
    cwd = "api"
    env.update(BOOKASPACE_TEST_DB_URL="jdbc:mysql://127.0.0.1:4000",
               BOOKASPACE_TEST_DB_USER="root")
    env.pop("BOOKASPACE_TEST_DB_PASSWORD", None)
    if target == "direct":
        cmd.extend(["-cp", str(Path("build/probe").resolve()) + os.pathsep + cp, "HealthProbe"])
    else:
        cmd.extend(["-cp", cp, "-ea", "-Djunit.vintage.discovery.issue.reporting.enabled=false",
                    "-Dfile.encoding=UTF-8", "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8",
                    "org.junit.platform.console.ConsoleLauncher", "execute", "--disable-banner",
                    "--details=summary", "--fail-if-no-tests",
                    "--select-class=app.bookaspace.platform.HealthTests"])
else:
    sys.exit("Expected health, direct or diff followed by a Java executable path and JVM flags")

subprocess.run(cmd, cwd=cwd, env=env, check=True, timeout=120)
usage = resource.getrusage(resource.RUSAGE_CHILDREN)
print("CPU (s)", round(usage.ru_utime + usage.ru_stime, 2),
      "peak RSS (MiB)", round(usage.ru_maxrss / 1024, 1))
