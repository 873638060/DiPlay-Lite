"""Summarize one DiPlay export, or compare the last logged session in each A1 B A2 export.

Reads local files only. Outputs fixed metric names and numbers. See 对比工具.md for units.
For shadow 0.3.37+, media_new_* is the per-domain increase since activity start.
Use check-rust-log.py to require coverage of every domain.
"""
import argparse
from collections import Counter
from pathlib import Path
import re
import runpy
import sys


LOG = runpy.run_path(str(Path(__file__).with_name("log_runs.py")))
# An identity marker certifies only the build flavor. Require evidence that at
# least one observer actually ran. Use check-rust-log.py to check every domain.
OBSERVER = re.compile(r"\brust(?:Shadow=v1 rustChecked=([0-9]{1,10}) rustDiff=0|"
                      r"(?:Media=v1 domain=(?P<media>navigation|video|touch|link)|"
                      r"Recovery=v1 domain=(?:retry|tcp|silence|video|reconnect)|"
                      r"Session=v1 host=[1-9][0-9]{0,18}) checked=(?P<checked>[0-9]{1,19}) diff=0)(?=\s|$)")
CONNECTION = re.compile(r"CONNECTION_DIAGNOSTIC attempt=(\d+) run=\d+ phase=\w+ "
                        r"(?:(start|teardown begin) transport=(\w+)|stage=(?:Failed|ControlEnded))\b")
TOUCH = re.compile(r"\btouch2frame avg=-?\d+ms max=([0-9]{1,18})ms n=([0-9]{1,18}) "
                   r"touchSendMax=([0-9]{1,18})ms .*?\btouchToOutputMax=([0-9]{1,18})ms\b")
STAGES = ("sourceGap", "arrivalGap", "intervalExcess", "submitGap", "codecResidence")
READ_TIMES = re.compile(r"\breadMonoMs=\[([0-9]{1,19}-[0-9]{1,19}(?:,[0-9]{1,19}-[0-9]{1,19}){0,3})\](?=\s|$)")


def numbers(text, *names):
    """Only accept unique, nonnegative integer fields with the requested names."""
    found = {}
    for token in text.split():
        key, _, value = token.partition("=")
        if key in names:
            if key in found or not re.fullmatch("[0-9]{1,18}", value):
                raise ValueError
            found[key] = int(value)
    return (found[key] for key in names)


def overlapping(audio, video):
    """Count each located audio wait once if any located video wait overlaps by >=200 ms."""
    # All intervals last at least 250 ms. Discard video waits that end too early
    # for this or any later audio wait. The remaining earliest start is sufficient.
    ordered = iter(sorted(video))
    current = next(ordered, None)
    hits = 0
    for start, end in sorted(audio):
        while current and current[1] < start + 200:
            current = next(ordered, None)
        if current and current[0] <= end - 200:
            hits += 1
    return hits


