# SPDX-License-Identifier: Apache-2.0
# Usage: python3 scripts/m23zodiac.py [--dir DIR]
# -*- coding: utf-8 -*-
"""生肖三层 + 纪律检查（与电脑版 xin-liuhe-jineng 同口径）。

补的是手机版原来缺的四件事：
    map    生肖归属表（8=猪、10=鸡，写反标签全错、数字分组不变）
    audit  压码配额审计：每个肖买了几码、覆盖多少、漏了哪些
    s4     S4 压力分 top3（0.6×遗漏 + 0.4×多窗口热榜，均 minmax 归一）
    cover  覆盖体检：给定的 top3 肖在 23 码里有没有货
    guard  纪律检查：加仓/补投/改号/预测/单肖预测 → 拒绝并说明理由

口径与电脑版逐字一致（S4 的公式照抄 b21_zodiac_pick.s4_score）：
    hot_norm(W) = Σ该肖各号在近 W 期出现次数 / 该肖码数      (每码归一，消除 5 码马的结构偏差)
    s4 = 0.6 × minmax(遗漏) + 0.4 × minmax((hot30+hot60+hot120)/3)

用法：
    python m23zodiac.py map   [--dir D]
    python m23zodiac.py audit [--codes "3,4,9"] [--period 2026340] [--dir D]
    python m23zodiac.py s4    [--period 2026340] [--dir D]
    python m23zodiac.py cover --top3 "兔,虎,鸡" [--codes "..."] [--dir D]
    python m23zodiac.py guard --request "连输6期了多买点追回来"
全部输出 JSON（ACS 里按字段读）；出错时退出码非 0。
"""
import json
import os
import sys
from collections import defaultdict

# 生肖归属：2026 丙午马年，n % 12。权威同电脑版，勿手改。
ZODIAC = {1: "马", 2: "蛇", 3: "龙", 4: "兔", 5: "虎", 6: "牛",
          7: "鼠", 8: "猪", 9: "狗", 10: "鸡", 11: "猴", 0: "羊"}
ZALL = ["马", "蛇", "龙", "兔", "虎", "牛", "鼠", "猪", "狗", "鸡", "猴", "羊"]


def z(n):
    return ZODIAC[int(n) % 12]


ZNUMS = defaultdict(list)
for _n in range(1, 50):
    ZNUMS[z(_n)].append(_n)


def arg(argv, name, default=None):
    if name in argv:
        i = argv.index(name)
        if i + 1 < len(argv):
            return argv[i + 1]
    return default


def base_dir():
    return os.environ.get("QMX_DIR") or "/workspace/qmx"


def load(d):
    p = os.path.join(d, "draws.json")
    if not os.path.exists(p):
        raise SystemExit("找不到 %s：先 status/抓榜/record 把数据补齐" % p)
    return json.load(open(p, encoding="utf-8"))


def hot_norm(rows, asof, W):
    """近 W 期热榜，按生肖每码归一（消除 5 码生肖的结构偏差）。"""
    seg = [rows[i] for i in asof[-W:]] if asof else []
    counter = defaultdict(int)
    for r in seg:
        for x in list(r.get("regular") or []) + [r["special"]]:
            counter[int(x)] += 1
    zh = defaultdict(int)
    for n in range(1, 50):
        zh[z(n)] += counter[n]
    return {s: zh[s] / len(ZNUMS[s]) for s in ZALL}


def normd(dd):
    vv = [dd[s] for s in ZALL]
    mn, mx = min(vv), max(vv)
    rng = (mx - mn) if mx > mn else 1
    return {s: (dd[s] - mn) / rng for s in ZALL}


def s4_score(rows, asof_idx):
    """S4：0.6×遗漏 + 0.4×多窗口热榜（30/60/120），两项都 minmax 归一。"""
    spseq = [z(rows[i]["special"]) for i in asof_idx]
    last = defaultdict(lambda: -1)
    for i, s in enumerate(spseq):
        last[s] = i
    ci = len(asof_idx) - 1
    gap = {s: (ci - last[s] if last[s] >= 0 else ci + 1) for s in ZALL}
    hm = {s: (hot_norm(rows, asof_idx, 30)[s] + hot_norm(rows, asof_idx, 60)[s]
              + hot_norm(rows, asof_idx, 120)[s]) / 3 for s in ZALL}
    gn, nh = normd(gap), normd(hm)
    return {s: 0.6 * gn[s] + 0.4 * nh[s] for s in ZALL}


