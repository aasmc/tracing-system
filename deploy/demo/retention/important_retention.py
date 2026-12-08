#!/usr/bin/env python3
from datetime import datetime, timezone
import json
import os
from pathlib import Path
import sys
import time

import live_smoke
import retention_drill


class ImportantRetention(retention_drill.RetentionDrill):
    def compose(self, *args):
        return [
            "docker",
            "compose",
            "-f",
            "docker-compose.yml",
            "-f",
            "deploy/demo/retention/docker-compose.retention.yml",
            "-f",
            "deploy/demo/retention/docker-compose.important-retention.yml",
            *args,
        ]

    def run(self):
        self.result["settings"].update({
            "ordinary_window": "5m",
            "important_rule_retention": "PT7M",
            "important_cleanup_interval": "5s",
            "test_clock": "real wall clock; no synthetic offset",
            "ui": "real Keycloak and Chromium",
        })
        self.execute("compose-config", self.compose("--profile", "verify", "config", "--quiet"))
        self.execute("npm-ci", ["npm", "ci"], cwd=live_smoke.UI_E2E, timeout=300)
        self.execute("browser-install", ["npx", "playwright", "install", "chromium"], cwd=live_smoke.UI_E2E, timeout=300)
        self.execute("verifier-build", self.compose("--profile", "verify", "build", "verifier"), timeout=300)
        self.execute("up", self.compose("up", "-d", *retention_drill.SERVICES, "tc-ui"), timeout=300)
        self.wait_startup()
        self.wait_ui()

        ordinary = self.verifier(
            "ordinary-workflow", "custom-workflow", "u-42", "ordinary-client", "success"
        )
        rule = self.verifier(
            "create-important-rule", "create-important-rule", "A9 retention SMS", "PT7M", "retention-client"
        )
        important = self.verifier(
            "important-workflow", "custom-workflow", "u-42", "retention-client", "success"
        )
        important_trace = important["trace_ids"][1]
        ordinary_trace = ordinary["trace_ids"][0]
        if self.trace(important_trace)["http_status"] != 200 or self.trace(ordinary_trace)["http_status"] != 200:
            raise RuntimeError("initial ordinary/important traces are not readable")
        registry = self.opensearch(
            "important-registry-initial", "GET",
            "/tc-important-registry-v1/_doc/" + important_trace + "?realtime=true&routing=" + important_trace,
        )["_source"]
        first_text, expiry_text = registry["first_received_at"], registry["expires_at"]
        first_received = datetime.fromisoformat(first_text.replace("Z", "+00:00")).timestamp()
        important_expiry = datetime.fromisoformat(expiry_text.replace("Z", "+00:00")).timestamp()
        if abs((important_expiry - first_received) - 420) > 0.01:
            raise RuntimeError("important expiry is not first_received_at + seven minutes")
        self.record(
            "important_workflow_created",
            important_trace=important_trace,
            ordinary_trace=ordinary_trace,
            first_received_at=first_text,
            expires_at=expiry_text,
            rule_id=rule["id"],
        )

        deadline = time.monotonic() + 420
        while time.monotonic() < deadline:
            ordinary_result = self.trace(ordinary_trace)
            if ordinary_result["http_status"] == 404:
                break
            time.sleep(5)
        else:
            raise RuntimeError("ordinary trace did not expire during the shortened ordinary window")
        self.require_important_after_ordinary(important, ordinary_trace, important_trace)
        self.browser("survived", important_trace, important["session_id"])

        self.sleep_until(important_expiry, "wait_for_important_expiry")
        deadline = time.monotonic() + 120
        expired = None
        while time.monotonic() < deadline:
            expired = self.trace(important_trace)
            if expired["http_status"] == 404:
                break
            time.sleep(5)
        if expired is None or expired["http_status"] != 404:
            raise RuntimeError("important trace did not disappear after important expiry")
        self.require_cleanup(important_trace)
        self.browser("expired", important_trace, important["session_id"])

        self.result.update({
            "status": "PASS",
            "rule": rule,
            "ordinary": {
                "session_id": ordinary["session_id"],
                "trace_ids": ordinary["trace_ids"],
                "trace_after_ordinary_expiry": 404,
            },
            "important": {
                "session_id": important["session_id"],
                "trace_ids": important["trace_ids"],
                "surviving_trace_id": important_trace,
                "first_received_at": first_text,
                "expires_at": expiry_text,
                "after_ordinary_expiry": 200,
                "after_important_expiry": 404,
                "partial_operation": True,
                "browser_before_and_after": True,
            },
            "completed_at": datetime.now(timezone.utc).isoformat(),
        })

    def require_important_after_ordinary(self, important, ordinary_trace, important_trace):
        detail = self.trace(important_trace)
        summary = detail["detail"]["summary"]
        if detail["http_status"] != 200 or not summary.get("important") or not summary.get("expiresAt"):
            raise RuntimeError("important trace is not authoritative/readable after ordinary expiry")
        deadline = time.monotonic() + 120
        while True:
            operation = self.verifier("partial-operation", "operation-view", important["session_id"])
            view = operation["operation"]
            if operation["http_status"] == 200 and view.get("partial") and len(view.get("traces", [])) == 1:
                break
            if time.monotonic() >= deadline:
                raise RuntimeError("operation is not partial with exactly one important member")
            time.sleep(2)
        search = self.verifier("important-search-after-ordinary", "important-search", "auth.factor", "SMS")
        ids = {item["traceId"] for item in search["page"]["traces"]}
        if important_trace not in ids:
            raise RuntimeError("important trace is not searchable after ordinary expiry")
        ordinary_rows = self.count(
            "ordinary-rows-after-expiry", "tc-span-read-v1", {"term": {"trace_id": ordinary_trace}}
        )
        if ordinary_rows != 0:
            raise RuntimeError("ordinary span documents remain after ordinary expiry")
        self.record("important_survived_ordinary", trace=important_trace, operation_partial=True)

    def require_cleanup(self, trace_id):
        deadline = time.monotonic() + 90
        counts = None
        while time.monotonic() < deadline:
            query = {"term": {"trace_id": trace_id}}
            counts = {
                "registry": self.count("important-cleanup-registry", "tc-important-registry-v1", query),
                "spans": self.count("important-cleanup-spans", "tc-important-span-v1", query),
                "attributes": self.count("important-cleanup-attributes", "tc-important-attribute-v1", query),
                "resources": self.count("important-cleanup-resources", "tc-important-resource-v1", {"match_all": {}}),
            }
            if not any(counts.values()):
                break
            time.sleep(5)
        if counts is None or any(counts.values()):
            raise RuntimeError(f"important registry/spans/attributes/matches/resources remain: {counts}")
        search = self.verifier("important-search-after-expiry", "important-search", "auth.factor", "SMS")
        if search["page"]["traces"]:
            raise RuntimeError("expired important trace remains in important search")
        self.record("important_expired_cleanup", trace=trace_id, counts=counts)

    def trace(self, trace_id):
        return self.verifier("trace-" + trace_id, "trace-detail", trace_id)

    def wait_ui(self):
        deadline = time.monotonic() + 90
        while time.monotonic() < deadline:
            containers = self.inspect("ui-startup-poll")
            ui = next((
                item for item in containers
                if item.get("Config", {}).get("Labels", {}).get("com.docker.compose.service") == "tc-ui"
            ), None)
            if ui and ui.get("State", {}).get("Health", {}).get("Status") == "healthy":
                return
            time.sleep(2)
        raise RuntimeError("tc-ui did not become healthy")

    def browser(self, phase, trace_id, session_id):
        env = os.environ.copy()
        env.update({
            "UI_BASE_URL": f"http://localhost:{os.environ['A9_UI_PORT']}",
            "RETENTION_TRACE_ID": trace_id,
            "RETENTION_SESSION_ID": session_id,
            "EXPECT_EXPIRED": "true" if phase == "expired" else "false",
            "PLAYWRIGHT_OUTPUT_DIR": str(self.evidence / ("playwright-" + phase)),
            "PLAYWRIGHT_JSON_OUTPUT": str(self.evidence / ("playwright-" + phase + ".json")),
        })
        self.execute(
            "browser-" + phase,
            ["npm", "test", "--", "/retention-journey\\.spec\\.ts$"],
            cwd=live_smoke.UI_E2E,
            env=env,
            timeout=180,
        )
        self.record("browser_complete", phase=phase, real_keycloak=True, chromium=True)


def main():
    if len(sys.argv) != 2:
        raise SystemExit("usage: important_retention.py EVIDENCE_DIRECTORY")
    drill = ImportantRetention(Path(sys.argv[1]).resolve())
    try:
        drill.run()
    except Exception as error:
        drill.finish(error)
        raise
    drill.finish()


if __name__ == "__main__":
    main()