class Run:
    def __init__(self, startup):
        self.startup = startup
        self.header = startup.header
        self.start = None
        self.count = Counter()
        self.peak = {}
        self.times = {"audio101": [], "video": []}
        self.skipped = 0
        self.shadow = False
        self.non_media_active = False
        self.media = {}
        self.issue = False

    @property
    def active(self):
        return self.non_media_active or any(self.new_media(name) for name in self.media)

    def new_media(self, name):
        if self.startup.base_missing() or name not in self.media:
            return None
        return self.media[name] - self.startup.baseline(name)

    def maximum(self, key, value):
        self.peak[key] = max(self.peak.get(key, 0), value)

    def receive(self, name, text):
        packets, ms, waits, longest = numbers(text, "packets", "windowMs", "readsOver250Ms", "readMaxMs")
        if waits > packets or (longest >= 250) != (waits > 0):
            raise ValueError
        if name == "audio101":
            gaps, after = numbers(text, "seqForwardGaps", "seqMissingAfterReadOver250Ms")
            if after > gaps or (after and not waits):
                raise ValueError
            self.count.update(audio101_forward=gaps, audio101_after_long=after)
        self.count[name + "_windows"] += 1
        self.count[name + "_packets"] += packets
        self.count[name + "_window_ms"] += ms
        self.count[name + "_reads_ge250"] += waits
        if packets:
            self.maximum(name + "_read_max_ms", longest)
        # Only the first four long reads in a window have timestamps.
        if "readMonoMs=" in text:
            match = READ_TIMES.search(text)
            if not match:
                raise ValueError
            spans = [tuple(map(int, pair.split("-"))) for pair in match[1].split(",")]
            if len(spans) > waits or any(end - start < 250 for start, end in spans):
                raise ValueError
            self.times[name].extend(spans)

    def cadence(self, text):
        match = re.search(r"\bstage=(\w+)\b", text)
        if not match or match[1] not in STAGES:
            return  # Never merge paired event records, sampled percentiles or other stages.
        name = match[1]
        n, ge100, peak = numbers(text, "n", "ge100", "maxUs")
        if ge100 > n or (peak >= 100_000) != (ge100 > 0):
            raise ValueError
        self.count[name + "_n"] += n
        self.count[name + "_ge100"] += ge100
        if n:
            self.maximum(name + "_max_ms", peak / 1000)

    def prompt(self, text):
        finish = text.split("=", 1)[1].split(" ", 1)[0]
        if finish not in ("drained", "deadline", "cancelled", "error"):
            raise ValueError
        missing, concealed, pending = numbers(text, "missing", "concealed", "pendingBytes")
        if concealed > missing:
            raise ValueError
        # A head of -1 means pendingBytes=0 is a placeholder, not an empty track.
        # Older reports had no head field. Retain their original denominator and
        # expose its contribution rather than inferring it from tailSignalMs.
        heads = re.findall(r"(?:^|\s)tailHeadFrames=(\S*)", text)
        if heads and (len(heads) != 1 or not re.fullmatch("-1|[0-9]{1,10}", heads[0])
                      or int(heads[0]) > 0xffffffff):
            raise ValueError
        known = not heads or heads[0] != "-1"
        # Historical logs have no per-prompt tail signal measurements.
        if any(key in text for key in ("tailSignalMs=", "unwrittenBytes=", "zeroStreakMs=")):
            values = re.findall(r"(?:^|\s)tailSignalMs=(\S+)", text)
            if len(values) != 1 or not re.fullmatch("-1|[0-9]{1,18}", values[0]):
                raise ValueError
            signal = int(values[0])
            unwritten, stalled = numbers(text, "unwrittenBytes", "zeroStreakMs")
            self.count.update(tail_samples=1, tail_unknown=int(signal < 0), tail_known=int(signal >= 0),
                              tail_pending_signal=int(signal > 0),
                              deadline_pending_signal=int(finish == "deadline" and signal > 0),
                              unwritten_prompts=int(unwritten > 0), unwritten_bytes=unwritten)
            self.maximum("zero_streak_max_ms", stalled)
            if signal >= 0:
                self.maximum("tail_signal_max_ms", signal)
        self.count.update(prompts=1, prompts_with_gap=int(missing > 0),
                          prompt_missing=missing, prompt_concealed=concealed,
                          pending_known=int(known), pending_unknown=int(not known), pending_legacy=int(not heads),
                          deadline_pending=int(known and finish == "deadline" and pending > 0),
                          cancelled=int(finish == "cancelled"), prompt_errors=int(finish == "error"))

    def consume(self, text, mono):
        if LOG["RUST"].search(text):
            self.shadow = True
            observation = OBSERVER.search(text)
            if not observation or LOG["RUST"].search(text, 0, observation.start()) or LOG["RUST"].search(text, observation.end()):
                self.issue = True
            else:
                count = int(observation[1] or observation["checked"])
                domain = observation["media"]
                if count >= (1 << (31 if observation[1] else 63)):
                    self.issue = True
                elif domain:
                    if count < max(self.media.get(domain, 0), self.startup.baseline(domain) or 0):
                        self.issue = True
                    else:
                        self.media[domain] = count
                else:
                    self.non_media_active |= count > 0
        if "logDroppedTotal=" in text:
            dropped, = numbers(text, "logDroppedTotal")
            self.maximum("log_dropped_peak", dropped)
        if "observing=true scanResultMonoMs=" in text:
            scan = re.search(r"\bscanResultMonoMs=([0-9]{1,10})\[[0-9,]*\](?=\s|$)", text)
            if not scan:
                raise ValueError
            # PassiveWifiEvents.take resets the count and lists at most six timestamps.
            self.count["scan_broadcasts"] += int(scan[1])
        if text.startswith("Audio: prompt finish="):
            self.prompt(text)
        elif text.startswith("Receive: audio type=101 "):
            self.receive("audio101", text)
        elif text.startswith("Receive: video "):
            self.receive("video", text)
        elif text.startswith(("Cadence stream=110 ", "Video: Cadence stream=110 ")):
            self.cadence(text)
        elif text.startswith("Video: video stats rx="):
            touch = TOUCH.search(text)
            if not touch or "output=submitted" not in text:
                raise ValueError
            frame, pairs, send, submit = map(int, touch.groups())
            self.count.update(touch_frame_pairs=pairs, touch_submit_positive_windows=int(submit > 0))
            if pairs:
                self.maximum("touch_to_frame_max_ms", frame)
            if send:
                self.maximum("touch_send_max_ms", send)
            if submit:  # A matching decoder output can arrive in a later window with n=0.
                self.maximum("touch_to_submit_max_ms", submit)
        elif text.startswith("Video: new surface: first frame submitted after "):
            match = re.fullmatch(r"Video: new surface: first frame submitted after ([0-9]{1,18})ms", text)
            if not match:
                raise ValueError
            self.count["surface_first_n"] += 1
            self.maximum("surface_first_max_ms", int(match[1]))
        elif text.startswith("CONNECTION_DIAGNOSTIC "):
            event = CONNECTION.match(text)
            if event and event[2] == "start":
                self.start = None
                if event[3] == "WIRELESS":
                    self.count.update(wireless_starts=1, wireless_first_n=0)
                    if mono is not None:
                        self.start = (event[1], mono)
            elif event and self.start and event[1] == self.start[0]:
                self.start = None
        elif text == "Video: first frame submitted" and self.start is not None:
            start, self.start = self.start[1], None
            if mono is None or mono < start:
                raise ValueError
            self.count["wireless_first_n"] += 1
            self.maximum("wireless_first_max_ms", mono - start)

    def metrics(self):
        data = {"header_present": int(bool(self.header)), "rust_marker_seen": int(self.shadow),
                "build_known": int(self.startup.known()), "shadow_active": int(self.active),
                "shadow_issue": int(self.issue),
                "invalid_rows": self.skipped}
        required = self.startup.needs_base()
        valid = required and not self.startup.base_missing() and not self.startup.invalid
        data["media_base_complete"] = int(valid) if required else None
        for name in LOG["MEDIA_DOMAINS"]:
            data["media_new_" + name] = self.new_media(name) if valid else None

        def add(*names):
            for name in names:
                data[name] = self.count.get(name, self.peak.get(name))

        def rate(key, numerator, denominator, scale=100):
            total = self.count[denominator]
            data[key] = scale * self.count[numerator] / total if total else None

        add("log_dropped_peak", "scan_broadcasts", "prompts", "prompts_with_gap", "prompt_missing", "prompt_concealed",
            "pending_known", "pending_unknown", "pending_legacy", "deadline_pending",
            "cancelled", "prompt_errors", "tail_samples", "tail_known", "tail_unknown",
            "tail_pending_signal", "deadline_pending_signal", "tail_signal_max_ms",
            "unwritten_prompts", "unwritten_bytes", "zero_streak_max_ms")
        rate("prompts_with_gap_pct", "prompts_with_gap", "prompts")
        rate("deadline_pending_pct", "deadline_pending", "pending_known")
        rate("tail_pending_signal_pct", "tail_pending_signal", "tail_known")
        add("audio101_forward", "audio101_after_long")
        rate("audio101_forward_per100", "audio101_forward", "audio101_packets")
        for name in ("audio101", "video"):
            add(*(name + suffix for suffix in ("_windows", "_packets", "_window_ms",
                                               "_reads_ge250", "_read_max_ms")))
            rate(name + "_long_per_min", name + "_reads_ge250", name + "_window_ms", 60_000)
            data[name + "_located"] = len(self.times[name]) if self.count[name + "_windows"] else None
        audio, video = self.times["audio101"], self.times["video"]
        data["audio101_overlap200"] = overlapping(audio, video) if audio and video else None
        for name in STAGES:
            add(name + "_n", name + "_ge100", name + "_max_ms")
            rate(name + "_ge100_pct", name + "_ge100", name + "_n")
        add("touch_frame_pairs", "touch_send_max_ms", "touch_to_frame_max_ms",
            "touch_submit_positive_windows", "touch_to_submit_max_ms",
            "wireless_starts", "wireless_first_n", "wireless_first_max_ms",
            "surface_first_n", "surface_first_max_ms")
        return data


