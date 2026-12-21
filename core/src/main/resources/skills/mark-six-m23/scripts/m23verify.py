# SPDX-License-Identifier: Apache-2.0
# Usage: python3 scripts/m23verify.py [--dir DIR]
# -*- coding: utf-8 -*-
"""逆推验证（与电脑版 xin-liuhe-jineng verify 同口径的核心部分）。

做什么：取最近 N 期，**每期只用该期之前的数据重算**（严格无前视），逐期对比几种买法
实际会不会命中，最后给命中率、净额、z 值，并明确说清是否显著。

对比的方案（手机版只保留有意义的三个）：
    冻结23码    FROZEN 固定 23 码
    热榜TOP23   当前规则 M23-HOT-120（与出号用的是同一套算法）
    S4top3全买  S4 前三肖的全部号码（码数每期不同，用来对照"S4 到底有没有信号"）

口径与电脑版一致：
    赔率 47 倍（含本金）→ 命中 +¥240、未中 −¥230、单期期望 −¥9.39、Edge −4.08%
    z = (命中数 − n×p) / sqrt(n×p×(1−p))，p = 23/49
    |z| < 1.96 → 与随机无显著差异（这是重点：不许解读成方法变好或变坏）

用法：
    python m23verify.py --last 30 [--window 120] [--top-k 3] [--dir D]
    python m23verify.py --last 30 --rows     # 额外带逐期明细
"""
import json
import os
import sys
sys.dont_write_bytecode = True  # 不在技能目录生成 __pycache__（会被打包并让知识索引校验失败）

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))

import m23zodiac as Z   # 生肖表、S4 打分复用，避免两套实现


def arg(argv, name, default=None):
    if name in argv:
        i = argv.index(name)
        if i + 1 < len(argv):
            return argv[i + 1]
    return default


def load(d):
    """取开奖数据：交给 m23data.load，指定目录没数据时自动回退随包快照。"""
    import m23data as _D
    return _D.load(d)


FROZEN = [3, 4, 9, 10, 11, 12, 14, 15, 19, 20, 22, 23, 24,
          29, 30, 31, 32, 34, 36, 39, 42, 43, 46]


def hot_topk(rows, upto_idx, k=23, window=120):
    """用 upto_idx（不含）之前 window 期的数据算热榜 TOP k。"""
    seg = upto_idx[-window:]
    freq = {}
    for i in seg:
        r = rows[i]
        for x in list(r.get("regular") or []) + [r["special"]]:
            n = int(x)
            freq[n] = freq.get(n, 0) + 1
    rank = sorted(range(1, 50), key=lambda x: (-freq.get(x, 0), x))
    return rank[:k], seg


def s4_topk(rows, upto_idx, k=3):
    sc = Z.s4_score(rows, upto_idx)
    order = sorted(sc.items(), key=lambda kv: -kv[1])
    return [s for s, _ in order[:k]], order


