#!/usr/bin/env bash
#
# The T01 walkthrough, as curl calls against a running Sovereign.
#
# This is both the CI smoke test and the README's demo. It is the same script in both places on
# purpose: a demo that is not run by CI stops working, and a smoke test that only checks
# /actuator/health proves the process started, not that the engine works.
#
# Usage: ./scripts/smoke-test.sh [base-url]

set -euo pipefail

BASE="${1:-http://localhost:8080}"
FUND="northbank-pc-1"
PERIOD="2026Q4"

say() { printf '\n\033[1m%s\033[0m\n' "$1"; }
fail() { printf '\033[31mFAILED: %s\033[0m\n' "$1" >&2; exit 1; }

# Each write call carries an Idempotency-Key, as every write call must.
post() {
  local path="$1" key="$2" body="$3"
  curl -sS -X POST "$BASE$path" \
    -H 'Content-Type: application/json' \
    -H "Idempotency-Key: $key" \
    -d "$body"
}

say "Waiting for Sovereign to become ready"
for attempt in $(seq 1 60); do
  if curl -sf "$BASE/actuator/health/readiness" >/dev/null 2>&1; then
    echo "ready after ${attempt}s"
    break
  fi
  [ "$attempt" -eq 60 ] && fail "never became ready"
  sleep 1
done

say "1. Publish policy version 1: a 5% cap, a 2% buffer, a \$25,000 minimum holding"
post /policies policy-1 '{
  "version": 1,
  "redemptionCapRaw": 50000,
  "cashBufferRaw": 20000,
  "waterfall": ["CASH", "TBILL", "LIQUID_LOAN"],
  "haircutsRaw": {"CASH": 0, "TBILL": 5000, "LIQUID_LOAN": 30000},
  "fairnessMode": "PRO_RATA_CANCEL",
  "minimumHoldingCents": 2500000,
  "belowMinimumAfterProration": "FLAG_COMPULSORY",
  "coverageWarnRaw": 1000000,
  "coverageGateRaw": 500000,
  "maxPaymentRetries": 3,
  "antiDilutionLevyRaw": 0
}' | head -c 400; echo

say "2. Register Northbank: \$9,000,000 of loans, \$1,000,000 of sleeve, 1,000,000 units"
post /funds fund-1 '{
  "fundId": "northbank-pc-1",
  "illiquidBookCents": 900000000,
  "sleeve": {
    "CASH":        {"marketValueCents": 20000000, "haircutRaw": 0},
    "TBILL":       {"marketValueCents": 30000000, "haircutRaw": 5000},
    "LIQUID_LOAN": {"marketValueCents": 50000000, "haircutRaw": 30000}
  },
  "holdings": [
    {"investorId": "A", "unitsMicro": 100000000000},
    {"investorId": "B", "unitsMicro":  60000000000},
    {"investorId": "C", "unitsMicro":  10001000000},
    {"investorId": "Z", "unitsMicro": 829999000000}
  ],
  "policyVersion": 1
}' | head -c 400; echo

say "3. Open the 2026Q4 dealing period"
post "/funds/$FUND/periods" period-1 '{
  "periodId": "2026Q4",
  "dealingDate": "2026-12-31",
  "cutoffAt": "2026-12-24T17:00:00Z",
  "paymentDate": "2027-01-05",
  "policyVersion": 1
}' | head -c 300; echo

say "4. Three redemption requests: A wants 40,000 units, B 30,000, C all 10,001"
post "/periods/$PERIOD/requests" req-a \
  '{"type":"REDEMPTION","investorId":"A","unitsMicro":40000000000,"receivedAt":"2026-12-20T10:00:00Z"}'
echo
post "/periods/$PERIOD/requests" req-b \
  '{"type":"REDEMPTION","investorId":"B","unitsMicro":30000000000,"receivedAt":"2026-12-20T11:00:00Z"}'
echo
post "/periods/$PERIOD/requests" req-c \
  '{"type":"REDEMPTION","investorId":"C","unitsMicro":10001000000,"receivedAt":"2026-12-20T12:00:00Z"}'
echo

say "5. Close the window and strike the NAV at \$10,000,000 / \$10.000000 per unit"
post "/periods/$PERIOD/cutoff" cutoff-1 '"2026Q4"' | head -c 200; echo
post "/periods/$PERIOD/nav" nav-1 '{"strikeNavCents":1000000000,"navPerUnitMicro":10000000}' | head -c 300
echo

say "6. Run the period"
curl -sS -X POST "$BASE/periods/$PERIOD/run?asOf=2027-01-05"; echo

say "7. The result. Demand was 80,001 units against 50,000 of capacity."
RESULT=$(curl -sS "$BASE/periods/$PERIOD/result")
echo "$RESULT" | head -c 1200; echo

# The figures of §5, asserted. These are the numbers the whole project exists to get right.
check() {
  local label="$1" needle="$2"
  if echo "$RESULT" | grep -q "$needle"; then
    printf '  \033[32mok\033[0m   %s\n' "$label"
  else
    fail "$label (expected to find $needle)"
  fi
}

say "Checking the T01 figures"
check "capacity is \$500,000.00"            '"cents":50000000'
check "demand is 80,001 units"              '"micro":80001000000'
check "allocated is exactly 50,000 units"   '"micro":50000000000'
check "fill fraction is 62.4992%"           '"percent":"62.4992"'
check "payouts total \$499,999.98"          '"formatted":"499999.98"'
check "\$0.02 goes to the rounding account" '"roundingResidual":{"cents":2'
check "A is paid \$249,996.87"              '"formatted":"249996.87"'
check "B is paid \$187,497.65"              '"formatted":"187497.65"'
check "C is paid \$62,505.46"               '"formatted":"62505.46"'
check "the loan sale is \$207,731.94"       '"formatted":"207731.94"'
check "haircut cost is \$7,731.96"          '"formatted":"7731.96"'
check "the gate pro-rated at the cap"       '"state":"PRORATED_BY_CAP"'

say "8. C's statement, in plain English"
curl -sS "$BASE/periods/$PERIOD/statements/C" | tr ',' '\n' | grep -i explanation || true
echo

say "9. The dilution report: who paid for the liquidity"
curl -sS "$BASE/periods/$PERIOD/dilution"; echo

say "10. A six-period baseline simulation"
curl -sS -X POST "$BASE/simulations/baseline" | head -c 400; echo

printf '\n\033[32mSmoke test passed: every T01 figure reproduced.\033[0m\n'
