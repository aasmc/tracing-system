#!/usr/bin/env python3
import base64
import hashlib
import html.parser
import http.cookiejar
import json
import os
import re
import secrets
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid
from datetime import datetime, timezone
from decimal import Decimal, ROUND_HALF_UP

CALLBACK = "http://localhost:8080/auth/callback"
EXPECTED_SERVICES = (
    {"idp-service", "account-service", "audit-service"},
    {"idp-service", "account-service", "audit-service"},
    {"idp-service", "audit-service"},
)
EXPECTED_PATHS = (
    "/demo/login/first-factor",
    "/demo/login/second-factor",
    "/demo/login/token",
)


class VerificationError(RuntimeError):
    pass


class NoRedirect(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, request, fp, code, msg, headers, newurl):
        return None


class LocalSecureCookiePolicy(http.cookiejar.DefaultCookiePolicy):
    def set_ok_secure(self, cookie, request):
        return True

    def return_ok_secure(self, cookie, request):
        return True


class LoginForm(html.parser.HTMLParser):
    def __init__(self):
        super().__init__()
        self.action = None

    def handle_starttag(self, tag, attrs):
        attributes = dict(attrs)
        if tag == "form" and attributes.get("id") == "kc-form-login":
            self.action = attributes.get("action")


def timestamp_micros(value):
    match = re.fullmatch(r"(.+T\d{2}:\d{2}:\d{2})(?:\.(\d+))?(Z|[+-]\d{2}:\d{2})", value)
    if match is None:
        raise VerificationError(f"invalid ISO timestamp: {value}")
    whole_seconds = int(datetime.fromisoformat(match.group(1) + match.group(3)).timestamp())
    fraction = Decimal(match.group(2) or "0") / Decimal(10) ** len(match.group(2) or "0")
    return int(((Decimal(whole_seconds) + fraction) * 1_000_000).to_integral_value(rounding=ROUND_HALF_UP))


def bounded_body(response):
    body = response.read(2_000_001)
    if len(body) > 2_000_000:
        raise VerificationError("HTTP response exceeds 2000000 bytes")
    return body


def open_url(request, timeout=15, opener=None):
    client = opener or urllib.request.build_opener(NoRedirect)
    try:
        with client.open(request, timeout=timeout) as response:
            return response.status, response.headers, bounded_body(response)
    except urllib.error.HTTPError as error:
        with error:
            return error.code, error.headers, bounded_body(error)
    except (urllib.error.URLError, TimeoutError, OSError) as error:
        parsed = urllib.parse.urlsplit(request.full_url)
        reason = getattr(error, "reason", None)
        raise VerificationError(
            f"HTTP request failed: {type(error).__name__}, host={parsed.hostname}, port={parsed.port}, "
            f"reason={type(reason).__name__ if reason is not None else type(error).__name__}"
        ) from error


def json_request(method, url, token=None, payload=None, origin=None):
    headers = {"Accept": "application/json"}
    data = None
    if token is not None:
        headers["Authorization"] = f"Bearer {token}"
    if origin is not None:
        headers["Origin"] = origin
    if payload is not None:
        headers["Content-Type"] = "application/json"
        data = json.dumps(payload, separators=(",", ":")).encode()
    status, response_headers, body = open_url(
        urllib.request.Request(url, data=data, headers=headers, method=method)
    )
    try:
        decoded = json.loads(body) if body else None
    except (UnicodeDecodeError, json.JSONDecodeError) as error:
        if status >= 400:
            return status, response_headers, None
        raise VerificationError(f"{method} {url} returned non-JSON HTTP {status}") from error
    return status, response_headers, decoded


