#!/usr/bin/env bash
# Idempotent local security bootstrap; credentials come from docker-compose.yml.
set -euo pipefail

ES_URL="${ES_URL:-http://elasticsearch:9200}"
APP_ROLE="material_matching_app"
: "${ELASTIC_PASSWORD:?ELASTIC_PASSWORD is required}"
: "${KIBANA_PASSWORD:?KIBANA_PASSWORD is required}"
: "${MATERIAL_SEARCH_ES_USERNAME:?MATERIAL_SEARCH_ES_USERNAME is required}"
: "${MATERIAL_SEARCH_ES_PASSWORD:?MATERIAL_SEARCH_ES_PASSWORD is required}"

json_escape() { printf '%s' "$1" | sed -e 's/\\/\\\\/g' -e 's/"/\\"/g'; }

call() {
  local method="$1" path="$2" body="${3:-}" out code
  out="$(mktemp)"
  if [ -n "$body" ]; then
    code="$(curl --connect-timeout 5 --max-time 30 -s -o "$out" -w '%{http_code}' \
      -u "elastic:${ELASTIC_PASSWORD}" -X "$method" -H 'Content-Type: application/json' \
      "${ES_URL}${path}" -d "$body")"
  else
    code="$(curl --connect-timeout 5 --max-time 30 -s -o "$out" -w '%{http_code}' \
      -u "elastic:${ELASTIC_PASSWORD}" -X "$method" "${ES_URL}${path}")"
  fi
  if [ "$code" -lt 200 ] || [ "$code" -ge 300 ]; then
    echo "ERROR: $method $path -> HTTP $code: $(cat "$out")" >&2
    rm -f "$out"
    return 1
  fi
  rm -f "$out"
}

echo "Waiting for Elasticsearch at ${ES_URL} ..."
for _ in $(seq 1 120); do
  code="$(curl --connect-timeout 5 --max-time 10 -s -o /dev/null -w '%{http_code}' \
    -u "elastic:${ELASTIC_PASSWORD}" "${ES_URL}/_security/_authenticate" || true)"
  case "$code" in
    200) break ;;
    401) echo "ERROR: Elasticsearch rejects ELASTIC_PASSWORD from docker-compose.yml (password drift)." >&2
         echo "Run infra/elasticsearch/scripts/start.ps1 to repair it; see SECURITY_SETUP.md." >&2
         exit 3 ;;
  esac
  sleep 2
done
[ "${code:-}" = "200" ] || { echo "ERROR: Elasticsearch not reachable (last HTTP ${code:-none})." >&2; exit 2; }

E_PW="$(json_escape "$ELASTIC_PASSWORD")"
K_PW="$(json_escape "$KIBANA_PASSWORD")"
A_PW="$(json_escape "$MATERIAL_SEARCH_ES_PASSWORD")"

call POST "/_security/user/elastic/_password" "{\"password\":\"${E_PW}\"}"
echo "elastic password persisted"
call POST "/_security/user/kibana_system/_password" "{\"password\":\"${K_PW}\"}"
echo "kibana_system password set"
call PUT "/_security/role/${APP_ROLE}" '{
  "cluster": ["monitor"],
  "indices": [{ "names": ["material-goods-*"], "privileges": ["all"] }]
}'
echo "role ${APP_ROLE} ready"
call PUT "/_security/user/${MATERIAL_SEARCH_ES_USERNAME}" "{
  \"password\": \"${A_PW}\",
  \"roles\": [\"${APP_ROLE}\"],
  \"full_name\": \"Material Matching Engine\"
}"
echo "user ${MATERIAL_SEARCH_ES_USERNAME} ready"
echo "Security setup complete."
