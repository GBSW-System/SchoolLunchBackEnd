#!/usr/bin/env python3
"""Verify the service BootJar against its OpenAPI snapshot and the PR base."""
import argparse
import http.client
import json
import os
import re
import secrets
import subprocess
import sys
import tempfile
import time
from pathlib import Path

sys.dont_write_bytecode = True
from openapi_compatibility import Comparison

SERVICE = "slbe"
ROOT = Path(__file__).resolve().parents[1]
SNAPSHOT = Path("contract/openapi") / f"{SERVICE}.json"
MAX_BYTES = 2 * 1024 * 1024


def parse(raw):
    if len(raw) > MAX_BYTES:
        raise ValueError("OpenAPI snapshot exceeds 2 MiB.")
    doc = json.loads(raw)
    if (not isinstance(doc, dict) or not str(doc.get("openapi", "")).startswith("3.")
            or not isinstance(doc.get("paths"), dict) or not doc["paths"]):
        raise ValueError("Expected an OpenAPI 3 document with service routes.")
    # Springdoc includes the random loopback port in its generated server entry.
    if isinstance(doc.get("servers"), list):
        doc["servers"] = [server for server in doc["servers"]
                          if not (isinstance(server, dict) and server.keys() == {"url", "description"}
                                  and server["description"] == "Generated server url")]
        if not doc["servers"]:
            del doc["servers"]
    return doc


def baseline(sha):
    if not sha:
        return None
    if not re.fullmatch(r"[0-9a-f]{40}(?:[0-9a-f]{24})?", sha):
        raise ValueError("--base must be a full Git commit SHA.")
    # A missing base commit is an error. A first PR introducing snapshots is valid.
    if not subprocess.check_output(["git", "ls-tree", sha, "--", str(SNAPSHOT)], cwd=ROOT):
        print(f"First snapshot for {SERVICE} in this PR.")
        return None
    return parse(subprocess.check_output(["git", "show", f"{sha}:{SNAPSHOT}"], cwd=ROOT))


def test_environment():
    # Explicit allowlist. Never inherit .env, Core credentials or production database settings.
    db = {f"SPRING_DATASOURCE_{key}": os.environ.get(f"SPRING_DATASOURCE_{key}", "")
          for key in ("URL", "USERNAME", "PASSWORD")}
    if not re.fullmatch(rf"jdbc:postgresql://127\.0\.0\.1:[0-9]{{1,5}}/{SERVICE}_test", db["SPRING_DATASOURCE_URL"]):
        raise ValueError(f"SPRING_DATASOURCE_URL must target a local {SERVICE}_test database on 127.0.0.1.")
    return {
        **db, "LANG": "C.UTF-8", "PATH": os.environ.get("PATH", os.defpath),
        "SERVER_ADDRESS": "127.0.0.1", "SERVER_PORT": "0",
        "SPRING_DOCKER_COMPOSE_ENABLED": "false",
        "NEIS_BASE_URL": "https://127.0.0.1:1",
        "SBE_API_URL": "https://127.0.0.1:1/api/sbe", "SBE_ALLOW_LOOPBACK_HTTP": "true",
        "SBE_DOCS_SOURCE_TOKEN": secrets.token_urlsafe(32),
    }


def export():
    jars = [jar for jar in (ROOT / "build/libs").glob(f"{SERVICE.upper()}-*.jar")
            if not jar.name.endswith("-plain.jar")]
    if len(jars) != 1:
        raise ValueError("Expected exactly one executable JAR. Run ./gradlew clean bootJar.")
    java = str(Path(os.environ["JAVA_HOME"]) / "bin/java") if os.environ.get("JAVA_HOME") else "java"
    env = test_environment()
    with tempfile.TemporaryDirectory() as scratch:
        log = Path(scratch) / "startup.log"
        with log.open("wb") as output, subprocess.Popen(
                [java, "-jar", str(jars[0])], cwd=scratch, env=env,
                stdout=output, stderr=subprocess.STDOUT) as process:
            try:
                deadline = time.monotonic() + 60
                while process.poll() is None and time.monotonic() < deadline:
                    # Let the OS assign the port and wait for this process to bind it.
                    port = re.search(rb"Tomcat started on port (\d+)", log.read_bytes())
                    if port:
                        break
                    time.sleep(0.2)
                else:
                    causes = re.findall(rb"Caused by: ([\w.$]+)", log.read_bytes())
                    cause = causes[-1].decode() if causes else "timeout or startup error"
                    raise ValueError(f"BootJar failed to start ({cause}). Check JDK and test DB configuration.")
                connection = http.client.HTTPConnection("127.0.0.1", int(port[1]), timeout=15)
                try:
                    connection.request("GET", f"/api/{SERVICE}/v3/api-docs",
                                       headers={"X-SBE-Docs-Token": env["SBE_DOCS_SOURCE_TOKEN"]})
                    with connection.getresponse() as response:
                        if response.status != 200:
                            raise ValueError(f"OpenAPI endpoint returned HTTP {response.status}.")
                        return parse(response.read(MAX_BYTES + 1))
                finally:
                    connection.close()
            finally:
                process.terminate()
                try:
                    process.wait(timeout=10)
                except subprocess.TimeoutExpired:
                    process.kill()
                    process.wait()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--base", default="", help="compare against the PR base commit")
    parser.add_argument("--write", action="store_true", help="update the service snapshot")
    args = parser.parse_args()
    try:
        previous = baseline(args.base)
        current = export()
        path = ROOT / SNAPSHOT
        raw = (json.dumps(current, ensure_ascii=False, indent=2, sort_keys=True) + "\n").encode()
        if path.is_symlink():
            raise ValueError("A regular snapshot file is required.")
        if args.write:
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_bytes(raw)
        stale = not path.is_file() or path.read_bytes() != raw
        if stale:
            print(f"{SNAPSHOT} differs from the build. Run python3 ci/check_openapi.py --write.", file=sys.stderr)
        findings = Comparison(previous, current).compare() if previous else []
        for finding in findings:
            print(json.dumps(finding), file=sys.stderr)
        if stale or findings:
            return 1
        print(f"{SNAPSHOT} matches the build ({len(current['paths'])} paths)."
              + (" No incompatible changes." if previous else ""))
        return 0
    except (ValueError, OSError, subprocess.CalledProcessError, http.client.HTTPException) as error:
        parser.error(str(error))


if __name__ == "__main__":
    sys.exit(main())