def read_runs(lines):
    runs = []
    current = None
    for startup, line in LOG["records"](lines):
        if current is None or current.startup is not startup:
            current = Run(startup)
            runs.append(current)
        if line is None:
            continue
        match = LOG["CLOCK"].search(line)
        try:
            current.consume(match[2] if match else line, int(match[1]) if match else None)
        except (ValueError, KeyError):
            current.skipped += 1
    # Ignore report metadata before the first startup. Keep a trailing empty run.
    if len(runs) > 1 and not (runs[0].header or runs[0].startup.invalid or runs[0].startup.identity
                              or runs[0].count or runs[0].shadow or runs[0].skipped):
        runs.pop(0)
    return runs or [Run(LOG["Startup"]())]


def comparable(key, values):
    return key.endswith(("_pct", "_per100", "_per_min", "_max_ms")) and None not in values


def validate(runs, duplicate):
    headers = [r.header for r in runs if r.header]
    if duplicate or len(headers) != len(set(headers)):
        return 1, "Duplicate file or startup."
    if any(r.skipped or r.startup.invalid for r in runs):
        return 1, "Malformed rows or conflicting startup markers."
    if not all(r.startup.known() for r in runs):
        return 3, "Unknown build identity. Logs through 0.3.33 are single-report only."
    if [r.startup.label() for r in runs] != ["standard", "rust-shadow", "standard"]:
        return 1, "Expected standard, rust-shadow, standard."
    if len({(r.header[1], *r.startup.identity[1:]) for r in runs}) != 1:
        return 1, "Version, code, revision or detail level differs."
    if runs[0].shadow or runs[2].shadow or runs[1].issue:
        return 1, "Conflicting Rust markers, unavailable observer or differing decisions."
    if runs[1].startup.base_missing():
        return 3, "Missing activity media baseline in B."
    if not runs[1].active:
        return 3, "No positive Rust observation in B."
    data = [r.metrics() for r in runs]
    if not any(comparable(k, [d[k] for d in data]) for k in data[0]):
        return 3, "No shared rate or peak across the three starts."
    return 0, ""


