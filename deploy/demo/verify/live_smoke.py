#!/usr/bin/env python3
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import time
import uuid

ROOT = Path(__file__).resolve().parents[3]
UI_E2E = ROOT / "opentelemetry-demo/ui-e2e"
LONG_RUNNING = (
    "opensearch", "kafka", "ingester", "query-api", "keycloak", "idp-service",
    "account-service", "audit-service", "tc-ui", "load-generator",
)
JOBS = ("kafka-init", "migrator", "keycloak-init", "demo-settings-init")
IMAGES = (
    "tcs-opensearch-migrator:local", "tcs-ingester:local", "tcs-query-api:local",
    "tcs-account-service:local", "tcs-audit-service:local", "tcs-idp-service:local",
    "tcs-ui:local", "tcs-load-generator:local", "tcs-demo-verifier:local", "tcs-demo-settings-init:local",
)


def secret_fingerprint(value):
    return hashlib.sha256(value.encode()).hexdigest()


def validate_generator_summary(summary, source):
    for name in ("operations_started", "operations_finished", "operations_completed", "operations_failed"):
        if not isinstance(summary.get(name), int) or summary[name] < 0:
            raise SmokeFailure(f"{source} summary has invalid {name}")
    if summary["operations_started"] != summary["operations_finished"]:
        raise SmokeFailure(f"{source} stopped with unfinished operations")
    if summary["operations_failed"] or summary["operations_completed"] != summary["operations_finished"]:
        raise SmokeFailure(f"{source} stopped with failed operations")
    fingerprints = summary.get("secret_fingerprints", [])
    if (
        summary.get("secret_fingerprint_count") != len(fingerprints)
        or len(set(fingerprints)) != len(fingerprints)
        or any(not isinstance(value, str) or not re.fullmatch(r"[0-9a-f]{64}", value) for value in fingerprints)
    ):
        raise SmokeFailure(f"{source} secret fingerprint summary is inconsistent")
    if summary["operations_finished"] and not fingerprints:
        raise SmokeFailure(f"{source} completed operations without secret fingerprints")
    return summary


def merge_generated_secret_fingerprints(background_summary, finite_summary, workflows):
    background = validate_generator_summary(background_summary, "initial background load")["secret_fingerprints"]
    finite = validate_generator_summary(finite_summary, "finite load")["secret_fingerprints"]
    verifier_flows = sorted({
        fingerprint
        for workflow in workflows
        for fingerprint in workflow.get("generated_secret_fingerprints", [])
    })
    union = set(background).union(finite, verifier_flows)
    if not union:
        raise SmokeFailure("generator emitted no secret fingerprints")
    return {
        "initial_background": sorted(background),
        "finite_load": sorted(finite),
        "verifier_flows": verifier_flows,
        "union": sorted(union),
    }


def generator_summary_from_log(content, source):
    summaries = []
    for line in content.splitlines():
        marker = line.find('{"event": "summary"')
        if marker >= 0:
            summaries.append(json.loads(line[marker:]))
    if len(summaries) != 1:
        raise SmokeFailure(f"{source} emitted {len(summaries)} summaries instead of one")
    return validate_generator_summary(summaries[0], source)


def scan_tokenized_secrets(content, fingerprints):
    candidates = set(re.findall(rb"[A-Za-z0-9_+.%=-]+", content))
    for candidate in list(candidates):
        candidates.update(part for part in candidate.split(b"=") if part)
    matched = set()
    for candidate in candidates:
        digest = hashlib.sha256(candidate).hexdigest()
        if digest in fingerprints:
            matched.add(digest)
    return {"scanned_tokens": len(candidates), "matched_sha256": sorted(matched)}


def scan_textual_values(content, fingerprints):
    values = content.splitlines()
    hashes = {hashlib.sha256(value.encode()).hexdigest() for value in values}
    return {
        "scanned_values": len(values),
        "unique_value_sha256": len(hashes),
        "matched_sha256": sorted(hashes.intersection(fingerprints)),
    }