def keycloak_token(username, password, scope="openid profile tcs.read"):
    base = os.environ.get("KEYCLOAK_URL", "http://keycloak:8080").rstrip("/")
    public_base = f"http://localhost:{os.environ['A9_KEYCLOAK_PORT']}" if os.environ.get("A9_KEYCLOAK_PORT") else "http://localhost:9080"
    verifier = base64.urlsafe_b64encode(secrets.token_bytes(48)).rstrip(b"=").decode()
    challenge = base64.urlsafe_b64encode(hashlib.sha256(verifier.encode()).digest()).rstrip(b"=").decode()
    state = secrets.token_urlsafe(24)
    parameters = urllib.parse.urlencode({
        "client_id": "tcs-ui",
        "redirect_uri": CALLBACK,
        "response_type": "code",
        "scope": scope,
        "state": state,
        "code_challenge": challenge,
        "code_challenge_method": "S256",
    })
    cookies = http.cookiejar.CookieJar(policy=LocalSecureCookiePolicy())
    opener = urllib.request.build_opener(NoRedirect, urllib.request.HTTPCookieProcessor(cookies))
    url = f"{base}/realms/tcs/protocol/openid-connect/auth?{parameters}"
    code = None
    for _ in range(8):
        status, headers, body = open_url(urllib.request.Request(url), opener=opener)
        if status == 200:
            parser = LoginForm()
            parser.feed(body.decode())
            if not parser.action:
                raise VerificationError("Keycloak login form was not found")
            action = parser.action.replace(public_base, base, 1)
            form = urllib.parse.urlencode({"username": username, "password": password}).encode()
            url = action
            status, headers, body = open_url(
                urllib.request.Request(
                    action,
                    data=form,
                    headers={"Content-Type": "application/x-www-form-urlencoded"},
                    method="POST",
                ),
                opener=opener,
            )
        if status in (301, 302, 303, 307, 308):
            location = headers.get("Location")
            if not location:
                raise VerificationError("Keycloak redirect has no Location")
            callback = urllib.parse.urlsplit(location)
            if callback.path == urllib.parse.urlsplit(CALLBACK).path:
                query = urllib.parse.parse_qs(callback.query)
                if query.get("state") != [state]:
                    raise VerificationError("Keycloak callback state mismatch")
                code = query.get("code", [None])[0]
                break
            url = urllib.parse.urljoin(url, location).replace(public_base, base, 1)
            continue
        if status != 200:
            raise VerificationError(f"Keycloak authorization returned HTTP {status}")
    if not code:
        raise VerificationError("Keycloak did not issue an authorization code")
    form = urllib.parse.urlencode({
        "grant_type": "authorization_code",
        "client_id": "tcs-ui",
        "redirect_uri": CALLBACK,
        "code": code,
        "code_verifier": verifier,
    }).encode()
    status, _, body = open_url(urllib.request.Request(
        f"{base}/realms/tcs/protocol/openid-connect/token",
        data=form,
        headers={"Content-Type": "application/x-www-form-urlencoded"},
        method="POST",
    ))
    if status != 200:
        raise VerificationError(f"Keycloak token exchange returned HTTP {status}")
    response = json.loads(body)
    token = response.get("access_token")
    if not isinstance(token, str) or not token:
        raise VerificationError("Keycloak response has no access token")
    return token


def token_claims(token):
    try:
        encoded = token.split(".")[1]
        encoded += "=" * (-len(encoded) % 4)
        return json.loads(base64.urlsafe_b64decode(encoded))
    except (IndexError, ValueError, json.JSONDecodeError) as error:
        raise VerificationError("Keycloak access token is not a JWT") from error


def api_url(path, query=None):
    base = os.environ.get("QUERY_BASE_URL", "http://query-api:8080").rstrip("/")
    url = base + path
    return url + ("?" + urllib.parse.urlencode(query) if query else "")


def operation(session_id, token):
    return json_request(
        "GET",
        api_url(
            "/api/v2/business-operations/idp.login",
            {"key": "idp.auth_session_id", "value": session_id},
        ),
        token,
    )


