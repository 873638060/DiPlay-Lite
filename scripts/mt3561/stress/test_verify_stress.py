"""Exercise the offline validator in memory. No archived run is altered."""
from contextlib import redirect_stdout
from io import StringIO
from pathlib import Path
import runpy
from unittest.mock import patch


check = runpy.run_path(str(Path(__file__).with_name("verify-stress.py")))["check"]
identity = "jniSha256=" + "A" * 64 + " kotlinSha256=" + "B" * 64
fixture = identity + """
START utc=2026-12-27T07:14:55.326966800Z seed=35610335 minBatches=100 minMinutes=0 pauseMs=0 jvm=25.0.4 heapLimitMiB=192
HEARTBEAT utc=2026-12-27T07:14:55.800408300Z elapsedMs=476 batches=1 sessions=1000 reconnect=1000 navPackets=100000 videoFrames=100000 touchEvents=10000 checks=678624 wirelessChecks=51160 navChecks=212464 videoChecks=400000 touchChecks=15000 diff=0 heapKiB=13760 peakSampledKiB=13760 gcRuns=1 threads=11 peakThreads=11 processCpuMs=1437 slowestBatchMs=417
PASS utc=2026-12-27T07:15:01.996957900Z elapsedMs=6671 batches=100 sessions=100000 reconnect=100000 navPackets=10000000 videoFrames=10000000 touchEvents=1000000 checks=67884767 wirelessChecks=5134877 navChecks=21249890 videoChecks=40000000 touchChecks=1500000 diff=0 heapKiB=31386 peakSampledKiB=32410 gcRuns=55 threads=7 peakThreads=11 processCpuMs=11265 slowestBatchMs=417
"""


def run():
    s = fixture
    for name, content, minutes, batches, expected in [
        ("valid-full", s, 0, 100, 0),
        ("declared-insufficient-duration", s, 480, 100, 1),
        ("insufficient-batches", s, 0, 101, 1),
        ("difference", s.replace("diff=0", "diff=1"), 0, 100, 1),
        ("dropped-checks", s.replace("checks=67884767", "checks=67884766"), 0, 100, 1),
        ("missing-touch", s.replace("touchEvents=1000000", "touchEvents=0"), 0, 100, 1),
        ("time-went-back", s.replace("elapsedMs=6671", "elapsedMs=100"), 0, 100, 1),
        ("overlong-gap", s.replace("elapsedMs=6671", "elapsedMs=186671")
                           .replace("07:15:01.996", "07:18:01.996"), 0, 100, 1),
        ("still-running", s.split("PASS ")[0], 0, 100, 3),
        ("duplicate-final", s + s, 0, 100, 1),
    ]:
        with patch.object(Path, "read_text", return_value=content), redirect_stdout(StringIO()):
            try:
                result = check(Path("synthetic"), minutes, batches)
            except ValueError:
                result = 1
            if result != expected:
                raise AssertionError((name, result, expected))
        print("ok", name, "exit", result)


if __name__ == "__main__":
    run()