def repository_provenance(repository):
    repository = Path(repository)
    head_result = subprocess.run(
        ["git", "rev-parse", "--verify", "HEAD"], cwd=repository,
        stdout=subprocess.PIPE, stderr=subprocess.PIPE, check=False, timeout=30,
    )
    head = head_result.stdout.decode().strip() if head_result.returncode == 0 else None
    listed = subprocess.run(
        ["git", "ls-files", "-z", "--cached", "--others", "--exclude-standard", "--"],
        cwd=repository, stdout=subprocess.PIPE, stderr=subprocess.PIPE, check=True, timeout=60,
    )
    paths = sorted(path.decode() for path in listed.stdout.split(b"\0") if path)
    digest = hashlib.sha256()
    for relative in paths:
        path = repository / relative
        if path.is_symlink():
            mode = "120000"
            content_hash = hashlib.sha256(os.readlink(path).encode()).hexdigest()
        elif path.is_file():
            mode = "100755" if path.stat().st_mode & 0o100 else "100644"
            content_hash = hashlib.sha256(path.read_bytes()).hexdigest()
        else:
            mode = "deleted"
            content_hash = ""
        digest.update(relative.encode() + b"\0" + mode.encode() + b"\0" + content_hash.encode() + b"\n")
    return {
        "head": head,
        "source_tree_sha256": digest.hexdigest(),
        "file_count": len(paths),
    }


def capture_source_provenance():
    return {
        "root": repository_provenance(ROOT),
        "opentelemetry-demo": repository_provenance(ROOT / "opentelemetry-demo"),
    }


class SmokeFailure(RuntimeError):
    pass