def business_login(username="u-42", client_id="bookstore-web", scenario="success"):
    base = os.environ.get("IDP_BASE_URL", "http://idp-service:8082").rstrip("/")
    status, _, first = json_request("POST", base + "/demo/login/first-factor", payload={
        "clientId": client_id, "username": username, "password": "secret" if username == "u-42" else f"demo-password-{int(username.rsplit('-', 1)[1]):03d}",
    })
    if status != 200 or first.get("status") != "SESSION_ISSUED":
        raise VerificationError(f"first factor returned HTTP {status}")
    session_id = first.get("sessionId")
    if not isinstance(session_id, str) or not session_id.startswith("as-"):
        raise VerificationError("first factor returned no session id")
    status, _, second = json_request("POST", base + "/demo/login/second-factor", payload={
        "sessionId": session_id, "otp": "123456" if username == "u-42" else f"{int(username.rsplit('-', 1)[1]):06d}", "attempt": 1,
    })
    if status != 200 or second.get("status") != "CODE_ISSUED":
        raise VerificationError(f"second factor returned HTTP {status}")
    code = second.get("authorizationCode")
    if not isinstance(code, str) or not code:
        raise VerificationError("second factor returned no authorization code")
    status, _, token = json_request("POST", base + "/demo/login/token", payload={
        "clientId": client_id, "code": code,
    })
    if status != 200 or token.get("status") != "TOKEN_ISSUED":
        raise VerificationError(f"token exchange returned HTTP {status}")
    business_token = token.get("accessToken")
    if not isinstance(business_token, str) or not business_token:
        raise VerificationError("token exchange returned no access token")
    if scenario == "invalid_token":
        replay_status, _, _ = json_request("POST", base + "/demo/login/token", payload={"clientId": client_id, "code": code})
        if replay_status != 400:
            raise VerificationError(f"replayed token returned HTTP {replay_status}")
    elif scenario != "success":
        raise VerificationError(f"unknown business scenario {scenario}")
    return session_id, code, business_token


def business_secret_fingerprints(code, business_token):
    return sorted({
        hashlib.sha256(value.encode()).hexdigest()
        for value in ("secret", "123456", code, business_token)
    })


def wait_operation(session_id, timeout=120, expected_traces=3):
    token = keycloak_token("demo", os.environ["DEMO_USER_PASSWORD"])
    deadline = time.monotonic() + timeout
    last_status = None
    while time.monotonic() < deadline:
        status, _, view = operation(session_id, token)
        last_status = status
        if status == 200 and len(view.get("traces", [])) == expected_traces:
            traces = sorted(view["traces"], key=lambda item: item["summary"]["start"])
            if all(
                set(item["summary"].get("serviceNames", [])) == EXPECTED_SERVICES[index]
                and item["summary"].get("rootServiceName") == "idp-service"
                for index, item in enumerate(traces)
            ):
                return token, view
        time.sleep(1)
    raise VerificationError(f"operation did not reach {expected_traces} complete traces; last HTTP status {last_status}")


def _important_operation_evidence(session_id, view, listed, expected_traces):
    if expected_traces != len(EXPECTED_SERVICES):
        raise VerificationError("important operation readiness requires the three-trace idp.login workflow")
    traces = sorted(view.get("traces", []), key=lambda item: item["summary"]["start"])
    if (
        not view.get("important")
        or view.get("partial")
        or view.get("hasErrors")
        or view.get("truncated")
        or session_id not in view.get("primaryValues", [])
        or len(traces) != expected_traces
    ):
        return None
    if (
        not listed.get("important")
        or listed.get("partial")
        or listed.get("hasErrors")
        or listed.get("availableTraceCount") != expected_traces
        or listed.get("errorTraceCount") != 0
        or session_id not in listed.get("primaryValues", [])
    ):
        return None
    matched_rules = set()
    for index, linked in enumerate(traces):
        summary = linked["summary"]
        if (
            set(summary.get("serviceNames", [])) != EXPECTED_SERVICES[index]
            or summary.get("rootServiceName") != "idp-service"
            or not summary.get("rootSpanFound")
            or summary.get("errorCount") != 0
            or not summary.get("important")
            or not summary.get("expiresAt")
            or not summary.get("matchedRules")
        ):
            return None
        for rule in summary["matchedRules"]:
            if not rule.get("ruleId") or not rule.get("ruleName"):
                return None
            matched_rules.add(rule["ruleName"])
        has_session = any(
            item.get("key") == "idp.auth_session_id" and item.get("value") == session_id
            for item in linked.get("linkingValues", [])
        )
        if has_session != (index < 2):
            return None
    return {
        "operation_id": listed.get("id"),
        "session_id": session_id,
        "trace_ids": [item["summary"]["traceId"] for item in traces],
        "trace_count": len(traces),
        "important": True,
        "partial": False,
        "matched_rules": sorted(matched_rules),
        "services": [sorted(names) for names in EXPECTED_SERVICES],
    }


