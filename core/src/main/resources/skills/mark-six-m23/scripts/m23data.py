# SPDX-License-Identifier: Apache-2.0
# Usage: python3 scripts/m23data.py [args]
"""新澳六合 · 热榜数据驱动出码（M23-DATA-v1）。

与 23 码冻结法(M23-FROZEN)并行:冻结法是固定覆盖,本脚本按开奖历史里的热榜出码。
两者命中概率都是「买入码数/49」,期望都为负;区别只在选号依据,不是预测模型。

用法:
  m23data.py record --issue 2026323 --regular 2,8,9,15,33,41 --special 47 [--dir DIR]
  m23data.py import-csv --file raw.csv [--dir DIR]   # 711 导出 CSV，整批导入并校验
  m23data.py analyze [--dir DIR] [--window 120]
  m23data.py combo [--dir DIR] [--k 23] [--window 120] [--max-age-hours 72]
  m23data.py status [--dir DIR]
  m23data.py set-pick --issue 2026323 [--dir DIR]
  m23data.py pending [--dir DIR]
  m23data.py settle --issue 2026324 [--stake 10] [--payout 47] [--dir DIR]

数据文件 draws.json（与 zodiac 技能共用）:
  [{"issue":"2026323","regular":[33,8,29,15,41,23],"special":47,"recorded":"2026-11-20T21:40:00"}, ...]
"""
import json
import os
import sys
from datetime import datetime

W30, W60, W120 = 30, 60, 120        # 保留常量；当前口径只用 W120
RULE_HOT = "M23-HOT-120-20261128"     # 与电脑版同一个规则号


SEED_DIR = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), "data")


def base_dir():
    """数据目录：优先 /workspace/qmx（自己抓的最新数据），没有就用随包快照。

    2026-12-06 起不再因为"数据不是当期"而拒绝出码 —— 拿不到现场数据就用快照，
    但必须在结果里标明数据截止到哪一期（seed_latest / seed_periods），不许冒充当期。
    """
    for b in ("/workspace", os.getcwd()):
        if os.path.isdir(b):
            d = os.path.join(b, "qmx")
            if os.path.exists(os.path.join(d, "draws.json")):
                return d
    if os.path.exists(os.path.join(SEED_DIR, "draws.json")):
        return SEED_DIR
    for b in ("/workspace", os.getcwd()):
        if os.path.isdir(b):
            return os.path.join(b, "qmx")
    return "qmx"


def paths(d):
    os.makedirs(d, exist_ok=True)
    return os.path.join(d, "draws.json"), os.path.join(d, "picks.jsonl")


def settle_path(d):
    os.makedirs(d, exist_ok=True)
    return os.path.join(d, "settlements-data.jsonl")


def read_jsonl(p):
    if not os.path.exists(p):
        return []
    rows = []
    for line in open(p, encoding="utf-8"):
        line = line.strip()
        if line:
            rows.append(json.loads(line))
    return rows


def load(d):
    """读开奖数据。指定目录没有 draws.json 时回退随包快照（不再直接返回空）。

    2026-12-06 加固：手机上 /workspace/qmx 可能建了目录但没数据，
    这时应该用随包快照继续出码，而不是让任务失败。
    """
    p, _ = paths(d)
    if not os.path.exists(p):
        seed_p = os.path.join(SEED_DIR, "draws.json")
        if os.path.exists(seed_p) and os.path.abspath(p) != os.path.abspath(seed_p):
            p = seed_p
        else:
            return []
    try:
        rows = json.load(open(p, encoding="utf-8"))
    except (ValueError, OSError) as e:
        raise SystemExit("开奖数据读不了（%s）：%s" % (p, e))
    if not isinstance(rows, list):
        raise SystemExit("开奖数据格式不对（应为数组）：%s" % p)
    rows = [r for r in rows if isinstance(r, dict) and r.get("issue") is not None
            and r.get("regular") is not None and r.get("special") is not None]
    rows.sort(key=lambda r: str(r["issue"]))
    return rows


def save(d, rows):
    p, _ = paths(d)
    json.dump(rows, open(p, "w", encoding="utf-8"), ensure_ascii=False, indent=0)


def arg(argv, name, default=None):
    if name in argv:
        i = argv.index(name)
        if i + 1 < len(argv):
            return argv[i + 1]
    return default


def nums(s):
    return [int(x) for x in str(s).replace(" ", "").split(",") if x]



