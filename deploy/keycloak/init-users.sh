#!/bin/bash
set -euo pipefail

: "${KEYCLOAK_ADMIN:?set KEYCLOAK_ADMIN}"
: "${KEYCLOAK_ADMIN_PASSWORD:?set KEYCLOAK_ADMIN_PASSWORD}"
: "${DEMO_USER_PASSWORD:?set DEMO_USER_PASSWORD}"
: "${NOACCESS_USER_PASSWORD:?set NOACCESS_USER_PASSWORD}"
: "${ADMIN_USER_PASSWORD:?set ADMIN_USER_PASSWORD}"

KCADM=(/opt/keycloak/bin/kcadm.sh)
KEYCLOAK_URL=${KEYCLOAK_URL:-http://keycloak:8080}
UI_BASE_URL=${UI_BASE_URL:-http://localhost:8080}

until "${KCADM[@]}" config credentials --server "$KEYCLOAK_URL" --realm master \
    --user "$KEYCLOAK_ADMIN" --password "$KEYCLOAK_ADMIN_PASSWORD" >/dev/null; do
    sleep 2
done

ensure_realm_role() {
    local name=$1
    if ! "${KCADM[@]}" get "roles/$name" -r tcs >/dev/null 2>&1; then
        "${KCADM[@]}" create roles -r tcs -s "name=$name" >/dev/null
    fi
}
ensure_realm_role tcs-reader
ensure_realm_role tcs-admin

if ! "${KCADM[@]}" get client-scopes/tcs-read-scope -r tcs >/dev/null 2>&1; then
    "${KCADM[@]}" create client-scopes -r tcs \
        -b '{"id":"tcs-read-scope","name":"tcs.read","protocol":"openid-connect","attributes":{"include.in.token.scope":"true","display.on.consent.screen":"false"}}' >/dev/null
fi

if ! "${KCADM[@]}" get client-scopes/tcs-read-scope/protocol-mappers/models -r tcs \
    | grep -Eq '"name"[[:space:]]*:[[:space:]]*"tcs-api-audience"'; then
    "${KCADM[@]}" create client-scopes/tcs-read-scope/protocol-mappers/models -r tcs \
        -b '{"name":"tcs-api-audience","protocol":"openid-connect","protocolMapper":"oidc-audience-mapper","config":{"included.client.audience":"tcs-api","access.token.claim":"true"}}' >/dev/null
fi

if ! "${KCADM[@]}" get client-scopes/tcs-read-scope/scope-mappings/realm -r tcs \
    | grep -Eq '"name"[[:space:]]*:[[:space:]]*"tcs-reader"'; then
    reader_role_id=$("${KCADM[@]}" get roles/tcs-reader -r tcs --fields id \
        | sed -n 's/.*"id"[[:space:]]*:[[:space:]]*"\([^"]*\)".*/\1/p')
    : "${reader_role_id:?tcs-reader role id not found}"
    "${KCADM[@]}" create client-scopes/tcs-read-scope/scope-mappings/realm -r tcs \
        -b "[{\"id\":\"$reader_role_id\",\"name\":\"tcs-reader\"}]" >/dev/null
fi
if ! "${KCADM[@]}" get clients/tcs-ui-client/optional-client-scopes -r tcs \
    | grep -Eq '"id"[[:space:]]*:[[:space:]]*"tcs-read-scope"'; then
    "${KCADM[@]}" update clients/tcs-ui-client/optional-client-scopes/tcs-read-scope -r tcs >/dev/null
fi

if ! "${KCADM[@]}" get client-scopes/tcs-admin-scope -r tcs >/dev/null 2>&1; then
    "${KCADM[@]}" create client-scopes -r tcs \
        -b '{"id":"tcs-admin-scope","name":"tcs.admin","protocol":"openid-connect","attributes":{"include.in.token.scope":"true","display.on.consent.screen":"false"}}' >/dev/null
fi

if ! "${KCADM[@]}" get client-scopes/tcs-admin-scope/protocol-mappers/models -r tcs \
    | grep -Eq '"name"[[:space:]]*:[[:space:]]*"tcs-api-audience"'; then
    "${KCADM[@]}" create client-scopes/tcs-admin-scope/protocol-mappers/models -r tcs \
        -b '{"name":"tcs-api-audience","protocol":"openid-connect","protocolMapper":"oidc-audience-mapper","config":{"included.client.audience":"tcs-api","access.token.claim":"true"}}' >/dev/null
fi

if ! "${KCADM[@]}" get client-scopes/tcs-admin-scope/scope-mappings/realm -r tcs \
    | grep -Eq '"name"[[:space:]]*:[[:space:]]*"tcs-admin"'; then
    admin_role_id=$("${KCADM[@]}" get roles/tcs-admin -r tcs --fields id \
        | sed -n 's/.*"id"[[:space:]]*:[[:space:]]*"\([^"]*\)".*/\1/p')
    : "${admin_role_id:?tcs-admin role id not found}"
    "${KCADM[@]}" create client-scopes/tcs-admin-scope/scope-mappings/realm -r tcs \
        -b "[{\"id\":\"$admin_role_id\",\"name\":\"tcs-admin\"}]" >/dev/null
fi
if ! "${KCADM[@]}" get clients/tcs-ui-client/optional-client-scopes -r tcs \
    | grep -Eq '"id"[[:space:]]*:[[:space:]]*"tcs-admin-scope"'; then
    "${KCADM[@]}" update clients/tcs-ui-client/optional-client-scopes/tcs-admin-scope -r tcs >/dev/null
fi

client_scope_id() {
    local line current_id="" name
    while IFS= read -r line; do
        if [[ "$line" == *'"id"'* ]]; then
            current_id=$(sed -n 's/.*"id"[[:space:]]*:[[:space:]]*"\([^"]*\)".*/\1/p' <<<"$line")
        elif [[ "$line" == *'"name"'* ]]; then
            name=$(sed -n 's/.*"name"[[:space:]]*:[[:space:]]*"\([^"]*\)".*/\1/p' <<<"$line")
            if [[ "$name" == "$1" ]]; then
                echo "$current_id"
                return 0
            fi
        fi
    done < <("${KCADM[@]}" get client-scopes -r tcs --fields id,name)
    return 1
}

"${KCADM[@]}" update clients/tcs-ui-client -r tcs \
    -s "redirectUris=[\"$UI_BASE_URL/auth/callback\",\"$UI_BASE_URL/auth/silent-renew\",\"http://localhost:8080/auth/callback\",\"http://localhost:8080/auth/silent-renew\"]" \
    -s "webOrigins=[\"$UI_BASE_URL\",\"http://localhost:8080\"]" >/dev/null

if ! "${KCADM[@]}" get clients/tcs-ui-client/default-client-scopes -r tcs \
    | grep -Eq '"name"[[:space:]]*:[[:space:]]*"profile"'; then
    profile_scope_id=$(client_scope_id profile)
    : "${profile_scope_id:?profile client scope id not found}"
    "${KCADM[@]}" update "clients/tcs-ui-client/default-client-scopes/$profile_scope_id" -r tcs >/dev/null
fi

user_id() {
    "${KCADM[@]}" get users -r tcs --query "username=$1" --fields id \
        | sed -n 's/.*"id"[[:space:]]*:[[:space:]]*"\([^"]*\)".*/\1/p' \
        | head -n 1
}

ensure_user() {
    local username=$1
    local password=$2
    local id
    id=$(user_id "$username")
    if [[ -z "$id" ]]; then
        "${KCADM[@]}" create users -r tcs \
            -s "username=$username" \
            -s enabled=true \
            -s "email=$username@example.test" \
            -s emailVerified=true \
            -s firstName="$username" \
            -s lastName=User >/dev/null
    else
        "${KCADM[@]}" update "users/$id" -r tcs \
            -s "email=$username@example.test" \
            -s emailVerified=true \
            -s firstName="$username" \
            -s lastName=User >/dev/null
    fi
    "${KCADM[@]}" set-password -r tcs --username "$username" --new-password "$password" >/dev/null
}

ensure_user demo "$DEMO_USER_PASSWORD"
ensure_user noaccess "$NOACCESS_USER_PASSWORD"
ensure_user admin "$ADMIN_USER_PASSWORD"
"${KCADM[@]}" add-roles -r tcs --uusername demo --rolename tcs-reader >/dev/null
"${KCADM[@]}" add-roles -r tcs --uusername admin --rolename tcs-reader >/dev/null
"${KCADM[@]}" add-roles -r tcs --uusername admin --rolename tcs-admin >/dev/null
noaccess_id=$(user_id noaccess)
: "${noaccess_id:?noaccess user id not found}"
if "${KCADM[@]}" get "users/$noaccess_id/role-mappings/realm" -r tcs \
    | grep -Eq '"name"[[:space:]]*:[[:space:]]*"tcs-reader"'; then
    "${KCADM[@]}" remove-roles -r tcs --uusername noaccess --rolename tcs-reader >/dev/null
fi
if "${KCADM[@]}" get "users/$noaccess_id/role-mappings/realm" -r tcs \
    | grep -Eq '"name"[[:space:]]*:[[:space:]]*"tcs-admin"'; then
    "${KCADM[@]}" remove-roles -r tcs --uusername noaccess --rolename tcs-admin >/dev/null
fi