def wait_important_operation(session_id, timeout=120, expected_traces=3):
    # Projection eventually consistent: important records могут появиться раньше flags/linked operation.
    token = keycloak_token("demo", os.environ["DEMO_USER_PASSWORD"])
    deadline = time.monotonic() + timeout
    last_status = None
    while time.monotonic() < deadline:
        try:
            status, _, view = operation(session_id, token)
            list_status, _, page = json_request(
                "GET", api_url("/api/v2/important-operations", {"definition": "idp.login", "limit": "100"}), token
            )
            last_status = (status, list_status)
            if status == 200 and list_status == 200:
                listed = next(
                    (
                        item
                        for item in page.get("operations", [])
                        if session_id in item.get("primaryValues", [])
                    ),
                    None,
                )
                if listed is not None:
                    evidence = _important_operation_evidence(session_id, view, listed, expected_traces)
                    if evidence is not None:
                        return evidence
        except VerificationError:
            pass
        time.sleep(1)
    raise VerificationError(
        f"important operation did not reach {expected_traces} linked important traces; last HTTP statuses {last_status}"
    )


def wait_indexed_keys(token, timeout=60):
    required = {"idp.auth_session_id", "oauth.authorization_code", "user_id"}
    deadline = time.monotonic() + timeout
    keys = []
    while time.monotonic() < deadline:
        status, _, keys = json_request("GET", api_url("/api/v2/attribute-keys"), token)
        if status == 200 and required.issubset(keys) and "otp.attempt" not in keys:
            return keys
        time.sleep(1)
    raise VerificationError(f"indexed keys are not ready: required={sorted(required)}, actual={sorted(keys)}")


def verify_operation(session_id, view, token, code, business_token):
    if view.get("definition") != "idp.login" or view.get("hasErrors") or view.get("truncated"):
        raise VerificationError("operation header has an unexpected definition/error/truncation state")
    if session_id not in view.get("primaryValues", []):
        raise VerificationError("operation does not contain its primary session value")
    traces = sorted(view["traces"], key=lambda item: item["summary"]["start"])
    trace_ids = [item["summary"]["traceId"] for item in traces]
    if len(set(trace_ids)) != 3:
        raise VerificationError("operation trace ids are not unique")
    details = []
    otp_span = None
    for index, linked in enumerate(traces):
        summary = linked["summary"]
        if set(summary.get("serviceNames", [])) != EXPECTED_SERVICES[index]:
            raise VerificationError(
                f"T{index + 1} service names {sorted(summary.get('serviceNames', []))} "
                f"do not match {sorted(EXPECTED_SERVICES[index])}"
            )
        if summary.get("rootServiceName") != "idp-service" or not summary.get("rootSpanFound"):
            raise VerificationError(f"T{index + 1} has no IdP root")
        if summary.get("errorCount") != 0:
            raise VerificationError(f"T{index + 1} contains errors")
        status, _, detail = json_request("GET", api_url(f"/api/v2/traces/{summary['traceId']}"), token)
        if status != 200 or detail.get("traceId") != summary["traceId"]:
            raise VerificationError(f"T{index + 1} detail returned HTTP {status}")
        roots = [span for span in detail.get("spans", []) if not span.get("parentSpanId")]
        if len(roots) != 1 or not roots[0].get("name", "").endswith(EXPECTED_PATHS[index]):
            raise VerificationError(f"T{index + 1} root operation name is incorrect")
        if roots[0].get("serviceName") != "idp-service":
            raise VerificationError(f"T{index + 1} root service is incorrect")
        details.append(detail)
        linking = linked.get("linkingValues", [])
        if any(item.get("key") == "idp.auth_session_id" and item.get("value") == session_id for item in linking):
            if index == 2:
                raise VerificationError("token trace unexpectedly links directly by session")
        elif index < 2:
            raise VerificationError(f"T{index + 1} lacks its session linking value")
    code_hash = hashlib.sha256(code.encode()).hexdigest()
    for index in (1, 2):
        if not any(
            item.get("key") == "oauth.authorization_code" and item.get("value") == code_hash
            for item in traces[index].get("linkingValues", [])
        ):
            raise VerificationError(f"T{index + 1} lacks the hashed-code linking value")
    if view.get("start") != traces[0]["summary"]["start"]:
        raise VerificationError("operation timeline start does not match T1")
    for index, detail in enumerate(details):
        for span in detail.get("spans", []):
            attributes = {item.get("key"): item.get("value") for item in span.get("attributes", [])}
            if index == 1 and attributes.get("otp.attempt") == "1" and otp_span is None:
                otp_span = (detail["traceId"], span["spanId"])
            if "oauth.authorization_code" in attributes and attributes["oauth.authorization_code"] != code_hash:
                raise VerificationError("an indexed authorization-code value is not the expected SHA-256 hash")
    if otp_span is None:
        raise VerificationError("otp.attempt is absent from T2 details")
    keys = wait_indexed_keys(token)
    status, _, search = json_request(
        "GET", api_url("/api/v2/traces", [("attr.idp.auth_session_id", session_id), ("limit", "100")]), token
    )
    if status != 200 or {item["traceId"] for item in search.get("traces", [])} != set(trace_ids[:2]):
        raise VerificationError("session attribute search did not return exactly T1 and T2")
    status, _, non_indexed = json_request(
        "GET", api_url("/api/v2/traces", [("attr.otp.attempt", "1"), ("limit", "100")]), token
    )
    if status != 200 or non_indexed.get("traces"):
        raise VerificationError("non-indexed otp.attempt unexpectedly produced search results")
    serialized = json.dumps(details)
    for secret in (code, business_token, "123456", '"secret"'):
        if secret in serialized:
            raise VerificationError("raw business secret found in trace attributes")
    security = verify_api_security(token)
    return {
        "session_id": session_id,
        "authorization_code_sha256": code_hash,
        "trace_ids": trace_ids,
        "otp_trace_id": otp_span[0],
        "otp_span_id": otp_span[1],
        "services": [sorted(names) for names in EXPECTED_SERVICES],
        "timeline": {"start": view["start"], "end": view["end"], "traces": 3},
        "indexed_keys": sorted(keys),
        "otp_attempt_indexed": False,
        "security": security,
    }


