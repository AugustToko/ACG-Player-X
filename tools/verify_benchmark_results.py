"""Require successful device tests and AndroidX measurements for the CI smoke suite."""

import argparse
import json
import math
from pathlib import Path
from xml.etree import ElementTree


PACKAGE = "top.geek_studio.chenlongcould.musicplayer.benchmark."
EXPECTED = {
    ("PlaybackProcessRecoveryTest", "forceStopRestoresQueueAndPlaybackModes"): None,
    ("StartupBenchmark", "coldStartupWithoutCompilation"): "timeToInitialDisplayMs",
    ("StartupBenchmark", "coldStartupWithBaselineProfile"): "timeToInitialDisplayMs",
    ("SettingsScrollBenchmark", "settingsScrollFrameTiming"): "frameDurationCpuMs",
    ("LargeLibraryScrollBenchmark", "tenThousandSongLibraryScrollFrameTiming"): "frameDurationCpuMs",
}


def verify(test_results, additional_output):
    passed = set()
    for path in sorted(test_results.rglob("TEST-*.xml")):
        root = ElementTree.parse(path).getroot()
        for case in root.iter("testcase"):
            key = (case.get("classname", "").removeprefix(PACKAGE), case.get("name"))
            for status in ("failure", "error", "skipped"):
                if case.find(status) is not None:
                    raise ValueError(f"{key[0]}.{key[1]}: {status} in {path}")
            passed.add(key)

    missing = EXPECTED.keys() - passed
    if missing:
        raise ValueError("Missing passing device tests: " + ", ".join(
            f"{cls}.{method}" for cls, method in sorted(missing)
        ))

    measured = set()
    for path in sorted(additional_output.rglob("*benchmarkData.json")):
        for benchmark in json.loads(path.read_text()).get("benchmarks", []):
            key = (benchmark["className"].removeprefix(PACKAGE), benchmark["name"])
            metric_name = EXPECTED.get(key)
            if metric_name is None:
                continue
            # Startup records one value per iteration, frame timing records arrays of frames.
            for section in ("metrics", "sampledMetrics"):
                metric = benchmark.get(section, {}).get(metric_name, {})
                for run in metric.get("runs", []):
                    samples = run if isinstance(run, list) else [run]
                    if any(type(value) in (int, float) and math.isfinite(value) for value in samples):
                        measured.add(key)
                        break
    for key, metric_name in EXPECTED.items():
        if metric_name and key not in measured:
            raise ValueError(f"Missing {metric_name} samples for {key[0]}.{key[1]}")
    print(f"Verified {len(EXPECTED)} device tests and {len(measured)} benchmark measurements.")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("test_results", type=Path)
    parser.add_argument("additional_output", type=Path)
    args = parser.parse_args()
    try:
        verify(args.test_results, args.additional_output)
    except (ValueError, ElementTree.ParseError, OSError) as error:
        parser.exit(1, f"Benchmark verification failed: {error}\n")
