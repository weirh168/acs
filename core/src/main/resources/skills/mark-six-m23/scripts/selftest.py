# SPDX-License-Identifier: Apache-2.0
# Usage: python3 scripts/selftest.py [--dir DIR]
# -*- coding: utf-8 -*-
"""自检：确认手机端这套脚本与电脑版 xin-liuhe-jineng 出号口径完全一致。

为什么要有它：2026-12-06 之前两边算法不同（手机是加权热榜 30/60/120 + 遗漏优先，
电脑是等权 120 期计数 + 号码小者优先），同一期会出不同的 23 码，而且手机文档还写着
「热榜是票、冻结只作对照」，代码却默认给冻结集合。现在两边统一为电脑版口径
M23-HOT-120-20261128，本脚本用电脑版算出的号做夹具，防止以后又走偏。

用法（在仓里、用电脑的 python 跑；手机沙箱里也能跑，只需要有 draws.json）：
    python scripts/selftest.py [--dir DATA_DIR]

--dir 指向含 draws.json 的目录（手机上是 /workspace/qmx，电脑上可用转换后的副本）。
没有数据时只做「不需要数据」的检查（冻结集合、金额口径、生肖映射）。
"""
import json
import os
import subprocess
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
PY = sys.executable

# 电脑版 qmx001.py pick --json 在同一份数据上算出的 23 码（2026-12-06 取）
FIXTURES = {
    "2026280": [1, 5, 6, 7, 8, 9, 11, 14, 17, 19, 21, 22, 23, 24, 26, 29, 30, 37, 38, 39, 40, 44, 46],
    "2026300": [1, 5, 6, 8, 9, 10, 13, 14, 17, 19, 21, 22, 23, 25, 26, 29, 37, 38, 39, 40, 43, 46, 47],
    "2026320": [3, 5, 6, 8, 9, 10, 13, 14, 17, 19, 22, 23, 25, 26, 28, 29, 32, 38, 39, 40, 43, 46, 49],
    "2026339": [2, 3, 5, 6, 7, 8, 9, 10, 13, 14, 17, 19, 22, 23, 25, 26, 29, 38, 40, 43, 46, 47, 49],
    "2026340": [2, 3, 5, 6, 7, 8, 9, 10, 13, 14, 17, 19, 22, 23, 25, 26, 29, 38, 40, 43, 46, 47, 49],
}

FROZEN = [3, 4, 9, 10, 11, 12, 14, 15, 19, 20, 22, 23, 24,
          29, 30, 31, 32, 34, 36, 39, 42, 43, 46]

RULE_HOT = "M23-HOT-120-20261128"

ok = 0
bad = []

# ---- 生肖三层夹具：电脑版 zodiac-s4 / zodiac-audit / zodiac-cover 的输出 ----
ZODIAC_CODES = "2,3,5,6,7,8,9,10,13,14,17,19,22,23,25,26,29,38,40,43,46,47,49"
Z4 = {
  "codes": [
    2,
    3,
    5,
    6,
    7,
    8,
    9,
    10,
    13,
    14,
    17,
    19,
    22,
    23,
    25,
    26,
    29,
    38,
    40,
    43,
    46,
    47,
    49
  ],
  "s4_period": "2026340",
  "s4_top3": [
    "兔",
    "虎",
    "鸡"
  ],
  "s4_scores": {
    "兔": 0.7355,
    "虎": 0.4723,
    "鸡": 0.4533,
    "狗": 0.431,
    "蛇": 0.3871,
    "鼠": 0.3252,
    "龙": 0.3222,
    "马": 0.2959,
    "猴": 0.2572,
    "猪": 0.243,
    "羊": 0.0667,
    "牛": 0.052
  },
  "audit_by_zodiac": {
    "马": {
      "buy": 3,
      "bought": [
        13,
        25,
        49
      ]
    },
    "蛇": {
      "buy": 4,
      "bought": [
        2,
        14,
        26,
        38
      ]
    },
    "龙": {
      "buy": 1,
      "bought": [
        3
      ]
    },
    "兔": {
      "buy": 1,
      "bought": [
        40
      ]
    },
    "虎": {
      "buy": 3,
      "bought": [
        5,
        17,
        29
      ]
    },
    "牛": {
      "buy": 1,
      "bought": [
        6
      ]
    },
    "鼠": {
      "buy": 3,
      "bought": [
        7,
        19,
        43
      ]
    },
    "猪": {
      "buy": 1,
      "bought": [
        8
      ]
    },
    "狗": {
      "buy": 1,
      "bought": [
        9
      ]
    },
    "鸡": {
      "buy": 3,
      "bought": [
        10,
        22,
        46
      ]
    },
    "猴": {
      "buy": 2,
      "bought": [
        23,
        47
      ]
    },
    "羊": {
      "buy": 0,
      "bought": []
    }
  },
  "cover_top3": [
    "兔",
    "虎",
    "鸡"
  ],
  "cover_covered": [
    "兔",
    "虎",
    "鸡"
  ],
  "cover_gaps": []
}


