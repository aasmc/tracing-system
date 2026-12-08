#!/usr/bin/env python3
import hashlib
import json
import os
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest import mock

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


class IndexedKeyReadinessTests(unittest.TestCase):
    def test_wait_indexed_keys_tolerates_stale_cache_and_stays_bounded(self):
        ready = ["idp.auth_session_id", "oauth.authorization_code", "user_id"]
        with (
            mock.patch.object(
                verifier, "json_request", side_effect=[(200, {}, ["user_id"]), (200, {}, ready)]
            ) as request,
            mock.patch.object(verifier.time, "sleep", return_value=None),
        ):
            self.assertEqual(ready, verifier.wait_indexed_keys("token", timeout=1))
        self.assertEqual(2, request.call_count)

        with (
            mock.patch.object(verifier, "json_request", return_value=(200, {}, ["user_id"])),
            mock.patch.object(verifier.time, "monotonic", side_effect=[0.0, 0.0, 2.0]),
            mock.patch.object(verifier.time, "sleep", return_value=None),
        ):
            with self.assertRaisesRegex(verifier.VerificationError, "indexed keys are not ready"):
                verifier.wait_indexed_keys("token", timeout=1)


class ImportantOperationReadinessTests(unittest.TestCase):
    SESSION = "as-ready-user-000"
    OPERATION_ID = "f71d6b6f-25b8-4ef0-9c0f-123456789abc"

    def setUp(self):
        self.trace_ids = [f"{index:032x}" for index in (1, 2, 3)]
        traces = []
        for index, services in enumerate(verifier.EXPECTED_SERVICES):
            linking = (
                [{"key": "idp.auth_session_id", "value": self.SESSION, "spanId": f"{index + 1:016x}"}]
                if index < 2
                else []
            )
            traces.append({
                "summary": {
                    "traceId": self.trace_ids[index],
                    "start": f"2026-12-08T00:00:0{index}Z",
                    "serviceNames": sorted(services),
                    "rootServiceName": "idp-service",
                    "rootSpanFound": True,
                    "errorCount": 0,
                    "important": True,
                    "expiresAt": "2026-12-09T00:00:00Z",
                    "matchedRules": [{"ruleId": "rule-success", "ruleName": "Demo: successful user-000"}],
                },
                "linkingValues": linking,
            })
        self.view = {
            "important": True,
            "partial": False,
            "hasErrors": False,
            "truncated": False,
            "primaryValues": [self.SESSION],
            "traces": traces,
        }
        self.listed = {
            "id": self.OPERATION_ID,
            "important": True,
            "partial": False,
            "hasErrors": False,
            "availableTraceCount": 3,
            "errorTraceCount": 0,
            "primaryValues": [self.SESSION],
        }

    def test_wait_requires_linked_operation_and_matched_important_metadata(self):
        evidence = verifier._important_operation_evidence(self.SESSION, self.view, self.listed, 3)
        self.assertEqual(self.SESSION, evidence["session_id"])
        self.assertEqual(3, evidence["trace_count"])
        self.assertEqual(["Demo: successful user-000"], evidence["matched_rules"])

        ordinary = dict(self.view, important=False)
        self.assertIsNone(verifier._important_operation_evidence(self.SESSION, ordinary, self.listed, 3))
        missing_rules = json.loads(json.dumps(self.view))
        missing_rules["traces"][0]["summary"]["matchedRules"] = []
        self.assertIsNone(verifier._important_operation_evidence(self.SESSION, missing_rules, self.listed, 3))
        partial_list = dict(self.listed, availableTraceCount=0)
        self.assertIsNone(verifier._important_operation_evidence(self.SESSION, self.view, partial_list, 3))

    def test_wait_important_operation_is_bounded(self):
        with (
            mock.patch.dict(os.environ, {"DEMO_USER_PASSWORD": "test-password"}),
            mock.patch.object(verifier, "keycloak_token", return_value="token"),
            mock.patch.object(verifier, "operation", return_value=(200, {}, self.view)),
            mock.patch.object(
                verifier, "json_request", return_value=(200, {}, {"operations": [self.listed]})
            ) as request,
            mock.patch.object(verifier.time, "sleep", return_value=None),
        ):
            evidence = verifier.wait_important_operation(self.SESSION, timeout=1)
            self.assertEqual(self.OPERATION_ID, evidence["operation_id"])
            self.assertEqual(
                verifier.api_url("/api/v2/important-operations", {"definition": "idp.login", "limit": "100"}),
                request.call_args.args[1],
            )

        with (
            mock.patch.dict(os.environ, {"DEMO_USER_PASSWORD": "test-password"}),
            mock.patch.object(verifier, "keycloak_token", return_value="token"),
            mock.patch.object(verifier, "operation", return_value=(200, {}, dict(self.view, important=False))),
            mock.patch.object(verifier, "json_request", return_value=(200, {}, {"operations": []})),
            mock.patch.object(verifier.time, "monotonic", side_effect=[0.0, 0.0, 2.0]),
            mock.patch.object(verifier.time, "sleep", return_value=None),
        ):
            with self.assertRaisesRegex(verifier.VerificationError, "linked important traces"):
                verifier.wait_important_operation(self.SESSION, timeout=1)

    def test_demo_readiness_uses_user_000_and_exposes_operation_evidence(self):
        analytics = {
            "dataAsOf": "2026-12-08T00:00:00Z",
            "results": [
                {"name": name, "traceCount": 5, "operationCount": 2}
                for name in (
                    "Demo: all traces",
                    "Demo: bookstore traces",
                    "Demo: all operations",
                    "Demo: idp.login operations",
                    "Demo: traces by client",
                )
            ],
        }
        with (
            mock.patch.dict(os.environ, {"DEMO_USER_PASSWORD": "test-password"}),
            mock.patch.object(verifier, "keycloak_token", return_value="token"),
            mock.patch.object(verifier, "_analytics", return_value=analytics),
            mock.patch.object(
                verifier, "json_request", return_value=(200, {}, {"total": 5, "errors": 2})
            ),
            mock.patch.object(verifier, "custom_workflow", return_value={"session_id": self.SESSION}) as workflow,
            mock.patch.object(
                verifier, "wait_important_operation", return_value={"session_id": self.SESSION, "trace_count": 3}
            ) as wait,
        ):
            result = verifier.demo_readiness()
        workflow.assert_called_once_with("user-000", "bookstore-web", "success")
        wait.assert_called_once_with(self.SESSION)
        self.assertEqual(self.SESSION, result["important_session_id"])
        self.assertEqual(1, result["important_operation_count"])
        self.assertEqual(3, result["important_operation"]["trace_count"])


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