def verify_api_security(demo_token):
    missing, _, _ = json_request("GET", api_url("/api/v2/attribute-keys"))
    invalid, _, _ = json_request("GET", api_url("/api/v2/attribute-keys"), "invalid-token")
    noaccess_token = keycloak_token("noaccess", os.environ["NOACCESS_USER_PASSWORD"])
    noaccess, _, _ = json_request("GET", api_url("/api/v2/attribute-keys"), noaccess_token)
    if (missing, invalid, noaccess) != (401, 401, 403):
        raise VerificationError(f"API auth statuses were {missing}/{invalid}/{noaccess}, expected 401/401/403")
    positive, headers, _ = json_request(
        "GET", api_url("/api/v2/attribute-keys"), demo_token, origin="http://localhost:8080"
    )
    negative, negative_headers, _ = json_request(
        "GET", api_url("/api/v2/attribute-keys"), demo_token, origin="http://evil.invalid"
    )
    if positive != 200 or headers.get("Access-Control-Allow-Origin") != "http://localhost:8080":
        raise VerificationError("positive CORS check failed")
    if negative not in (200, 403) or negative_headers.get("Access-Control-Allow-Origin") is not None:
        raise VerificationError(f"negative CORS check failed with HTTP {negative}")
    return {
        "missing_token": missing,
        "invalid_token": invalid,
        "noaccess": noaccess,
        "cors_positive": positive,
        "cors_negative": negative,
        "cors_negative_allow_origin": negative_headers.get("Access-Control-Allow-Origin"),
    }


def dead_letter_metric():
    url = os.environ.get("INGESTER_BASE_URL", "http://ingester:8080") + "/actuator/prometheus"
    status, _, body = open_url(urllib.request.Request(url))
    if status != 200:
        raise VerificationError(f"ingester prometheus endpoint returned HTTP {status}")
    match = re.search(
        rb'^tcs_ingest_records_total\{[^}]*outcome="dead_letter"[^}]*\}\s+([0-9.eE+-]+)$',
        body,
        re.MULTILINE,
    )
    if not match:
        raise VerificationError("dead_letter metric was not found")
    return float(match.group(1))


def _analytics(token, window=None):
    query = {"window": window} if window else None
    status, _, view = json_request("GET", api_url("/api/v2/analytics", query), token)
    if status != 200:
        raise VerificationError(f"analytics returned HTTP {status}")
    return view


def _analytics_widget(view, name):
    return next((item for item in view.get("results", []) if item.get("name") == name), None)