def freshness(rows, max_age_hours):
    """最新一期是不是新抓的:看 recorded 时间。过期就拒绝出码(铁律:必须用当时热榜)。"""
    from datetime import datetime as _dt
    if not rows:
        return False, None, "没有任何历史数据"
    rec = rows[-1].get("recorded")
    if not rec:
        return False, None, "最新一期没有记录抓取时间，无法确认是否为当时数据；请重新 record"
    try:
        when = _dt.fromisoformat(rec)
    except ValueError:
        return False, None, "抓取时间格式不对：%s" % rec
    age = (_dt.now() - when).total_seconds() / 3600.0
    fresh = age <= max_age_hours
    # 2026-12-06 用户取消铁律：数据旧也照样出码，只把"截止到哪一期、多久前"如实写在结果里
    msg = ("最新一期 %s 抓于 %.1f 小时前" % (rows[-1]["issue"], age)) if fresh else \
          ("最新一期 %s 是 %.1f 小时前的数据（已超过 %.0f 小时），按快照继续出码，"
           "结果里必须标明数据截止期号" % (rows[-1]["issue"], age, max_age_hours))
    return True, round(age, 1), msg



def cmd_import_csv(d, path, replace):
    """导入 711「导出 CSV」：列 = 彩种,期号,开奖时间,号码区域,开奖号码（6 正码 + 特码）。"""
    import csv as _csv
    if not path or not os.path.exists(path):
        raise SystemExit("CSV 不存在：%s" % path)
    rows = load(d) if not replace else []
    have = {str(r["issue"]) for r in rows}
    added, skipped, bad = 0, 0, []
    now = datetime.now().isoformat(timespec="seconds")
    with open(path, encoding="utf-8-sig", newline="") as f:
        for rec in _csv.reader(f):
            if len(rec) < 5 or not rec[1].strip().isdigit():
                continue
            issue = rec[1].strip()
            zones = rec[3].split()
            nums = [int(x) for x in rec[4].split() if x.strip().isdigit()]
            if zones.count("special") != 1 or len(nums) != len(zones):
                bad.append({"issue": issue, "reason": "区域与号码数不一致", "raw": rec})
                continue
            si = zones.index("special")
            special = nums[si]
            regular = [n for i, n in enumerate(nums) if i != si]
            if len(regular) != 6 or len(set(regular)) != 6 or special in regular:
                bad.append({"issue": issue, "reason": "正码/特码不合法", "raw": rec})
                continue
            if any(not 1 <= n <= 49 for n in regular + [special]):
                bad.append({"issue": issue, "reason": "号码越界", "raw": rec})
                continue
            if issue in have:
                skipped += 1
                continue
            rows.append({"issue": issue, "regular": regular, "special": special, "recorded": now})
            have.add(issue)
            added += 1
    save(d, rows)
    rows.sort(key=lambda r: str(r["issue"]))
    issues = [str(r["issue"]) for r in rows]
    gaps = [(a, b) for a, b in zip(issues, issues[1:]) if int(b) - int(a) != 1]
    print(json.dumps({
        "ok": True, "added": added, "skipped_existing": skipped, "bad": bad[:5],
        "total": len(rows), "range": [issues[0], issues[-1]] if issues else None,
        "gaps": gaps[:5], "gaps_count": len(gaps),
        "note": "gaps 是期号断档，跨年或停开时可能出现；同一批次内断档要回查",
    }, ensure_ascii=False))


def cmd_record(d, issue, regular, special):
    if not issue:
        raise SystemExit("record 需要 --issue")
    if len(regular) != 6 or len(set(regular)) != 6:
        raise SystemExit("正码必须 6 个且不重复，收到 %d 个: %s" % (len(regular), regular))
    if special in regular:
        raise SystemExit("特码不能与正码重复")
    for n in regular + [special]:
        if not 1 <= n <= 49:
            raise SystemExit("号码超出 1-49: %d" % n)
    rows = [r for r in load(d) if str(r["issue"]) != str(issue)]
    rows.append({"issue": str(issue), "regular": regular, "special": special,
                 "recorded": datetime.now().isoformat(timespec="seconds")})
    save(d, rows)
    print(json.dumps({"ok": True, "issue": issue, "regular": regular, "special": special,
                      "total_draws": len(rows)}, ensure_ascii=False))


