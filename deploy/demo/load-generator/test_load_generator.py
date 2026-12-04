import hashlib
import io
import json
import random
import signal
import threading
import unittest
from collections import Counter
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from unittest import mock
from urllib.error import URLError

import load_generator as lg


class BusinessFakeTransport:
    def __init__(self):
        self.calls = []
        self.sessions = {}
        self.codes = {}
        self.tokens = []
        self._counter = 0
        self._lock = threading.Lock()

    def post(self, path, payload, timeout, headers):
        with self._lock:
            self._counter += 1
            counter = self._counter
            self.calls.append((path, dict(payload), timeout, dict(headers)))
            if path == "/demo/login/first-factor":
                if payload["password"] != self._password(payload["username"]):
                    return lg.HttpResponse(401, {"status": "INVALID_CREDENTIALS"})
                session_id = f"session-{counter}"
                self.sessions[session_id] = payload["username"]
                return lg.HttpResponse(
                    200,
                    {
                        "status": "SESSION_ISSUED",
                        "sessionId": session_id,
                        "userId": payload["username"],
                        "factor": "PASSWORD",
                    },
                )
            if path == "/demo/login/second-factor":
                session_id = payload["sessionId"]
                username = self.sessions.get(session_id)
                if username is None:
                    return lg.HttpResponse(400, {"status": "INVALID_SESSION"})
                if payload["otp"] != self._otp(username):
                    return lg.HttpResponse(401, {"status": "INVALID_OTP"})
                del self.sessions[session_id]
                code = f"raw-code-{counter}"
                self.codes[code] = username
                return lg.HttpResponse(
                    200,
                    {
                        "status": "CODE_ISSUED",
                        "authorizationCode": code,
                        "clientId": "bookstore-web",
                        "userId": username,
                        "factor": "SMS",
                    },
                )
            if path == "/demo/login/token":
                code = payload["code"]
                username = self.codes.pop(code, None)
                if username is None:
                    return lg.HttpResponse(400, {"status": "INVALID_AUTHORIZATION_CODE"})
                token = f"raw-token-{counter}"
                self.tokens.append(token)
                return lg.HttpResponse(
                    200,
                    {"status": "TOKEN_ISSUED", "accessToken": token, "userId": username},
                )
            raise AssertionError(f"unexpected path: {path}")

    @staticmethod
    def _password(username):
        return f"demo-password-{username.rsplit('-', 1)[1]}"

    @staticmethod
    def _otp(username):
        return f"{int(username.rsplit('-', 1)[1]):06d}"


class QueuedTransport:
    def __init__(self, results):
        self.results = list(results)
        self.calls = []

    def post(self, path, payload, timeout, headers):
        self.calls.append((path, dict(payload), timeout, dict(headers)))
        if not self.results:
            raise AssertionError("unexpected extra request")
        result = self.results.pop(0)
        if isinstance(result, BaseException):
            raise result
        return result


class CoordinatedTransport(BusinessFakeTransport):
    def __init__(self):
        super().__init__()
        self.barrier = threading.Barrier(2)
        self.active = 0
        self.max_active = 0
        self.coordinated = 0

    def post(self, path, payload, timeout, headers):
        with self._lock:
            self.active += 1
            self.max_active = max(self.max_active, self.active)
            coordinate = self.coordinated < 2
            self.coordinated += 1
        try:
            if coordinate:
                self.barrier.wait(timeout=2)
            return super().post(path, payload, timeout, headers)
        finally:
            with self._lock:
                self.active -= 1


def response(status, body):
    return lg.HttpResponse(status, body)


def first_response(session="session-1"):
    return response(200, {"status": "SESSION_ISSUED", "sessionId": session, "userId": "user-000"})


def second_response(code="code-1"):
    return response(
        200,
        {"status": "CODE_ISSUED", "authorizationCode": code, "clientId": "bookstore-web", "userId": "user-000"},
    )


def token_response():
    return response(200, {"status": "TOKEN_ISSUED", "accessToken": "token-1", "userId": "user-000"})


def config(**overrides):
    values = {
        "rate": 1000.0,
        "workers": 2,
        "users": 50,
        "duration": None,
        "seed": 7,
        "base_url": "http://127.0.0.1:8082",
        "request_timeout": 0.25,
    }
    values.update(overrides)
    return lg.Config(**values)