def demo_readiness():
    token = keycloak_token("demo", os.environ["DEMO_USER_PASSWORD"])
    analytics = _analytics(token)
    required = {
        "Demo: all traces",
        "Demo: bookstore traces",
        "Demo: all operations",
        "Demo: idp.login operations",
        "Demo: traces by client",
    }
    if not required.issubset({item.get("name") for item in analytics.get("results", [])}):
        raise VerificationError("seeded analytics widgets are missing")
    for name in ("Demo: all traces", "Demo: bookstore traces"):
        widget = _analytics_widget(analytics, name)
        if widget is None or widget.get("traceCount", 0) <= 0:
            raise VerificationError(f"analytics widget {name} is still zero")
    for name in ("Demo: all operations", "Demo: idp.login operations"):
        widget = _analytics_widget(analytics, name)
        if widget is None or widget.get("operationCount", 0) <= 0:
            raise VerificationError(f"operation widget {name} is not projected")
    if not analytics.get("dataAsOf"):
        raise VerificationError("analytics projection has no dataAsOf")
    status, _, important = json_request("GET", api_url("/api/v2/important-traces/stats"), token)
    if status != 200 or important.get("total", 0) <= 0 or important.get("errors", 0) <= 0:
        raise VerificationError("important success/error data is not ready")
    workflow = custom_workflow("user-000", "bookstore-web", "success")
    important_operation = wait_important_operation(workflow["session_id"])
    return {
        "status": "PASS",
        "trace_count": _analytics_widget(analytics, "Demo: all traces")["traceCount"],
        "bookstore_trace_count": _analytics_widget(analytics, "Demo: bookstore traces")["traceCount"],
        "all_operation_count": _analytics_widget(analytics, "Demo: all operations")["operationCount"],
        "idp_operation_count": _analytics_widget(analytics, "Demo: idp.login operations")["operationCount"],
        "important_total": important["total"],
        "important_errors": important["errors"],
        "important_session_id": workflow["session_id"],
        "important_operation_count": 1,
        "important_operation": important_operation,
        "dataAsOf": analytics["dataAsOf"],
    }


