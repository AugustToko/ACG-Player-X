#!/usr/bin/env python3
"""Check the generated profiles against the benchmark app's AGP merge outputs and APK."""

import hashlib
import json
from pathlib import Path
import re
import sys
from zipfile import BadZipFile, ZipFile


APP = Path("modern-app")
GENERATED = APP / "src/main/generated/baselineProfiles"
REPORT = Path("build/profile-consumption.json")
# AGP 9.4 MergeArtProfileTask and MergeStartupProfileTask emit these artifacts before R8.
# The app variant is benchmark. The benchmarkBenchmark variant belongs to the test module.
PROFILES = {
    "baseline-prof.txt": "merged_art_profile",
    "startup-prof.txt": "merged_startup_profile",
}
APP_RULE = re.compile(r"[HSP]*Ltop/geek_studio/chenlongcould/musicplayer/[^;\s]+;(?:->\S+)?")


def single_output(directory, pattern):
    files = sorted(path for path in directory.glob(pattern) if path.is_file())
    if not files:
        raise ValueError(f"Missing benchmark output {directory / pattern}")
    if len(files) != 1:
        raise ValueError("Ambiguous benchmark outputs: " + ", ".join(map(str, files)))
    return files[0]


def app_rules(path):
    if not path.is_file():
        raise ValueError(f"Missing generated profile {path}")
    content = path.read_bytes()
    if not content.strip():
        raise ValueError(f"Empty profile {path}")
    # Only the rule owner counts. A library method may reference the app in its parameters.
    lines = (line.strip() for line in content.decode("utf-8-sig").splitlines())
    rules = {line for line in lines if APP_RULE.fullmatch(line)}
    if not rules:
        raise ValueError(f"No application-owned rules in {path}")
    return rules, {
        "path": str(path),
        "sha256": hashlib.sha256(content).hexdigest(),
        "applicationRules": len(rules),
    }


def verify_merge(filename, artifact):
    generated, source = app_rules(GENERATED / filename)
    directory = APP / "build/intermediates" / artifact / "benchmark"
    merged, output = app_rules(single_output(directory, f"**/{filename}"))
    shared = generated & merged
    if not shared:
        raise ValueError(f"No shared application rules between {source['path']} and {output['path']}")
    return {
        "generated": source,
        "merged": output,
        "sharedApplicationRules": len(shared),
        "example": min(shared),
    }


def verify_apk():
    apk = single_output(APP / "build/outputs/apk/benchmark", "*.apk")
    assets = {}
    with ZipFile(apk) as archive:
        for name in ("assets/dexopt/baseline.prof", "assets/dexopt/baseline.profm"):
            if name not in archive.namelist():
                raise ValueError(f"Missing {name} in {apk}")
            content = archive.read(name)
            if not content:
                raise ValueError(f"Empty {name} in {apk}")
            assets[name] = {"bytes": len(content), "sha256": hashlib.sha256(content).hexdigest()}
    return {"path": str(apk), "assets": assets}


def main():
    report = {"variant": "benchmark", "profiles": {}, "errors": []}
    for filename, artifact in PROFILES.items():
        try:
            report["profiles"][filename] = verify_merge(filename, artifact)
        except (OSError, ValueError) as error:
            report["errors"].append(f"{filename}: {error}")
    try:
        report["apk"] = verify_apk()
    except (OSError, ValueError, BadZipFile) as error:
        report["errors"].append(f"Benchmark APK: {error}")

    REPORT.parent.mkdir(parents=True, exist_ok=True)
    REPORT.write_text(json.dumps(report, indent=2) + "\n", encoding="utf-8")
    for name, result in report["profiles"].items():
        print(f"{name}: {result['sharedApplicationRules']} generated app rules present in the merge")
    if report["errors"]:
        for error in report["errors"]:
            print(f"Profile verification failed: {error}", file=sys.stderr)
        return 1
    print(f"Verified both dexopt assets in {report['apk']['path']}. Report: {REPORT}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