class L06ConfigurationTests(unittest.TestCase):
    def test_defaults_and_environment_contract(self):
        defaults = lg.Config.from_env({})
        self.assertEqual(1.0, defaults.rate)
        self.assertEqual(2, defaults.workers)
        self.assertEqual(50, defaults.users)
        self.assertIsNone(defaults.duration)
        self.assertEqual("http://localhost:8082", defaults.base_url)

        configured = lg.Config.from_env(
            {
                "LOAD_RATE": "2.5",
                "LOAD_WORKERS": "3",
                "LOAD_USERS": "4",
                "LOAD_DURATION": "5.5",
                "LOAD_SEED": "19",
                "LOAD_BASE_URL": "http://idp:8082/",
                "LOAD_REQUEST_TIMEOUT": "1.25",
            }
        )
        self.assertEqual(2.5, configured.rate)
        self.assertEqual(3, configured.workers)
        self.assertEqual(4, configured.users)
        self.assertEqual(5.5, configured.duration)
        self.assertEqual(19, configured.seed)
        self.assertEqual("http://idp:8082", configured.base_url)
        self.assertEqual(1.25, configured.request_timeout)

    def test_invalid_configuration_fails_fast(self):
        invalid = [
            ("LOAD_RATE", "0"),
            ("LOAD_RATE", "nan"),
            ("LOAD_WORKERS", "0"),
            ("LOAD_WORKERS", "many"),
            ("LOAD_USERS", "0"),
            ("LOAD_USERS", "51"),
            ("LOAD_DURATION", "0"),
            ("LOAD_DURATION", "inf"),
            ("LOAD_SEED", "not-an-int"),
            ("LOAD_REQUEST_TIMEOUT", "0"),
            ("LOAD_REQUEST_TIMEOUT", "nan"),
            ("LOAD_BASE_URL", "file:///tmp/idp"),
        ]
        for name, value in invalid:
            with self.subTest(name=name, value=value), self.assertRaisesRegex(lg.ConfigError, name):
                lg.Config.from_env({name: value})


