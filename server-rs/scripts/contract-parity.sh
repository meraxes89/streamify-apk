#!/usr/bin/env bash
# Differential contract gate (1:1 replacement parity).
#
# Runs server/test/contract/api-contract.test.js against BOTH the Rust relay
# (server-rs) and the Node reference server (server/) in the SAME
# environment, then fails only when the Rust relay fails a test the Node
# reference passes. Upstream conditions that affect both implementations
# identically (e.g. YouTube's bot gate on datacenter egress IPs, which
# blocks /api/stream resolve for BOTH servers) pass the gate — the Node
# reference defines the expected behavior in the current environment.
#
# On a non-gated egress (residential / self-hosted runner), the reference
# passes 21/21 and the Rust relay must too.

set -uo pipefail

PORT="${CONTRACT_PORT:-3199}"
BASE="http://127.0.0.1:${PORT}"
SUITE="test/contract/api-contract.test.js"
REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
TMP="${RUNNER_TEMP:-/tmp}"
DATA_DIR="${TMP}/streamify-contract-data"
# A green gate must mean real parity, not "both servers failed everything".
MIN_PASS="${CONTRACT_MIN_PASS:-16}"
# Explicit list of tests known to be environment-gated; see file header.
ALLOWED_FAILING_FILE="${CONTRACT_ALLOWED_FAILING_FILE:-${REPO_ROOT}/server-rs/scripts/contract-known-gated.txt}"
ENFORCE_ALLOWLIST="${CONTRACT_ENFORCE_ALLOWLIST:-0}"

summary_num() {
  # $1=log file, $2=metric (pass|fail|tests)
  grep -E "^# $2 [0-9]+ " "$1" | awk '{print $3}' | tail -n1
}

strip_comments() {
  # Print non-empty, non-comment lines.
  grep -vE '^[[:space:]]*(#|$)' "$1" 2>/dev/null || true
}

run_suite_against() {
  local log_file="$1"
  (cd "${REPO_ROOT}/server" && TEST_BASE_URL="${BASE}" timeout 300 node --test "${SUITE}") > "${log_file}" 2>&1
  local status=$?
  if ! grep -q '^# tests ' "${log_file}"; then
    echo "::error::contract suite did not complete against this server (exit ${status})"
    tail -n 60 "${log_file}" || true
    return 1
  fi
  grep -E '^[[:space:]]*not ok [0-9]+ - ' "${log_file}" \
    | sed -E 's/^[[:space:]]*not ok [0-9]+ - //; s/[[:space:]]+$//' \
    | sort -u > "${log_file}.failures" || true
  return 0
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

mkdir -p "${DATA_DIR}/rust" "${DATA_DIR}/node"

echo "=== Rust relay (server-rs) ==="
RUST_LOG="${TMP}/server-rs.log"
(cd "${REPO_ROOT}/server-rs" && exec env \
  STREAMIFY_DISABLE_AUTO_UPDATE=1 \
  STREAMIFY_PORT="${PORT}" \
  STREAMIFY_DATA_DIR="${DATA_DIR}/rust" \
  ./target/release/streamify-server-rs) > "${RUST_LOG}" 2>&1 &
RUST_PID=$!
if ! wait_for_health; then tail -n 50 "${RUST_LOG}" || true; kill "${RUST_PID}" 2>/dev/null || true; exit 1; fi
RUST_LOG_FILE="${TMP}/contract-rust.log"
run_suite_against "${RUST_LOG_FILE}" || { kill "${RUST_PID}" 2>/dev/null || true; exit 1; }
kill "${RUST_PID}" 2>/dev/null || true
sleep 1

echo "=== Node reference (server/) ==="
NODE_LOG="${TMP}/server-node.log"
(cd "${REPO_ROOT}/server" && exec env \
  STREAMIFY_DISABLE_AUTO_UPDATE=1 \
  STREAMIFY_PORT="${PORT}" \
  STREAMIFY_DATA_DIR="${DATA_DIR}/node" \
  node bin/streamify-server.mjs) > "${NODE_LOG}" 2>&1 &
NODE_PID=$!
if ! wait_for_health; then tail -n 50 "${NODE_LOG}" || true; kill "${NODE_PID}" 2>/dev/null || true; exit 1; fi
NODE_LOG_FILE="${TMP}/contract-node.log"
run_suite_against "${NODE_LOG_FILE}" || { kill "${NODE_PID}" 2>/dev/null || true; exit 1; }
kill "${NODE_PID}" 2>/dev/null || true

echo "--- Rust relay: failing tests ---"
cat "${RUST_LOG_FILE}.failures" || true
echo "--- Node reference: failing tests ---"
cat "${NODE_LOG_FILE}.failures" || true
echo "--- Rust relay: suite summary ---"
grep -E '^# (tests|pass|fail) ' "${RUST_LOG_FILE}" || true
echo "--- Node reference: suite summary ---"
grep -E '^# (tests|pass|fail) ' "${NODE_LOG_FILE}" || true

# Parity rule: the Rust relay must fail NOTHING the Node reference passes.
EXTRA="$(comm -23 "${RUST_LOG_FILE}.failures" "${NODE_LOG_FILE}.failures")"
if [ -n "${EXTRA}" ]; then
  echo "::error::parity regression: the Rust relay failed tests the Node reference passed:"
  echo "${EXTRA}"
  echo "--- Rust relay server log (tail) ---"
  tail -n 60 "${RUST_LOG}" || true
  echo "--- Rust contract log (tail) ---"
  tail -n 150 "${RUST_LOG_FILE}" || true
  exit 1
fi

# Pinned minimum: a green gate must not be reachable by both sides failing.
RUST_PASS="$(summary_num "${RUST_LOG_FILE}" pass || echo 0)"; RUST_PASS="${RUST_PASS:-0}"
NODE_PASS="$(summary_num "${NODE_LOG_FILE}" pass || echo 0)"; NODE_PASS="${NODE_PASS:-0}"
if [ "${RUST_PASS}" -lt "${MIN_PASS}" ]; then
  echo "::error::Rust relay passed ${RUST_PASS} tests (< minimum ${MIN_PASS}); parity cannot be green when both sides fail together"
  exit 1
fi
if [ "${NODE_PASS}" -lt "${MIN_PASS}" ]; then
  echo "::error::Node reference passed ${NODE_PASS} tests (< minimum ${MIN_PASS}); environment is broken, parity is meaningless"
  exit 1
fi

# When enforcing, the Node baseline may only fail tests named in the allowlist.
if [ "${ENFORCE_ALLOWLIST}" = "1" ] && [ -s "${ALLOWED_FAILING_FILE}" ]; then
  ALLOWED="$(strip_comments "${ALLOWED_FAILING_FILE}" | sort -u)"
  UNLISTED="$(comm -23 "${NODE_LOG_FILE}.failures" <(printf '%s\n' "${ALLOWED}"))"
  if [ -n "${UNLISTED}" ]; then
    echo "::error::Node reference failed tests not in ${ALLOWED_FAILING_FILE}:"
    echo "${UNLISTED}"
    exit 1
  fi
fi

echo "Contract parity OK: the Rust relay fails nothing the Node reference fails in this environment (1:1 replacement); Rust pass=${RUST_PASS}, Node pass=${NODE_PASS}, min=${MIN_PASS}."
