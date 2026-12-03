#!/bin/sh
set -eu

jq -n \
  --arg apiBaseUrl "${API_BASE_URL:-}" \
  --arg oidcIssuer "${OIDC_ISSUER:-}" \
  --arg oidcClientId "${OIDC_CLIENT_ID:-}" \
  '{apiBaseUrl: $apiBaseUrl, oidcIssuer: $oidcIssuer, oidcClientId: $oidcClientId}' \
  > /usr/share/nginx/html/config.json
