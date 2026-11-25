"""Publish VSC3 candidates to a fresh local repository and build external consumers.

No remote publication, device commands, emulator creation or Maven/GPG signing are performed.
Consumer APKs use ordinary local Android debug signing.
Maven Central is read only to compare the already-published API 0.2.0 baseline.
"""
import argparse
import hashlib
import io
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import urllib.request
import xml.etree.ElementTree as ET
import zipfile

ROOT = Path(__file__).resolve().parent.parent
ANDROID = ROOT / "AndroidSessionReplay"
FIXTURE = ROOT / "tools/vsc3-consumer-fixture"
CANDIDATES = ["replay-format", "replay-crypto", "replay-sdk", "replay-compose", "replay-bom", "session-replay-api-base"]
HISTORICAL = ["session-replay-bom", "session-replay-protocol"]
NS = {"m": "http://maven.apache.org/POM/4.0.0"}


def properties(path):
    return dict(line.strip().split("=", 1) for line in path.read_text(encoding="utf-8").splitlines()
                if "=" in line and not line.lstrip().startswith("#"))


def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    output = args.output.resolve()
    if output.exists() and any(output.iterdir()):
        parser.error("Use a new, empty preflight output directory")
    output.mkdir(parents=True, exist_ok=True)
    config = properties(ANDROID / "gradle.properties")
    group, version = config["sessionReplay.groupId"], config["replayV3.version"]
    env = os.environ.copy()
    if not env.get("ANDROID_HOME"):
        sdk = properties(ANDROID / "local.properties")["sdk.dir"]
        env["ANDROID_HOME"] = re.sub(r"\\(.)", r"\1", sdk)
    gradle = str(ANDROID / ("gradlew.bat" if os.name == "nt" else "gradlew"))

    def run(log_name, project, tasks, props=()):
        # Task names are deliberately fixed to local publication/build/verification actions.
        assert all("CentralPortal" not in task and task != "publish" for task in tasks)
        with (output / log_name).open("wb") as log:
            subprocess.run([gradle, "-p", str(project), *props, *tasks, "--console=plain"],
                           env=env, stdout=log, stderr=subprocess.STDOUT, check=True)

    repository = output / "maven"
    run("candidate-publication.log", ANDROID,
        [f":{module}:publishReleasePublicationToLocalBuildRepository" for module in CANDIDATES],
        [f"-PsessionReplay.localRepository={repository}"])
    publication_log = (output / "candidate-publication.log").read_text(encoding="utf-8", errors="replace")
    link_warnings = [line for line in publication_log.splitlines()
                     if re.search(r"couldn't resolve link|unresolved link", line, re.IGNORECASE)]
    if link_warnings:
        raise RuntimeError("Candidate API documentation contains unresolved links; inspect candidate-publication.log")
    # Review old metadata separately: these immutable 0.2.0 coordinates are not release candidates.
    historical_repo = output / "historical-review-maven"
    run("historical-publication-review.log", ANDROID,
        [f":{module}:publishReleasePublicationToLocalBuildRepository" for module in HISTORICAL],
        [f"-PsessionReplay.localRepository={historical_repo}"])

    modules = {}
    for name in CANDIDATES:
        directory = repository / group.replace(".", "/") / name / version
        stem = name + "-" + version
        pom = ET.parse(directory / (stem + ".pom")).getroot()
        assert pom.findtext("m:groupId", namespaces=NS) == group
        assert pom.findtext("m:artifactId", namespaces=NS) == name
        assert pom.findtext("m:version", namespaces=NS) == version
        for field in ["name", "description", "url", "licenses/license/name", "licenses/license/url", "developers/developer/id", "scm/url"]:
            assert pom.findtext("m:" + field.replace("/", "/m:"), namespaces=NS), (name, field)
        assert (directory / (stem + ".module")).is_file()
        deps = []
        for dep in pom.findall("m:dependencies/m:dependency", NS):
            g = dep.findtext("m:groupId", namespaces=NS)
            a = dep.findtext("m:artifactId", namespaces=NS)
            v = dep.findtext("m:version", namespaces=NS)
            assert g != "ASR" and v != "unspecified"
            if g == group:
                assert a in CANDIDATES and v == version, (name, a, v)
            deps.append({"group": g, "artifact": a, "version": v})
        entry = {"dependencies": deps}
        if name != "replay-bom":
            with zipfile.ZipFile(directory / (stem + "-sources.jar")) as sources:
                assert any(n.endswith((".kt", ".java")) for n in sources.namelist())
            with zipfile.ZipFile(directory / (stem + "-javadoc.jar")) as docs:
                assert sum(n.endswith(".html") for n in docs.namelist()) > 1
            if name in ["replay-sdk", "replay-compose", "session-replay-api-base"]:
                with zipfile.ZipFile(directory / (stem + ".aar")) as aar:
                    manifest = ET.fromstring(aar.read("AndroidManifest.xml"))
                    minimum = manifest.find("uses-sdk").get("{http://schemas.android.com/apk/res/android}minSdkVersion")
                    assert minimum == ("24" if name == "replay-compose" else "19")
                    entry["minSdk"] = int(minimum)
            else:
                with zipfile.ZipFile(directory / (stem + ".jar")) as jar:
                    majors = {int.from_bytes(jar.read(n)[6:8], "big") for n in jar.namelist() if n.endswith(".class")}
                    assert majors and max(majors) <= 52
                    entry["classFileMajorVersions"] = sorted(majors)
        else:
            aligned = pom.findall("m:dependencyManagement/m:dependencies/m:dependency", NS)
            assert {d.findtext("m:artifactId", namespaces=NS) for d in aligned} == set(CANDIDATES) - {"replay-bom"}
            assert all(d.findtext("m:version", namespaces=NS) == version for d in aligned)
        assert not list(directory.glob("*.asc")), "Local candidate repository must remain unsigned"
        entry["artifacts"] = {p.name: {"bytes": p.stat().st_size, "sha256": sha(p)} for p in sorted(directory.iterdir()) if p.is_file()}
        modules[name] = entry
    print("Candidate metadata, sources, API docs, bytecode and manifests verified", flush=True)

    baseline = output / "published-api-baseline"
    baseline.mkdir()
    baseline_url = f"https://repo.maven.apache.org/maven2/{group.replace('.', '/')}/session-replay-api-base/0.2.0/session-replay-api-base-0.2.0.aar"
    baseline_aar = baseline / "session-replay-api-base-0.2.0.aar"
    baseline_aar.write_bytes(urllib.request.urlopen(baseline_url, timeout=30).read())
    candidate_aar = repository / group.replace(".", "/") / "session-replay-api-base" / version / f"session-replay-api-base-{version}.aar"
    jars = {}
    for label, path in [("published", baseline_aar), ("candidate", candidate_aar)]:
        with zipfile.ZipFile(path) as aar:
            jars[label] = aar.read("classes.jar")
        jar_path = baseline / (label + "-api.jar")
        jar_path.write_bytes(jars[label])
        api = subprocess.check_output(["javap", "-classpath", str(jar_path), "fun.abbas.replay.recorder.api.ReplayPrivacy"], text=True)
        (baseline / (label + "-privacy-api.txt")).write_text(api, encoding="utf-8")
    with zipfile.ZipFile(io.BytesIO(jars["published"])) as before, zipfile.ZipFile(io.BytesIO(jars["candidate"])) as after:
        old = {n for n in before.namelist() if n.endswith(".class")}
        new = {n for n in after.namelist() if n.endswith(".class")}
        comparison = {"url": baseline_url, "sha256": sha(baseline_aar), "addedClasses": sorted(new - old),
                      "removedClasses": sorted(old - new), "changedClasses": sorted(n for n in old & new if before.read(n) != after.read(n))}
    comparison["publishedHasRevisionMethod"] = "long revision();" in (baseline / "published-privacy-api.txt").read_text()
    comparison["candidateHasRevisionMethod"] = "long revision();" in (baseline / "candidate-privacy-api.txt").read_text()
    assert comparison["candidateHasRevisionMethod"]
    published_historical = {}
    for name in HISTORICAL:
        url = f"https://repo.maven.apache.org/maven2/{group.replace('.', '/')}/{name}/0.2.0/{name}-0.2.0.pom"
        destination = baseline / (name + "-0.2.0.pom")
        destination.write_bytes(urllib.request.urlopen(url, timeout=30).read())
        published_historical[name] = {"url": url, "sha256": sha(destination), "candidate": False}

    builds = {}
    for mode in ["module", "pom"]:
        props = [f"-PfixtureRepository={repository}", f"-PfixtureGroup={group}", f"-PfixtureVersion={version}"]
        if mode == "pom":
            props.append("-PfixturePomOnly=true")
        tasks = [f":{name}:{task}" for name in ["base", "encrypted", "compose"]
                 for task in ["assembleDebug", "assembleRelease", "verifyPublishedDependencies"]]
        tasks.append(":base:lintDebug")
        run(f"consumer-{mode}.log", FIXTURE, tasks, props)
        builds[mode] = {}
        for name in ["base", "encrypted", "compose"]:
            report = FIXTURE / name / "build/reports" / f"published-dependencies-{mode}.txt"
            shutil.copy2(report, output / f"dependencies-{name}-{mode}.txt")
            builds[mode][name] = report.read_text().splitlines()
            for kind in ["debug", "release"]:
                apk = FIXTURE / name / "build/outputs/apk" / kind / f"{name}-{kind}.apk"
                dest = output / f"consumer-{name}-{kind}-{mode}.apk"
                shutil.copy2(apk, dest)
        print("External consumer debug/R8 release builds passed using " + mode + " metadata", flush=True)

    run("desktop-host.log", ROOT / "SessionReplayPlayer", [":desktopApp:compileKotlin", ":desktopApp:compileTestKotlin"])
    shutil.copy2(FIXTURE / "base/build/reports/lint-results-debug.txt", output / "base-consumer-lint.txt")
    tracked = subprocess.check_output(["git", "diff", "--name-only"], cwd=ROOT, text=True).splitlines()
    untracked = subprocess.check_output(["git", "ls-files", "--others", "--exclude-standard"], cwd=ROOT, text=True).splitlines()
    summary = {"group": group, "version": version, "remotePublication": False, "deviceTests": False,
               "baseCommit": subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=ROOT, text=True).strip(),
               "workspaceStatus": subprocess.check_output(["git", "status", "--short"], cwd=ROOT, text=True),
               "modules": modules, "documentationLinkWarnings": link_warnings,
               "publishedApiComparison": comparison, "publishedHistorical": published_historical,
               "consumerDependencies": builds,
               "sourceSha256": {p: sha(ROOT / p) for p in sorted(set(tracked + untracked)) if (ROOT / p).is_file()},
               "outputs": {p.name: {"bytes": p.stat().st_size, "sha256": sha(p)} for p in sorted(output.iterdir()) if p.is_file()}}
    (output / "preflight.json").write_text(json.dumps(summary, ensure_ascii=False, indent=2), encoding="utf-8")
    print("PASS: local publication and external consumer preflight; no remote publication performed", flush=True)


if __name__ == "__main__":
    main()
