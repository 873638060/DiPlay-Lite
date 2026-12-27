"""Offline fixtures. Run python -B test_compare_runs.py."""
from contextlib import redirect_stderr, redirect_stdout
from io import StringIO
from pathlib import Path
import runpy
import unittest
from unittest.mock import patch


TOOL = runpy.run_path(str(Path(__file__).resolve().with_name("compare-runs.py")))
READ = TOOL["read_runs"]
HEAD = "DiPlay log started 2007-05-13 pid=123 build=0.3.33 monoMs=1"
CURRENT = HEAD.replace("0.3.33", "0.3.37")
STANDARD = "DiPlay variant=standard code=157 revision=abc123def456 detailed=true"
SHADOW = STANDARD.replace("standard", "rust-shadow")
BASE = "DiPlay mediaBase navigation=0 video=0 touch=0 link=0"
MARKER = "rustMedia=v1 domain=link checked=1 diff=0"
START = "CONNECTION_DIAGNOSTIC attempt=1 run=0 phase=IDLE start transport=WIRELESS"
FIRST = "Video: first frame submitted"
PROMPT = "Audio: prompt finish=deadline pendingBytes=30 missing=4 concealed=3"
AUDIO = ("Receive: audio type=101 packets=40 readMaxMs=250 seqForwardGaps=7 "
         "seqGapLast=[expected=1 received=8 missing=7] windowMs=2000 readsOver250Ms=1 "
         "seqMissingAfterReadOver250Ms=5")
TOUCH = ("Video: video stats rx=30.0fps shown=29.8fps maxGap=200ms touch2frame avg=42ms "
         "max=90ms n=3 touchSendMax=7ms decode p50=8ms touchToOutputMax=95ms output=submitted")


def stage(n, ge100, peak, name="intervalExcess"):
    return (f"Cadence stream=110 t0Ms=10 t1Ms=5010 stage={name} n={n} sampled=1 "
            f"p90Us=7 p99Us=9 maxUs={peak} ge100={ge100} lt5=0")


def run_cli(*logs):
    # No files are written. The caller-owned streams model independent export files.
    streams = [StringIO("\r\n".join(log)) for log in logs]
    output = StringIO()
    with patch.object(Path, "open", side_effect=streams), patch.object(Path, "samefile", return_value=False):
        with redirect_stdout(output):
            code = TOOL["main"]([f"private-name-{i}" for i in range(len(logs))])
    return code, output.getvalue()


def values(text, name):
    return next(line.split()[1:] for line in text.splitlines() if line.split()[0] == name)