class L06WorkflowTests(unittest.TestCase):
    def setUp(self):
        self.sleeps = []

    def executor(self, transport, users=50):
        return lg.WorkflowExecutor(config(users=users), transport, sleeper=self.sleeps.append, output=io.StringIO())

    def test_scenario_boundaries_and_deterministic_mix(self):
        self.assertEqual(lg.SUCCESS, lg.choose_scenario(0.0))
        self.assertEqual(lg.SUCCESS, lg.choose_scenario(0.799999))
        self.assertEqual(lg.INVALID_OTP, lg.choose_scenario(0.8))
        self.assertEqual(lg.INVALID_OTP, lg.choose_scenario(0.899999))
        self.assertEqual(lg.BAD_PASSWORD, lg.choose_scenario(0.9))
        self.assertEqual(lg.INVALID_TOKEN, lg.choose_scenario(0.95))

        def sample():
            rng = random.Random(2026)
            return Counter(lg.choose_scenario(rng.random()) for _ in range(10000))

        first = sample()
        self.assertEqual(first, sample())
        self.assertAlmostEqual(0.8, first[lg.SUCCESS] / 10000, delta=0.015)
        self.assertAlmostEqual(0.1, first[lg.INVALID_OTP] / 10000, delta=0.01)
        self.assertAlmostEqual(0.05, first[lg.BAD_PASSWORD] / 10000, delta=0.008)
        self.assertAlmostEqual(0.05, first[lg.INVALID_TOKEN] / 10000, delta=0.008)

    def test_success_is_one_complete_three_request_business_workflow(self):
        transport = BusinessFakeTransport()
        result = self.executor(transport).execute(0, scenario=lg.SUCCESS)
        self.assertEqual("completed", result.outcome)
        self.assertEqual(
            ["/demo/login/first-factor", "/demo/login/second-factor", "/demo/login/token"],
            [call[0] for call in transport.calls],
        )
        self.assertEqual("user-000", transport.calls[0][1]["username"])
        self.assertEqual("bookstore-web", transport.calls[0][1]["clientId"])
        self.assertEqual(transport.calls[1][1]["sessionId"], result.session_id)
        self.assertEqual(1, transport.calls[1][1]["attempt"])
        self.assertEqual(2, len(self.sleeps))
        self.assertTrue(all(0.01 <= delay <= 0.05 for delay in self.sleeps))
        self.assertNotEqual(self.sleeps[0], self.sleeps[1])

    def test_synthetic_users_and_server_sessions_are_unique_per_operation(self):
        transport = BusinessFakeTransport()
        executor = self.executor(transport)
        results = [executor.execute(index, scenario=lg.SUCCESS) for index in range(50)]
        self.assertEqual(50, len({call[1]["username"] for call in transport.calls[::3]}))
        self.assertEqual(50, len({result.session_id for result in results}))
        self.assertEqual([f"user-{index:03d}" for index in range(50)], [call[1]["username"] for call in transport.calls[::3]])

    def test_invalid_otp_has_one_business_aware_correction_then_completes(self):
        transport = BusinessFakeTransport()
        result = self.executor(transport).execute(3, scenario=lg.INVALID_OTP)
        self.assertEqual("completed", result.outcome)
        self.assertEqual(4, len(transport.calls))
        first, second = transport.calls[1:3]
        self.assertNotEqual(first[1]["otp"], second[1]["otp"])
        self.assertEqual((1, 2), (first[1]["attempt"], second[1]["attempt"]))
        self.assertEqual("000003", second[1]["otp"])

    def test_invalid_otp_is_abandoned_when_correction_is_rejected(self):
        transport = QueuedTransport(
            [first_response(), response(401, {"status": "INVALID_OTP"}), response(401, {"status": "INVALID_OTP"})]
        )
        result = self.executor(transport).execute(0, scenario=lg.INVALID_OTP)
        self.assertEqual("abandoned", result.outcome)
        self.assertEqual(3, len(transport.calls))

    def test_bad_password_starts_a_corrected_new_login(self):
        transport = BusinessFakeTransport()
        result = self.executor(transport).execute(4, scenario=lg.BAD_PASSWORD)
        self.assertEqual("completed", result.outcome)
        self.assertEqual(4, len(transport.calls))
        first, corrected = transport.calls[:2]
        self.assertEqual(first[0], corrected[0])
        self.assertEqual(first[1]["username"], corrected[1]["username"])
        self.assertNotEqual(first[1]["password"], corrected[1]["password"])
        self.assertEqual("demo-password-004", corrected[1]["password"])

    def test_invalid_token_replay_is_expected_and_never_blindly_retried(self):
        transport = BusinessFakeTransport()
        result = self.executor(transport).execute(5, scenario=lg.INVALID_TOKEN)
        self.assertEqual("completed_with_expected_rejection", result.outcome)
        self.assertEqual(4, len(transport.calls))
        self.assertEqual(transport.calls[2][1]["code"], transport.calls[3][1]["code"])
        self.assertEqual("/demo/login/token", transport.calls[3][0])

    def test_unexpected_business_4xx_abandons_without_retry(self):
        transport = QueuedTransport([response(400, {"status": "INVALID_SESSION"})])
        result = self.executor(transport).execute(0, scenario=lg.SUCCESS)
        self.assertEqual("abandoned", result.outcome)
        self.assertEqual(1, len(transport.calls))

    def test_network_and_5xx_retries_are_bounded_and_exponential(self):
        transport = QueuedTransport(
            [response(503, {}), URLError("temporary"), first_response(), second_response(), token_response()]
        )
        result = self.executor(transport).execute(0, scenario=lg.SUCCESS)
        self.assertEqual("completed", result.outcome)
        self.assertEqual(3, len([call for call in transport.calls if call[0].endswith("first-factor")]))
        self.assertEqual([0.05, 0.1], self.sleeps[:2])

        failed_transport = QueuedTransport([response(500, {}), response(502, {}), response(503, {})])
        failed = self.executor(failed_transport).execute(0, scenario=lg.SUCCESS)
        self.assertEqual("failed", failed.outcome)
        self.assertEqual(3, len(failed_transport.calls))
        self.assertEqual([0.05, 0.1], self.sleeps[4:6])

    def test_ambiguous_single_use_network_outcome_abandons_without_replay(self):
        for step, responses in [
            ("second-factor", [first_response(), URLError("lost after send")]),
            ("token", [first_response(), second_response(), response(503, {})]),
        ]:
            with self.subTest(step=step):
                transport = QueuedTransport(responses)
                result = self.executor(transport).execute(0, scenario=lg.SUCCESS)
                self.assertEqual("abandoned_ambiguous", result.outcome)
                self.assertEqual(len(responses), len(transport.calls))

    def test_timeout_trace_context_and_secret_logging_contract(self):
        output = io.StringIO()
        transport = BusinessFakeTransport()
        executor = lg.WorkflowExecutor(config(request_timeout=0.375), transport, sleeper=lambda _: None, output=output)
        for scenario in (lg.SUCCESS, lg.INVALID_OTP, lg.BAD_PASSWORD, lg.INVALID_TOKEN):
            executor.execute(8, scenario=scenario)
        self.assertTrue(all(call[2] == 0.375 for call in transport.calls))
        self.assertTrue(all("traceparent" not in {key.lower() for key in call[3]} for call in transport.calls))
        logs = output.getvalue()
        for secret in ("demo-password-008", "wrong-password", "wrong-otp", "000008", "raw-code-", "raw-token-"):
            self.assertNotIn(secret, logs)
        for line in logs.splitlines():
            json.loads(line)

    def test_summary_fingerprints_cover_every_actual_generated_secret(self):
        output = io.StringIO()
        transport = BusinessFakeTransport()
        generator = lg.LoadGenerator(
            config(rate=10000, workers=2, duration=0.05), transport, output=output
        )
        summary = generator.run()
        raw_secrets = set(transport.tokens)
        for _, payload, _, _ in transport.calls:
            for key in ("password", "otp", "code"):
                if key in payload:
                    raw_secrets.add(payload[key])
        expected = {hashlib.sha256(value.encode()).hexdigest() for value in raw_secrets}
        self.assertTrue(expected)
        self.assertEqual(expected, set(summary["secret_fingerprints"]))
        self.assertEqual(len(expected), summary["secret_fingerprint_count"])
        serialized = json.dumps(summary)
        for raw_secret in raw_secrets:
            self.assertNotIn(raw_secret, serialized)


