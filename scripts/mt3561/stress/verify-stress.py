"""Check a run-stress.ps1 result and detect gaps. No timestamps from device logs are consulted."""
from datetime import datetime
from pathlib import Path
import argparse
import re
import sys


def require(condition, message):
    if not condition:
        raise ValueError(message)


def timestamp(raw):
    # Python 3.9 expects 3 or 6 fractional digits. Instant.now() may emit nine.
    return datetime.fromisoformat(re.sub(r"(\.\d{6})\d{3}Z$", r"\1Z", raw).replace("Z", "+00:00"))


def check(path, minutes, batches):
    lines = path.read_text(encoding="utf-8-sig").splitlines()
    require(len(lines) >= 3, "waiting for first completed batch")
    require(re.fullmatch(r"jniSha256=[0-9A-Fa-f]{64} kotlinSha256=[0-9A-Fa-f]{64}", lines[0]),
            "absent build identity")
    require(lines[1].startswith("START "), "missing invocation")
    settings = dict(token.split("=", 1) for token in lines[1].split()[1:])
    started = timestamp(settings["utc"])
    expected_batches = max(batches, int(settings["minBatches"]))
    expected_ms = max(minutes, int(settings["minMinutes"])) * 60_000
    prev = {}
    fields = ("batches", "checks", "wirelessChecks", "navChecks", "videoChecks", "touchChecks")
    clock = count = gap = 0
    max_live = 0
    max_heap = 0
    complete = False
    for line in lines[2:]:
        require(not complete, "trailing records after PASS")
        state, *values = line.split()
        require(state in ("HEARTBEAT", "PASS"), "failure or unexpected line")
        complete = state == "PASS"
        raw = dict(tok.split("=", 1) for tok in values)
        current = timestamp(raw.pop("utc"))
        row = {k: int(v) for k, v in raw.items()}
        n = row["batches"]
        require(n > 0 and row["diff"] == 0, "nonzero differences or empty batch")
        require(row["sessions"] == row["reconnect"] == n * 1_000, "wireless count mismatch")
        require(row["navPackets"] == row["videoFrames"] == n * 100_000, "media count mismatch")
        require(row["touchEvents"] == n * 10_000, "touch count mismatch")
        require(row["checks"] == sum(row[k] for k in fields[2:]), "JNI count mismatch")
        require(row["wirelessChecks"] >= n * 10_000 and row["navChecks"] >= row["navPackets"]
                and row["videoChecks"] >= row["videoFrames"] and row["touchChecks"] >= row["touchEvents"],
                "missing observer coverage")
        require(all(row[k] >= prev.get(k, 0) for k in fields), "counter went backwards")
        require(complete or n > prev.get("batches", 0), "no progress")
        require(row["threads"] > 0 and row["heapKiB"] > 0, "missing JVM statistics")
        delta = row["elapsedMs"] - clock
        require(delta >= 0, "time went backwards")
        gap = max(gap, delta)
        clock = row["elapsedMs"]
        prev = row
        max_live = max(max_live, row["threads"])
        max_heap = max(max_heap, row["peakSampledKiB"])
        count += 1
    require(abs((current - started).total_seconds() * 1000 - clock) <= 15_000,
            "wall clock and measured duration disagree")
    require(gap <= 150_000, "monitor gap longer than 150 seconds")
    if complete:
        require(clock >= expected_ms and prev["batches"] >= expected_batches, "insufficient runtime or coverage")
    print("PASS" if complete else "PARTIAL",
          "elapsedMs=%d observations=%d maxGapMs=%d batches=%d checks=%d diff=0" %
          (clock, count, gap, prev["batches"], prev["checks"]),
          "maxObservedThreads=%d maxSampledHeapKiB=%d slowestBatchMs=%d" %
          (max_live, max_heap, prev["slowestBatchMs"]))
    return 0 if complete else 3


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("report", type=Path)
    parser.add_argument("--minutes", type=int, default=0)
    parser.add_argument("--batches", type=int, default=1)
    args = parser.parse_args()
    try:
        sys.exit(check(args.report, args.minutes, args.batches))
    except (KeyError, ValueError, OSError, TypeError, OverflowError) as error:
        print("INCOMPLETE OR INVALID", type(error).__name__, str(error)[:120])
        sys.exit(1)