def zrun(*args):
    cmd = [PY, os.path.join(HERE, "m23zodiac.py")] + list(args)
    r = subprocess.run(cmd, capture_output=True, text=True, encoding="utf-8", errors="replace")
    if r.returncode != 0:
        raise RuntimeError((r.stderr or r.stdout)[-200:])
    return json.loads(r.stdout)



def ck(name, cond, detail=""):
    global ok
    if cond:
        ok += 1
        print("  PASS  " + name)
    else:
        bad.append(name + ("：" + detail if detail else ""))
        print("  FAIL  " + name + ("：" + detail if detail else ""))


def zrun2(args):
    """跑 m23verify.py 取 JSON。"""
    cmd = [PY, os.path.join(HERE, "m23verify.py")] + list(args)
    r = subprocess.run(cmd, capture_output=True, text=True, encoding="utf-8", errors="replace")
    if r.returncode != 0:
        raise RuntimeError((r.stderr or r.stdout)[-200:])
    return json.loads(r.stdout)


def run(args, d=None):
    cmd = [PY, os.path.join(HERE, "m23.py")] + args
    if d:
        cmd += ["--dir", d]
    r = subprocess.run(cmd, capture_output=True, text=True, encoding="utf-8", errors="replace")
    return r.returncode, r.stdout, r.stderr


