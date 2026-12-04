#!/usr/bin/env python3
import hashlib
import json
import math
import os
import queue
import random
import signal
import sys
import threading
import time
import urllib.error
import urllib.request
from collections import Counter
from dataclasses import dataclass
from http import HTTPStatus
from urllib.parse import urlsplit

SUCCESS = "success"
INVALID_OTP = "invalid_otp"
BAD_PASSWORD = "bad_password"
INVALID_TOKEN = "invalid_token"

FIRST_FACTOR = "/demo/login/first-factor"
SECOND_FACTOR = "/demo/login/second-factor"
TOKEN = "/demo/login/token"
MAX_REQUEST_ATTEMPTS = 3
RETRY_BASE_SECONDS = 0.05
THINK_MIN_SECONDS = 0.01
THINK_MAX_SECONDS = 0.05
MAX_WORKERS = 128
MAX_RATE = 10000.0
MAX_TIMEOUT = 120.0


class ConfigError(ValueError):
    pass


class RequestFailure(Exception):
    pass


class AmbiguousStep(Exception):
    pass


class ProtocolError(Exception):
    pass


@dataclass(frozen=True)
class Config:
    rate: float = 1.0
    workers: int = 2
    users: int = 50
    duration: float | None = None
    seed: int = 0
    base_url: str = "http://localhost:8082"
    request_timeout: float = 1.0

    def __post_init__(self):
        _finite_bound("LOAD_RATE", self.rate, maximum=MAX_RATE)
        _integer_bound("LOAD_WORKERS", self.workers, maximum=MAX_WORKERS)
        _integer_bound("LOAD_USERS", self.users, maximum=50)
        if self.duration is not None:
            _finite_bound("LOAD_DURATION", self.duration)
        if isinstance(self.seed, bool) or not isinstance(self.seed, int):
            raise ConfigError("LOAD_SEED must be an integer")
        _finite_bound("LOAD_REQUEST_TIMEOUT", self.request_timeout, maximum=MAX_TIMEOUT)
        if not isinstance(self.base_url, str):
            raise ConfigError("LOAD_BASE_URL must be an absolute HTTP(S) URL")
        normalized = self.base_url.rstrip("/")
        parsed = urlsplit(normalized)
        if (
            parsed.scheme not in ("http", "https")
            or not parsed.netloc
            or parsed.query
            or parsed.fragment
        ):
            raise ConfigError("LOAD_BASE_URL must be an absolute HTTP(S) URL without query or fragment")
        object.__setattr__(self, "base_url", normalized)
        object.__setattr__(self, "rate", float(self.rate))
        object.__setattr__(self, "request_timeout", float(self.request_timeout))
        if self.duration is not None:
            object.__setattr__(self, "duration", float(self.duration))

    @classmethod
    def from_env(cls, environ=None):
        env = os.environ if environ is None else environ
        values = {}
        parsers = {
            "LOAD_RATE": ("rate", _parse_float),
            "LOAD_WORKERS": ("workers", _parse_int),
            "LOAD_USERS": ("users", _parse_int),
            "LOAD_DURATION": ("duration", _parse_float),
            "LOAD_SEED": ("seed", _parse_int),
            "LOAD_BASE_URL": ("base_url", str),
            "LOAD_REQUEST_TIMEOUT": ("request_timeout", _parse_float),
        }
        for name, (attribute, parser) in parsers.items():
            if name in env and env[name] != "":
                try:
                    values[attribute] = parser(env[name])
                except (TypeError, ValueError) as error:
                    raise ConfigError(f"{name} has an invalid value") from error
        return cls(**values)


def _parse_float(value):
    return float(value)


def _parse_int(value):
    stripped = value.strip()
    if not stripped or stripped != str(int(stripped)):
        raise ValueError("not an integer")
    return int(stripped)


def _finite_bound(name, value, maximum=None):
    if isinstance(value, bool) or not isinstance(value, (int, float)):
        raise ConfigError(f"{name} must be a finite number greater than zero")
    if not math.isfinite(value) or value <= 0 or (maximum is not None and value > maximum):
        limit = f" and no greater than {maximum}" if maximum is not None else ""
        raise ConfigError(f"{name} must be finite, greater than zero{limit}")


