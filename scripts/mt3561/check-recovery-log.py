"""Inspect sampled R2 counters, never sum cumulative values from different instances.

Exit 0 requires positive samples in all five domains without observed issues.
Exit 1 signals differences, unavailable observers or malformed records.
Exit 2 means a usage or file error. Exit 3 means incomplete sample coverage.
"""
import argparse
from dataclasses import dataclass
from pathlib import Path
import re
import sys


KINDS = {"retry": range(1, 6), "tcp": range(30, 38), "silence": (10,),
         "video": (20, 21), "reconnect": (40, 41)}
HEADER = re.compile(r"(v1|unavailable) domain=([a-z]+) checked=([0-9]{1,19}) diff=([0-9]{1,19})(.*)")
DETAIL = re.compile(r" kind=([0-9]{1,2})(?: kotlin=(-?[0-9]{1,19}) rust=(-?[0-9]{1,19})"
                    r" replay=\[recovery((?: -?[0-9]{1,19}){8})\])?")


def integer(token, bits=64):
    value = int(token)
    if not -(1 << (bits - 1)) <= value < (1 << (bits - 1)):
        raise ValueError
    return value


@dataclass
class Domain:
    max_checked: int = 0
    max_diff: int = 0
    unavailable: int = 0
    malformed: int = 0
    samples: bool = False

    def record(self, match):
        status, name, checked, diff, detail = match.groups()
        checked, diff = integer(checked), integer(diff)
        if diff > checked:
            raise ValueError
        self.max_checked = max(self.max_checked, checked)
        self.max_diff = max(self.max_diff, diff)
        if status == "unavailable":
            self.unavailable += 1
            if detail:
                raise ValueError
            return
        event = DETAIL.fullmatch(detail)
        if not event or int(event[1]) not in KINDS[name]:
            raise ValueError
        row = None
        if event[4]:
            kotlin, rust = integer(event[2]), integer(event[3])
            fields = [integer(s, 32 if i < 2 else 64) for i, s in enumerate(event[4].split())]
            if not diff or kotlin == rust or fields[0] != int(event[1]) or fields[-1] != kotlin:
                raise ValueError
            row = "recovery " + " ".join(map(str, fields))
        self.samples |= checked > 0
        return row


def inspect(lines, replay=None):
    domains = {key: Domain() for key in KINDS}
    unknown = exported = 0
    for line in lines:
        _, marker, record = line.partition("rustRecovery=")
        if not marker:
            continue
        match = HEADER.fullmatch(record.rstrip())
        tag = re.search(r"\bdomain=([a-z]+)\b", record)
        domain = domains.get(tag[1]) if tag else None
        if domain is None:
            unknown += 1
            continue
        try:
            if not match:
                raise ValueError
            row = domain.record(match)
        except ValueError:
            domain.malformed += 1
            continue
        if row and replay is not None:
            print(row, file=replay)
            exported += 1
    for name, item in domains.items():
        print(f"{name:9} max_checked={item.max_checked} max_diff={item.max_diff} "
              f"unavailable={item.unavailable} no_samples={int(not item.samples)} malformed={item.malformed}")
    print(f"unassigned_malformed={unknown} exported={exported}")
    if unknown or any(d.malformed or d.max_diff or d.unavailable for d in domains.values()):
        return 1
    return 0 if all(d.samples for d in domains.values()) else 3


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("log", type=Path)
    parser.add_argument("--replay", type=Path, help="Create a new diplay-replay input of numeric mismatches")
    args = parser.parse_args()
    try:
        with args.log.open(encoding="utf-8-sig", errors="replace") as lines:
            if args.replay is None:
                return inspect(lines)
            with args.replay.open("x", encoding="ascii", newline="\n") as output:
                return inspect(lines, output)
    except FileExistsError:
        print("Replay target already exists. Refusing to overwrite it.", file=sys.stderr)
    except OSError:
        print("Cannot read log or create replay file.", file=sys.stderr)
    return 2


if __name__ == "__main__":
    sys.exit(main())