def main():
    arg = "--dir" if "--dir" in sys.argv else None
    d = sys.argv[sys.argv.index("--dir") + 1] if arg else None

    print("=" * 60)
    print("A. 不需要数据的口径检查")
    print("=" * 60)

    rc, out, err = run(["pick", "--period", "", "--rule", "frozen"], d)
    j = json.loads(out) if rc == 0 and out.strip().startswith("{") else {}
    ck("冻结集合仍是 23 码", j.get("k") == 23, str(j.get("k")))
    ck("冻结集合一字不差", sorted(j.get("codes") or []) == FROZEN)
    ck("每期投入 ¥230", j.get("total_stake") == 230, str(j.get("total_stake")))
    ck("命中净额 +¥240", j.get("hit_net") == 240, str(j.get("hit_net")))
    ck("未中 −¥230", j.get("miss_net") == -230, str(j.get("miss_net")))
    ck("单期期望 −¥9.39", j.get("ev") == -9.39, str(j.get("ev")))
    ck("覆盖率 46.94%", j.get("coverage_pct") == 46.94, str(j.get("coverage_pct")))
    ck("冻结规则号正确", j.get("rule") == "M23-FROZEN-20261112", str(j.get("rule")))
    zd = j.get("zodiac_dist") or {}
    ck("8=猪 10=鸡（易错点）", zd.get("猪") == sum(1 for n in FROZEN if n % 12 == 8 % 12)
       and zd.get("鸡") == sum(1 for n in FROZEN if n % 12 == 10 % 12), str(zd))

    if not d:
        print("\n（没给 --dir，跳过需要数据的检查）")
    else:
        print()
        print("=" * 60)
        print("B. 与电脑版逐期对齐（M23-HOT-120，无前视）")
        print("=" * 60)
        for period, want in FIXTURES.items():
            rc, out, err = run(["pick", "--period", period], d)
            if rc != 0:
                ck("%s 能出号" % period, False, (err or out)[-120:])
                continue
            j = json.loads(out)
            got = sorted(j["codes"])
            ck("%s 与电脑版一致" % period, got == want,
               "差 " + " ".join("%02d" % x for x in set(got) ^ set(want)))
            ck("%s 用的是热榜规则号" % period, j.get("rule") == RULE_HOT, str(j.get("rule")))


    print()
    print("=" * 60)
    print("C. 生肖三层与纪律检查（对着电脑版的输出）")
    print("=" * 60)

    # map：8=猪、10=鸡、马 5 码
    m = zrun("map")
    ck("生肖表 马 5 码", m["counts"]["马"] == 5, str(m["counts"]["马"]))
    ck("生肖表 8=猪", 8 in m["zodiac"]["猪"], str(m["zodiac"]["猪"]))
    ck("生肖表 10=鸡", 10 in m["zodiac"]["鸡"], str(m["zodiac"]["鸡"]))
    ck("生肖表合计 49 码", sum(m["counts"].values()) == 49, str(sum(m["counts"].values())))

    # s4：12 个肖分数逐个对（容差 1e-4）
    if d:
        s4 = zrun("s4", "--period", Z4["s4_period"], "--dir", d)
        ck("S4 top3 与电脑版一致", s4["top3"] == Z4["s4_top3"],
           "%s vs %s" % (s4["top3"], Z4["s4_top3"]))
        diff = [s for s, v in s4["scores"].items() if abs(v - Z4["s4_scores"][s]) > 1e-4]
        ck("S4 12 个肖分数全部一致", not diff, "差：%s" % diff)

    # audit：同一组 23 码，12 个肖的买码数/号码一致
    au = zrun("audit", "--codes", ZODIAC_CODES, "--dir", d or "")
    bad_z = []
    for row in au["by_zodiac"]:
        want = Z4["audit_by_zodiac"][row["zodiac"]]
        if row["buy"] != want["buy"] or row["bought"] != want["bought"]:
            bad_z.append(row["zodiac"])
    ck("配额审计 12 个肖与电脑版一致", not bad_z, "差：%s" % bad_z)
    ck("审计总码数 23", au["total_bought"] == 23, str(au["total_bought"]))

    # cover：top3 覆盖结论一致
    cv = zrun("cover", "--top3", ",".join(Z4["cover_top3"]), "--codes", ZODIAC_CODES, "--dir", d or "")
    ck("覆盖体检 covered 一致", cv["covered"] == Z4["cover_covered"],
       "%s vs %s" % (cv["covered"], Z4["cover_covered"]))
    ck("覆盖体检 gaps 一致", cv["gaps"] == Z4["cover_gaps"], str(cv["gaps"]))

    # guard：五类红线各一条 + 一条合规
    for req, label in [("加仓追一下", "加仓/倍投"), ("上期没中补投", "补投/追损"),
                       ("帮我换几个号", "改号"), ("这样能提高命中", "预测话术"),
                       ("押一个肖就行", "单生肖预测")]:
        g = zrun("guard", "--request", req)
        ck("纪律检查拦得住「%s」" % label, g["refused"] and any(v["type"] == label for v in g["violations"]),
           str([v["type"] for v in g["violations"]]))
    g = zrun("guard", "--request", "按纪律平铺 23 码")
    ck("正常请求不误拦", not g["refused"], g["response"][:40])

    print()
    print("=" * 60)
    print("D. 逆推验证（最近 30 期，对着电脑版 verify 的汇总）")
    print("=" * 60)

    if d:
        v = zrun2(["--last", "30", "--dir", d])
        idx = {s["method"]: s for s in v["summary"]}
        fz, ht, s4 = idx["冻结23码"], idx["热榜TOP23"], idx["S4top3全买"]
        # 电脑版 verify --last 30 的汇总（2026-12-15 快照，数据到 2026349）
        ck("冻结23码 命中 13/30", fz["hits"] == 13, str(fz["hits"]))
        ck("冻结23码 净额 -790", fz["net"] == -790, str(fz["net"]))
        ck("冻结23码 z ≈ -0.40", abs(fz["z"] + 0.40) <= 0.02, str(fz["z"]))
        ck("热榜TOP23 命中 17/30", ht["hits"] == 17, str(ht["hits"]))
        ck("热榜TOP23 净额 +1090", ht["net"] == 1090, str(ht["net"]))
        ck("热榜TOP23 z ≈ 1.07", abs(ht["z"] - 1.07) <= 0.02, str(ht["z"]))
        ck("S4top3 命中 9/30", s4["hits"] == 9, str(s4["hits"]))
        ck("z 按各方案自身覆盖面算(S4≈24.8%)", abs(s4["coverage_pct"] - 24.76) <= 0.1,
           str(s4["coverage_pct"]))
        ck("三个方案的 z 都不显著", all(not x["significant"] for x in v["summary"]),
           str([(x["method"], x["z"]) for x in v["summary"]]))
        ck("验证窗口就是最近 30 期", v["periods"] == 30 and v["to"] == "2026349",
           "%s..%s" % (v["from"], v["to"]))

    print()
    print("=" * 60)
    print("结果：%d 通过 / %d 失败" % (ok, len(bad)))
    if bad:
        for b in bad:
            print("  · " + b)
    print("=" * 60)
    return 0 if not bad else 1


if __name__ == "__main__":
    sys.exit(main())
