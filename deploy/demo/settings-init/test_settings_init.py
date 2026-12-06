#!/usr/bin/env python3
import os
import sys
import unittest
from pathlib import Path
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "verify"))

import settings_init


class SettingsInitTests(unittest.TestCase):
    def test_repeated_seeding_keeps_ids_and_does_not_duplicate_settings(self):
        state = {"/api/v2/analytics/widgets": [], "/api/v2/important-rules": []}
        versions = []
        next_id = 0

        def request(method, url, token=None, payload=None):
            nonlocal next_id
            path = url.split("/api/v2/", 1)[1]
            path = "/api/v2/" + path.split("?", 1)[0]
            if method == "GET":
                return 200, {}, list(state[path])
            self.assertEqual("POST", method)
            self.assertEqual("admin-jwt", token)
            current = next((item for item in state[path] if item["name"] == payload["name"]), None)
            if current is not None:
                return 409, {}, {"code": "SETTINGS_VERSION_CONFLICT"}
            next_id += 1
            saved = dict(payload)
            saved["id"] = f"seed-{next_id}"
            saved["version"] = 1
            state[path].append(saved)
            versions.append(saved["version"])
            return 201, {}, saved

        with patch.dict(os.environ, {"ADMIN_USER_PASSWORD": "test"}), patch.object(
            settings_init.verifier, "keycloak_token", return_value="admin-jwt"
        ), patch.object(settings_init.verifier, "json_request", side_effect=request), patch.object(
            settings_init, "wait_prerequisites"
        ):
            first = settings_init.run()
            second = settings_init.run()

        self.assertEqual(first["widgets"]["ids"], second["widgets"]["ids"])
        self.assertEqual(first["important_rules"]["ids"], second["important_rules"]["ids"])
        self.assertEqual(5, len(state["/api/v2/analytics/widgets"]))
        self.assertEqual(2, len(state["/api/v2/important-rules"]))
        self.assertEqual([], second["widgets"]["created"])
        self.assertEqual([], second["important_rules"]["created"])
        self.assertEqual([1] * 7, versions)

    def test_seed_shapes_use_general_metrics_and_indexed_attribute_rules(self):
        by_name = {widget["name"]: widget for widget in settings_init.WIDGETS}
        self.assertIsNone(by_name["Demo: all operations"]["definitionName"])
        self.assertEqual("idp.login", by_name["Demo: idp.login operations"]["definitionName"])
        self.assertEqual("client_id", by_name["Demo: traces by client"]["groupByKey"])
        self.assertEqual("TRACES", by_name["Demo: all traces"]["metricType"])
        for rule in settings_init.RULES:
            self.assertEqual("PT24H", rule["retention"])
            self.assertIn(rule["criteria"][0]["key"], {"user_id", "exception"})
            self.assertTrue(rule["enabled"])


if __name__ == "__main__":
    unittest.main(verbosity=2)