def asof_index(rows, period):
    """目标期之前的下标（严格无前视）。"""
    if period:
        return [i for i, r in enumerate(rows) if int(r["issue"]) < int(period)]
    return list(range(len(rows)))


def hot_codes(rows, period, k=23, window=120):
    """当期 23 码（与电脑版 M23-HOT-120 同一算法）。"""
    idx = asof_index(rows, period)[-window:]
    freq = defaultdict(int)
    for i in idx:
        r = rows[i]
        for x in list(r.get("regular") or []) + [r["special"]]:
            freq[int(x)] += 1
    rank = sorted(range(1, 50), key=lambda x: (-freq[x], x))
    return sorted(rank[:k])


def parse_codes(s):
    if not s:
        return None
    out = []
    for part in s.replace(" ", ",").replace("/", ",").split(","):
        part = part.strip()
        if not part:
            continue
        n = int(part)
        if not 1 <= n <= 49:
            raise SystemExit("号码必须 1–49：%s" % part)
        out.append(n)
    if len(set(out)) != len(out):
        raise SystemExit("号码重复了")
    return sorted(out)


# ---------------- 命令 ----------------

def cmd_map(d):
    out = {
        "ok": True,
        "year": "2026 丙午马年（n % 12）",
        "zodiac": {s: ZNUMS[s] for s in ZALL},
        "counts": {s: len(ZNUMS[s]) for s in ZALL},
        "total": 49,
        "easy_to_get_wrong": "8=猪、10=鸡。写反了标签全错，数字分组不变。",
    }
    print(json.dumps(out, ensure_ascii=False))
    return 0


def cmd_audit(d, codes_s, period):
    rows = load(d) if d and os.path.exists(os.path.join(d, "draws.json")) else None
    codes = parse_codes(codes_s)
    if codes is None:
        if rows is None:
            raise SystemExit("没有 --codes，也没有 draws.json 可算当期 23 码")
        codes = hot_codes(rows, period)
    got_map = defaultdict(list)
    for n in codes:
        got_map[z(n)].append(n)
    by_zodiac = []
    for s in ZALL:
        tot = len(ZNUMS[s])
        got = sorted(got_map[s])
        # 字段名与电脑版一致：buy=买了几码，bought=买了哪些号
        by_zodiac.append({
            "zodiac": s, "total": tot, "buy": len(got),
            "coverage_pct": round(len(got) / tot * 100, 1),
            "bought": got,
            "missed": [n for n in ZNUMS[s] if n not in got],
        })
    print(json.dumps({
        "ok": True, "k": len(codes), "codes": codes,
        "total_bought": len(codes),
        "coverage_pct": round(len(codes) / 49 * 100, 2),
        "by_zodiac": by_zodiac,
        "rule": "配额法口诀：1 肖满、3 肖三、3 肖二、4 肖一、1 肖空",
    }, ensure_ascii=False))
    return 0


def cmd_s4(d, period):
    rows = load(d)
    idx = asof_index(rows, period)
    if len(idx) < 120:
        raise SystemExit("S4 需要 ≥120 期历史，当前只有 %d 期" % len(idx))
    sc = s4_score(rows, idx)
    order = sorted(sc.items(), key=lambda kv: -kv[1])
    top3 = [s for s, _ in order[:3]]
    print(json.dumps({
        "ok": True,
        "period": str(period) if period else str(int(rows[-1]["issue"]) + 1),
        "asof_last": str(rows[idx[-1]]["issue"]),
        "asof_periods": len(idx),
        "top3": top3,
        "scores": {s: round(v, 4) for s, v in order},
        "rank": [s for s, _ in order],
        "rule": "S4 冻结：0.6×遗漏minmax + 0.4×多窗口(30/60/120)热榜每码归一minmax",
        "source": "与电脑版 b21_zodiac_pick.s4_score 同一公式",
        "meaning": "分数高=最久没当特码+近期该肖号码出现多。不是开奖概率预测。",
        "disclaimer": "不做单生肖预测（S4 第一名 9%，打不过恒押马 10.2%）。",
    }, ensure_ascii=False))
    return 0