class L06RunnerTests(unittest.TestCase):
    def test_workers_in_flight_and_duration_are_bounded_and_joined(self):
        transport = CoordinatedTransport()
        generator = lg.LoadGenerator(
            config(rate=1000, workers=2, duration=0.05), transport, output=io.StringIO()
        )
        summary = generator.run()
        self.assertGreater(summary["operations_started"], 0)
        self.assertEqual(2, transport.max_active)
        self.assertLessEqual(transport.max_active, 2)
        self.assertEqual(summary["operations_started"], summary["operations_finished"])
        self.assertTrue(generator.worker_threads)
        self.assertTrue(all(not thread.is_alive() for thread in generator.worker_threads))
        self.assertLessEqual(summary["in_flight_peak"], 2)

    def test_sigterm_handler_stops_scheduling_and_pre_stopped_run_is_clean(self):
        stop_event = threading.Event()
        with mock.patch("signal.signal") as install:
            lg.install_signal_handlers(stop_event)
            handler = install.call_args_list[0].args[1]
        handler(signal.SIGTERM, None)
        self.assertTrue(stop_event.is_set())

        transport = BusinessFakeTransport()
        generator = lg.LoadGenerator(config(duration=10), transport, output=io.StringIO(), stop_event=stop_event)
        summary = generator.run()
        self.assertEqual(0, summary["operations_started"])
        self.assertTrue(all(not thread.is_alive() for thread in generator.worker_threads))


class L06LoopbackSmokeTests(unittest.TestCase):
    def test_finite_real_http_run_against_loopback_only(self):
        state = BusinessFakeTransport()

        class SmokeHandler(BaseHTTPRequestHandler):
            def do_POST(self):
                length = int(self.headers.get("Content-Length", "0"))
                payload = json.loads(self.rfile.read(length))
                result = state.post(self.path, payload, 1.0, dict(self.headers))
                encoded = json.dumps(result.body).encode()
                self.send_response(result.status)
                self.send_header("Content-Type", "application/json")
                self.send_header("Content-Length", str(len(encoded)))
                self.end_headers()
                self.wfile.write(encoded)

            def log_message(self, *args):
                return

        server = ThreadingHTTPServer(("127.0.0.1", 0), SmokeHandler)
        server_thread = threading.Thread(target=server.serve_forever)
        server_thread.start()
        try:
            generator = lg.LoadGenerator(
                config(
                    rate=40,
                    workers=2,
                    duration=0.15,
                    base_url=f"http://127.0.0.1:{server.server_port}",
                    request_timeout=1,
                ),
                lg.UrllibTransport(),
                output=io.StringIO(),
            )
            summary = generator.run()
        finally:
            server.shutdown()
            server.server_close()
            server_thread.join(timeout=2)

        self.assertFalse(server_thread.is_alive())
        self.assertGreater(summary["operations_started"], 0)
        self.assertEqual(0, summary["operations_failed"])
        self.assertEqual(summary["operations_started"], summary["operations_finished"])
        self.assertEqual(summary["operations_started"], sum(summary["scenarios"].values()))
        self.assertGreaterEqual(summary["requests"], 3 * summary["operations_started"])


if __name__ == "__main__":
    unittest.main()
