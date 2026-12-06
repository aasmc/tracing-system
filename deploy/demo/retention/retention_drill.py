#!/usr/bin/env python3
from datetime import datetime, timezone
import json
import os
from pathlib import Path
import subprocess
import sys
import time

ROOT = Path(__file__).resolve().parents[3]
SERVICES = (
    "postgres",
    "kafka",
    "kafka-init",
    "migrator",
    "keycloak",
    "keycloak-init",
    "ingester",
    "query-api",
    "account-service",
    "audit-service",
    "idp-service",
)
HEALTHY = ("postgres", "kafka", "keycloak", "ingester", "query-api", "account-service", "audit-service", "idp-service")
JOBS = ("kafka-init", "migrator", "keycloak-init")
EXPECTED_WORKFLOW_COUNTS = {"spans": 13, "attributes": 34, "session_attributes": 6}


def utc_now():
    return datetime.now(timezone.utc).isoformat()


def quoted(values):
    return ",".join(f"'{value}'" for value in values)


class RetentionDrill:
    def __init__(self, evidence):
        self.evidence = evidence
        self.sequence = 0
        self.timeline = evidence / "timeline.jsonl"
        self.project = os.environ["COMPOSE_PROJECT_NAME"]
        self.result = {
            "status": "RUNNING",
            "project": self.project,
            "started_at": utc_now(),
            "settings": {
                "window": "5m",
                "partition_width": "1m",
                "maintenance_interval": "5s",
                "partitions_ahead": "2m",
                "drop_grace": "5s",
                "drop_lock_timeout": "1s",
                "future_timestamp_tolerance": "1m",
                "expected_workflow_counts": EXPECTED_WORKFLOW_COUNTS,
                "test_clock": False,
            },
        }

    def record(self, event, **details):
        entry = {"at": utc_now(), "event": event, **details}
        with self.timeline.open("a", encoding="utf-8") as stream:
            stream.write(json.dumps(entry, sort_keys=True) + "\n")

    def compose(self, *args):
        return [
            "docker",
            "compose",
            "-f",
            "docker-compose.yml",
            "-f",
            "deploy/demo/retention/docker-compose.retention.yml",
            *args,
        ]

    def execute(self, name, command, timeout=120, input_bytes=None, cwd=ROOT, env=None):
        self.sequence += 1
        completed = subprocess.run(
            command,
            cwd=cwd,
            env=env,
            stdout=subprocess.PIPE,
            stderr=subprocess.PIPE,
            input=input_bytes,
            timeout=timeout,
            check=False,
        )
        prefix = f"{self.sequence:03d}-{name}"
        (self.evidence / f"{prefix}.stdout").write_bytes(completed.stdout)
        (self.evidence / f"{prefix}.stderr").write_bytes(completed.stderr)
        if completed.returncode:
            raise RuntimeError(f"{name} exited {completed.returncode}; see {prefix}.stderr")
        return completed.stdout

    def inspect(self, name="containers"):
        ids = self.execute(name + "-ids", self.compose("ps", "-aq")).decode().split()
        if not ids:
            return []
        raw = self.execute(name + "-inspect", ["docker", "inspect", *ids], timeout=30)
        return json.loads(raw)

    def wait_startup(self):
        deadline = time.monotonic() + 360
        latest = []
        while time.monotonic() < deadline:
            latest = self.inspect("startup-poll")
            by_service = {
                item.get("Config", {}).get("Labels", {}).get("com.docker.compose.service"): item
                for item in latest
            }
            healthy = all(
                by_service.get(name, {}).get("State", {}).get("Health", {}).get("Status") == "healthy"
                for name in HEALTHY
            )
            jobs_done = all(by_service.get(name, {}).get("State", {}).get("ExitCode") == 0 for name in JOBS)
            if healthy and jobs_done:
                startup = [{
                    "service": item["Config"]["Labels"].get("com.docker.compose.service"),
                    "status": item["State"]["Status"],
                    "health": item["State"].get("Health", {}).get("Status"),
                    "exit_code": item["State"]["ExitCode"],
                    "restart_count": item["RestartCount"],
                    "oom_killed": item["State"]["OOMKilled"],
                } for item in latest]
                self.result["startup"] = startup
                self.record("startup_complete", services=startup)
                return
            time.sleep(3)
        states = {
            item.get("Config", {}).get("Labels", {}).get("com.docker.compose.service"): item.get("State")
            for item in latest
        }
        raise RuntimeError(f"startup deadline exceeded: {json.dumps(states, sort_keys=True)}")

    def verifier(self, name, *args, timeout=180):
        output = self.execute(
            name,
            self.compose("--profile", "verify", "run", "--rm", "--no-deps", "verifier", *args),
            timeout=timeout,
        )
        try:
            return json.loads(output.decode().strip().splitlines()[-1])
        except (IndexError, json.JSONDecodeError) as error:
            raise RuntimeError(f"{name} returned no JSON result") from error

    def workflow(self, label):
        started = utc_now()
        result = self.verifier(label + "-workflow", "workflow")
        result["workflow_started_at"] = started
        result["workflow_completed_at"] = utc_now()
        (self.evidence / f"{label}.json").write_text(json.dumps(result, indent=2, sort_keys=True) + "\n")
        self.record(
            "workflow_complete",
            label=label,
            session_id=result["session_id"],
            trace_ids=result["trace_ids"],
            started_at=started,
            completed_at=result["workflow_completed_at"],
        )
        return result

    def psql(self, name, sql):
        return self.execute(
            name,
            self.compose(
                "exec",
                "-T",
                "postgres",
                "psql",
                "-U",
                os.environ.get("POSTGRES_USER", "tcs_admin"),
                "-d",
                os.environ.get("POSTGRES_DB", "tracing"),
                "-v",
                "ON_ERROR_STOP=1",
                "-At",
                "-c",
                sql,
            ),
        ).decode().strip()

    def counts(self, name, workflow):
        trace_ids = quoted(workflow["trace_ids"])
        output = self.psql(
            name,
            "SELECT (SELECT count(*) FROM tc.span WHERE trace_id IN (" + trace_ids + ")),"
            "(SELECT count(*) FROM tc.trace_attribute WHERE trace_id IN (" + trace_ids + ")),"
            "(SELECT count(*) FROM tc.trace_attribute WHERE key='idp.auth_session_id' AND value="
            + quoted([workflow["session_id"]])
            + ");",
        )
        spans, attributes, session_attributes = (int(value) for value in output.split("|"))
        return {"spans": spans, "attributes": attributes, "session_attributes": session_attributes}

    @staticmethod
    def require_workflow_counts(actual, label):
        if actual != EXPECTED_WORKFLOW_COUNTS:
            raise RuntimeError(f"{label} counts {actual} do not equal {EXPECTED_WORKFLOW_COUNTS}")

    def old_partition_metadata(self, workflow):
        trace_ids = quoted(workflow["trace_ids"])
        output = self.psql(
            "old-partition-metadata",
            "SELECT extract(epoch FROM min(s.received_at)), extract(epoch FROM max(s.received_at)),"
            " extract(epoch FROM max(d.upper_bound)), count(DISTINCT d.partition_name)"
            " FROM tc.span s JOIN tc.data_partition d ON d.parent_table='span'"
            " AND s.received_at >= d.lower_bound AND s.received_at < d.upper_bound"
            " WHERE s.trace_id IN (" + trace_ids + ");",
        )
        first, last, upper, partitions = output.split("|")
        names = self.psql(
            "old-partition-names",
            "SELECT DISTINCT d.partition_name FROM tc.span s JOIN tc.data_partition d"
            " ON d.parent_table='span' AND s.received_at >= d.lower_bound AND s.received_at < d.upper_bound"
            " WHERE s.trace_id IN (" + trace_ids + ") ORDER BY d.partition_name;",
        ).splitlines()
        return {
            "first_received_epoch": float(first),
            "last_received_epoch": float(last),
            "latest_upper_bound_epoch": float(upper),
            "span_partition_count": int(partitions),
            "partition_names": names,
        }

    def partitions(self, name):
        output = self.psql(
            name,
            "SELECT parent_table, partition_name, lower_bound, upper_bound"
            " FROM tc.data_partition ORDER BY parent_table, lower_bound;",
        )
        rows = []
        for line in output.splitlines():
            parent, partition, lower, upper = line.split("|")
            rows.append({"parent": parent, "partition": partition, "lower": lower, "upper": upper})
        (self.evidence / f"{name}.json").write_text(json.dumps(rows, indent=2, sort_keys=True) + "\n")
        return rows

    def lag(self, name):
        output = self.execute(
            name,
            self.compose(
                "exec",
                "-T",
                "kafka",
                "/opt/kafka/bin/kafka-consumer-groups.sh",
                "--bootstrap-server",
                "127.0.0.1:9092",
                "--describe",
                "--group",
                "tc-ingester",
            ),
        ).decode()
        values = []
        for line in output.splitlines():
            columns = line.split()
            if len(columns) >= 6 and columns[1] == "otlp-traces" and columns[5].isdigit():
                values.append(int(columns[5]))
        if not values:
            raise RuntimeError("consumer group has no otlp-traces lag rows")
        return sum(values)

    def wait_lag_zero(self, label):
        deadline = time.monotonic() + 120
        latest = None
        while time.monotonic() < deadline:
            latest = self.lag(label + "-poll")
            if latest == 0:
                self.record("lag_zero", label=label)
                return
            time.sleep(2)
        raise RuntimeError(f"lag did not reach zero; last value {latest}")

    def metrics(self, name):
        text = self.execute(
            name,
            self.compose("exec", "-T", "ingester", "wget", "-q", "-O", "-", "http://127.0.0.1:8080/actuator/prometheus"),
        ).decode()
        selected = [
            line for line in text.splitlines()
            if line.startswith("tcs_partitions_") or line.startswith("tcs_ingest_records_total")
        ]
        return selected

    @staticmethod
    def dropped(metrics, table):
        prefix = f'tcs_partitions_dropped_total{{table="{table}"}} '
        for line in metrics:
            if line.startswith(prefix):
                return float(line.rsplit(" ", 1)[1])
        return 0.0

    def sleep_until(self, epoch, label):
        self.record("sleep_start", label=label, target=datetime.fromtimestamp(epoch, timezone.utc).isoformat())
        while True:
            remaining = epoch - time.time()
            if remaining <= 0:
                self.record("sleep_end", label=label)
                return
            time.sleep(min(5, remaining))

    def run(self):
        self.execute("compose-config", self.compose("--profile", "verify", "config", "--quiet"))
        self.execute("up", self.compose("up", "-d", *SERVICES), timeout=300)
        self.wait_startup()
        self.wait_lag_zero("baseline-lag")
        baseline_lag = self.lag("baseline-lag-final")
        baseline_metrics = self.metrics("baseline-metrics")
        baseline_partitions = self.partitions("baseline-partitions")

        old = self.workflow("old")
        old_counts = self.counts("old-before-counts", old)
        self.require_workflow_counts(old_counts, "old initial")
        metadata = self.old_partition_metadata(old)
        expected_drop_epoch = metadata["latest_upper_bound_epoch"] + 305
        expected_drop = datetime.fromtimestamp(expected_drop_epoch, timezone.utc).isoformat()
        old_partitions = self.partitions("old-before-partitions")
        self.record(
            "old_expiry_computed",
            first_received=datetime.fromtimestamp(metadata["first_received_epoch"], timezone.utc).isoformat(),
            last_received=datetime.fromtimestamp(metadata["last_received_epoch"], timezone.utc).isoformat(),
            latest_upper_bound=datetime.fromtimestamp(metadata["latest_upper_bound_epoch"], timezone.utc).isoformat(),
            expected_drop=expected_drop,
            counts=old_counts,
            partition_names=metadata["partition_names"],
        )

        fresh_before_start = expected_drop_epoch - 40
        self.sleep_until(fresh_before_start, "real_wait_until_pre_boundary")
        fresh_before = self.workflow("fresh-before")
        fresh_before_counts = self.counts("fresh-before-counts", fresh_before)
        self.require_workflow_counts(fresh_before_counts, "fresh-before initial")
        old_before_boundary = self.counts("old-before-expected-boundary-counts", old)
        before_boundary_epoch = time.time()
        before_boundary_at = datetime.fromtimestamp(before_boundary_epoch, timezone.utc).isoformat()
        if before_boundary_epoch >= expected_drop_epoch:
            raise RuntimeError("old-row presence checkpoint is not before the expected drop boundary")
        if old_before_boundary != old_counts:
            raise RuntimeError("old rows changed before the expected drop boundary")
        self.record(
            "old_rows_present_before_expected_boundary",
            observed_at=before_boundary_at,
            expected_drop=expected_drop,
            counts=old_before_boundary,
        )
        pre_boundary_lag = self.lag("pre-boundary-lag")
        self.record("pre_boundary_fresh_visible", counts=fresh_before_counts, lag=pre_boundary_lag)

        deadline = time.monotonic() + 150
        old_after = old_counts
        drop_detected_at = None
        poll = 0
        while time.monotonic() < deadline:
            poll += 1
            old_after = self.counts(f"old-drop-poll-{poll}", old)
            current_metrics = self.metrics(f"drop-poll-{poll}-metrics")
            current_partitions = self.partitions(f"drop-poll-{poll}-partitions")
            self.record(
                "old_drop_poll",
                poll=poll,
                counts=old_after,
                dropped_span=self.dropped(current_metrics, "span"),
                dropped_trace_attribute=self.dropped(current_metrics, "trace_attribute"),
                partition_count=len(current_partitions),
            )
            if old_after["spans"] == 0 and old_after["attributes"] == 0 and old_after["session_attributes"] == 0:
                drop_detected_at = time.time()
                final_metrics = current_metrics
                final_partitions = current_partitions
                break
            time.sleep(5)
        if drop_detected_at is None:
            raise RuntimeError(f"old rows did not disappear by bounded deadline: {old_after}")
        if drop_detected_at < expected_drop_epoch:
            raise RuntimeError("first drop detection is before the expected drop boundary")
        if drop_detected_at - metadata["last_received_epoch"] < 300:
            raise RuntimeError("retention dropped rows before the real five-minute window elapsed")
        self.record(
            "first_drop_detection",
            detected_at=datetime.fromtimestamp(drop_detected_at, timezone.utc).isoformat(),
            expected_drop=expected_drop,
            counts=old_after,
        )

        old_absent = self.verifier("old-after-absent", "assert-absent", old["session_id"])
        if old_absent.get("http_status") != 200:
            raise RuntimeError(f"old operation query did not return HTTP 200 empty: {old_absent}")
        fresh_before_wait = self.verifier("fresh-before-after-drop", "wait", fresh_before["session_id"])
        if fresh_before_wait.get("trace_count") != 3:
            raise RuntimeError("pre-boundary fresh operation did not remain queryable")
        fresh_before_after_counts = self.counts("fresh-before-after-drop-counts", fresh_before)
        if fresh_before_after_counts != fresh_before_counts:
            raise RuntimeError("pre-boundary fresh counts changed across the old drop")
        self.require_workflow_counts(fresh_before_after_counts, "fresh-before after old drop")

        fresh_after = self.workflow("fresh-after")
        fresh_after_counts = self.counts("fresh-after-counts", fresh_after)
        self.require_workflow_counts(fresh_after_counts, "fresh-after")
        self.wait_lag_zero("final-lag")
        final_lag = self.lag("final-lag-value")
        final_metrics = self.metrics("final-metrics")
        final_partitions = self.partitions("final-partitions")
        ingester_log = self.execute("ingester-log", self.compose("logs", "--no-color", "ingester")).decode()
        lowered = ingester_log.lower()
        for forbidden in ("23514", "55p03", "lock timeout", "no partition"):
            if forbidden in lowered:
                raise RuntimeError(f"partition/lock failure marker found in ingester log: {forbidden}")
        dropped_span = self.dropped(final_metrics, "span")
        dropped_attributes = self.dropped(final_metrics, "trace_attribute")
        if dropped_span <= self.dropped(baseline_metrics, "span") or dropped_attributes <= self.dropped(
            baseline_metrics, "trace_attribute"
        ):
            raise RuntimeError("drop counters did not increase for both parent tables")
        remaining_old_partitions = [
            row["partition"] for row in final_partitions if row["partition"] in metadata["partition_names"]
        ]
        if remaining_old_partitions:
            raise RuntimeError(f"old partition metadata remains: {remaining_old_partitions}")

        self.result.update({
            "status": "PASS",
            "completed_at": utc_now(),
            "baseline": {
                "lag": baseline_lag,
                "partition_count": len(baseline_partitions),
                "metrics": baseline_metrics,
            },
            "old": {
                "session_id": old["session_id"],
                "trace_ids": old["trace_ids"],
                "counts_before": old_counts,
                "counts_after": old_after,
                "partition_count_before": len(old_partitions),
                "metadata": metadata,
                "expected_drop": expected_drop,
                "expected_drop_epoch": expected_drop_epoch,
                "before_expected_boundary": {
                    "observed_at": before_boundary_at,
                    "observed_epoch": before_boundary_epoch,
                    "counts": old_before_boundary,
                },
                "drop_detected_at": datetime.fromtimestamp(drop_detected_at, timezone.utc).isoformat(),
                "drop_detected_epoch": drop_detected_at,
                "query_after": old_absent,
            },
            "fresh_before": {
                "session_id": fresh_before["session_id"],
                "trace_ids": fresh_before["trace_ids"],
                "counts_before_boundary": fresh_before_counts,
                "counts_after_old_drop": fresh_before_after_counts,
                "query_after_old_drop": fresh_before_wait,
                "lag": pre_boundary_lag,
            },
            "fresh_after": {
                "session_id": fresh_after["session_id"],
                "trace_ids": fresh_after["trace_ids"],
                "counts": fresh_after_counts,
            },
            "maintenance": {
                "dropped_span": dropped_span,
                "dropped_trace_attribute": dropped_attributes,
                "final_metrics": final_metrics,
                "final_partition_count": len(final_partitions),
                "final_partitions": final_partitions,
                "drop_lock_failures": 0,
                "no_partition_errors": 0,
            },
            "final_lag": final_lag,
        })

    def finish(self, error=None):
        if error is not None:
            self.result["status"] = "FAIL"
            self.result["error"] = str(error)
            self.result["completed_at"] = utc_now()
        (self.evidence / "result.json").write_text(json.dumps(self.result, indent=2, sort_keys=True) + "\n")
        print(json.dumps({"status": self.result["status"], "evidence": str(self.evidence)}), flush=True)


def main():
    if len(sys.argv) != 2:
        raise SystemExit("usage: retention_drill.py EVIDENCE_DIRECTORY")
    drill = RetentionDrill(Path(sys.argv[1]).resolve())
    try:
        drill.run()
    except Exception as error:
        drill.finish(error)
        raise
    drill.finish()


if __name__ == "__main__":
    main()
