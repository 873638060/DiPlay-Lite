"""Inspect one or more detailed DiPlay startup logs. Keep the neighboring R2/R3 tools.

Exit 0 requires a known shadow build and positive samples in both R1 paths, all R2 domains,
R3 and all media domains, separately in each selected startup.
For 0.3.37+ media, max_checked is the increase since the activity's header.
max_diff remains cumulative for the process, including previous differences.
Exit 1 means a difference, unavailable observer, malformed data or broken continuity.
Exit 2 indicates a usage or file error. Exit 3 means missing sample coverage.
"""
import argparse
from dataclasses import dataclass
from pathlib import Path
import re
import runpy
import sys


HERE = Path(__file__).resolve().parent
LOG = runpy.run_path(str(HERE / "log_runs.py"))


def inspector(name, legacy):
    script = HERE / name
    if not script.is_file():
        script = HERE.parent / legacy / name
    return runpy.run_path(str(script))["inspect"]


RECOVERY = inspector("check-recovery-log.py", "lite-0.3.31")
SESSION = inspector("check-session-log.py", "lite-0.3.32")
KINDS = {"navigation": range(1, 10), "video": range(20, 26),
         "touch": (40, 41), "link": (60, 61, 62)}
NUM = r"[0-9]{1,19}"
WINDOW = re.compile(rf"rustShadow=(v1|unavailable) rustChecked=({NUM}) rustDiff=({NUM})(?=\s|$)")
WINDOW_FIELD = re.compile(r"rust(?:Shadow|Checked|Diff)=")
MEDIA = re.compile(rf"(v1|unavailable) domain=([a-z]+) checked=({NUM}) diff=({NUM})"
                   rf"(?: replay=\[media((?: -?{NUM}){{7}})\] rust=(-?{NUM}))?")
STATUS = {0: "matched", 1: "issue", 3: "missing"}


def integer(token, bits=64):
    value = int(token)
    if not -(1 << (bits - 1)) <= value < (1 << (bits - 1)):
        raise ValueError
    return value


@dataclass
class Counters:
    max_checked: int = 0
    max_diff: int = 0
    unavailable: bool = False
    malformed: int = 0
    first: tuple = ()

    def update(self, status, checked, diff, cumulative=False, base=0):
        if diff > checked or checked < base:
            raise ValueError
        checked -= base
        if cumulative and (checked < self.max_checked or diff < self.max_diff):
            self.malformed += 1
        self.max_checked = max(self.max_checked, checked)
        self.max_diff = max(self.max_diff, diff)
        self.unavailable |= status == "unavailable"

    def result(self):
        if self.max_diff or self.malformed or self.unavailable:
            return 1
        return 0 if self.max_checked else 3

    def summary(self):
        return (f"max_checked={self.max_checked} max_diff={self.max_diff} "
                f"unavailable={int(self.unavailable)} no_samples={int(not self.max_checked)} "
                f"malformed={self.malformed}")


def record_window(line, counts):
    # RustShadow.take resets each receiver's Int counters. Decrypt stats can follow.
    match = WINDOW.search(line)
    if not match or WINDOW_FIELD.search(line, 0, match.start()) or WINDOW_FIELD.search(line, match.end()):
        raise ValueError
    counts.update(match[1], integer(match[2], 32), integer(match[3], 32))


def record_media(match, counts, startup):
    status, name, checked, diff, detail, rust = match.groups()
    counts.update(status, integer(checked), integer(diff), cumulative=True,
                  base=startup.baseline(name) or 0)
    if not detail:
        return
    values = tuple(integer(field, 32 if i < 2 else 64) for i, field in enumerate(detail.split()))
    result = integer(rust)
    if not int(diff) or values[0] not in KINDS[name] or values[-1] < 0 or result == values[-1]:
        raise ValueError
    if values[0] == 9 and (not startup.known() or int(startup.identity[1]) < 156):
        raise ValueError
    # A process reports the same first difference on every subsequent snapshot.
    if counts.first and counts.first != (values, result):
        raise ValueError
    counts.first = (values, result)


def combine(results):
    if 1 in results:
        return 1
    return 3 if 3 in results else 0


