"""Run with python -B test_rust_log.py. No device or Rust toolchain is required."""
from contextlib import redirect_stderr, redirect_stdout
from io import StringIO
from pathlib import Path
import runpy
import unittest
from unittest.mock import patch


TOOL = runpy.run_path(str(Path(__file__).resolve().with_name("check-rust-log.py")))
START = "DiPlay log started 2007-05-13 01:45:35.606 pid=123 build=0.3.37 monoMs=100"
NEXT = START.replace("pid=123", "pid=124")
IDENTITY = "DiPlay variant=rust-shadow code=157 revision=abc123def456 detailed=true"
BASE = "DiPlay mediaBase navigation=0 video=0 touch=0 link=0"
R1 = "Receive: sample rustShadow=v1 rustChecked=12 rustDiff=0 decryptMaxUs=9"
TIMELINE = "Video timeline stats samples=8 rustShadow=v1 rustChecked=7 rustDiff=0"
R2 = [f"rustRecovery=v1 domain={name} checked=3 diff=0 kind={kind}"
      for name, kind in (("retry", 1), ("tcp", 30), ("silence", 10), ("video", 20), ("reconnect", 40))]
R3 = "rustSession=v1 host=1 checked=1 diff=0 replay=[session 0 1 0 0 0 17] rust=17"
MEDIA = [f"rustMedia=v1 domain={name} checked=5 diff=0"
         for name in ("navigation", "video", "touch", "link")]
FULL = [R1, TIMELINE, *R2, R3, *MEDIA]
RECOVERY_DIFF = ("rustRecovery=v1 domain=retry checked=4 diff=1 kind=1 kotlin=16001 rust=0 "
                 "replay=[recovery 1 0 0 0 0 0 0 16001]")
MEDIA_DIFF = ("rustMedia=v1 domain=navigation checked=6 diff=1 "
              "replay=[media 8 1 -1 0 0 0 0] rust=-1")


def check(lines):
    log = StringIO(START + "\n" + IDENTITY + "\n" + BASE + "\n" +
                   "".join("01:02:03 PRIVATE " + line + "\r\n" for line in lines))
    results, replay = StringIO(), StringIO()
    with redirect_stdout(results):
        code = TOOL["inspect"](log, replay)
    return code, results.getvalue(), replay.getvalue()


def exported(lines, run=None, save=False):
    stream, summary, replay = StringIO("\n".join(lines)), StringIO(), StringIO()
    with redirect_stdout(summary):
        code = TOOL["inspect"](stream, replay if save else None, run)
    return code, summary.getvalue(), replay.getvalue()


