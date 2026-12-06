#!/usr/bin/env python3
import json
import os
from pathlib import Path
import sys
import time

import live_smoke


class AnalyticsDemo(live_smoke.LiveSmoke):
    def compose(self, *args):
        return [
            "docker",
            "compose",
            "-f",
            "docker-compose.yml",
            "-f",
            "deploy/demo/analytics/docker-compose.analytics.yml",
            *args,
        ]

    def run(self):
        self.execute("00-cold-down", self.compose("down", "-v", "--remove-orphans"))
        self.execute("01-config", self.compose("config", "--quiet"))
        self.execute("02-build", self.compose("build"), timeout=1200)
        self.execute("03-verifier-build", self.compose("--profile", "verify", "build", "verifier"), timeout=300)
        self.execute("04-up", self.compose("up", "-d"), timeout=300)
        self.wait_applications()
        self.execute("04-stop-audit", self.compose("stop", "audit-service"))
        try:
            self.result["error_probe"] = self.verifier("05-error-probe", "error-probe")
        finally:
            self.execute("06-restore-audit", self.compose("start", "audit-service"))
        self.wait_applications()
        self.wait_healthy()

        first_line = self.execute(
            "04-settings-first-log", self.compose("logs", "--no-color", "demo-settings-init")
        ).decode().strip().splitlines()[-1]
        first = json.loads(first_line[first_line.index("{"):])
        repeated = json.loads(self.execute(
            "05-settings-repeat", self.compose("run", "--rm", "--no-deps", "demo-settings-init")
        ).decode().strip().splitlines()[-1])
        if repeated["widgets"]["created"] or repeated["important_rules"]["created"]:
            raise live_smoke.SmokeFailure("repeated settings initialization created duplicates")
        if first["widgets"]["ids"] != repeated["widgets"]["ids"] or first["important_rules"]["ids"] != repeated["important_rules"]["ids"]:
            raise live_smoke.SmokeFailure("settings IDs changed during repeated initialization")
        self.result["settings_idempotency"] = repeated

        self.execute("06-stop-load", self.compose("stop", "load-generator"))
        self.result["readiness"] = self.verifier("07-readiness", "demo-readiness")
        success = self.verifier("08-success", "custom-workflow", "user-000", "bookstore-web", "success")
        additional = self.verifier("09-additional", "custom-workflow", "user-001", "bookstore-web", "success")
        analytics = self.verifier("10-analytics", "demo-analytics")
        self.result["workflows"] = {"success": success, "additional": additional}
        self.result["api"] = analytics

        view = analytics["analytics"]
        from_value = view["from"]
        to_value = view["to"]
        counts = self.psql(
            "11-sql-operation-counts",
            "SELECT (SELECT count(*) FROM tc.operation_instance WHERE started_at >= '" + from_value + "' AND started_at < '" + to_value + "'),"
            "(SELECT count(*) FROM tc.operation_instance WHERE definition_name='idp.login' AND started_at >= '" + from_value + "' AND started_at < '" + to_value + "');",
        )
        all_sql, idp_sql = (int(value) for value in counts.split("|"))
        all_widget = self.widget(view, "Demo: all operations")["operationCount"]
        idp_widget = self.widget(view, "Demo: idp.login operations")["operationCount"]
        if (all_widget, idp_widget) != (all_sql, idp_sql):
            raise live_smoke.SmokeFailure(
                f"operation counts API/SQL differ: all {all_widget}/{all_sql}, idp {idp_widget}/{idp_sql}"
            )
        trace_counts = self.psql(
            "12-sql-trace-counts",
            "SELECT (SELECT count(DISTINCT trace_id) FROM tc.span WHERE start_time >= '" + from_value + "' AND start_time < '" + to_value + "'),"
            "(SELECT count(DISTINCT trace_id) FROM tc.trace_attribute WHERE key='client_id' AND value='bookstore-web' AND start_time >= '" + from_value + "' AND start_time < '" + to_value + "');",
        )
        all_traces_sql, bookstore_sql = (int(value) for value in trace_counts.split("|"))
        all_traces = self.widget(view, "Demo: all traces")["traceCount"]
        bookstore = self.widget(view, "Demo: bookstore traces")["traceCount"]
        if (all_traces, bookstore) != (all_traces_sql, bookstore_sql):
            raise live_smoke.SmokeFailure("trace counts API/SQL differ")
        if self.widget(view, "Demo: idp.login operations")["operationCount"] < 2:
            raise live_smoke.SmokeFailure("three-trace workflows were not counted as operations")
        success_trace = success["trace_ids"][-1]
        successful_ids = {item["traceId"] for item in analytics["successful"]["traces"]}
        errors_only_ids = {item["traceId"] for item in analytics["errors_only"]["traces"]}
        error_trace = next(item["traceId"] for item in analytics["errors_only"]["traces"])
        if success_trace not in successful_ids:
            raise live_smoke.SmokeFailure("successful important trace is missing from its rule filter")
        if success_trace in errors_only_ids or error_trace not in errors_only_ids:
            raise live_smoke.SmokeFailure("errorsOnly filter is incorrect")
        self.result["exact_counts"] = {
            "all_operations": all_widget,
            "idp_operations": idp_widget,
            "all_traces": all_traces,
            "bookstore_traces": bookstore,
            "sql_matches": True,
            "important_success_error": True,
            "errors_only": True,
        }

        browser_env = os.environ.copy()
        browser_env.update({
            "LIVE_WIDGET_NAME": analytics["widget"]["name"],
            "SUCCESS_TRACE_ID": success_trace,
            "ERROR_TRACE_ID": error_trace,
            "IMPORTANT_SESSION_ID": success["session_id"],
            "UI_BASE_URL": f"http://localhost:{os.environ['A9_UI_PORT']}",
            "PLAYWRIGHT_OUTPUT_DIR": str(self.evidence / "playwright"),
            "PLAYWRIGHT_JSON_OUTPUT": str(self.evidence / "analytics-playwright.json"),
        })
        self.execute("13-npm-ci", ["npm", "ci"], cwd=live_smoke.UI_E2E, timeout=300)
        self.execute("14-browser-install", ["npx", "playwright", "install", "chromium"], cwd=live_smoke.UI_E2E, timeout=300)
        self.execute(
            "15-browser",
            ["npm", "test", "--", "analytics-journey.spec.ts"],
            cwd=live_smoke.UI_E2E,
            env=browser_env,
            timeout=240,
        )
        self.result["browser"] = {
            "status": "PASS",
            "spec": "analytics-journey.spec.ts",
            "admin_windows_widget": True,
            "demo_mutation_forbidden": True,
            "important_waterfall_timeline": True,
            "runtime_refresh": True,
        }
        self.result["status"] = "PASS"
        return self.result

    def wait_applications(self):
        deadline = time.monotonic() + 300
        while time.monotonic() < deadline:
            containers = self.inspect_containers()
            by_service = {
                item.get("Config", {}).get("Labels", {}).get("com.docker.compose.service"): item
                for item in containers
            }
            if all(
                by_service.get(name, {}).get("State", {}).get("Health", {}).get("Status") == "healthy"
                for name in live_smoke.LONG_RUNNING
            ):
                return
            time.sleep(3)
        raise live_smoke.SmokeFailure("long-running applications did not become healthy")

    @staticmethod
    def widget(view, name):
        return next(item for item in view["results"] if item["name"] == name)


def main():
    if len(sys.argv) != 2:
        raise SystemExit("usage: analytics_demo.py EVIDENCE_DIRECTORY")
    demo = AnalyticsDemo(Path(sys.argv[1]).resolve())
    try:
        demo.run()
    except Exception as error:
        demo.result["status"] = "FAIL"
        demo.result["error"] = str(error)
        demo.finish()
        raise
    demo.finish()


if __name__ == "__main__":
    main()
