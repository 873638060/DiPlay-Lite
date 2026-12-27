"""Share DiPlay export boundaries between consistency checks and run comparisons."""
from dataclasses import dataclass
import re


HEADER = re.compile(r"DiPlay log started .*?\bpid=([0-9]{1,10}) build=(\S+) monoMs=([0-9]{1,19})")
IDENTITY = re.compile(r"DiPlay variant=(standard|rust-shadow) code=([0-9]{1,9}) "
                      r"revision=([0-9a-f]{12}|unknown) detailed=(true|false)")
FILE_START = re.compile(r"--- (?:previous(?:-[0-9]+)?|diplay)\.log ---")
CLOCK = re.compile(r"(?:^|\s)monoMs=([0-9]{1,19}) (.*)$")
RUST = re.compile(r"\brust(?:Shadow|Checked|Diff|Recovery|Session|Media)=")
MEDIA_DOMAINS = ("navigation", "video", "touch", "link")
MEDIA_BASE = re.compile(r"DiPlay mediaBase" + "".join(
    rf" {name}=([0-9]{{1,19}})" for name in MEDIA_DOMAINS))


@dataclass
class Startup:
    header: tuple = ()
    identity: tuple = ()
    invalid: bool = False
    media_base: tuple = ()
    incomplete: bool = False

    def mark(self, text):
        match = IDENTITY.fullmatch(text)
        if not match or (self.identity and self.identity != match.groups()):
            self.invalid = True
        else:
            self.identity = match.groups()
            if self.media_base and self.identity[0] == "standard":
                self.invalid = True

    def version(self):
        version = self.header and re.fullmatch(r"0\.3\.([1-9][0-9]{1,2})", self.header[1])
        return int(version[1]) if version else 0

    def needs_base(self):
        return self.identity[:1] == ("rust-shadow",) and self.version() >= 37

    def base_missing(self):
        return self.needs_base() and (self.incomplete or not self.media_base)

    def mark_base(self, text):
        match = MEDIA_BASE.fullmatch(text)
        if not match or self.identity[:1] == ("standard",):
            self.invalid = True
            return
        values = tuple(map(int, match.groups()))
        if max(values) >= 1 << 63 or (self.media_base and self.media_base != values):
            self.invalid = True
            return
        self.media_base = values

    def baseline(self, name):
        if not self.needs_base():
            return 0  # 0.3.34–0.3.36 used cumulative process totals.
        return self.media_base[MEDIA_DOMAINS.index(name)] if self.media_base else None

    def known(self):
        if not self.header or not self.identity or self.invalid:
            return False
        _, code, revision, _ = self.identity
        version = self.version()
        return (version >= 34 and int(code) == 120 + version
                and revision not in ("unknown", "000000000000"))

    def label(self):
        return self.identity[0] if self.known() else "unknown"


def records(lines):
    """Yield (startup, line). None marks a boundary even when the final log is empty."""
    current = Startup()
    seen = {}
    boundary = False
    marked = False
    for line in lines:
        line = line.strip()
        if FILE_START.fullmatch(line):
            boundary = True
            continue
        if line.startswith("DiPlay log started"):
            current.incomplete |= bool(current.header) and not marked
            marked = False
            match = HEADER.fullmatch(line)
            key = match.groups() if match else ()
            boundary = False
            if key and current.header == key:  # adjacent archived files repeat the startup header
                continue
            current = Startup(header=key, invalid=not key)
            if key:
                if key in seen:
                    seen[key].invalid = current.invalid = True
                seen[key] = current
            yield current, None
            continue
        if not line:
            continue
        if boundary:
            # Never assign a truncated segment's counters to the preceding startup.
            current.incomplete |= bool(current.header) and not marked
            marked = False
            current = Startup(invalid=True)
            yield current, None
            boundary = False
        if "DiPlay variant=" in line:
            current.mark(line[line.index("DiPlay variant="):])
            yield current, None
        elif "DiPlay mediaBase" in line:
            current.mark_base(line[line.index("DiPlay mediaBase"):])
            marked = True
            yield current, None
        else:
            if (not marked or not current.identity) and RUST.search(line):
                current.incomplete = True
            yield current, line
    current.incomplete |= bool(current.header) and not marked