def _integer_bound(name, value, maximum):
    if isinstance(value, bool) or not isinstance(value, int) or not 1 <= value <= maximum:
        raise ConfigError(f"{name} must be an integer between 1 and {maximum}")


@dataclass(frozen=True)
class HttpResponse:
    status: int
    body: dict


class UrllibTransport:
    def __init__(self, base_url=None):
        self.base_url = base_url

    def post(self, path, payload, timeout, headers):
        if not self.base_url:
            raise RequestFailure("transport base URL is not configured")
        request = urllib.request.Request(
            self.base_url + path,
            data=json.dumps(payload, separators=(",", ":")).encode("utf-8"),
            headers=headers,
            method="POST",
        )
        try:
            with urllib.request.urlopen(request, timeout=timeout) as response:
                return HttpResponse(response.status, _read_json(response))
        except urllib.error.HTTPError as error:
            with error:
                return HttpResponse(error.code, _read_json(error))


def _read_json(response):
    raw = response.read(65537)
    if len(raw) > 65536:
        raise ProtocolError("response body exceeds 65536 bytes")
    if not raw:
        return {}
    try:
        body = json.loads(raw)
    except (UnicodeDecodeError, json.JSONDecodeError) as error:
        raise ProtocolError("response body is not valid JSON") from error
    if not isinstance(body, dict):
        raise ProtocolError("response JSON must be an object")
    return body


@dataclass(frozen=True)
class WorkflowResult:
    operation_id: int
    scenario: str
    outcome: str
    requests: int
    session_id: str | None = None
    error: str | None = None


@dataclass
class _Operation:
    operation_id: int
    scenario: str
    rng: random.Random
    requests: int = 0


def choose_scenario(value):
    if value < 0.8:
        return SUCCESS
    if value < 0.9:
        return INVALID_OTP
    if value < 0.95:
        return BAD_PASSWORD
    return INVALID_TOKEN