def demo_analytics():
    admin_token = keycloak_token("admin", os.environ["ADMIN_USER_PASSWORD"], scope="openid profile tcs.read tcs.admin")
    demo_token = keycloak_token("demo", os.environ["DEMO_USER_PASSWORD"])
    status, _, options = json_request("GET", api_url("/api/v2/analytics/options"), admin_token)
    if status != 200 or options.get("defaultWindow") != "PT1H":
        raise VerificationError("analytics options have an unexpected default")
    for preset in ("PT1M", "PT5M", "PT1H"):
        if preset not in options.get("windowPresets", []):
            raise VerificationError(f"analytics preset {preset} is missing")
    windows = []
    for window in ("PT1M", "PT5M", "PT1H"):
        view = _analytics(admin_token, window)
        if view.get("window") != window or not view.get("from") or not view.get("to"):
            raise VerificationError(f"analytics did not apply {window}")
        windows.append({"window": window, "from": view["from"], "to": view["to"]})
    status, _, too_large = json_request("GET", api_url("/api/v2/analytics", {"window": "PT2H"}), admin_token)
    if status != 400 or too_large.get("code") != "ANALYTICS_WINDOW_TOO_LARGE":
        raise VerificationError("analytics window above max did not return the expected 400")

    name = f"Live generic widget {uuid.uuid4()}"
    widget_body = {
        "name": name,
        "metricType": "TRACES",
        "definitionName": None,
        "groupByKey": None,
        "position": 10,
        "enabled": True,
        "criteria": [{"key": "client_id", "value": "bookstore-web"}],
    }
    status, _, widget = json_request("POST", api_url("/api/v2/analytics/widgets"), admin_token, widget_body)
    if status != 201:
        raise VerificationError(f"admin widget create returned HTTP {status}")
    status, _, forbidden = json_request("POST", api_url("/api/v2/analytics/widgets"), demo_token, widget_body)
    demo_mutation_status = status
    if status != 403:
        raise VerificationError(f"demo widget mutation returned HTTP {status}")
    analytics = _analytics(admin_token)
    live_widget = _analytics_widget(analytics, name)
    if live_widget is None or live_widget.get("traceCount", 0) <= 0:
        raise VerificationError("generic runtime widget did not produce a nonzero count")
    status, _, widgets = json_request("GET", api_url("/api/v2/analytics/widgets"), admin_token)
    persisted = next((item for item in widgets if item.get("id") == widget["id"]), None)
    if status != 200 or persisted is None:
        raise VerificationError("runtime widget is absent from the settings API")
    for field in ("id", "name", "metricType", "definitionName", "groupByKey", "position", "enabled", "version", "criteria"):
        if persisted.get(field) != widget.get(field):
            raise VerificationError(f"runtime widget field {field} does not match the settings API")
    for field in ("createdAt", "updatedAt"):
        created_at = timestamp_micros(widget[field])
        persisted_at = timestamp_micros(persisted[field])
        if created_at != persisted_at:
            raise VerificationError(
                f"runtime widget timestamp {field} changed unexpectedly: "
                f"create={widget[field]}, persisted={persisted[field]}, microsecond_diff={persisted_at - created_at}"
            )
    status, _, rules = json_request("GET", api_url("/api/v2/important-rules"), admin_token)
    if status != 200 or not {"Demo: successful user-000", "Demo: downstream BadGateway errors"}.issubset(
        {item.get("name") for item in rules}
    ):
        raise VerificationError("seeded important rules do not match the API")
    success_rule = next(item for item in rules if item.get("name") == "Demo: successful user-000")
    status, _, important_stats = json_request("GET", api_url("/api/v2/important-traces/stats"), admin_token)
    status, _, important_traces = json_request("GET", api_url("/api/v2/important-traces"), admin_token)
    status, _, successful = json_request(
        "GET", api_url("/api/v2/important-traces", {"ruleId": success_rule["id"]}), admin_token
    )
    status, _, errors_only = json_request("GET", api_url("/api/v2/important-traces", {"errorsOnly": "true"}), admin_token)
    status, _, error_operations = json_request("GET", api_url("/api/v2/important-operations", {"errorsOnly": "true"}), admin_token)
    if important_stats.get("total", 0) <= 0 or important_stats.get("errors", 0) <= 0:
        raise VerificationError("important statistics have no success/error data")
    if not important_traces.get("traces") or not successful.get("traces") or not errors_only.get("traces"):
        raise VerificationError("important traces, successful rule data or errorsOnly data is empty")
    return {
        "status": "PASS",
        "windows": windows,
        "above_max": {"status": 400, "code": "ANALYTICS_WINDOW_TOO_LARGE"},
        "widget": widget,
        "widget_result": live_widget,
        "analytics": analytics,
        "rules": rules,
        "important_stats": important_stats,
        "important_traces": important_traces,
        "successful": successful,
        "errors_only": errors_only,
        "error_operations": error_operations,
        "demo_mutation_status": demo_mutation_status,
    }


def custom_workflow(username, client_id, scenario):
    session_id, code, business_token = business_login(username, client_id, scenario)
    expected = 4 if scenario == "invalid_token" else 3
    token, view = wait_operation(session_id, expected_traces=expected)
    if scenario == "invalid_token":
        traces = sorted(view["traces"], key=lambda item: item["summary"]["start"])
        trace_ids = [item["summary"]["traceId"] for item in traces]
        if len(set(trace_ids)) != 4 or not view.get("hasErrors") or view.get("truncated"):
            raise VerificationError("invalid-token operation does not contain four traces and an error")
        if not any(item["summary"].get("errorCount", 0) > 0 for item in traces):
            raise VerificationError("invalid-token operation has no error trace")
        result = {
            "session_id": session_id,
            "authorization_code_sha256": hashlib.sha256(code.encode()).hexdigest(),
            "trace_ids": trace_ids,
            "has_errors": True,
        }
    else:
        result = verify_operation(session_id, view, token, code, business_token)
    result["client_id"] = client_id
    result["username"] = username
    result["scenario"] = scenario
    result["generated_secret_fingerprints"] = business_secret_fingerprints(code, business_token)
    return result


def error_probe():
    base = os.environ.get("IDP_BASE_URL", "http://idp-service:8082").rstrip("/")
    status, _, response = json_request("POST", base + "/demo/login/first-factor", payload={
        "clientId": "bookstore-web", "username": "u-42", "password": "secret",
    })
    if status not in (502, 504):
        raise VerificationError(f"outage error probe returned HTTP {status}")
    return {"status": "PASS", "http_status": status, "expected_indexed_value": str(status)}