class LiveSmoke:
    def __init__(self, evidence):
        self.evidence = evidence
        self.evidence.mkdir(parents=True, exist_ok=False)
        self.source_started = capture_source_provenance()
        self.result = {"status": "RUNNING", "checks": {}}

    def compose(self, *args):
        return ["docker", "compose", "--profile", "verify", *args]

    def execute(self, name, command, timeout=120, input_bytes=None, env=None, cwd=ROOT):
        completed = subprocess.run(
            command,
            cwd=cwd,
            env=env,
            input=input_bytes,
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
            timeout=timeout,
            check=False,
        )
        (self.evidence / f"{name}.stdout").write_bytes(completed.stdout)
        (self.evidence / f"{name}.stderr").write_bytes(completed.stderr)
        if completed.returncode:
            raise SmokeFailure(f"{name} exited {completed.returncode}; see {name}.stderr")
        return completed.stdout

    def inspect_containers(self):
        ids = self.execute("container-ids", self.compose("ps", "-aq")).decode().split()
        if not ids:
            return []
        raw = subprocess.run(
            ["docker", "inspect", *ids], stdout=subprocess.PIPE, stderr=subprocess.PIPE,
            timeout=30, check=False,
        )
        if raw.returncode:
            raise SmokeFailure("docker inspect failed")
        return json.loads(raw.stdout)

    def wait_healthy(self):
        deadline = time.monotonic() + 300
        latest = []
        while time.monotonic() < deadline:
            latest = self.inspect_containers()
            by_service = {
                item.get("Config", {}).get("Labels", {}).get("com.docker.compose.service"): item
                for item in latest
            }
            healthy = all(
                by_service.get(name, {}).get("State", {}).get("Health", {}).get("Status") == "healthy"
                for name in LONG_RUNNING
            )
            jobs_done = all(by_service.get(name, {}).get("State", {}).get("ExitCode") == 0 for name in JOBS)
            if healthy and jobs_done:
                return latest
            time.sleep(3)
        states = {
            item.get("Config", {}).get("Labels", {}).get("com.docker.compose.service"): {
                "status": item.get("State", {}).get("Status"),
                "health": item.get("State", {}).get("Health", {}).get("Status"),
                "exit_code": item.get("State", {}).get("ExitCode"),
            }
            for item in latest
        }
        raise SmokeFailure(f"startup deadline exceeded: {json.dumps(states, sort_keys=True)}")

    def verifier(self, name, *args, timeout=180):
        output = self.execute(
            name,
            self.compose("run", "--rm", "--no-deps", "verifier", *args),
            timeout=timeout,
        )
        try:
            return json.loads(output.decode().strip().splitlines()[-1])
        except (json.JSONDecodeError, IndexError) as error:
            raise SmokeFailure(f"{name} returned no JSON result") from error

    def lag(self, name):
        output = self.execute(
            name,
            self.compose(
                "exec", "-T", "kafka", "/opt/kafka/bin/kafka-consumer-groups.sh",
                "--bootstrap-server", "127.0.0.1:9092", "--describe", "--group", "tc-ingester",
            ),
        ).decode()
        values = []
        for line in output.splitlines():
            columns = line.split()
            if len(columns) >= 6 and columns[1] == "otlp-traces" and columns[5].isdigit():
                values.append(int(columns[5]))
        if not values:
            raise SmokeFailure("consumer group has no otlp-traces lag rows")
        return sum(values)

    def wait_lag_zero(self, name, timeout=180):
        deadline = time.monotonic() + timeout
        latest = None
        while time.monotonic() < deadline:
            latest = self.lag(name)
            if latest == 0:
                return
            time.sleep(3)
        raise SmokeFailure(f"consumer lag did not return to zero; last value {latest}")

    def opensearch(self, name, method, path, payload=None):
        command = self.compose(
            "exec", "-T", "opensearch", "curl", "-fsS", "-X", method,
            "-H", "Content-Type: application/json", "--data-binary", "@-",
            "http://127.0.0.1:9200" + path,
        )
        body = json.dumps(payload if payload is not None else {}, separators=(",", ":")).encode()
        output = self.execute(name, command, input_bytes=body, timeout=120)
        return json.loads(output) if output.strip() else {}

    def opensearch_count(self, name, index, query):
        response = self.opensearch(name, "POST", "/" + index + "/_count", {"query": query})
        return int(response["count"])

    def opensearch_search(self, name, index, body):
        return self.opensearch(name, "POST", "/" + index + "/_search", body)

    def read_all_documents(self):
        indices = (
            "tc-span-read-v1,tc-attribute-read-v1,tc-resource-read-v1,"
            "tc-important-span-v1,tc-important-attribute-v1,tc-important-resource-v1"
        )
        response = self.opensearch(
            "14-l12-opensearch-first-page", "POST", "/" + indices + "/_search?scroll=1m",
            {"size": 1000, "sort": ["_doc"], "query": {"match_all": {}}},
        )
        documents = []
        while True:
            hits = response.get("hits", {}).get("hits", [])
            documents.extend(hit.get("_source", {}) for hit in hits)
            if not hits:
                break
            response = self.opensearch(
                "14-l12-opensearch-scroll", "POST", "/_search/scroll",
                {"scroll": "1m", "scroll_id": response["_scroll_id"]},
            )
        scroll_id = response.get("_scroll_id")
        if scroll_id:
            self.opensearch("14-l12-opensearch-clear-scroll", "DELETE", "/_search/scroll", {"scroll_id": [scroll_id]})
        return documents

    @staticmethod
    def textual_values(value):
        if isinstance(value, str):
            yield value
        elif isinstance(value, dict):
            for nested in value.values():
                yield from LiveSmoke.textual_values(nested)
        elif isinstance(value, list):
            for nested in value:
                yield from LiveSmoke.textual_values(nested)

    def read_all_textual_values(self):
        return "\n".join(
            value
            for document in self.read_all_documents()
            for value in self.textual_values(document)
        )


    def run(self):
        started = time.monotonic()
        self.execute("00-cold-down", self.compose("down", "-v", "--remove-orphans"))
        self.execute("01-build", self.compose("build"), timeout=1200)
        try:
            self.execute("02-up", ["docker", "compose", "up", "-d"], timeout=180)
        except SmokeFailure:
            self.execute("02-up-diagnostics", self.compose("logs", "--no-color"), timeout=60)
            raise
        containers = self.wait_healthy()
        container_evidence = [{
            "service": item["Config"]["Labels"].get("com.docker.compose.service"),
            "image_id": item["Image"],
            "state": item["State"]["Status"],
            "health": item["State"].get("Health", {}).get("Status"),
            "exit_code": item["State"]["ExitCode"],
            "restart_count": item["RestartCount"],
            "oom_killed": item["State"]["OOMKilled"],
        } for item in containers]
        (self.evidence / "startup.json").write_text(json.dumps(container_evidence, indent=2, sort_keys=True))
        image_evidence = {}
        for image in IMAGES:
            output = self.execute(
                "image-" + re.sub(r"[^a-z0-9]", "-", image.lower()),
                ["docker", "image", "inspect", image, "--format", "{{.Id}}"],
            )
            image_evidence[image] = output.decode().strip()
        (self.evidence / "images.json").write_text(json.dumps(image_evidence, indent=2, sort_keys=True))
        topics = self.execute(
            "03-topics",
            self.compose(
                "exec", "-T", "kafka", "/opt/kafka/bin/kafka-topics.sh",
                "--bootstrap-server", "127.0.0.1:9092", "--describe",
            ),
        ).decode()
        if "Topic: otlp-traces.dlq" not in topics or "PartitionCount: 3" not in topics:
            raise SmokeFailure("Kafka topic topology is missing")
        self.result["startup"] = {"healthy": list(LONG_RUNNING), "jobs_exit_zero": list(JOBS)}
        self.execute("04-stop-background-load", self.compose("stop", "load-generator"))
        background_log = self.execute(
            "04-background-load-log", self.compose("logs", "--no-color", "load-generator")
        ).decode()
        background_summary = generator_summary_from_log(background_log, "initial background load")
        (self.evidence / "04-background-summary.json").write_text(
            json.dumps(background_summary, indent=2, sort_keys=True) + "\n"
        )
        self.result["initial_background_load"] = background_summary

        l08 = self.verifier("10-l08-workflow", "workflow")
        (self.evidence / "l08.json").write_text(json.dumps(l08, indent=2, sort_keys=True))
        self.result["checks"]["L-08"] = {
            "status": "PASS", "session_id": l08["session_id"], "trace_ids": l08["trace_ids"],
            "code_sha256": l08["authorization_code_sha256"],
        }

        browser_env = os.environ.copy()
        browser_env.update({
            "L09_SESSION_ID": l08["session_id"],
            "L09_TRACE_IDS": ",".join(l08["trace_ids"]),
            "L09_OTP_TRACE_ID": l08["otp_trace_id"],
            "L09_OTP_SPAN_ID": l08["otp_span_id"],
            "PLAYWRIGHT_OUTPUT_DIR": str(self.evidence / "playwright"),
            "PLAYWRIGHT_JSON_OUTPUT": str(self.evidence / "l09-playwright.json"),
        })
        self.execute("11-npm-ci", ["npm", "ci"], cwd=UI_E2E, timeout=300)
        self.execute("11-browser-install", ["npx", "playwright", "install", "chromium"], cwd=UI_E2E, timeout=300)
        self.execute("11-l09-playwright", ["npm", "test", "--", "/journey\\.spec\\.ts$"], cwd=UI_E2E, env=browser_env, timeout=180)
        self.result["checks"]["L-09"] = {
            "status": "PASS", "real_browser": "Chromium 140 / Playwright 1.55.0",
            "trace_ids_opened": l08["trace_ids"], "otp_span": l08["otp_span_id"],
            "api_auth": "401 missing/invalid, 403 noaccess", "browser_errors": 0,
        }

        before = self.verifier("12-l10-metric-before", "metric")["dead_letter"]
        key = uuid.uuid4().hex
        value = b"not-protobuf-" + uuid.uuid4().hex.encode()
        self.execute(
            "12-l10-produce",
            self.compose(
                "exec", "-T", "kafka", "/opt/kafka/bin/kafka-console-producer.sh",
                "--bootstrap-server", "127.0.0.1:9092", "--topic", "otlp-traces",
                "--property", "parse.key=true", "--property", "key.separator=\t",
            ),
            input_bytes=key.encode() + b"\t" + value + b"\n",
        )
        dlq = self.execute(
            "12-l10-dlq",
            self.compose(
                "exec", "-T", "kafka", "/opt/kafka/bin/kafka-console-consumer.sh",
                "--bootstrap-server", "127.0.0.1:9092", "--topic", "otlp-traces.dlq",
                "--from-beginning", "--max-messages", "1", "--timeout-ms", "20000",
                "--property", "print.key=true", "--property", "print.value=true",
                "--property", "print.headers=true", "--property", "key.separator=|",
            ),
            timeout=40,
        ).decode()
        if key not in dlq or value.decode() not in dlq:
            raise SmokeFailure("DLQ did not preserve the original key/value")
        if "tcs-dlq-reason:UNDECODABLE" not in dlq or "tcs-dlq-source-partition:" not in dlq or "tcs-dlq-source-offset:" not in dlq:
            raise SmokeFailure("DLQ reason/source headers are missing")
        deadline = time.monotonic() + 60
        after = before
        while time.monotonic() < deadline:
            after = self.verifier("12-l10-metric-poll", "metric")["dead_letter"]
            if after >= before + 1:
                break
            time.sleep(2)
        if after < before + 1:
            raise SmokeFailure("dead_letter metric did not increase")
        recovered_dlq = self.verifier("12-l10-post-dlq-workflow", "workflow")
        self.result["checks"]["L-10"] = {
            "status": "PASS", "key": key, "value_sha256": hashlib.sha256(value).hexdigest(),
            "dead_letter_before": before, "dead_letter_after": after,
            "post_dlq_trace_ids": recovered_dlq["trace_ids"],
        }

        self.wait_lag_zero("13-l11-lag-baseline")
        self.execute("13-l11-pause", self.compose("pause", "opensearch"))
        paused_session = None
        try:
            paused = self.verifier("13-l11-login-paused", "login")
            paused_session = paused["session_id"]
            deadline = time.monotonic() + 90
            paused_lag = 0
            while time.monotonic() < deadline:
                paused_lag = self.lag("13-l11-lag-poll")
                if paused_lag > 0:
                    break
                time.sleep(2)
            if paused_lag <= 0:
                raise SmokeFailure("consumer lag did not increase while OpenSearch was paused")
            self.verifier("13-l11-absent-1", "assert-absent", paused_session)
            time.sleep(3)
            self.verifier("13-l11-absent-2", "assert-absent", paused_session)
        finally:
            self.execute("13-l11-unpause", self.compose("unpause", "opensearch"))
        recovered = self.verifier("13-l11-recovered", "wait", paused_session)
        if recovered["trace_count"] != 3:
            raise SmokeFailure("recovery did not produce exactly three traces")
        spans = self.opensearch_search(
            "13-l11-span-identities", "tc-span-read-v1",
            {"size": 1000, "_source": ["trace_id", "span_id"],
             "query": {"terms": {"trace_id": recovered["trace_ids"]}}},
        )["hits"]["hits"]
        identities = {(hit["_source"]["trace_id"], hit["_source"]["span_id"]) for hit in spans}
        rows, distinct = len(spans), len(identities)
        if rows != distinct:
            raise SmokeFailure("duplicate logical span identities found after recovery")
        self.wait_lag_zero("13-l11-lag-recovered")
        self.result["checks"]["L-11"] = {
            "status": "PASS", "session_id": paused_session, "paused_lag": paused_lag,
            "recovered_trace_ids": recovered["trace_ids"], "span_rows": rows,
            "distinct_span_identities": distinct, "recovered_lag": 0, "unpaused": True,
        }

        load_started = time.monotonic()
        lag_samples = []
        with (self.evidence / "14-l12-load.log").open("wb") as load_log:
            process = subprocess.Popen(
                self.compose(
                    "run", "--rm", "--no-deps", "-e", "LOAD_DURATION=300", "-e", "LOAD_RATE=1",
                    "-e", "LOAD_WORKERS=2", "-e", "LOAD_SEED=42", "load-generator",
                ),
                cwd=ROOT, stdout=load_log, stderr=subprocess.STDOUT,
            )
            while process.poll() is None:
                if time.monotonic() - load_started > 390:
                    process.terminate()
                    raise SmokeFailure("finite load exceeded 390 seconds")
                time.sleep(5)
                sample = self.lag("14-l12-lag-sample")
                lag_samples.append({"seconds": round(time.monotonic() - load_started, 3), "lag": sample})
                if sample > 500:
                    process.terminate()
                    raise SmokeFailure(f"load lag exceeded bound: {sample}")
            if process.returncode:
                raise SmokeFailure(f"finite load exited {process.returncode}")
        load_elapsed = time.monotonic() - load_started
        if load_elapsed < 300:
            raise SmokeFailure(f"finite load was shorter than five minutes: {load_elapsed}")
        finite_summary = generator_summary_from_log(
            (self.evidence / "14-l12-load.log").read_text(), "finite load"
        )
        fingerprint_sources = merge_generated_secret_fingerprints(
            background_summary, finite_summary, (l08, recovered_dlq, paused)
        )
        generated_fingerprints = set(fingerprint_sources["union"])
        self.wait_lag_zero("14-l12-lag-final")
        final_containers = self.inspect_containers()
        runtime = []
        for item in final_containers:
            service = item["Config"]["Labels"].get("com.docker.compose.service")
            if service in LONG_RUNNING and service != "load-generator":
                if item["RestartCount"] or item["State"]["OOMKilled"]:
                    raise SmokeFailure(f"{service} restarted or was OOM-killed")
                runtime.append({
                    "service": service, "restart_count": item["RestartCount"],
                    "oom_killed": item["State"]["OOMKilled"], "health": item["State"].get("Health", {}).get("Status"),
                })
        password_keys = (
            "KEYCLOAK_ADMIN_PASSWORD", "DEMO_USER_PASSWORD", "NOACCESS_USER_PASSWORD", "ADMIN_USER_PASSWORD",
        )
        logs = self.execute("14-l12-all-logs", self.compose("logs", "--no-color"), timeout=60)
        leaked = [name for name in password_keys if os.environ[name].encode() in logs]
        if b"123456" in logs:
            leaked.append("business OTP")
        all_fingerprints = generated_fingerprints.union(
            secret_fingerprint(os.environ[name]) for name in password_keys
        )
        combined_logs = logs + b"\n" + (self.evidence / "14-l12-load.log").read_bytes()
        token_scan = scan_tokenized_secrets(combined_logs, all_fingerprints)
        textual_scan = scan_textual_values(self.read_all_textual_values(), all_fingerprints)
        if token_scan["matched_sha256"]:
            leaked.extend(f"fingerprint:{digest}" for digest in token_scan["matched_sha256"])
        if leaked:
            raise SmokeFailure(f"secret material found in logs: {', '.join(leaked)}")
        if textual_scan["matched_sha256"]:
            raise SmokeFailure("raw secret fingerprints matched textual JSON/attribute values")
        if textual_scan["scanned_values"] == 0:
            raise SmokeFailure("no textual JSON/attribute values were scanned")
        documents = self.read_all_documents()
        secret_attributes = sum(
            1
            for document in documents
            if isinstance(document.get("attributes"), dict)
            and any(key in document["attributes"] for key in ("password", "otp", "access_token", "accessToken"))
        )
        malformed_hashes = sum(
            1
            for document in documents
            if document.get("key") == "oauth.authorization_code"
            and not re.fullmatch(r"[0-9a-f]{64}", str(document.get("value", "")))
        )
        if secret_attributes or malformed_hashes:
            raise SmokeFailure("secret-like attributes or unhashed authorization codes found")
        self.result["checks"]["L-12"] = {
            "status": "PASS", "duration_seconds": round(load_elapsed, 3),
            "load_summary": finite_summary, "lag_max": max((sample["lag"] for sample in lag_samples), default=0),
            "lag_samples": lag_samples, "lag_final": 0, "runtime": runtime,
            "log_secret_matches": leaked,
            "initial_background_secret_fingerprint_count": len(fingerprint_sources["initial_background"]),
            "finite_load_secret_fingerprint_count": len(fingerprint_sources["finite_load"]),
            "verifier_flow_secret_fingerprint_count": len(fingerprint_sources["verifier_flows"]),
            "generated_secret_fingerprint_count": len(generated_fingerprints),
            "scanned_log_tokens": token_scan["scanned_tokens"],
            "tokenized_log_secret_matches": token_scan["matched_sha256"],
            "scanned_textual_values": textual_scan["scanned_values"],
            "unique_textual_value_hashes": textual_scan["unique_value_sha256"],
            "textual_value_secret_matches": textual_scan["matched_sha256"],
            "secret_attribute_rows": secret_attributes,
            "malformed_code_hashes": malformed_hashes, "benchmark": False,
        }
        self.result["status"] = "PASS"
        self.result["elapsed_seconds"] = round(time.monotonic() - started, 3)
        return self.result

    def finish(self):
        source_finished = capture_source_provenance()
        equivalent = all(
            self.source_started[name]["source_tree_sha256"] == source_finished[name]["source_tree_sha256"]
            for name in self.source_started
        )
        provenance = {
            "start": self.source_started,
            "end": source_finished,
            "post_run_content_equivalent": equivalent,
        }
        (self.evidence / "source-provenance.json").write_text(
            json.dumps(provenance, indent=2, sort_keys=True) + "\n"
        )
        self.result["source_provenance"] = provenance
        provenance_failure = self.result["status"] == "PASS" and not equivalent
        if provenance_failure:
            self.result["status"] = "FAIL"
            self.result["error"] = "source tree content changed during the live run"
        files = sorted(path for path in self.evidence.rglob("*") if path.is_file() and path.name != "run.json")
        digest = hashlib.sha256()
        hashes = {}
        for path in files:
            relative = path.relative_to(self.evidence).as_posix()
            value = hashlib.sha256(path.read_bytes()).hexdigest()
            hashes[relative] = value
            digest.update(relative.encode() + b"\0" + value.encode() + b"\n")
        self.result["evidence_sha256"] = digest.hexdigest()
        self.result["evidence_files"] = hashes
        (self.evidence / "run.json").write_text(json.dumps(self.result, indent=2, sort_keys=True) + "\n")
        print(json.dumps({
            "status": self.result["status"], "evidence": str(self.evidence),
            "evidence_sha256": self.result["evidence_sha256"],
        }), flush=True)
        if provenance_failure:
            raise SmokeFailure(self.result["error"])


def main():
    if len(sys.argv) != 2:
        raise SystemExit("usage: live_smoke.py EVIDENCE_DIRECTORY")
    smoke = LiveSmoke(Path(sys.argv[1]).resolve())
    try:
        smoke.run()
    except Exception as error:
        smoke.result["status"] = "FAIL"
        smoke.result["error"] = str(error)
        smoke.finish()
        raise
    smoke.finish()


if __name__ == "__main__":
    main()