class CompareRunsTest(unittest.TestCase):
    def test_reused_process_counters_cannot_establish_current_activity(self):
        a = [CURRENT, STANDARD, AUDIO]
        b_head = CURRENT.replace("123", "456")
        header = [b_head, SHADOW]
        base = BASE.replace("link=0", "link=1")
        b = [*header, base, AUDIO, MARKER]
        c = [CURRENT.replace("123", "789"), STANDARD, AUDIO]
        advanced = MARKER.replace("checked=1", "checked=2")
        for rows in ([*header, AUDIO, MARKER], b):
            for selection in ([rows], [a, rows, c]):
                code, text = run_cli(*selection)
                self.assertEqual(3, code)
                self.assertNotIn("B-A1", text)
        self.assertEqual(0, run_cli(a, [*b, advanced, advanced], c)[0])
        code, text = run_cli([*b, advanced])
        self.assertEqual(0, code)
        self.assertEqual(["1"], values(text, "media_new_link"))
        self.assertEqual(["0"], values(text, "shadow_issue"))
        duplicate = ["--- diplay.log ---", b_head, SHADOW, base]
        self.assertEqual(0, run_cli(a, b + duplicate + [advanced], c)[0])
        for rows in (b + [BASE], b + [base + " PRIVATE"], b + [advanced, MARKER],
                     b + [MARKER.replace("diff=0", "diff=1")],
                     b + [MARKER.replace("checked=1", "checked=0")],
                     b + [advanced] + duplicate + [MARKER]):
            for selection in ([rows], [a, rows, c]):
                code, text = run_cli(*selection)
                self.assertEqual(1, code)
                self.assertNotIn("B-A1", text)
                self.assertNotIn("PRIVATE", text)
        self.assertEqual(1, run_cli([CURRENT, STANDARD, BASE, AUDIO])[0])

    def test_legacy_aba_remains_available_before_activity_baselines(self):
        for version in (34, 35, 36):
            runs = [[CURRENT.replace("123", str(i)).replace("0.3.37", f"0.3.{version}"),
                     flavor.replace("157", str(120 + version)), AUDIO]
                    for i, flavor in enumerate((STANDARD, SHADOW, STANDARD), 1)]
            runs[1].append(MARKER)
            self.assertEqual(0, run_cli(*runs)[0])

    def test_positive_non_media_observers_cannot_replace_a_required_baseline(self):
        a = [CURRENT, STANDARD, AUDIO]
        b = [CURRENT.replace("123", "456"), SHADOW]
        c = [CURRENT.replace("123", "789"), STANDARD, AUDIO]
        for marker in ("rustShadow=v1 rustChecked=3 rustDiff=0",
                       "rustRecovery=v1 domain=retry checked=1 diff=0 kind=1",
                       "rustSession=v1 host=2 checked=1 diff=0"):
            for rows in ([*b, marker, AUDIO], [*b, marker, BASE, AUDIO],
                         [*b, BASE, marker, AUDIO, "--- diplay.log ---", *b, AUDIO]):
                for selection in ([rows], [a, rows, c]):
                    code, text = run_cli(*selection)
                    self.assertEqual(3, code)
                    self.assertNotIn("B-A1", text)

    def test_each_domain_has_its_own_cumulative_high_water_mark(self):
        base = "DiPlay mediaBase navigation=11 video=22 touch=33 link=44"
        rows = [CURRENT, SHADOW, base, AUDIO]
        domains = ("navigation", "video", "touch", "link")
        for number, domain in enumerate(domains, 1):
            marker = MARKER.replace("link", domain).replace("checked=1", f"checked={11 * number}")
            rows.extend([marker, marker])
        self.assertEqual(3, run_cli(rows)[0])
        for number, domain in enumerate(domains, 1):
            rows.append(MARKER.replace("link", domain).replace("checked=1", f"checked={12 * number}"))
        code, text = run_cli(rows)
        self.assertEqual(0, code)
        self.assertEqual(["1"], values(text, "media_base_complete"))
        for number, domain in enumerate(domains, 1):
            self.assertEqual([str(number)], values(text, "media_new_" + domain))
            self.assertEqual(1, run_cli([*rows, rows[2 + number * 2]])[0])

    def test_unknown_head_does_not_count_as_confirmed_empty(self):
        empty = PROMPT.replace("pendingBytes=30", "pendingBytes=0")
        unknown = empty + " tailHeadFrames=-1 tailSignalMs=-1 unwrittenBytes=20 zeroStreakMs=4"
        known = PROMPT + " tailHeadFrames=800 tailSignalMs=0 unwrittenBytes=0 zeroStreakMs=0"
        rows = READ([known, unknown])[0].metrics()
        self.assertEqual(2, rows["prompts"])
        self.assertEqual(1, rows["pending_known"])
        self.assertEqual(1, rows["pending_unknown"])
        self.assertEqual(0, rows["pending_legacy"])
        self.assertEqual(1, rows["deadline_pending"])
        self.assertEqual(100.0, rows["deadline_pending_pct"])
        self.assertEqual(20, rows["unwritten_bytes"])
        only_unknown = READ([unknown])[0].metrics()
        self.assertEqual(0, only_unknown["pending_known"])
        self.assertIsNone(only_unknown["deadline_pending_pct"])
        self.assertIsNone(only_unknown["tail_pending_signal_pct"])

    def test_pending_legacy_rows_and_zero_head_keep_their_own_semantics(self):
        clean = "Audio: prompt finish=drained pendingBytes=0 missing=0 concealed=0"
        no_pcm = clean + " tailHeadFrames=0 tailSignalMs=-1 unwrittenBytes=0 zeroStreakMs=0"
        legacy = READ([PROMPT, clean])[0].metrics()
        self.assertEqual(2, legacy["pending_legacy"])
        self.assertEqual(2, legacy["pending_known"])
        self.assertEqual(50.0, legacy["deadline_pending_pct"])
        mixed = READ([PROMPT, clean, no_pcm, clean + " tailHeadFrames=-1"])[0].metrics()
        self.assertEqual(3, mixed["pending_known"])
        self.assertEqual(2, mixed["pending_legacy"])
        self.assertEqual(1, mixed["pending_unknown"])
        self.assertEqual(1, mixed["tail_unknown"])
        self.assertAlmostEqual(100.0 / 3, mixed["deadline_pending_pct"])

    def test_invalid_head_measurement_is_not_a_legacy_observation(self):
        rows = [PROMPT + " tailHeadFrames=" + token
                for token in ("", "-2", "4294967296", "1 tailHeadFrames=-1", "bad")]
        group = READ(rows)[0]
        self.assertEqual(len(rows), group.skipped)
        self.assertIsNone(group.metrics()["pending_legacy"])
        self.assertIsNone(group.metrics()["prompts"])

    def test_tail_measurements_keep_unknown_apart_from_silence_and_failed_writes(self):
        samples = [PROMPT + " tailSignalMs=5 unwrittenBytes=12 zeroStreakMs=320",
                   PROMPT + " tailSignalMs=-1 unwrittenBytes=0 zeroStreakMs=0",
                   PROMPT + " tailSignalMs=0 unwrittenBytes=0 zeroStreakMs=77",
                   PROMPT.replace("deadline", "error") + " tailSignalMs=15 unwrittenBytes=2 zeroStreakMs=12"]
        data = READ(samples)[0].metrics()
        self.assertEqual(4, data["tail_samples"])
        self.assertEqual(1, data["tail_unknown"])
        self.assertEqual(3, data["tail_known"])
        self.assertAlmostEqual(200 / 3, data["tail_pending_signal_pct"])
        self.assertEqual(1, data["deadline_pending_signal"])
        self.assertEqual(2, data["tail_pending_signal"])
        self.assertEqual(2, data["unwritten_prompts"])
        self.assertEqual(14, data["unwritten_bytes"])
        self.assertEqual(320, data["zero_streak_max_ms"])
        self.assertEqual(15, data["tail_signal_max_ms"])
        self.assertEqual(1, data["prompt_errors"])
        self.assertIsNone(READ(samples[1:2])[0].metrics()["tail_signal_max_ms"])
        self.assertIsNone(READ(samples[1:2])[0].metrics()["tail_pending_signal_pct"])
        self.assertIsNone(READ([PROMPT])[0].metrics()["tail_samples"])
        bad = [PROMPT + " tailSignalMs=1", samples[1].replace("=-1", "=-2"), samples[0] + " tailSignalMs=1"]
        self.assertEqual(3, READ(bad)[0].skipped)

    def test_prompt_and_receive_counts_have_separate_populations(self):
        clean = "Audio: prompt finish=drained pendingBytes=0 missing=0 concealed=0"
        metrics = READ([PROMPT, clean, AUDIO, AUDIO.replace("101", "100")])[0].metrics()
        self.assertEqual(2, metrics["prompts"])
        self.assertEqual(50, metrics["prompts_with_gap_pct"])
        self.assertEqual(1, metrics["deadline_pending"])
        self.assertEqual(4, metrics["prompt_missing"])
        self.assertEqual(7, metrics["audio101_forward"])
        self.assertEqual(5, metrics["audio101_after_long"])
        self.assertEqual(17.5, metrics["audio101_forward_per100"])
        self.assertEqual(30, metrics["audio101_long_per_min"])

    def test_reads_use_only_observed_windows_and_not_interval_list_length(self):
        data = READ(["Receive: video packets=30 readMaxMs=600 windowMs=5000 readsOver250Ms=5 readMonoMs=[1-300]",
                     "Receive: video packets=10 readMaxMs=249 windowMs=1000 readsOver250Ms=0"])[0].metrics()
        self.assertEqual(5, data["video_reads_ge250"])
        self.assertEqual(50, data["video_long_per_min"])
        self.assertEqual(600, data["video_read_max_ms"])

    def test_located_wait_overlap_counts_each_audio_once_at_inclusive_boundary(self):
        audio = AUDIO.replace("readsOver250Ms=1", "readsOver250Ms=5").replace("readMaxMs=250", "readMaxMs=300")
        audio += " readMonoMs=[100-400,500-800,900-1200,2000-2300]"
        video = ("Receive: video packets=44 readMaxMs=300 windowMs=5000 readsOver250Ms=3 "
                 "readMonoMs=[1001-1301,200-500,150-450]")
        result = READ([audio, video])[0].metrics()
        self.assertEqual(5, result["audio101_reads_ge250"])
        self.assertEqual(4, result["audio101_located"])
        self.assertEqual(3, result["video_located"])
        self.assertEqual(1, result["audio101_overlap200"])
        self.assertIsNone(READ([audio])[0].metrics()["audio101_overlap200"])
        self.assertEqual(1, TOOL["overlapping"]([(100, 400)], [(200, 500)]))

    def test_scan_broadcasts_count_only_active_samples_and_include_unlisted_times(self):
        runs = READ(["observing=false scanResultMonoMs=1[100]",
                     "observing=true scanResultMonoMs=8[100,200,300,400,500,600]",
                     "observing=true scanResultMonoMs=1[700]"])
        self.assertEqual(9, runs[0].metrics()["scan_broadcasts"])

    def test_frame_thresholds_are_count_weighted_and_ignore_paired_outliers(self):
        data = READ([stage(5000, 100, 200300), stage(1000, 20, 100000),
                     stage(1, 1, 500000).replace("110", "111"),
                     stage(1, 1, 900000, "pairedArrivalExcess"),
                     "Video: " + stage(10, 0, 20331, "submitGap"),
                     "Video timeline stats samples=12 arrivalMaxMs=1000"])[0].metrics()
        self.assertEqual(6000, data["intervalExcess_n"])
        self.assertEqual(2, data["intervalExcess_ge100_pct"])
        self.assertEqual(200.3, data["intervalExcess_max_ms"])
        self.assertEqual(20.331, data["submitGap_max_ms"])
        self.assertIsNone(data["arrivalGap_n"])
        self.assertFalse(any("p95" in key.lower() for key in data))

    def test_submitted_touch_output_can_fall_in_a_later_window(self):
        stale = TOUCH.replace("n=3", "n=0").replace("max=90ms", "max=0ms")
        data = READ([TOUCH, stale.replace("95ms", "114ms"), TOUCH.replace("stats rx=", "stats stream=111 rx=")])[0].metrics()
        self.assertEqual(3, data["touch_frame_pairs"])
        self.assertEqual(90, data["touch_to_frame_max_ms"])
        self.assertEqual(114, data["touch_to_submit_max_ms"])
        self.assertEqual(2, data["touch_submit_positive_windows"])
        empty = READ([stale.replace("95ms", "0ms")])[0].metrics()
        self.assertIsNone(empty["touch_to_submit_max_ms"])
        self.assertIsNone(empty["touch_to_frame_max_ms"])

    def test_rollover_preserves_only_one_startup_pair_and_surface_is_separate(self):
        logs = [HEAD, "23:59:59.999  monoMs=11 " + START, HEAD,
                "00:00:00.001  monoMs=20 Video: new surface: first frame submitted after 4ms",
                "monoMs=22 " + FIRST, "monoMs=99 " + FIRST]
        runs = READ(logs)
        self.assertEqual(1, len(runs))
        data = runs[0].metrics()
        self.assertEqual(1, data["wireless_first_n"])
        self.assertEqual(11, data["wireless_first_max_ms"])
        self.assertEqual(4, data["surface_first_max_ms"])

    def test_never_pair_across_a_reset_failure_or_backwards_clock(self):
        for separator in (HEAD.replace("123", "456"), START.replace("start", "teardown begin"),
                          START.replace("WIRELESS", "WIRED"), START.replace("start transport=WIRELESS", "stage=Failed")):
            runs = READ([HEAD, "monoMs=10 " + START, separator, "monoMs=50 " + FIRST])
            self.assertTrue(all(run.metrics()["wireless_first_max_ms"] is None for run in runs))
        backwards = READ(["monoMs=100 " + START, "monoMs=99 " + FIRST])[0]
        self.assertEqual(1, backwards.skipped)
        self.assertIsNone(backwards.metrics()["wireless_first_max_ms"])

    def test_repeated_dropped_counters_are_never_added_and_zero_denominators_are_missing(self):
        data = READ(["logDroppedTotal=11", "logDroppedTotal=11", stage(0, 0, 0),
                     "Receive: video packets=0 windowMs=0 readMaxMs=0 readsOver250Ms=0"])[0].metrics()
        self.assertEqual(11, data["log_dropped_peak"])
        self.assertIsNone(data["intervalExcess_ge100_pct"])
        self.assertIsNone(data["video_long_per_min"])
        self.assertIsNone(data["video_read_max_ms"])

    def test_three_exports_exclude_earlier_segments_and_show_both_deltas(self):
        a = [CURRENT, STANDARD, stage(100, 5, 110000)]
        b = [*a, CURRENT.replace("123", "456"), SHADOW, BASE, stage(100, 3, 111000), MARKER]
        c = [*b, CURRENT.replace("123", "789"), "monoMs=2 " + STANDARD, stage(100, 4, 112000)]
        code, out = run_cli(a, b, c)
        self.assertEqual(0, code)
        self.assertEqual(["5.000", "3.000", "4.000", "-2.000", "-1.000"], values(out, "intervalExcess_ge100_pct"))
        self.assertEqual(["100", "100", "100", "-", "-"], values(out, "intervalExcess_n"))
        self.assertNotIn("private-name", out)
        self.assertNotIn("pid=", out)
        code, out = run_cli(b)
        self.assertEqual(0, code)
        self.assertEqual(["5.000", "3.000"], values(out, "intervalExcess_ge100_pct"))

    def test_identity_and_revisions_are_required_before_any_deltas(self):
        a = [CURRENT, STANDARD, PROMPT]
        header = CURRENT.replace("123", "456")
        b = [header, SHADOW, BASE, PROMPT, MARKER]
        c = [CURRENT.replace("123", "789"), STANDARD, PROMPT]
        self.assertEqual(0, run_cli(a, b, c)[0])
        for invalid in ([header, STANDARD, PROMPT, MARKER], [header, SHADOW, PROMPT],
                        [header.replace("37", "36"), SHADOW.replace("157", "156"), PROMPT, MARKER],
                        [header, SHADOW.replace("true", "false"), PROMPT, MARKER],
                        [header, SHADOW.replace("abc123", "fff000"), PROMPT, MARKER],
                        [header, SHADOW.replace("157", "158"), PROMPT, MARKER],
                        [header, SHADOW.replace("abc123def456", "unknown"), PROMPT, MARKER],
                        [header, SHADOW.replace("abc123def456", "PRIVATE"), PROMPT, MARKER],
                        [header, PROMPT, MARKER], [HEAD, PROMPT, MARKER], [PROMPT, MARKER],
                        [header, SHADOW, PROMPT, MARKER.replace("link", "unknown")],
                        [header, SHADOW, PROMPT, MARKER.replace("checked=1", "checked=9999999999999999999")],
                        [*b, MARKER.replace("v1", "unavailable")], [*b, MARKER.replace("diff=0", "diff=1")],
                        [*b, STANDARD], [*b, "--- diplay.log ---", PROMPT], [*b, PROMPT + " missing=1"],
                        [header, SHADOW, PROMPT, MARKER.replace("checked=1", "checked=0")]):
            code, out = run_cli(a, invalid, c)
            self.assertIn(code, (1, 3))
            self.assertIn("Deltas withheld", out)
            self.assertNotIn("B-A1", out)
            self.assertNotIn("PRIVATE", out)
            self.assertNotIn("abc123", out)
        self.assertEqual(1, run_cli(a + [MARKER], b, c)[0])
        self.assertEqual(1, run_cli(a, b, a)[0])
        self.assertEqual(0, run_cli([HEAD, PROMPT])[0])

    def test_all_four_observer_families_can_confirm_an_active_shadow_build(self):
        for marker in ("rustShadow=v1 rustChecked=229 rustDiff=0 decryptMaxMs=1",
                       "rustRecovery=v1 domain=retry checked=1 diff=0 kind=1",
                       "rustSession=v1 host=2 checked=1 diff=0 replay=[session 0 1 0 0 0 17] rust=17",
                       MARKER):
            runs = [[CURRENT.replace("123", str(pid)), mode, AUDIO]
                    for pid, mode in enumerate((STANDARD, SHADOW, STANDARD), 1)]
            runs[1].insert(2, BASE)
            runs[1].append(marker)
            self.assertEqual(0, run_cli(*runs)[0])

    def test_no_common_metric_withholds_both_deltas(self):
        a = [CURRENT, STANDARD, PROMPT]
        b = [CURRENT.replace("123", "456"), SHADOW, BASE, MARKER, AUDIO, PROMPT]
        c = [CURRENT.replace("123", "789"), STANDARD, AUDIO]
        code, out = run_cli(a, b, c)
        self.assertEqual(3, code)
        self.assertNotIn("B-A1", out)
        code, out = run_cli([*a, AUDIO], b, c)
        self.assertEqual(0, code)
        self.assertEqual(["-", "-"], values(out, "deadline_pending_pct")[-2:])

    def test_overlapping_latest_groups_withhold_deltas(self):
        code, out = run_cli([HEAD, PROMPT], [HEAD, PROMPT], [HEAD, PROMPT])
        self.assertEqual(1, code)
        self.assertIn("Deltas withheld", out)
        self.assertNotIn("B-A1", out)

    def test_missing_latest_group_is_not_replaced_by_the_previous_run(self):
        code, out = run_cli([HEAD, PROMPT], [PROMPT, HEAD.replace("123", "456")], [AUDIO])
        self.assertEqual(3, code)
        self.assertEqual("-", values(out, "prompts")[1])
        self.assertEqual(3, run_cli(["unrelated"])[0])

    def test_invalid_and_unrecognized_metadata_is_not_printed(self):
        code, out = run_cli(["PRIVATE", PROMPT + " missing=PRIVATE", PROMPT.replace("missing=4", "missing=0"),
                             stage(2, 3, 400000),
                             AUDIO.replace("250 seq", "20 seq"), TOUCH.replace("95ms", "PRIVATE")])
        self.assertEqual(1, code)
        self.assertEqual(["5"], values(out, "invalid_rows"))
        self.assertNotIn("PRIVATE", out)
        self.assertNotIn("private-name", out)
        self.assertEqual(["-"], values(out, "prompts"))

    def test_invalid_argument_count_and_read_errors(self):
        with redirect_stderr(StringIO()) as errors:
            with self.assertRaises(SystemExit) as usage:
                TOOL["main"](["one", "two"])
            self.assertEqual(2, usage.exception.code)
            with patch.object(Path, "open", side_effect=PermissionError):
                self.assertEqual(2, TOOL["main"](["PRIVATE"]))
            self.assertNotIn("PRIVATE", errors.getvalue())


if __name__ == "__main__":
    unittest.main(verbosity=2)