class WorkflowExecutor:
    def __init__(
        self, config, transport, sleeper=time.sleep, output=None, log_lock=None, secret_fingerprints=None
    ):
        self.config = config
        self.transport = transport
        self.sleeper = sleeper
        self.output = sys.stdout if output is None else output
        self.log_lock = threading.Lock() if log_lock is None else log_lock
        self.secret_fingerprints = set() if secret_fingerprints is None else secret_fingerprints

    def execute(self, operation_id, scenario=None):
        rng = random.Random(f"{self.config.seed}:{operation_id}")
        selected = choose_scenario(rng.random()) if scenario is None else scenario
        if selected not in (SUCCESS, INVALID_OTP, BAD_PASSWORD, INVALID_TOKEN):
            raise ValueError(f"unknown scenario: {selected}")
        operation = _Operation(operation_id, selected, rng)
        session_id = None
        outcome = "failed"
        error = None
        try:
            outcome, session_id = self._run(operation)
        except AmbiguousStep:
            outcome = "abandoned_ambiguous"
            error = "single-use step outcome is ambiguous"
        except (RequestFailure, ProtocolError) as failure:
            outcome = "failed"
            error = str(failure)
        except Exception as failure:
            outcome = "failed"
            error = f"unexpected {type(failure).__name__}"
        result = WorkflowResult(operation_id, selected, outcome, operation.requests, session_id, error)
        self._log_result(result)
        return result

    def _run(self, operation):
        username = f"user-{operation.operation_id % self.config.users:03d}"
        password = f"demo-password-{operation.operation_id % self.config.users:03d}"
        otp = f"{operation.operation_id % self.config.users:06d}"

        if operation.scenario == BAD_PASSWORD:
            wrong_password = f"wrong-password-{operation.operation_id}"
            self._remember_secret(wrong_password)
            rejected = self._first_factor(operation, username, wrong_password)
            if rejected.status != HTTPStatus.UNAUTHORIZED:
                return "abandoned", None
            self._think(operation)

        self._remember_secret(password)
        first = self._first_factor(operation, username, password)
        if first.status != HTTPStatus.OK:
            return "abandoned", None
        session_id = self._required_string(first.body, "sessionId")
        if first.body.get("status") != "SESSION_ISSUED":
            raise ProtocolError("first-factor status is not SESSION_ISSUED")

        self._think(operation)
        self._remember_secret(otp)
        if operation.scenario == INVALID_OTP:
            wrong_otp = f"wrong-otp-{operation.operation_id}"
            self._remember_secret(wrong_otp)
            rejected = self._second_factor(operation, session_id, wrong_otp, attempt=1)
            if rejected.status != HTTPStatus.UNAUTHORIZED:
                return "abandoned", session_id
            self._think(operation)
            second = self._second_factor(operation, session_id, otp, attempt=2)
        else:
            second = self._second_factor(operation, session_id, otp, attempt=1)
        if second.status != HTTPStatus.OK:
            return "abandoned", session_id
        if second.body.get("status") != "CODE_ISSUED":
            raise ProtocolError("second-factor status is not CODE_ISSUED")
        code = self._required_string(second.body, "authorizationCode")
        self._remember_secret(code)

        self._think(operation)
        token = self._token(operation, code)
        if token.status != HTTPStatus.OK:
            return "abandoned", session_id
        if token.body.get("status") != "TOKEN_ISSUED":
            raise ProtocolError("token status is not TOKEN_ISSUED")
        access_token = self._required_string(token.body, "accessToken")
        self._remember_secret(access_token)

        if operation.scenario == INVALID_TOKEN:
            self._think(operation)
            replay = self._token(operation, code)
            if replay.status == HTTPStatus.BAD_REQUEST:
                return "completed_with_expected_rejection", session_id
            return "failed", session_id
        return "completed", session_id

    def _first_factor(self, operation, username, password):
        return self._request(
            operation,
            FIRST_FACTOR,
            {"clientId": "bookstore-web", "username": username, "password": password},
        )

    def _second_factor(self, operation, session_id, otp, attempt):
        return self._request(
            operation,
            SECOND_FACTOR,
            {"sessionId": session_id, "otp": otp, "attempt": attempt},
            single_use=True,
        )

    def _token(self, operation, code):
        return self._request(
            operation,
            TOKEN,
            {"clientId": "bookstore-web", "code": code},
            single_use=True,
        )

    def _request(self, operation, path, payload, single_use=False):
        for attempt in range(1, MAX_REQUEST_ATTEMPTS + 1):
            operation.requests += 1
            try:
                response = self.transport.post(
                    path,
                    payload,
                    self.config.request_timeout,
                    {"Content-Type": "application/json", "Accept": "application/json"},
                )
            except (urllib.error.URLError, TimeoutError, OSError) as error:
                if single_use:
                    raise AmbiguousStep(path) from error
                if attempt == MAX_REQUEST_ATTEMPTS:
                    raise RequestFailure(f"{path}: network {type(error).__name__}") from error
                self.sleeper(RETRY_BASE_SECONDS * (2 ** (attempt - 1)))
                continue
            if response.status >= 500:
                if single_use:
                    raise AmbiguousStep(path)
                if attempt == MAX_REQUEST_ATTEMPTS:
                    raise RequestFailure(f"{path}: HTTP {response.status}")
                self.sleeper(RETRY_BASE_SECONDS * (2 ** (attempt - 1)))
                continue
            return response
        raise AssertionError("unreachable")

    def _remember_secret(self, value):
        fingerprint = hashlib.sha256(value.encode()).hexdigest()
        with self.log_lock:
            self.secret_fingerprints.add(fingerprint)

    def _think(self, operation):
        self.sleeper(operation.rng.uniform(THINK_MIN_SECONDS, THINK_MAX_SECONDS))

    @staticmethod
    def _required_string(body, name):
        value = body.get(name)
        if not isinstance(value, str) or not value:
            raise ProtocolError(f"response is missing {name}")
        return value

    def _log_result(self, result):
        event = {
            "event": "operation_finished",
            "operation_id": result.operation_id,
            "scenario": result.scenario,
            "outcome": result.outcome,
            "requests": result.requests,
        }
        if result.session_id:
            event["session_id"] = result.session_id
        if result.error:
            event["error"] = result.error
        with self.log_lock:
            print(json.dumps(event, sort_keys=True), file=self.output, flush=True)


