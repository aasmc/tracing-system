#!/usr/bin/env python3
import hashlib
import json
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

import live_smoke
import verifier


class TimestampPersistenceTests(unittest.TestCase):
    def test_database_microseconds_match_nanosecond_api_timestamp(self):
        for created_value, persisted_value in (
            ("2026-12-06T11:09:10.033950296Z", "2026-12-06T11:09:10.033950Z"),
            ("2026-12-06T11:24:02.291481501Z", "2026-12-06T11:24:02.291482Z"),
        ):
            with self.subTest(created=created_value):
                self.assertEqual(verifier.timestamp_micros(created_value), verifier.timestamp_micros(persisted_value))

    def test_real_microsecond_difference_is_not_ignored(self):
        created = verifier.timestamp_micros("2026-12-06T11:09:10.033950296Z")
        persisted = verifier.timestamp_micros("2026-12-06T11:09:10.033951Z")
        self.assertEqual(1, persisted - created)


class SecretEvidenceTests(unittest.TestCase):
    def test_initial_background_fingerprints_are_required_in_union(self):
        background = hashlib.sha256(b"background-only").hexdigest()
        finite = hashlib.sha256(b"finite-only").hexdigest()
        shared = hashlib.sha256(b"shared").hexdigest()
        verifier = hashlib.sha256(b"verifier-only").hexdigest()
        background_summary = {
            "operations_started": 8,
            "operations_finished": 8,
            "operations_completed": 8,
            "operations_failed": 0,
            "secret_fingerprints": [background, shared],
            "secret_fingerprint_count": 2,
        }
        finite_summary = {
            "operations_started": 300,
            "operations_finished": 300,
            "operations_completed": 300,
            "operations_failed": 0,
            "secret_fingerprints": [finite, shared],
            "secret_fingerprint_count": 2,
        }
        merged = live_smoke.merge_generated_secret_fingerprints(
            background_summary,
            finite_summary,
            [{"generated_secret_fingerprints": [verifier, shared]}],
        )
        self.assertEqual({background, shared}, set(merged["initial_background"]))
        self.assertEqual({finite, shared}, set(merged["finite_load"]))
        self.assertEqual({verifier, shared}, set(merged["verifier_flows"]))
        self.assertEqual({background, finite, verifier, shared}, set(merged["union"]))

    def test_tokenized_logs_and_all_text_values_match_by_content(self):
        raw_secrets = {
            "demo-password-008",
            "wrong-password-8",
            "000008",
            "wrong-otp-8",
            "14dc5f43-c34d-4c18-a23f-c48a435a0e20",
            "at-99d4f1d4-b148-45f3-a511-b72821412bfa",
        }
        fingerprints = {hashlib.sha256(value.encode()).hexdigest() for value in raw_secrets}
        logs = (
            b'{"password":"demo-password-008","wrong":"wrong-password-8"}\n'
            b'otp=000008 wrongOtp=wrong-otp-8\n'
            b'code:14dc5f43-c34d-4c18-a23f-c48a435a0e20\n'
            b'token="at-99d4f1d4-b148-45f3-a511-b72821412bfa"\n'
        )
        log_result = live_smoke.scan_tokenized_secrets(logs, fingerprints)
        self.assertEqual(fingerprints, set(log_result["matched_sha256"]))
        self.assertGreater(log_result["scanned_tokens"], 0)
        self.assertNotIn("demo-password-008", json.dumps(log_result))

        text_values = "ordinary\nwrong-otp-8\nat-99d4f1d4-b148-45f3-a511-b72821412bfa\n"
        value_result = live_smoke.scan_textual_values(text_values, fingerprints)
        self.assertEqual(3, value_result["scanned_values"])
        self.assertEqual(
            {
                hashlib.sha256("wrong-otp-8".encode()).hexdigest(),
                hashlib.sha256("at-99d4f1d4-b148-45f3-a511-b72821412bfa".encode()).hexdigest(),
            },
            set(value_result["matched_sha256"]),
        )


class SourceProvenanceTests(unittest.TestCase):
    def test_unborn_head_and_working_tree_cover_all_nonignored_states(self):
        with tempfile.TemporaryDirectory() as directory:
            repository = Path(directory)
            subprocess.run(["git", "init", "-q"], cwd=repository, check=True)
            (repository / ".gitignore").write_text("ignored.py\n")
            (repository / "tracked.py").write_text("staged = True\n")
            subprocess.run(["git", "add", ".gitignore", "tracked.py"], cwd=repository, check=True)
            (repository / "tracked.py").write_text("staged = False\n")
            (repository / "untracked.py").write_text("included = True\n")
            (repository / "ignored.py").write_text("included = False\n")

            first = live_smoke.repository_provenance(repository)
            self.assertIsNone(first["head"])
            self.assertEqual(3, first["file_count"])
            self.assertEqual(first["source_tree_sha256"], live_smoke.repository_provenance(repository)["source_tree_sha256"])

            (repository / "untracked.py").write_text("included = False\n")
            changed = live_smoke.repository_provenance(repository)
            self.assertNotEqual(first["source_tree_sha256"], changed["source_tree_sha256"])

    def test_missing_file_is_part_of_the_deterministic_tree(self):
        with tempfile.TemporaryDirectory() as directory:
            repository = Path(directory)
            subprocess.run(["git", "init", "-q"], cwd=repository, check=True)
            tracked = repository / "tracked.py"
            tracked.write_text("present = True\n")
            subprocess.run(["git", "add", "tracked.py"], cwd=repository, check=True)
            before = live_smoke.repository_provenance(repository)
            tracked.unlink()
            after = live_smoke.repository_provenance(repository)
            self.assertNotEqual(before["source_tree_sha256"], after["source_tree_sha256"])
            self.assertEqual(1, after["file_count"])


if __name__ == "__main__":
    unittest.main(verbosity=2)
