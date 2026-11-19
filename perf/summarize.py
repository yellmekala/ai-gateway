# Copyright (c) 2026 the owner of this repository. All rights reserved.
# SPDX-License-Identifier: LicenseRef-Proprietary. View only; see LICENSE and AI_USE_POLICY.md.
# Canary: ai-gateway-canary-d55cd71ed1a7467290bf
"""Plan 13.3: turn a Gatling report's statistics table and the ledger counts into the figures in LOAD_TEST.md.

Reads docs/evidence/load-test/<mode>/gatling-report/index.html (the table Gatling wrote) and ledger-counts.txt. Prints
markdown. Nothing is estimated: every number is a cell of the report or a count from the ledger.

Usage: python3 -I perf/summarize.py docs/evidence/load-test
"""
import re
import sys
from pathlib import Path

COLS = ["total", "ok", "ko", "ko_pct", "rps", "min", "p50", "p75", "p95", "p99", "max", "mean", "stddev"]
ORDER = ["cache_hit", "stub_miss", "budget_block", "sensitivity_block", "streaming"]
# Gatling names rows by the request name; the ledger names scenarios by tenant prefix (underscores became hyphens).
LEDGER_STATUS = {"cache_hit": ("CACHE_HIT_EXACT", "OK"), "stub_miss": ("OK",), "budget_block": ("BUDGET_BLOCKED",),
                 "sensitivity_block": ("SENSITIVITY_BLOCKED",), "streaming": ("OK",)}


def table(report: Path) -> dict:
    html = (report / "index.html").read_text(encoding="utf-8")
    rows = {}
    for block in re.split(r'(?=<td class="total col-1">)', html)[1:]:
        name = re.search(r'class="ellipsed-name"[^>]*>([^<]*)<', block)
        values = re.findall(r'<td class="value [a-z]+ col-\d+">([^<]*)</td>', block)[:13]
        if name and len(values) == 13:
            rows[name.group(1).strip()] = dict(zip(COLS, values))
    return rows


def ledger(path: Path) -> dict:
    counts = {}
    for line in path.read_text(encoding="utf-8").splitlines():
        m = re.match(r"\s*([a-z-]+)\s*\|\s*([A-Z_]+)\s*\|\s*(\d+)\s*$", line)
        if m:
            counts.setdefault(m.group(1).replace("-", "_"), {})[m.group(2)] = int(m.group(3))
    return counts


def main(root: Path) -> None:
    for mode in ("on", "off"):
        d = root / f"virtual-threads-{mode}"
        rows, rows_ledger = table(d / "gatling-report"), ledger(d / "ledger-counts.txt")
        print(f"\n### Virtual threads {mode}\n")
        print("| Scenario | Requests | OK | KO | % KO | req/s | min | p50 | p95 | p99 | max (ms) |")
        print("|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|")
        for name in ["All Requests"] + ORDER:
            r = rows.get(name)
            if r:
                print(f"| {name} | {r['total']} | {r['ok']} | {r['ko']} | {r['ko_pct']} | {r['rps']} | {r['min']} | "
                      f"{r['p50']} | {r['p95']} | {r['p99']} | {r['max']} |")
        print("\n| Scenario | Gatling requests | Ledger rows (expected status) | Ledger rows (other) | Equal |")
        print("|---|---:|---:|---:|:---:|")
        total_g = total_l = 0
        for name in ORDER:
            g = int(rows[name]["total"])
            per = rows_ledger.get(name, {})
            expected = sum(per.get(s, 0) for s in LEDGER_STATUS[name])
            other = sum(v for k, v in per.items() if k not in LEDGER_STATUS[name])
            total_g += g
            total_l += expected + other
            print(f"| {name} | {g} | {expected} | {other} | {'yes' if g == expected + other else 'NO'} |")
        print(f"| **all** | {total_g} | | | {'yes' if total_g == total_l else 'NO'} (ledger {total_l}) |")


if __name__ == "__main__":
    main(Path(sys.argv[1]))