def score(rows, window):
    """热榜分：**与电脑版 xin-liuhe-jineng 同一口径（M23-HOT-120-20261128）**。

    窗口 W=120；热度 = 该号在窗口内 正码(6)+特码(1) 的出现次数（等权计数，不加时间权重）；
    排序 = 热度降序，同热度取号码小者。只用「目标期之前」的数据（无前视）。
    """
    seg = rows[-window:] if window else rows
    freq = {x: 0 for x in range(1, 50)}
    for r in seg:
        for x in list(r.get("regular") or []) + [r["special"]]:
            freq[int(x)] += 1
    last = {}
    for i, r in enumerate(rows):
        for x in list(r.get("regular") or []) + [r["special"]]:
            last[int(x)] = i
    miss = {x: (len(rows) - 1 - last[x]) if x in last else len(rows) for x in range(1, 50)}
    return seg, freq, miss


def hot_tail(freq, top):
    tot = {}
    for x, f in freq.items():
        tot[x % 10] = tot.get(x % 10, 0.0) + f
    order = sorted(tot.items(), key=lambda kv: -kv[1])
    return [t for t, _ in order[:top]]


def cmd_analyze(d, window):
    rows = load(d)
    if len(rows) < 30:
        raise SystemExit("历史不足 30 期（当前 %d 期），先 record 补数据再分析" % len(rows))
    seg, freq, miss = score(rows, window)
    hot = sorted(range(1, 50), key=lambda x: (-freq[x], -miss[x]))
    cold = sorted(range(1, 50), key=lambda x: (freq[x], -miss[x]))
    sp = (seg[-1] or {}).get("special")
    print(json.dumps({
        "ok": True, "draws": len(rows), "latest_issue": str(seg[-1]["issue"]),
        "latest_special": sp,
        "hot_top10": hot[:10], "hot_scores": {str(x): round(freq[x], 2) for x in hot[:10]},
        "cold_top10": cold[:10],
        "never_seen": [x for x in range(1, 50) if miss[x] >= len(rows)],
        "hot_tail_3": hot_tail(freq, 3), "cold_tail_3": [t for t, _ in sorted(
            {x % 10: 0 for x in range(1, 50)}.items())[:0]] or None,
        "note": "热榜只描述历史频次与遗漏，不含任何预测能力",
    }, ensure_ascii=False))


def cmd_combo(d, k, window, max_age_hours, period=None):
    rows = load(d)
    # 与电脑版一致：严格只用「目标期之前」的数据（无前视）
    if period:
        rows = [r for r in rows if int(r["issue"]) < int(period)]
    # 2026-12-06 取消铁律：不足 30 期、数据过期都不再拒绝，照热榜出码，只在结果里标注依据
    age = None
    fmsg = ""
    if not rows:
        raise SystemExit("一期数据都没有（既没有 /workspace/qmx/draws.json，也没有随包快照）")
    if not period:
        _, age, fmsg = freshness(rows, max_age_hours)
    seg, freq, miss = score(rows, window)
    # 与电脑版逐字一致：热度降序，同热度取号码小者（不看遗漏）
    rank = sorted(range(1, 50), key=lambda x: (-freq[x], x))
    codes = sorted(rank[:k])
    print(json.dumps({
        "ok": True, "rule": RULE_HOT, "k": k, "codes": codes,
        "coverage_pct": round(k / 49 * 100, 2),
        "basis": {"draws": len(rows), "window": len(seg), "latest_issue": str(seg[-1]["issue"]),
                  "recorded": rows[-1].get("recorded"), "age_hours": age},
        "top_scores": {str(x): freq[x] for x in rank[:k]},
        "tie_break": "同热度取号码小者",
        "note": "按热榜 TOP%d 取号（与电脑版同一算法）；命中概率仍是 %d/49，期望为负" % (k, k),
    }, ensure_ascii=False))


def cmd_status(d):
    rows = load(d)
    p, _ = paths(d)
    print(json.dumps({
        "ok": True, "draws_file": p, "draws": len(rows),
        "latest": (str(rows[-1]["issue"]), rows[-1]["special"]) if rows else None,
        "ready_for_data_pick": len(rows) >= 30 and freshness(rows, 72)[0],
        "freshness": freshness(rows, 72)[2] if rows else "没有数据",
        "note": "≥30 期才能按热榜出码；不足时用冻结 23 码",
    }, ensure_ascii=False))


def cmd_set_pick(d, issue):
    """把当前热榜 23 码写入 picks.jsonl，供后续结算对照(不改冻结集合)。"""
    rows = load(d)
    if len(rows) < 30:
        raise SystemExit("历史不足 30 期，无法按热榜出码")
    seg, freq, miss = score(rows, 120)
    rank = sorted(range(1, 50), key=lambda x: (-freq[x], -miss[x]))
    codes = sorted(rank[:23])
    _, plog = paths(d)
    with open(plog, "a", encoding="utf-8") as f:
        f.write(json.dumps({"ts": datetime.now().isoformat(timespec="seconds"),
                            "issue": issue, "rule": "M23-DATA-v1", "codes": codes,
                            "basis_draws": len(rows)}, ensure_ascii=False) + "\n")
    print(json.dumps({"ok": True, "issue": issue, "codes": codes, "log": plog}, ensure_ascii=False))



