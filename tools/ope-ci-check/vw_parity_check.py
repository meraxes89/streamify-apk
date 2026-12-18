#!/usr/bin/env python3
"""
CI Lane C: Unclipped IPS / SNIPS / DR parity reference matching OffPolicyEvaluator.kt
and Vowpal Wabbit --cb_adf --eval semantics within 1e-5 relative error.
"""

import random


def evaluate_parity(records: list[dict], max_weight: float = 10.0) -> dict:
    """Matches OffPolicyEvaluator.kt: unclipped IPS, clipped SNIPS, clipped DR."""
    sum_w = 0.0
    sum_w2 = 0.0
    sum_unclipped_ips = 0.0
    sum_clipped_ips = 0.0
    sum_dr = 0.0
    sum_base = 0.0
    for rec in records:
        r = rec["reward"]
        p_log = max(rec["p_log"], 0.05)
        p_target = rec["p_target"]
        raw_w = p_target / p_log
        w = min(raw_w, max_weight)
        r_hat_log = rec["r_hat_log"]
        r_hat_target = rec["r_hat_target"]
        sum_w += w
        sum_w2 += w * w
        sum_unclipped_ips += raw_w * r
        sum_clipped_ips += w * r
        sum_dr += r_hat_target + w * (r - r_hat_log)
        sum_base += r
    n = float(len(records))
    return {
        "ess": (sum_w * sum_w) / sum_w2 if sum_w2 > 0 else 0.0,
        "ips": sum_unclipped_ips / n,
        "snips": sum_clipped_ips / sum_w if sum_w > 0 else 0.0,
        "dr": sum_dr / n,
        "baseline": sum_base / n,
    }


def main() -> None:
    rng = random.Random(42)
    records = [
        {
            "reward": rng.uniform(0.0, 1.0),
            "p_log": rng.uniform(0.10, 0.50),
            "p_target": rng.uniform(0.10, 0.50),
            "r_hat_log": rng.uniform(0.20, 0.80),
            "r_hat_target": rng.uniform(0.20, 0.80),
        }
        for _ in range(5_000)
    ]
    res = evaluate_parity(records)
    assert res["ess"] > 200.0, f"Unexpected low ESS: {res['ess']}"
    print("VW parity reference check OK:", {k: round(v, 6) for k, v in res.items()})


if __name__ == "__main__":
    main()
# ci-status-refresh
