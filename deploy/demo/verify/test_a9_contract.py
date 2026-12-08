#!/usr/bin/env python3
from pathlib import Path
import unittest


ROOT = Path(__file__).resolve().parents[3]


class A9ContractTests(unittest.TestCase):
    def test_settings_init_uses_general_admin_api_without_sql_or_business_classification(self):
        script = (ROOT / "deploy/demo/settings-init/settings_init.py").read_text(encoding="utf-8")
        self.assertIn("/api/v2/analytics/widgets", script)
        self.assertIn("/api/v2/important-rules", script)
        self.assertIn("tcs.admin", script)
        self.assertNotIn("psql", script)
        self.assertNotIn("important_trace", script)
        for service in ("idp-service", "account-service", "audit-service"):
            production = ROOT / "opentelemetry-demo" / service / "src/main/java"
            self.assertNotIn("ImportantTrace", "".join(path.read_text() for path in production.rglob("*.java")))

    def test_isolated_live_runners_clean_only_their_own_project(self):
        for name in (
            "deploy/demo/analytics/run-analytics.sh",
            "deploy/demo/retention/run-important-retention.sh",
        ):
            script = (ROOT / name).read_text(encoding="utf-8")
            self.assertIn("COMPOSE_PROJECT_NAME=", script)
            self.assertIn("down -v --remove-orphans", script)
            self.assertIn("trap cleanup EXIT", script)
            self.assertIn("ADMIN_USER_PASSWORD", script)
        start = (ROOT / "start-demo.sh").read_text(encoding="utf-8")
        self.assertFalse(any(
            line.strip().startswith(("compose down", "docker compose down")) for line in start.splitlines()
        ))
        self.assertIn(".env.local", start)

    def test_retention_uses_real_short_windows_and_ui_api_evidence(self):
        profile = (ROOT / "deploy/demo/retention/docker-compose.retention.yml").read_text(encoding="utf-8")
        self.assertIn("TCS_RETENTION_WINDOW: 5m", profile)
        self.assertIn("TCS_RETENTION_MAINTENANCE_INTERVAL: 5s", profile)
        script = (ROOT / "deploy/demo/retention/important_retention.py").read_text(encoding="utf-8")
        self.assertIn('"PT7M"', script)
        self.assertIn('"retention-client"', script)
        self.assertIn('"ordinary-client"', script)
        self.assertIn("tc-important-resource-v1", script)
        self.assertIn("retention-journey", script)

    def test_live_browser_has_no_msw_substitute(self):
        directory = ROOT / "opentelemetry-demo/ui-e2e"
        sources = "".join(path.read_text(encoding="utf-8") for path in directory.glob("*.ts"))
        self.assertIn("kc-login", sources)
        self.assertIn("errorsOnly", sources)
        self.assertNotIn("msw", sources.lower())
        self.assertIn("UI_BASE_URL", sources)
        self.assertIn("IMPORTANT_SESSION_ID", sources)
        self.assertIn("important-operation.png", sources)
        verifier = (ROOT / "deploy/demo/verify/verifier.py").read_text(encoding="utf-8")
        self.assertIn("wait_important_operation", verifier)
        self.assertIn('custom_workflow("user-000", "bookstore-web", "success")', verifier)


if __name__ == "__main__":
    unittest.main(verbosity=2)