def create_important_rule(name, retention, client_id):
    token = keycloak_token("admin", os.environ["ADMIN_USER_PASSWORD"], scope="openid profile tcs.read tcs.admin")
    body = {
        "name": name,
        "retention": retention,
        "enabled": True,
        "criteria": [
            {"key": "auth.factor", "value": "SMS"},
            {"key": "client_id", "value": client_id},
        ],
    }
    status, _, rule = json_request("POST", api_url("/api/v2/important-rules"), token, body)
    if status != 201:
        raise VerificationError(f"important rule create returned HTTP {status}")
    return rule


def trace_detail(trace_id):
    token = keycloak_token("demo", os.environ["DEMO_USER_PASSWORD"])
    status, _, detail = json_request("GET", api_url(f"/api/v2/traces/{trace_id}"), token)
    return {"http_status": status, "detail": detail}


def main():
    command = sys.argv[1] if len(sys.argv) > 1 else "workflow"
    if command == "error-probe":
        result = error_probe()
    elif command == "create-important-rule":
        result = create_important_rule(sys.argv[2], sys.argv[3], sys.argv[4])
    elif command == "trace-detail":
        result = trace_detail(sys.argv[2])
    elif command == "operation-view":
        token = keycloak_token("demo", os.environ["DEMO_USER_PASSWORD"])
        status, _, view = operation(sys.argv[2], token)
        result = {"http_status": status, "operation": view}
    elif command == "important-search":
        token = keycloak_token("demo", os.environ["DEMO_USER_PASSWORD"])
        status, _, page = json_request(
            "GET", api_url("/api/v2/important-traces", [(f"attr.{sys.argv[2]}", sys.argv[3])]), token
        )
        result = {"http_status": status, "page": page}
    elif command == "demo-readiness":
        result = demo_readiness()
    elif command == "demo-analytics":
        result = demo_analytics()
    elif command == "custom-workflow":
        result = custom_workflow(sys.argv[2], sys.argv[3], sys.argv[4])
    elif command == "login":
        session_id, code, business_token = business_login()
        result = {
            "check": "L-11 login while OpenSearch paused",
            "session_id": session_id,
            "generated_secret_fingerprints": business_secret_fingerprints(code, business_token),
        }
    elif command == "metric":
        result = {"dead_letter": dead_letter_metric()}
    elif command in ("wait", "assert-absent"):
        session_id = sys.argv[2]
        if command == "assert-absent":
            token = keycloak_token("demo", os.environ["DEMO_USER_PASSWORD"])
            try:
                status, _, view = operation(session_id, token)
            except VerificationError as error:
                if "reason=TimeoutError" not in str(error):
                    raise
                result = {"check": "L-11 absent", "session_id": session_id, "http_status": "timeout"}
            else:
                if status not in (404, 500, 503) and not (status == 200 and not view.get("traces")):
                    raise VerificationError(f"paused operation became visible with HTTP {status}")
                result = {"check": "L-11 absent", "session_id": session_id, "http_status": status}
        else:
            token, view = wait_operation(session_id)
            result = {
                "check": "L-11 recovered",
                "session_id": session_id,
                "trace_ids": [item["summary"]["traceId"] for item in sorted(
                    view["traces"], key=lambda item: item["summary"]["start"]
                )],
                "trace_count": len(view["traces"]),
            }
    elif command == "workflow":
        session_id, code, business_token = business_login()
        token, view = wait_operation(session_id)
        result = verify_operation(session_id, view, token, code, business_token)
        result["generated_secret_fingerprints"] = business_secret_fingerprints(code, business_token)
        claims = token_claims(token)
        result["keycloak"] = {"issuer": claims.get("iss"), "audience": claims.get("aud"), "scope": claims.get("scope")}
        result["check"] = "L-08/L-09 API/L-12 CORS"
    else:
        raise VerificationError(f"unknown command {command}")
    result["verified_at"] = datetime.now(timezone.utc).isoformat()
    print(json.dumps(result, sort_keys=True))


if __name__ == "__main__":
    try:
        main()
    except (VerificationError, KeyError, TypeError, ValueError) as error:
        print(json.dumps({"error": str(error)}), file=sys.stderr)
        raise SystemExit(1)