def table(names, runs, compare=False):
    columns = [run.metrics() for run in runs]
    names = names + (["B-A1", "B-A2"] if compare else [])
    print(f"{'metric':31}" + "".join(f" {name:>12}" for name in names))
    for key in columns[0]:
        values = [column[key] for column in columns]
        if compare:
            first, middle, last = values
            paired = comparable(key, values)
            values += [middle - ref if paired else None
                       for ref in (first, last)]
        cells = ["-" if v is None else f"{v:.3f}" if isinstance(v, float) else str(v) for v in values]
        print(f"{key:31}" + "".join(f" {cell:>12}" for cell in cells))


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("logs", type=Path, nargs="+", metavar="LOG")
    paths = parser.parse_args(argv).logs
    if len(paths) not in (1, 3):
        parser.error("Supply one log, or three logs in A1 B A2 order.")
    exports = []
    try:
        for path in paths:
            with path.open(encoding="utf-8-sig", errors="replace") as stream:
                exports.append(read_runs(stream))
        duplicate = any(path.samefile(other) for i, path in enumerate(paths) for other in paths[:i])
    except OSError:
        print("Cannot read a requested log.", file=sys.stderr)
        return 2
    if len(paths) == 1:
        runs = exports[0]
        table([f"S{i + 1}" for i in range(len(runs))], runs)
        if any(not r.startup.known() for r in runs):
            print("Unconfirmed build identity. Logs through 0.3.33 lack the variant marker.")
        if any(r.skipped or r.startup.invalid or (r.startup.needs_base() and r.issue) for r in runs):
            status = 1
        elif any(not any(r.count.values()) or r.startup.base_missing() or
                 (r.startup.needs_base() and not r.active) for r in runs):
            status = 3
        else:
            status = 0
    else:
        runs = [groups[-1] for groups in exports]
        status, reason = validate(runs, duplicate)
        print("Earlier groups excluded (A1 B A2):", *(len(groups) - 1 for groups in exports))
        table(["A1", "B", "A2"], runs, compare=not status)
        if status:
            print(reason, "Deltas withheld.")
    print("Observed rows only. Rates use recorded windows. No overall percentiles or physical display times.")
    print("A dash means missing or inapplicable. Percentage deltas use percentage points.")
    return status


if __name__ == "__main__":
    sys.exit(main())