def cmd_pending(d):
    picks = read_jsonl(paths(d)[1])
    settled = {r["issue"] for r in read_jsonl(settle_path(d))}
    draws = {str(r["issue"]): r for r in load(d)}
    todo = []
    for p in picks:
        iss = str(p.get("issue") or "")
        if not iss or iss in settled:
            continue
        draw = draws.get(iss)
        todo.append({"issue": iss, "codes": len(p.get("codes") or []),
                     "has_result": draw is not None,
                     "special": draw["special"] if draw else None})
    print(json.dumps({"ok": True, "pending": todo, "count": len(todo),
                      "note": "has_result=true 的才能结算；没有开奖结果的先补 record"},
                     ensure_ascii=False))


def cmd_settle(d, issue, stake, payout):
    picks = [p for p in read_jsonl(paths(d)[1]) if str(p.get("issue")) == str(issue)]
    if not picks:
        raise SystemExit("没有 %s 期的出码记录（picks.jsonl），不能结算" % issue)
    draw = next((r for r in load(d) if str(r["issue"]) == str(issue)), None)
    if draw is None:
        raise SystemExit("%s 期还没有登记开奖结果，先用 record 补该期再结算" % issue)
    pick = picks[-1]
    codes = pick.get("codes") or []
    special = draw["special"]
    hit = special in codes
    total = stake * len(codes) if codes else 0
    net = (stake * payout - total) if hit else -total
    sp = settle_path(d)
    rows = [r for r in read_jsonl(sp) if str(r.get("issue")) != str(issue)]
    rows.append({"issue": str(issue), "special": special, "hit": hit, "k": len(codes),
                 "stake": stake, "payout": payout, "net": net, "rule": "M23-DATA-v1",
                 "codes": codes})
    with open(sp, "w", encoding="utf-8") as f:
        for r in rows:
            f.write(json.dumps(r, ensure_ascii=False) + "\n")
    n = len(rows)
    hits = sum(1 for r in rows if r["hit"])
    cum = sum(r["net"] for r in rows)
    p = len(codes) / 49 if codes else 0
    z = ((hits - n * p) / ((n * p * (1 - p)) ** 0.5)) if n and 0 < p < 1 else 0.0
    print(json.dumps({
        "ok": True, "issue": str(issue), "special": special, "hit": hit,
        "k": len(codes), "net": net, "cumulative_net": cum,
        "periods": n, "hits": hits,
        "hit_rate_pct": round(hits / n * 100, 2) if n else 0,
        "theoretical_pct": round(p * 100, 2),
        "z": round(z, 3), "significant": abs(z) >= 1.96,
        "note": "命中率偏离 46.94% 且 |z|<1.96 属正常波动，不代表方法有效或失效",
    }, ensure_ascii=False))


def main(argv):
    if len(argv) < 2:
        raise SystemExit(__doc__)
    cmd = argv[1]
    d = arg(argv, "--dir") or base_dir()
    if cmd == "import-csv":
        cmd_import_csv(d, arg(argv, "--file"), "--replace" in argv)
    elif cmd == "record":
        cmd_record(d, arg(argv, "--issue"), nums(arg(argv, "--regular", "")), int(arg(argv, "--special", 0)))
    elif cmd == "analyze":
        cmd_analyze(d, int(arg(argv, "--window", 120) or 120))
    elif cmd == "combo":
        cmd_combo(d, int(arg(argv, "--k", 23) or 23), int(arg(argv, "--window", 120) or 120),
                  float(arg(argv, "--max-age-hours", 72) or 72), arg(argv, "--period"))
    elif cmd == "status":
        cmd_status(d)
    elif cmd == "set-pick":
        cmd_set_pick(d, arg(argv, "--issue"))
    elif cmd == "pending":
        cmd_pending(d)
    elif cmd == "settle":
        cmd_settle(d, arg(argv, "--issue"), int(arg(argv, "--stake", 10) or 10),
                   int(arg(argv, "--payout", 47) or 47))
    else:
        raise SystemExit(__doc__)


if __name__ == "__main__":
    main(sys.argv)