def inspect_run(startup, lines, replay):
    windows = {"receive": Counters(), "timeline": Counters()}
    media = {key: Counters() for key in KINDS}
    unknown = exported = bad_window = 0
    for line in lines:
        if WINDOW_FIELD.search(line):
            paths = [key for key, marker in (("receive", "Receive: "), ("timeline", "Video timeline stats "))
                     if marker in line]
            if len(paths) != 1:
                bad_window += 1
                continue
            counts = windows[paths[0]]
            try:
                record_window(line, counts)
            except ValueError:
                counts.malformed += 1
        _, marker, record = line.partition("rustMedia=")
        if not marker:
            continue
        match = MEDIA.fullmatch(record.rstrip())
        if not match or match[2] not in media:
            unknown += 1
            continue
        counts = media[match[2]]
        try:
            record_media(match, counts, startup)
        except ValueError:
            counts.malformed += 1

    print("[R1] windows")
    for name, counts in windows.items():
        print(name, counts.summary())
    print(f"unassigned_malformed={bad_window}")
    print("[R2] recovery")
    r2 = RECOVERY(lines, replay)
    print("[R3] sessions")
    r3 = SESSION(lines, replay)
    if startup.base_missing():
        print("[media] missing activity baseline, samples withheld")
    elif startup.needs_base():
        print("[media] new checks since activity start, cumulative process differences")
    else:
        print("[media] cumulative process counters")
    for name, counts in media.items():
        if startup.base_missing():
            counts.max_checked = 0  # Still report differences and counter regressions.
        print(f"{name:10} {counts.summary()} first_replay={int(bool(counts.first))}")
        if replay is not None and counts.first:
            print("media", *counts.first[0], file=replay)
            exported += 1
    print(f"unassigned_malformed={unknown} exported={exported}")
    identity = 0 if startup.label() == "rust-shadow" and startup.identity[3] == "true" else 3
    if startup.invalid or (startup.label() == "standard" and lines):
        identity = 1
    results = {"R1": 1 if bad_window else combine([item.result() for item in windows.values()]),
               "R2": r2, "R3": r3,
               "media": 1 if unknown else combine([item.result() for item in media.values()]),
               "identity": identity}
    code = combine(results.values())
    print(" ".join(f"{key}={STATUS[value]}" for key, value in results.items()), f"exit={code}")
    return code


def select(stream, run=None):
    # Retain only numeric observation lines. A run still exists when it has no observations.
    groups = []
    for startup, line in LOG["records"](stream):
        if line is not None and not LOG["RUST"].search(line):
            continue
        if not groups or groups[-1][0] is not startup:
            groups.append((startup, []))
        if line is not None:
            groups[-1][1].append(line)
    if not groups:
        groups = [(LOG["Startup"](), [])]
    if run is not None and not 1 <= run <= len(groups):
        raise ValueError("No such run.")
    return [(i, *group) for i, group in enumerate(groups, 1) if run is None or i == run]


def report(groups, replay=None):
    if replay is not None and len(groups) != 1:
        raise ValueError("Choose a single --run N for --replay.")
    results = []
    for i, startup, lines in groups:
        print(f"[S{i}] variant={startup.label()}")
        if not startup.known():
            print("Build identity unconfirmed. Legacy logs through 0.3.33 lack the variant marker.")
        results.append(inspect_run(startup, lines, replay))
    code = combine(results)
    print(f"starts={len(results)} overall={STATUS[code]} exit={code}")
    print("Observed samples only. Hardware acceptance and full scenario coverage are unverified.")
    return code


def inspect(stream, replay=None, run=None):
    return report(select(stream, run), replay)


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("log", type=Path)
    parser.add_argument("--run", type=int, help="One-based startup number, defaults to all")
    parser.add_argument("--replay", type=Path, help="Create a new numeric diplay-replay input")
    args = parser.parse_args(argv)
    try:
        with args.log.open(encoding="utf-8-sig", errors="replace") as source:
            groups = select(source, args.run)
        if args.replay is None:
            return report(groups)
        if len(groups) != 1:
            raise ValueError("Choose a single --run N for --replay.")
        with args.replay.open("x", encoding="ascii", newline="\n") as output:
            return report(groups, output)
    except ValueError:
        print("Select a valid single --run N before exporting a replay.", file=sys.stderr)
        return 2
    except FileExistsError:
        print("Replay target already exists. Nothing overwritten.", file=sys.stderr)
    except OSError:
        print("Cannot read log, load neighboring tools or write replay file.", file=sys.stderr)
    return 2


if __name__ == "__main__":
    sys.exit(main())
