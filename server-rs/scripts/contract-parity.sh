#!/usr/bin/env bash
# Black-box API contract gate for server-rs.
#
# Runs server-rs/tests/contract/api-contract.test.js against the compiled
# Rust relay binary and verifies at least CONTRACT_MIN_PASS tests pass.
# Optional CONTRACT_ENFORCE_ALLOWLIST=1 restricts any failures to
# server-rs/scripts/contract-known-gated.txt (e.g. datacenter YouTube bot-gating).

set -uo pipefail

PORT="${CONTRACT_PORT:-3199}"
BASE="http://127.0.0.1:${PORT}"
REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
SUITE="${REPO_ROOT}/server-rs/tests/contract/api-contract.test.js"
TMP="${RUNNER_TEMP:-/tmp}"
DATA_DIR="${TMP}/streamify-contract-data"
MIN_PASS="${CONTRACT_MIN_PASS:-16}"
ALLOWED_FAILING_FILE="${CONTRACT_ALLOWED_FAILING_FILE:-${REPO_ROOT}/server-rs/scripts/contract-known-gated.txt}"
ENFORCE_ALLOWLIST="${CONTRACT_ENFORCE_ALLOWLIST:-0}"

summary_num() {
  grep -E "^# $2 [0-9]+" "$1" | awk '{print $3}' | tail -n1
}

strip_comments() {
  grep -vE '^[[:space:]]*(#|$)' "$1" 2>/dev/null || true
}

wait_for_health() {
  local i
  for i in $(seq 1 90); do
    if curl -fsS "${BASE}/api/health" > /dev/null 2>&1; then
      return 0
    fi
    sleep 0.5
  done
  echo "::error::server did not become healthy on ${BASE}"
  return 1
}

mkdir -p "${DATA_DIR}/rust"

echo "=== Rust relay (server-rs) ==="
RUST_LOG="${TMP}/server-rs.log"
(cd "${REPO_ROOT}/server-rs" && exec env \
  STREAMIFY_DISABLE_AUTO_UPDATE=1 \
  STREAMIFY_PORT="${PORT}" \
  STREAMIFY_DATA_DIR="${DATA_DIR}/rust" \
  ./target/release/streamify-server-rs) > "${RUST_LOG}" 2>&1 &
RUST_PID=$!
trap 'kill "${RUST_PID}" 2>/dev/null || true' EXIT

if ! wait_for_health; then
  tail -n 50 "${RUST_LOG}" || true
  exit 1
fi

RUST_LOG_FILE="${TMP}/contract-rust.log"
TEST_BASE_URL="${BASE}" timeout 300 node --test "${SUITE}" > "${RUST_LOG_FILE}" 2>&1 || true

if ! grep -q '^# tests ' "${RUST_LOG_FILE}"; then
  echo "::error::contract suite did not complete against server-rs"
  tail -n 60 "${RUST_LOG_FILE}" || true
  exit 1
fi

grep -E '^[[:space:]]*not ok [0-9]+ - ' "${RUST_LOG_FILE}" \
  | sed -E 's/^[[:space:]]*not ok [0-9]+ - //; s/[[:space:]]+$//' \
  | sort -u > "${RUST_LOG_FILE}.failures" || true

echo "--- Rust relay: failing tests ---"
cat "${RUST_LOG_FILE}.failures" || true
echo "--- Rust relay: suite summary ---"
grep -E '^# (tests|pass|fail) ' "${RUST_LOG_FILE}" || true

RUST_PASS="$(summary_num "${RUST_LOG_FILE}" pass || echo 0)"; RUST_PASS="${RUST_PASS:-0}"
if [ "${RUST_PASS}" -lt "${MIN_PASS}" ]; then
  echo "::error::Rust relay passed ${RUST_PASS} tests (< minimum ${MIN_PASS})"
  tail -n 60 "${RUST_LOG}" || true
  tail -n 150 "${RUST_LOG_FILE}" || true
  exit 1
fi

if [ "${ENFORCE_ALLOWLIST}" = "1" ] && [ -s "${ALLOWED_FAILING_FILE}" ]; then
  ALLOWED="$(strip_comments "${ALLOWED_FAILING_FILE}" | sort -u)"
  UNLISTED="$(comm -23 "${RUST_LOG_FILE}.failures" <(printf '%s\n' "${ALLOWED}"))"
  if [ -n "${UNLISTED}" ]; then
    echo "::error::Rust relay failed tests not in ${ALLOWED_FAILING_FILE}:"
    echo "${UNLISTED}"
    exit 1
  fi
fi

echo "Contract gate OK: Rust pass=${RUST_PASS}, min=${MIN_PASS}."
# ci-status-refresh