class LoadGenerator:
    def __init__(self, config, transport=None, output=None, stop_event=None):
        self.config = config
        self.transport = UrllibTransport(config.base_url) if transport is None else transport
        if isinstance(self.transport, UrllibTransport) and self.transport.base_url is None:
            self.transport.base_url = config.base_url
        self.output = sys.stdout if output is None else output
        self.stop_event = threading.Event() if stop_event is None else stop_event
        self.worker_threads = []
        self._log_lock = threading.Lock()
        self.secret_fingerprints = set()

    def run(self):
        work = queue.Queue(maxsize=self.config.workers)
        counters = Counter()
        scenarios = Counter()
        counter_lock = threading.Lock()
        started_at = time.monotonic()

        def worker():
            while True:
                operation_id = work.get()
                try:
                    if operation_id is None:
                        return
                    with counter_lock:
                        counters["in_flight"] += 1
                        counters["in_flight_peak"] = max(counters["in_flight_peak"], counters["in_flight"])
                    executor = WorkflowExecutor(
                        self.config,
                        self.transport,
                        output=self.output,
                        log_lock=self._log_lock,
                        secret_fingerprints=self.secret_fingerprints,
                    )
                    result = executor.execute(operation_id)
                    with counter_lock:
                        scenarios[result.scenario] += 1
                        counters["requests"] += result.requests
                        if result.outcome in ("completed", "completed_with_expected_rejection"):
                            counters["operations_completed"] += 1
                        else:
                            counters["operations_failed"] += 1
                        counters[f"outcome_{result.outcome}"] += 1
                finally:
                    if operation_id is not None:
                        with counter_lock:
                            counters["in_flight"] -= 1
                            counters["operations_finished"] += 1
                    work.task_done()

        self.worker_threads = [
            threading.Thread(target=worker, name=f"load-worker-{index}", daemon=False)
            for index in range(self.config.workers)
        ]
        for thread in self.worker_threads:
            thread.start()

        next_due = started_at
        operation_id = 0
        try:
            while not self.stop_event.is_set() and not self._duration_expired(started_at):
                now = time.monotonic()
                if now < next_due:
                    remaining = self._remaining_duration(started_at, next_due - now)
                    if self.stop_event.wait(remaining):
                        break
                if self.stop_event.is_set() or self._duration_expired(started_at):
                    break
                queued = False
                while not self.stop_event.is_set() and not self._duration_expired(started_at):
                    try:
                        work.put(operation_id, timeout=min(0.1, self._remaining_duration(started_at, 0.1)))
                        queued = True
                        break
                    except queue.Full:
                        continue
                if not queued:
                    break
                operation_id += 1
                counters["operations_started"] += 1
                next_due += 1.0 / self.config.rate
        finally:
            for _ in self.worker_threads:
                work.put(None)
            for thread in self.worker_threads:
                thread.join()

        with counter_lock:
            summary = {
                "operations_started": counters["operations_started"],
                "operations_finished": counters["operations_finished"],
                "operations_completed": counters["operations_completed"],
                "operations_failed": counters["operations_failed"],
                "requests": counters["requests"],
                "in_flight_peak": counters["in_flight_peak"],
                "scenarios": dict(sorted(scenarios.items())),
                "outcomes": {
                    key.removeprefix("outcome_"): value
                    for key, value in sorted(counters.items())
                    if key.startswith("outcome_")
                },
                "secret_fingerprints": sorted(self.secret_fingerprints),
                "secret_fingerprint_count": len(self.secret_fingerprints),
            }
        with self._log_lock:
            print(json.dumps({"event": "summary", **summary}, sort_keys=True), file=self.output, flush=True)
        return summary

    def _duration_expired(self, started_at):
        return self.config.duration is not None and time.monotonic() - started_at >= self.config.duration

    def _remaining_duration(self, started_at, requested):
        if self.config.duration is None:
            return requested
        remaining = self.config.duration - (time.monotonic() - started_at)
        return max(0.0, min(requested, remaining))


def install_signal_handlers(stop_event):
    def stop(signum, frame):
        stop_event.set()

    signal.signal(signal.SIGTERM, stop)
    signal.signal(signal.SIGINT, stop)


def main(environ=None):
    try:
        config = Config.from_env(environ)
    except ConfigError as error:
        print(json.dumps({"event": "configuration_error", "error": str(error)}), file=sys.stderr)
        return 2
    stop_event = threading.Event()
    install_signal_handlers(stop_event)
    summary = LoadGenerator(config, stop_event=stop_event).run()
    return 1 if summary["operations_failed"] else 0


if __name__ == "__main__":
    raise SystemExit(main())
