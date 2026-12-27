"""Check one process's detailed DiPlay R3 session log, grouped by host.

Exit 0 means observed samples were contiguous and matched, not hardware acceptance.
Exit 1 indicates missing or invalid records, an unavailable observer or differences.
Exit 2 indicates a usage or file error. Exit 3 means no session records were found.
"""
import argparse
from dataclasses import dataclass, field
from pathlib import Path
import re
import sys


NUM = r"[0-9]{1,19}"
HEADER = re.compile(rf"(v1|unavailable) host=({NUM}) checked=({NUM}) diff=({NUM})(.*)")
DETAIL = re.compile(rf" replay=\[session((?: {NUM}){{6}})\] rust=(-?{NUM})")
HOST = re.compile(rf"\bhost=({NUM})\b")
MAX_LONG = (1 << 63) - 1
MAX_INT = (1 << 31) - 1
MAX_TOKEN = (1 << 24) - 1


def valid_state(state):
    # Session ABI 1. Phase 0 is ready, 3 is closing, 4 is stopped.
    phase, waiting, token = state & 7, state & 8, (state >> 4) & MAX_TOKEN
    return (0 <= state >> 28 <= MAX_INT and phase <= 4
            and not (phase == 0 and token)
            and not (phase >= 3 and (waiting or token)))


def valid_result(value, event):
    return valid_state(value >> 4) and (value & 15) in (0, event)


def parse_detail(text):
    match = DETAIL.fullmatch(text)
    if not match:
        raise ValueError
    fields = tuple(map(int, match[1].split()))
    state, event, source, token, flags, expected = fields
    rust = int(match[2])
    if not (valid_state(state) and 1 <= event <= 11 and source <= MAX_INT
            and token <= MAX_TOKEN and (token != 0) == (event in (6, 7, 11))
            and flags <= 3 and valid_result(expected, event)
            and -1 - MAX_LONG <= rust <= MAX_LONG):
        raise ValueError
    return fields, rust


@dataclass
class Host:
    checked: int = 0
    diff: int = 0
    next_state: int = 0
    samples: int = 0
    missing_head: int = 0
    missing_inside: int = 0
    repeated_or_reversed: int = 0
    broken_chain: int = 0
    bad_counter: int = 0
    mismatches: int = 0
    negative_results: int = 0
    unavailable: int = 0
    malformed: int = 0
    events: set = field(default_factory=set)

    def record(self, match):
        if not match:
            raise ValueError
        status, _, checked, diff, detail = match.groups()
        checked, diff = int(checked), int(diff)
        if not 0 <= diff <= checked <= MAX_LONG:
            raise ValueError
        if status == "unavailable":
            if detail:
                raise ValueError
            self.unavailable = 1
            if checked > self.checked:
                self.missing(checked - self.checked)
            if checked < self.checked or not 0 <= diff - self.diff <= checked - self.checked:
                self.bad_counter += 1
            self.checked, self.diff = max(self.checked, checked), max(self.diff, diff)
            return None
        if checked == 0:
            raise ValueError
        fields, rust = parse_detail(detail)
        state, event, _, _, _, expected = fields
        if self.unavailable or (rust >= 0 and not valid_result(rust, event)):
            raise ValueError
        self.events.add(event)
        self.samples += 1
        mismatch = int(rust != expected)
        self.mismatches += mismatch
        if rust < 0:
            self.negative_results += 1
            self.unavailable = 1  # The following disable line refers to the same observer.
        skipped = checked - self.checked - 1
        if skipped < 0:
            self.repeated_or_reversed += 1
            return None
        if skipped:
            self.missing(skipped)
        elif self.next_state != state:
            self.broken_chain += 1
        # One mismatch increments diff once. Unseen events may contribute further increments.
        if not mismatch <= diff - self.diff <= skipped + mismatch:
            self.bad_counter += 1
        self.checked, self.diff = checked, diff
        self.next_state = rust >> 4
        if rust < 0:
            return None
        return "session " + " ".join(map(str, fields))

    def missing(self, count):
        if self.checked == 0:
            self.missing_head += count
        else:
            self.missing_inside += count

    def failed(self):
        return any((self.diff, self.missing_head, self.missing_inside, self.repeated_or_reversed,
                    self.broken_chain, self.bad_counter, self.mismatches, self.unavailable,
                    self.malformed))


def inspect(lines, replay=None):
    hosts = {}
    unassigned = exported = 0
    for line in lines:
        _, marker, record = line.partition("rustSession=")
        if not marker:
            continue
        tag = HOST.search(record)
        if not tag or not 1 <= int(tag[1]) <= MAX_LONG:
            unassigned += 1
            continue
        host = hosts.setdefault(int(tag[1]), Host())
        try:
            row = host.record(HEADER.fullmatch(record.rstrip()))
        except ValueError:
            host.malformed += 1
            continue
        if row and replay is not None:
            print(row, file=replay)
            exported += 1
    for key, item in sorted(hosts.items()):
        events = ",".join(map(str, sorted(item.events))) or "-"
        print(f"host={key} samples={item.samples} checked={item.checked} diff={item.diff} "
              f"events={events} mismatches={item.mismatches} missing_head={item.missing_head} "
              f"missing_inside={item.missing_inside} repeated_or_reversed={item.repeated_or_reversed} "
              f"broken_chain={item.broken_chain} bad_counter={item.bad_counter} "
              f"negative_results={item.negative_results} unavailable={item.unavailable} "
              f"malformed={item.malformed}")
    print(f"hosts={len(hosts)} samples={sum(h.samples for h in hosts.values())} "
          f"unassigned_malformed={unassigned} exported={exported}")
    print("Log consistency only. Hardware acceptance and full scenario coverage are unverified.")
    if unassigned or any(host.failed() for host in hosts.values()):
        return 1
    return 0 if hosts else 3


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("log", type=Path)
    parser.add_argument("--replay", type=Path, help="Create a new file of numeric diplay-replay snapshots")
    args = parser.parse_args()
    try:
        with args.log.open(encoding="utf-8-sig", errors="replace") as lines:
            if args.replay is None:
                return inspect(lines)
            with args.replay.open("x", encoding="ascii", newline="\n") as output:
                return inspect(lines, output)
    except FileExistsError:
        print("Replay target already exists. Nothing overwritten.", file=sys.stderr)
    except OSError:
        print("Cannot read log or write replay file.", file=sys.stderr)
    return 2


if __name__ == "__main__":
    sys.exit(main())