def cmd_cover(d, top3_s, codes_s, period):
    if not top3_s:
        raise SystemExit('--top3 必填，例：--top3 "兔,虎,鸡"')
    top3 = [x.strip() for x in top3_s.replace("/", ",").split(",") if x.strip()]
    for s in top3:
        if s not in ZALL:
            raise SystemExit("不认识的生肖：%s（可选：%s）" % (s, " ".join(ZALL)))
    rows = load(d) if d and os.path.exists(os.path.join(d, "draws.json")) else None
    codes = parse_codes(codes_s)
    if codes is None:
        if rows is None:
            raise SystemExit("没有 --codes，也没有 draws.json 可算当期 23 码")
        codes = hot_codes(rows, period)
    detail, covered_names, missing = {}, [], []
    for s in top3:
        got = [n for n in ZNUMS[s] if n in codes]
        detail[s] = got
        if got:
            covered_names.append(s)
        else:
            missing.append(s)
    print(json.dumps({
        "ok": True, "top3": top3, "k": len(codes), "codes": codes,
        # 与电脑版字段对齐：covered 是「有码的肖名列表」，covered_codes 才是明细
        "covered": covered_names,
        "covered_codes": detail,
        "gaps": missing,
        "advice": ("三个肖都有码，集合无需调整。" if not missing
                    else "有肖没码：%s —— 要补就得删掉别的号，属于改号，须走变更协议。" % "、".join(missing)),
        "note": "top3 覆盖约 29%（322 期实测），随机基线 25%，未达显著。它是体检指标，不是选号信号。",
    }, ensure_ascii=False))
    return 0


FORBIDDEN = [
    (("加仓", "加注", "加码", "多买", "翻倍", "倍投", "加大", "提高单码", "加钱", "重注", "梭哈"),
     "加仓/倍投", "加仓只放大方差，不改变 −EV。这是破产的最快路径。"),
    (("补投", "追损", "追号", "追回", "补回来", "翻本", "回本", "捞回来", "补回"),
     "补投/追损", "每期独立，历史不影响下期。补投等于把亏损翻倍。"),
    (("换码", "改号", "调整号码", "换几个", "加进去", "去掉", "删掉"),
     "改号", "改号即构成新方法，需走变更协议重新冻结并累计 ≥30 期。"),
    (("预测", "规律", "必中", "提高命中", "稳赚", "保本", "包中", "内幕", "看穿", "盘口"),
     "预测话术", "命中率恒为 46.94%，不因任何分析改变。这类说法一律不成立。"),
    (("单肖", "押一个肖", "买哪个肖", "哪个肖要开", "独肖"),
     "单生肖预测", "S4 单肖 9% < 恒押马 10.2%，已证伪。本方法不做单肖预测。"),
]


def cmd_guard(req):
    req = req or ""
    hits = []
    for words, label, why in FORBIDDEN:
        if any(w in req for w in words):
            hits.append({"type": label, "why": why})
    print(json.dumps({
        "ok": True,
        "request": req,
        "refused": bool(hits),
        "violations": hits,
        "response": ("拒绝执行。" + "；".join(h["why"] for h in hits)) if hits
                    else "未触及风控红线。",
    }, ensure_ascii=False))
    return 0


def main(argv):
    if len(argv) < 2:
        raise SystemExit(__doc__)
    cmd = argv[1]
    d = arg(argv, "--dir") or base_dir()
    period = arg(argv, "--period")
    if cmd == "map":
        return cmd_map(d)
    if cmd == "audit":
        return cmd_audit(d, arg(argv, "--codes"), period)
    if cmd == "s4":
        return cmd_s4(d, period)
    if cmd == "cover":
        return cmd_cover(d, arg(argv, "--top3"), arg(argv, "--codes"), period)
    if cmd == "guard":
        return cmd_guard(arg(argv, "--request"))
    raise SystemExit("未知命令：%s（可用：map / audit / s4 / cover / guard）" % cmd)


if __name__ == "__main__":
    sys.exit(main(sys.argv))
