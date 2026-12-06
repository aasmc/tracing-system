#!/usr/bin/env python3
import json
import os
import time

import verifier


WIDGETS = (
    {
        "name": "Demo: all traces",
        "metricType": "TRACES",
        "definitionName": None,
        "groupByKey": None,
        "position": 0,
        "enabled": True,
        "criteria": [],
    },
    {
        "name": "Demo: bookstore traces",
        "metricType": "TRACES",
        "definitionName": None,
        "groupByKey": None,
        "position": 1,
        "enabled": True,
        "criteria": [{"key": "client_id", "value": "bookstore-web"}],
    },
    {
        "name": "Demo: all operations",
        "metricType": "OPERATIONS",
        "definitionName": None,
        "groupByKey": None,
        "position": 2,
        "enabled": True,
        "criteria": [],
    },
    {
        "name": "Demo: idp.login operations",
        "metricType": "OPERATIONS",
        "definitionName": "idp.login",
        "groupByKey": None,
        "position": 3,
        "enabled": True,
        "criteria": [{"key": "client_id", "value": "bookstore-web"}],
    },
    {
        "name": "Demo: traces by client",
        "metricType": "TRACES",
        "definitionName": None,
        "groupByKey": "client_id",
        "position": 4,
        "enabled": True,
        "criteria": [],
    },
)

RULES = (
    {
        "name": "Demo: successful user-000",
        "retention": "PT24H",
        "enabled": True,
        "criteria": [{"key": "user_id", "value": "user-000"}],
    },
    {
        "name": "Demo: downstream BadGateway errors",
        "retention": "PT24H",
        "enabled": True,
        "criteria": [{"key": "exception", "value": "BadGateway"}],
    },
)


def wait_prerequisites(token, timeout=180):
    deadline = time.monotonic() + timeout
    last = None
    while time.monotonic() < deadline:
        try:
            key_status, _, keys = verifier.json_request("GET", verifier.api_url("/api/v2/attribute-keys"), token)
            definition_status, _, definitions = verifier.json_request(
                "GET", verifier.api_url("/api/v2/business-operation-definitions"), token
            )
            last = (key_status, definition_status, keys, definitions)
            names = {item.get("name") for item in definitions} if definition_status == 200 else set()
            if key_status == 200 and definition_status == 200 and {"client_id", "user_id", "exception"}.issubset(keys) and "idp.login" in names:
                return
        except verifier.VerificationError as error:
            last = (type(error).__name__,)
        time.sleep(2)
    raise verifier.VerificationError(f"settings prerequisites were not ready: {last}")


def ensure_settings(token, path, seeds):
    status, _, existing = verifier.json_request("GET", verifier.api_url(path), token)
    if status != 200 or not isinstance(existing, list):
        raise verifier.VerificationError(f"GET {path} returned HTTP {status}")
    by_name = {item.get("name"): item for item in existing}
    created = []
    skipped = []
    identifiers = {}
    for seed in seeds:
        name = seed["name"]
        current = by_name.get(name)
        if current is None:
            status, _, saved = verifier.json_request("POST", verifier.api_url(path), token, seed)
            if status == 409:
                status, _, latest = verifier.json_request("GET", verifier.api_url(path), token)
                current = next((item for item in latest if item.get("name") == name), None) if status == 200 else None
                if current is None:
                    raise verifier.VerificationError(f"POST {path} conflict for {name}")
            elif status == 201:
                current = saved
            else:
                raise verifier.VerificationError(f"POST {path} for {name} returned HTTP {status}")
            if status == 201:
                created.append(name)
            else:
                skipped.append(name)
        else:
            skipped.append(name)
        identifiers[name] = current["id"]
    return {"created": created, "skipped": skipped, "ids": identifiers}


def run():
    token = verifier.keycloak_token(
        "admin",
        os.environ["ADMIN_USER_PASSWORD"],
        scope="openid profile tcs.read tcs.admin",
    )
    wait_prerequisites(token, timeout=float(os.environ.get("SETTINGS_INIT_TIMEOUT", "180")))
    widgets = ensure_settings(token, "/api/v2/analytics/widgets", WIDGETS)
    rules = ensure_settings(token, "/api/v2/important-rules", RULES)
    return {
        "status": "PASS",
        "admin_subject": "admin",
        "admin_scope": "openid profile tcs.read tcs.admin",
        "widgets": widgets,
        "important_rules": rules,
    }


def main():
    print(json.dumps(run(), sort_keys=True))


if __name__ == "__main__":
    try:
        main()
    except (verifier.VerificationError, KeyError, TypeError, ValueError) as error:
        print(json.dumps({"status": "FAIL", "error": str(error)}), flush=True)
        raise SystemExit(1)
