#!/usr/bin/env python3
import json
import os
from pathlib import Path
import re
import subprocess
import unittest

ROOT = Path(__file__).resolve().parents[3]
COMPOSE = ROOT / "docker-compose.yml"
REQUIRED_PASSWORDS = (
    "KEYCLOAK_ADMIN_PASSWORD",
    "DEMO_USER_PASSWORD",
    "NOACCESS_USER_PASSWORD",
    "ADMIN_USER_PASSWORD",
)
LONG_RUNNING = (
    "opensearch",
    "kafka",
    "ingester",
    "query-api",
    "keycloak",
    "idp-service",
    "account-service",
    "audit-service",
    "tc-ui",
    "load-generator",
)
APPLICATIONS = ("migrator", "ingester", "query-api", "idp-service", "account-service", "audit-service")
EXPECTED_SERVICES = {
    "opensearch",
    "kafka",
    "kafka-init",
    "migrator",
    "ingester",
    "query-api",
    "keycloak",
    "keycloak-init",
    "demo-settings-init",
    "idp-service",
    "account-service",
    "audit-service",
    "tc-ui",
    "load-generator",
    "verifier",
}


class ComposeContract(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.compose_text = COMPOSE.read_text(encoding="utf-8")
        env = os.environ.copy()
        env.update({name: "static-contract-placeholder" for name in REQUIRED_PASSWORDS})
        env["COMPOSE_PROJECT_NAME"] = "tcs-l07-static"
        env["COMPOSE_DISABLE_ENV_FILE"] = "1"
        result = subprocess.run(
            [
                "docker",
                "compose",
                "--profile",
                "verify",
                "-f",
                str(COMPOSE),
                "config",
                "--format",
                "json",
            ],
            cwd=ROOT,
            env=env,
            check=False,
            capture_output=True,
            text=True,
            timeout=60,
        )
        if result.returncode:
            raise AssertionError(f"docker compose config failed ({result.returncode}): {result.stderr}")
        cls.config = json.loads(result.stdout)
        cls.services = cls.config["services"]

    def test_service_inventory_and_exactly_three_business_services(self):
        self.assertEqual(EXPECTED_SERVICES, set(self.services))
        business = {
            name
            for name, service in self.services.items()
            if service.get("labels", {}).get("demo.role") == "business"
        }
        self.assertEqual({"idp-service", "account-service", "audit-service"}, business)

    def test_required_images_and_parameterized_builds(self):
        self.assertEqual("opensearchproject/opensearch:3.10.1", self.services["opensearch"]["image"])
        self.assertEqual("apache/kafka:4.2.2", self.services["kafka"]["image"])
        self.assertEqual("apache/kafka:4.2.2", self.services["kafka-init"]["image"])
        for name, module in (
            ("migrator", "tc-opensearch-migrator"),
            ("ingester", "tc-ingester"),
            ("query-api", "tc-query-api"),
            ("idp-service", "idp-service"),
            ("account-service", "account-service"),
            ("audit-service", "audit-service"),
        ):
            self.assertEqual(module, self.services[name]["build"]["args"]["MODULE"])
            self.assertTrue(self.services[name]["image"].startswith("tcs-"))
        self.assertEqual("tcs-load-generator:local", self.services["load-generator"]["image"])
        self.assertEqual("tcs-demo-verifier:local", self.services["verifier"]["image"])
        self.assertEqual("tcs-demo-settings-init:local", self.services["demo-settings-init"]["image"])
        self.assertEqual(["verify"], self.services["verifier"]["profiles"])

    def test_only_four_loopback_publications(self):
        expected = {
            "tc-ui": ("8080", "8080"),
            "query-api": ("8081", "8080"),
            "idp-service": ("8082", "8082"),
            "keycloak": ("9080", "8080"),
        }
        for name, service in self.services.items():
            ports = service.get("ports", [])
            if name not in expected:
                self.assertFalse(ports, f"{name} must not publish a port")
                continue
            self.assertEqual(1, len(ports))
            port = ports[0]
            self.assertEqual("127.0.0.1", port["host_ip"])
            self.assertEqual(expected[name], (str(port["published"]), str(port["target"])))

    def test_health_checks_have_bounded_deadlines(self):
        for name in LONG_RUNNING:
            with self.subTest(service=name):
                health = self.services[name]["healthcheck"]
                self.assertTrue(health["test"])
                for field in ("interval", "timeout", "start_period"):
                    self.assertGreater(_nanoseconds(health[field]), 0, f"{name}.{field}")
                retries = int(health["retries"])
                self.assertGreater(retries, 0)
                deadline = (
                    _nanoseconds(health["start_period"])
                    + retries * (_nanoseconds(health["interval"]) + _nanoseconds(health["timeout"]))
                )
                self.assertLessEqual(deadline, 5 * 60 * 1_000_000_000)

    def test_health_and_exit_gated_startup_order(self):
        self.assertEqual("service_healthy", self.services["migrator"]["depends_on"]["opensearch"]["condition"])
        self.assertEqual(
            "service_healthy", self.services["kafka-init"]["depends_on"]["kafka"]["condition"]
        )
        self.assertEqual(
            "service_healthy", self.services["keycloak-init"]["depends_on"]["keycloak"]["condition"]
        )
        for name in ("ingester", "query-api"):
            self.assertEqual(
                "service_completed_successfully",
                self.services[name]["depends_on"]["migrator"]["condition"],
            )
            self.assertEqual(
                "service_completed_successfully",
                self.services[name]["depends_on"]["keycloak-init"]["condition"],
            )
        self.assertEqual(
            "service_completed_successfully",
            self.services["ingester"]["depends_on"]["kafka-init"]["condition"],
        )
        for name in ("idp-service", "account-service", "audit-service"):
            self.assertEqual(
                "service_completed_successfully",
                self.services[name]["depends_on"]["kafka-init"]["condition"],
            )
            self.assertEqual(
                "service_completed_successfully",
                self.services[name]["depends_on"]["keycloak-init"]["condition"],
            )
        self.assertEqual("service_healthy", self.services["idp-service"]["depends_on"]["account-service"]["condition"])
        self.assertEqual("service_healthy", self.services["idp-service"]["depends_on"]["audit-service"]["condition"])
        self.assertEqual("service_healthy", self.services["tc-ui"]["depends_on"]["query-api"]["condition"])
        self.assertEqual("service_healthy", self.services["load-generator"]["depends_on"]["idp-service"]["condition"])
        settings = self.services["demo-settings-init"]
        self.assertEqual("service_healthy", settings["depends_on"]["query-api"]["condition"])
        self.assertEqual("service_healthy", settings["depends_on"]["idp-service"]["condition"])
        self.assertEqual("service_completed_successfully", settings["depends_on"]["keycloak-init"]["condition"])
        self.assertEqual("service_started", settings["depends_on"]["load-generator"]["condition"])
        self.assertIn("ADMIN_USER_PASSWORD", settings["environment"])

    def test_least_privilege_networks_and_no_docker_socket(self):
        self.assertEqual({"backend"}, set(self.services["opensearch"]["networks"]))
        self.assertEqual({"backend"}, set(self.services["kafka"]["networks"]))
        self.assertEqual({"backend"}, set(self.services["ingester"]["networks"]))
        self.assertEqual({"backend"}, set(self.services["account-service"]["networks"]))
        self.assertEqual({"backend"}, set(self.services["audit-service"]["networks"]))
        self.assertEqual({"backend", "edge"}, set(self.services["query-api"]["networks"]))
        self.assertEqual({"backend", "edge"}, set(self.services["keycloak"]["networks"]))
        self.assertEqual({"edge"}, set(self.services["tc-ui"]["networks"]))
        for name, service in self.services.items():
            with self.subTest(service=name):
                self.assertNotIn("privileged", service)
                self.assertIn("no-new-privileges:true", service.get("security_opt", []))
                for mount in service.get("volumes", []):
                    self.assertNotIn("docker.sock", mount.get("source", ""))
        for name in ("migrator", "ingester", "query-api"):
            environment = self.services[name]["environment"]
            self.assertEqual("http://opensearch:9200", environment["TCS_OPENSEARCH_URIS"])
            self.assertEqual("true", environment["TCS_OPENSEARCH_INSECURE"])
            self.assertFalse(any(key.startswith("SPRING_DATASOURCE") for key in environment))
        for name in ("migrator", "ingester"):
            self.assertEqual("100ms", self.services[name]["environment"]["TCS_OPENSEARCH_SCHEMA_REFRESH_INTERVAL"])
        self.assertEqual(
            ["opensearch-data:/usr/share/opensearch/data"],
            [f"{mount['source']}:{mount['target']}" for mount in self.services["opensearch"]["volumes"]
             if mount["type"] == "volume"],
        )

    def test_kafka_contract(self):
        kafka = self.services["kafka"]["environment"]
        self.assertEqual("false", kafka["KAFKA_AUTO_CREATE_TOPICS_ENABLE"])
        self.assertEqual("1", kafka["KAFKA_OFFSETS_TOPIC_REPLICATION_FACTOR"])
        script = (ROOT / "deploy/kafka/init-topics.sh").read_text(encoding="utf-8")
        for topic in ("otlp-traces", "otlp-traces.dlq"):
            self.assertIn(topic, script)
        self.assertIn("--partitions 3", script)
        self.assertIn("--replication-factor 1", script)
        self.assertIn("retention.ms", script)

    def test_keycloak_public_client_scope_role_users_and_internal_jwks(self):
        realm = json.loads((ROOT / "deploy/keycloak/tcs-realm.json").read_text(encoding="utf-8"))
        self.assertEqual("tcs", realm["realm"])
        self.assertIn("tcs-reader", {role["name"] for role in realm["roles"]["realm"]})
        self.assertIn("tcs-admin", {role["name"] for role in realm["roles"]["realm"]})
        client = next(client for client in realm["clients"] if client["clientId"] == "tcs-ui")
        self.assertTrue(client["publicClient"])
        self.assertTrue(client["standardFlowEnabled"])
        self.assertFalse(client["implicitFlowEnabled"])
        self.assertFalse(client["directAccessGrantsEnabled"])
        self.assertEqual("S256", client["attributes"]["pkce.code.challenge.method"])
        self.assertEqual(
            {"http://localhost:8080/auth/callback", "http://localhost:8080/auth/silent-renew"},
            set(client["redirectUris"]),
        )
        self.assertEqual("http://localhost:8080/", client["attributes"]["post.logout.redirect.uris"])
        init = (ROOT / "deploy/keycloak/init-users.sh").read_text(encoding="utf-8")
        for token in (
            "tcs.read",
            "tcs-reader",
            "tcs.admin",
            "tcs-admin",
            "tcs-api",
            "demo",
            "noaccess",
            "admin",
            "DEMO_USER_PASSWORD",
            "NOACCESS_USER_PASSWORD",
            "ADMIN_USER_PASSWORD",
            "UI_BASE_URL",
            "scope-mappings/realm",
        ):
            self.assertIn(token, init)
        query = self.services["query-api"]["environment"]
        self.assertEqual("http://localhost:9080/realms/tcs", query["OIDC_ISSUER"])
        self.assertEqual(
            "http://keycloak:8080/realms/tcs/protocol/openid-connect/certs",
            query["SPRING_SECURITY_OAUTH2_RESOURCESERVER_JWT_JWK_SET_URI"],
        )
        self.assertEqual("tcs-api", query["SPRING_SECURITY_OAUTH2_RESOURCESERVER_JWT_AUDIENCES"])
        self.assertEqual("http://localhost:9080", self.services["keycloak"]["environment"]["KC_HOSTNAME"])

    def test_utc_resources_reduced_pools_and_cors(self):
        for name, service in self.services.items():
            with self.subTest(service=name):
                self.assertEqual("UTC", service["environment"]["TZ"])
                resources = service["deploy"]["resources"]["limits"]
                self.assertGreater(float(resources["cpus"]), 0)
                self.assertGreater(int(resources["memory"]), 0)
        for name in APPLICATIONS:
            environment = self.services[name]["environment"]
            self.assertIn("-Duser.timezone=UTC", environment["JAVA_TOOL_OPTIONS"])
            self.assertIn("MaxRAMPercentage", environment["JAVA_TOOL_OPTIONS"])
        for name in ("ingester", "query-api"):
            self.assertEqual("true", self.services[name]["environment"]["TCS_OPENSEARCH_INSECURE"])
        self.assertEqual("3", self.services["ingester"]["environment"]["SPRING_KAFKA_LISTENER_CONCURRENCY"])
        self.assertEqual("1", self.services["ingester"]["environment"]["SPRING_KAFKA_CONSUMER_PROPERTIES_FETCH_MIN_BYTES"])
        self.assertEqual(
            "http://localhost:8080",
            self.services["query-api"]["environment"]["TCS_SECURITY_CORS_ALLOWED_ORIGINS"],
        )
        all_origins = json.dumps(self.config)
        self.assertNotIn("https://", all_origins.replace("https://www.w3.org/", ""))

    def test_demo_passwords_and_local_override_exclusions(self):
        example_values = None
        for filename in (".env", ".env.example"):
            values = dict(
                line.split("=", 1)
                for line in (ROOT / filename).read_text(encoding="utf-8").splitlines()
                if line and not line.startswith("#")
            )
            for name in REQUIRED_PASSWORDS:
                self.assertIn(name, values)
                self.assertTrue(values[name], name)
                self.assertFalse(values[name].startswith("replace-with-"), name)
                self.assertRegex(self.compose_text, rf"{name}:\s*\$\{{{name}:\?")
            if example_values is None:
                example_values = values
            else:
                self.assertEqual(example_values, values)
        self.assertNotIn('"users"', (ROOT / "deploy/keycloak/tcs-realm.json").read_text(encoding="utf-8"))
        gitignore = (ROOT / ".gitignore").read_text(encoding="utf-8").splitlines()
        self.assertIn("/.env.local", gitignore)
        self.assertNotIn("/.env", gitignore)
        dockerignore = (ROOT / ".dockerignore").read_text(encoding="utf-8")
        for excluded in (".git", ".env", "target", "node_modules"):
            self.assertIn(excluded, dockerignore)

    def test_demo_settings_init_is_admin_idempotent_and_bounded(self):
        script = (ROOT / "deploy/demo/settings-init/settings_init.py").read_text(encoding="utf-8")
        for token in (
            "keycloak_token",
            "ADMIN_USER_PASSWORD",
            "tcs.admin",
            "wait_prerequisites",
            "ensure_settings",
            "Demo: all traces",
            "Demo: all operations",
            "Demo: idp.login operations",
            "Demo: traces by client",
            "PT24H",
        ):
            self.assertIn(token, script)
        start = (ROOT / "start-demo.sh").read_text(encoding="utf-8")
        self.assertIn("demo-settings-init", start)
        self.assertIn("demo-readiness", start)
        self.assertIn("/important", start)
        self.assertIn("/settings", start)


def _nanoseconds(value):
    match = re.fullmatch(r"(\d+(?:\.\d+)?)(ns|us|ms|s|m|h)", value)
    if not match:
        raise AssertionError(f"invalid duration: {value}")
    factors = {"ns": 1, "us": 1_000, "ms": 1_000_000, "s": 1_000_000_000, "m": 60_000_000_000, "h": 3_600_000_000_000}
    return int(float(match.group(1)) * factors[match.group(2)])


if __name__ == "__main__":
    unittest.main(verbosity=2)
