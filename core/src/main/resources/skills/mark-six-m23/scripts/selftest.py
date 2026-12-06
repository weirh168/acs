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


def ck(name, cond, detail=""):
    global ok
    if cond:
        ok += 1
        print("  PASS  " + name)
    else:
        bad.append(name + ("：" + detail if detail else ""))
        print("  FAIL  " + name + ("：" + detail if detail else ""))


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
    print("结果：%d 通过 / %d 失败" % (ok, len(bad)))
    if bad:
        for b in bad:
            print("  · " + b)
    print("=" * 60)
    return 0 if not bad else 1


if __name__ == "__main__":
    sys.exit(main())