class RustLogTest(unittest.TestCase):
    def test_recreated_page_needs_new_samples_in_every_domain(self):
        first = [START, IDENTITY, BASE, *FULL]
        same_pid = START.replace("monoMs=100", "monoMs=500")
        got = BASE.replace("=0", "=5")
        second = [same_pid, IDENTITY, got, *FULL]
        code, summary, _ = exported(first + second, 2)
        self.assertEqual(3, code)
        self.assertEqual(4, summary.count("max_checked=0 max_diff=0"))
        self.assertEqual(3, exported(first + second)[0])
        fresh = [line.replace("checked=5", "checked=6") for line in MEDIA]
        for stale in range(4):
            samples = [x for i, x in enumerate(fresh) if i != stale]
            self.assertEqual(3, exported(first + second + samples, 2)[0])
        code, summary, _ = exported(first + second + fresh + fresh, 2)
        self.assertEqual(0, code)
        self.assertEqual(4, summary.count("max_checked=1 max_diff=0"))
        self.assertEqual(1, exported(second + fresh + MEDIA)[0])
        self.assertEqual(1, exported([same_pid, IDENTITY, got.replace("touch=5", "touch=6"), *FULL])[0])
        self.assertEqual(1, exported([*second, MEDIA[1].replace("diff=0", "diff=1")])[0])

    def test_037_shadow_requires_matching_baselines_legacy_does_not(self):
        self.assertEqual(3, exported([START, IDENTITY, *FULL])[0])
        for version in (34, 35, 36, 37, 38):
            header = START.replace("0.3.37", f"0.3.{version}")
            identity = IDENTITY.replace("157", str(120 + version))
            rows = [header, identity, *FULL]
            self.assertEqual(3 if version >= 37 else 0, exported(rows)[0])
        self.assertEqual(1, exported([START, IDENTITY.replace("rust-shadow", "standard"), BASE])[0])
        for bad in (BASE + " PRIVATE", BASE.replace("=0", "=-1"),
                    BASE.replace("touch=0", "video=0"), BASE.replace("=0", "=9223372036854775808"),
                    BASE.replace(" link=0", "")):
            code, text, _ = exported([START, IDENTITY, bad, *FULL])
            self.assertEqual(1, code)
            self.assertNotIn("PRIVATE", text)

    def test_rotation_preserves_page_baseline_and_high_water_mark(self):
        base = BASE.replace("link=0", "link=2")
        first = ["--- previous.log ---", START, IDENTITY, base, *FULL]
        header = ["--- diplay.log ---", START, IDENTITY]
        result = exported([*first, *header, "monoMs=101 " + base, *MEDIA])
        self.assertEqual(0, result[0])
        self.assertIn("max_checked=3 max_diff=0", result[1])
        self.assertEqual(1, exported([*first, *header, BASE, *MEDIA])[0])
        self.assertEqual(3, exported([*first, *header, *MEDIA])[0])
        self.assertEqual(1, exported([*first, *header, base, MEDIA[-1].replace("=5", "=4")])[0])

    def test_baselines_are_domain_specific_up_to_signed_long(self):
        maximum = (1 << 63) - 1
        base = f"DiPlay mediaBase navigation={maximum-1} video=1 touch=2 link=3"
        data = [START, IDENTITY, base, R1, TIMELINE, *R2, R3,
                MEDIA[0].replace("=5", f"={maximum}"), *MEDIA[1:]]
        code, summary, _ = exported(data)
        self.assertEqual(0, code)
        for name, expected in (("navigation", 1), ("video", 4), ("touch", 3), ("link", 2)):
            self.assertIn(f"{name:10} max_checked={expected} max_diff=0", summary)
        data[2] = base.replace(str(maximum - 1), str(maximum))
        self.assertEqual(3, exported(data)[0])
        self.assertEqual(1, exported([*data, MEDIA[0].replace("=5", f"={maximum+1}")])[0])

    def test_baseline_must_precede_observations_in_every_archive(self):
        data = [START, IDENTITY, BASE, *FULL]
        self.assertEqual(3, exported([START, IDENTITY, R1, *data[2:]])[0])
        self.assertEqual(3, exported([START, IDENTITY, *data])[0])
        self.assertEqual(3, exported([*data, START, IDENTITY])[0])
        self.assertEqual(1, exported([START, IDENTITY, *FULL, MEDIA_DIFF])[0])

    def test_different_incomplete_processes_cannot_cover_each_other(self):
        log = [START, IDENTITY, BASE, R1, TIMELINE, *R2, R3, NEXT, IDENTITY, BASE, *MEDIA]
        code, text, _ = exported(log)
        self.assertEqual(3, code)
        self.assertIn("starts=2 overall=missing", text)
        self.assertNotIn("pid=", text)
        self.assertNotIn("abc123", text)
        self.assertEqual(3, exported(log, 1)[0])
        self.assertEqual(3, exported(log, 2)[0])

    def test_identical_host_ids_and_reset_counters_are_process_local(self):
        for next_header in (NEXT, START.replace("monoMs=100", "monoMs=101")):
            data = [START, IDENTITY, BASE, *FULL, next_header, IDENTITY, BASE, *FULL]
            code, text, _ = exported(data)
            self.assertEqual(0, code)
            self.assertIn("starts=2 overall=matched", text)
            self.assertEqual(2, text.count("host=1 samples=1"))
            self.assertEqual(1, exported(data, 2, True)[2].count("session "))
            with self.assertRaises(ValueError):
                exported(data, save=True)
            with self.assertRaises(ValueError):
                exported(data, 3)
            self.assertEqual(1, exported([*data, START, IDENTITY, *FULL])[0])

    def test_adjacent_archives_share_state_and_marker_may_be_timestamped(self):
        data = ["report", "--- previous.log ---", START, IDENTITY, BASE, R1, TIMELINE, *R2,
                "--- diplay.log ---", START, "01:00:00.123 monoMs=100 " + IDENTITY, BASE, R3, *MEDIA]
        code, text, _ = exported(data)
        self.assertEqual(0, code)
        self.assertIn("starts=1 overall=matched", text)
        self.assertEqual(1, exported([*data, START, IDENTITY.replace("true", "false")])[0])
        self.assertEqual(1, exported([*data, "--- diplay.log ---", R1])[0])
        self.assertEqual(3, exported([*data, NEXT])[0])
        self.assertEqual(0, exported([*data, NEXT], 1)[0])

    def test_identity_is_required_and_regular_cannot_emit_rust_samples(self):
        for log in (FULL, [START, *FULL], [START.replace("37", "33"), *FULL],
                    [START, IDENTITY.replace("abc123def456", "unknown"), *FULL],
                    [START, IDENTITY.replace("true", "false"), *FULL]):
            self.assertEqual(3, exported(log)[0])
        self.assertEqual(1, exported([START, IDENTITY.replace("rust-shadow", "standard"), *FULL])[0])
        self.assertEqual(1, exported([START, IDENTITY + " PRIVATE", *FULL])[0])

    def test_receive_and_frame_timeline_need_independent_positive_samples(self):
        self.assertEqual(3, check([*FULL[1:], TIMELINE])[0])
        self.assertEqual(3, check([R1, *R2, R3, *MEDIA])[0])
        self.assertEqual(3, check([R1, TIMELINE.replace("=7", "=0"), *R2, R3, *MEDIA])[0])
        self.assertEqual(1, check([*FULL, TIMELINE.replace("timeline stats", "unknown")])[0])
        self.assertEqual(1, check([*FULL, TIMELINE.replace("Diff=0", "Diff=1")])[0])

    def test_multiple_starts_require_selection_before_opening_replay(self):
        text = "\n".join([START, IDENTITY, BASE, *FULL, NEXT, IDENTITY, BASE, *FULL])
        with redirect_stderr(StringIO()), patch.object(Path, "open", side_effect=[StringIO(text)]) as opened:
            self.assertEqual(2, TOOL["main"](["input", "--replay", "output"]))
            self.assertEqual(1, opened.call_count)

    def test_complete_and_repeated_counters_are_not_added(self):
        code, summary, replay = check([*FULL, *MEDIA, R1, R1.replace("12", "1")])
        self.assertEqual(0, code)
        self.assertIn("R1=matched R2=matched R3=matched media=matched", summary)
        self.assertIn("max_checked=12 max_diff=0", summary)
        self.assertEqual(4, summary.count("max_checked=5 max_diff=0"))
        self.assertEqual("session 0 1 0 0 0 17\n", replay)
        self.assertNotIn("PRIVATE", summary)

    def test_each_missing_section_or_domain_is_inconclusive(self):
        self.assertEqual(3, check([])[0])
        for row in FULL:
            with self.subTest(row=row):
                self.assertEqual(3, check([line for line in FULL if row != line])[0])
        zero = [R1.replace("12", "0"), *R2, R3, *MEDIA]
        self.assertEqual(3, check(zero)[0])
        self.assertEqual(3, check([*FULL[:-1], MEDIA[-1].replace("=5", "=0")])[0])

    def test_issues_override_missing_samples_and_never_disclose_log_prefix(self):
        for bad in (R1.replace("Diff=0", "Diff=1"), R1.replace("v1", "unavailable"),
                    "rustChecked=8 rustDiff=0", R1.replace("12", "2147483648"),
                    "rustRecovery=unavailable domain=video checked=0 diff=0",
                    "rustSession=unavailable host=1 checked=0 diff=0",
                    "rustMedia=unavailable domain=touch checked=0 diff=0",
                    MEDIA[1].replace("diff=0", "diff=1"), MEDIA[2].replace("touch", "PRIVATE")):
            with self.subTest(bad=bad):
                code, summary, replay = check([bad])
                self.assertEqual(1, code)
                self.assertNotIn("PRIVATE", summary + replay)

    def test_scoped_snapshot_export_deduplicates_first_media_difference(self):
        code, summary, replay = check([*FULL, RECOVERY_DIFF, MEDIA_DIFF,
                                       MEDIA_DIFF.replace("checked=6", "checked=17")])
        self.assertEqual(1, code)
        self.assertIn("max_checked=17 max_diff=1", summary)
        self.assertEqual(["recovery 1 0 0 0 0 0 0 16001", "session 0 1 0 0 0 17",
                          "media 8 1 -1 0 0 0 0"], replay.splitlines())

    def test_each_media_domain_exports_only_its_own_signed_snapshots(self):
        for name, row in (("navigation", "1 0 -1 1 0 0 0"),
                          ("video", "21 0 -9223372036854775808 9223372036854775807 10 0 0"),
                          ("touch", "40 0 -1 1 1 0 0"), ("link", "60 0 0 255 4 0 3")):
            line = f"rustMedia=v1 domain={name} checked=1 diff=1 replay=[media {row}] rust=-1"
            code, _, replay = check([line])
            self.assertEqual(1, code)
            self.assertEqual(f"media {row}\n", replay)

    def test_navigation_combined_event_is_exported_since_036(self):
        combined = MEDIA_DIFF.replace("8 1 -1", "9 1 -1")
        for version in range(34, 38):
            data = [START.replace("0.3.37", "0.3." + str(version)),
                    IDENTITY.replace("157", str(120 + version)), *([BASE] if version >= 37 else []), combined]
            code, _, replay = exported(data, save=True)
            self.assertEqual(1, code)
            self.assertEqual("media 9 1 -1 0 0 0 0\n" if version >= 36 else "", replay)

    def test_untrusted_or_invalid_rows_are_excluded(self):
        for bad in (MEDIA_DIFF + " PRIVATE", MEDIA_DIFF.replace("8 1", "60 1"),
                    MEDIA_DIFF.replace("8 1", "8 2147483648"), MEDIA_DIFF.replace("-1 ", "9223372036854775808 "),
                    MEDIA_DIFF.replace("rust=-1", "rust=0"), MEDIA_DIFF.replace("diff=1", "diff=0"),
                    MEDIA_DIFF.replace("diff=1", "diff=7"), MEDIA_DIFF.replace("8 1", "8 PRIVATE"),
                    MEDIA_DIFF.replace("v1", "v2"), MEDIA_DIFF.replace("] rust=", " 1] rust="),
                    RECOVERY_DIFF.replace("16001]", "PRIVATE]"), R3.replace("17]", "PRIVATE]")):
            with self.subTest(bad=bad):
                code, summary, replay = check([bad])
                self.assertEqual(1, code)
                self.assertNotIn("PRIVATE", summary)
                self.assertEqual("", replay)

    def test_changed_first_difference_and_rolled_back_counters_are_detected(self):
        self.assertEqual(1, check([*FULL, MEDIA[0].replace("=5", "=1")])[0])
        code, summary, replay = check([MEDIA_DIFF, MEDIA_DIFF.replace("rust=-1", "rust=1")])
        self.assertEqual(1, code)
        self.assertIn("malformed=1", summary)
        self.assertEqual(1, len(replay.splitlines()))

    def test_session_holes_and_broken_chains_are_not_masked(self):
        for next_count, key in ((2, "broken_chain=1"), (3, "missing_inside=1")):
            code, summary, _ = check([*FULL, R3.replace("checked=1", f"checked={next_count}")])
            self.assertEqual(1, code)
            self.assertIn(key, summary)

    def test_usage_read_errors_and_exclusive_output(self):
        with redirect_stderr(StringIO()):
            with self.assertRaises(SystemExit) as usage:
                TOOL["main"]([])
            self.assertEqual(2, usage.exception.code)
            with patch.object(Path, "open", side_effect=PermissionError):
                self.assertEqual(2, TOOL["main"](["input"]))
            with patch.object(Path, "open", side_effect=[StringIO(), FileExistsError]) as opened:
                self.assertEqual(2, TOOL["main"](["input", "--replay", "input"]))
                self.assertEqual("x", opened.call_args.args[0])


if __name__ == "__main__":
    unittest.main(verbosity=2)