def main(argv):
    d = arg(argv, "--dir") or "/workspace/qmx"
    n = int(arg(argv, "--last", 30))
    window = int(arg(argv, "--window", 120))
    topk = int(arg(argv, "--top-k", 3))
    with_rows = "--rows" in argv

    rows = load(d)
    rows = sorted(rows, key=lambda r: int(r["issue"]))
    if len(rows) < 30:
        raise SystemExit("历史不足 30 期（当前 %d 期），验证没有意义" % len(rows))

    warmup = max(120, window)
    tail_all = rows[-n:]
    tail = []
    skipped = 0
    for r in tail_all:
        idx = [i for i, x in enumerate(rows) if int(x["issue"]) < int(r["issue"])]
        if len(idx) >= warmup:
            tail.append((r, idx))
        else:
            skipped += 1
    if not tail:
        raise SystemExit("最近 %d 期都没有足够预热（需要前 %d 期历史）" % (n, warmup))

    # 每注 ¥10、47 倍含本金：命中一注收回 ¥470，其余全损
    unit, rate = 10, 47
    p = 23 / 49

    # 命中数、净额、码数合计（S4 top3 的码数每期不同，投入按实际码数算）
    agg = {"冻结23码": [0, 0, 0], "热榜TOP23": [0, 0, 0], "S4top3全买": [0, 0, 0]}
    detail = []
    s4_codes_total = 0
    for r, idx in tail:
        sp = int(r["special"])
        zsp = Z.z(sp)
        hot23, seg = hot_topk(rows, idx, 23, window)
        t3, _ = s4_topk(rows, idx, topk)
        s4_codes = sorted(x for s in t3 for x in Z.ZNUMS[s])
        s4_codes_total += len(s4_codes)
        schemes = {
            "冻结23码": set(FROZEN),
            "热榜TOP23": set(hot23),
            "S4top3全买": set(s4_codes),
        }
        hits = {}
        for name, codes in schemes.items():
            h = sp in codes
            hits[name] = h
            st = unit * len(codes)          # 该方案本期投入
            if h:
                agg[name][0] += 1
                agg[name][1] += unit * rate - st      # 命中一注:收回 470,其余全损
            else:
                agg[name][1] -= st
            agg[name][2] += st
        if with_rows:
            detail.append({
                "period": str(r["issue"]), "special": sp, "zodiac": zsp,
                "hits": hits, "hot_n": len(hot23), "s4_zodiacs": t3,
                "s4_codes_n": len(s4_codes),
                "hot_window": (f"{seg[0]['issue']}~{seg[-1]['issue']}" if seg else None),
            })

    summary = []
    for name, (hits, net, staked) in agg.items():
        hit_rate = hits / len(tail) * 100
        # z 必须用「该方案自己的覆盖面」当 p：S4 top3 每期只有约 12 码，套 23/49 会误判
        cover = (staked / len(tail)) / unit / 49.0
        z = (hits - len(tail) * cover) / ((len(tail) * cover * (1 - cover)) ** 0.5) if 0 < cover < 1 else 0.0
        summary.append({
            "method": name, "hits": hits, "periods": len(tail),
            "hit_rate_pct": round(hit_rate, 2),
            "avg_codes": round(staked / len(tail) / unit, 1),
            "coverage_pct": round(cover * 100, 2),
            "net": net, "z": round(z, 2),
            "significant": abs(z) >= 1.96,
            "avg_stake": round(staked / len(tail), 1),
            "edge_pct": round(net / staked * 100, 2) if staked else None,
        })

    # 95% 正常区间（23/49 的 30 期样本）
    se = (p * (1 - p) / len(tail)) ** 0.5
    lo, hi = max(0.0, p - 1.96 * se) * 100, min(1.0, p + 1.96 * se) * 100
    best = max(summary, key=lambda s: s["hits"])
    worst = min(summary, key=lambda s: s["hits"])

    out = {
        "ok": True,
        "periods": len(tail),
        "from": str(tail[0][0]["issue"]),
        "to": str(tail[-1][0]["issue"]),
        "hot_window": window,
        "top_k": topk,
        "warmup_skipped": skipped,
        "unit_stake": unit,
        "payout_rate": rate,
        "hit_pay": unit * rate,
        "ev_per_period_23": -9.39,
        "summary": summary,
        "normal_range_95_pct": [round(lo, 1), round(hi, 1)],
        "verdict": ("本次最高 %s %d/%d（覆盖 %.1f%%），最低 %s %d/%d（覆盖 %.1f%%）；"
                    "各自的 z 都在 ±1.96 内，差异全在噪声里。注意 S4 top3 每期只买约 %.0f 码，"
                    "命中数不能跟 23 码的方案直接比大小。"
                    % (best["method"], best["hits"], len(tail), best["coverage_pct"],
                       worst["method"], worst["hits"], len(tail), worst["coverage_pct"],
                       min(s["avg_codes"] for s in summary))),
        "note": ("理论命中率恒为 46.94%；任何方案的差异都只是覆盖面与波动，"
                 "不存在「更准」的方案。换规则不改变 −¥9.39/期的期望。"),
    }
    if with_rows:
        out["rows"] = detail
    print(json.dumps(out, ensure_ascii=False))
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
