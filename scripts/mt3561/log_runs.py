"""Share DiPlay export boundaries between consistency checks and run comparisons."""
from dataclasses import dataclass
import re


HEADER = re.compile(r"DiPlay log started .*?\bpid=([0-9]{1,10}) build=(\S+) monoMs=([0-9]{1,19})")
IDENTITY = re.compile(r"DiPlay variant=(standard|rust-shadow) code=([0-9]{1,9}) "
                      r"revision=([0-9a-f]{12}|unknown) detailed=(true|false)")
FILE_START = re.compile(r"--- (?:previous(?:-[0-9]+)?|diplay)\.log ---")
CLOCK = re.compile(r"(?:^|\s)monoMs=([0-9]{1,19}) (.*)$")
RUST = re.compile(r"\brust(?:Shadow|Checked|Diff|Recovery|Session|Media)=")


@dataclass
class Startup:
    header: tuple = ()
    identity: tuple = ()
    invalid: bool = False

    def mark(self, text):
        match = IDENTITY.fullmatch(text)
        if not match or (self.identity and self.identity != match.groups()):
            self.invalid = True
        else:
            self.identity = match.groups()

    def known(self):
        if not self.header or not self.identity or self.invalid:
            return False
        _, code, revision, _ = self.identity
        version = re.fullmatch(r"0\.3\.([0-9]{2})", self.header[1])
        return bool(version and int(version[1]) >= 34 and int(code) == 120 + int(version[1])
                    and revision not in ("unknown", "000000000000"))

    def label(self):
        return self.identity[0] if self.known() else "unknown"


def records(lines):
    """Yield (startup, line). None marks a boundary even when the final log is empty."""
    current = Startup()
    seen = {}
    boundary = False
    for line in lines:
        line = line.strip()
        if FILE_START.fullmatch(line):
            boundary = True
            continue
        if line.startswith("DiPlay log started"):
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
            current = Startup(invalid=True)
            yield current, None
            boundary = False
        if "DiPlay variant=" in line:
            current.mark(line[line.index("DiPlay variant="):])
            yield current, None
        else:
            yield current, line
