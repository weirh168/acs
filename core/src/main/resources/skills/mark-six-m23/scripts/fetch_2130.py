#!/usr/bin/env python3
# SPDX-License-Identifier: Apache-2.0
# Usage: python3 scripts/fetch_2130.py [--check] [--dry-run] [--dir DIR]
"""自动补录最新开奖：2130 的 H5 JSON 接口（无需浏览器/验证码，手机沙箱可用）。

接口：https://h5.2130a19.com:2130/kj2130/h5
  /index/uniteInfo  -> uniteInfos[lotteryType=2].lastLotteryRecord（新澳最新一期）
  /lottery/search   -> recordList[]（历史，每页约 10 期）
每期 numberList 前 6 个是正码、第 7 个是特码（与电脑库 reg/special 对应，正码统一按升序存）。

本地数据优先级：/workspace/qmx/draws.json（可写工作副本）→ 随包 data/draws.json。
只追加本地没有的、比本地最新更新的期；已有记录不覆盖；号码集合与本地不一致时拒绝写入。
"""
import argparse
import json
import os
import ssl
import sys
import time
import urllib.parse
import urllib.request
from datetime import datetime

API_BASES = ["https://h5.2130a19.com:2130/kj2130/h5"]
UA = ("Mozilla/5.0 (Linux; Android 14; HONOR) AppleWebKit/537.36 "
      "(KHTML, like Gecko) Chrome/121.0 Mobile Safari/537.36")
HEADERS = {"User-Agent": UA, "Accept": "application/json, text/plain, */*",
           "Referer": "https://h5.2130a19.com:2130/"}


def die(msg):
    print("ERROR: " + str(msg), file=sys.stderr)
    sys.exit(1)


def seed_path():
    return os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), "data", "draws.json")


def workspace_file(arg_dir=None):
    if arg_dir:
        return os.path.join(arg_dir, "draws.json")
    d = os.environ.get("QMX_DIR")
    if d:
        return os.path.join(d, "draws.json")
    if os.path.isdir("/workspace"):
        return "/workspace/qmx/draws.json"
    return seed_path()


def fetch_json(path, params=None):
    q = ("?" + urllib.parse.urlencode(params)) if params else ""
    last = None
    for attempt in range(3):
        for base in API_BASES:
            try:
                req = urllib.request.Request(base + path + q, headers=HEADERS)
                ctx = ssl._create_unverified_context()
                with urllib.request.urlopen(req, timeout=20, context=ctx) as resp:
                    raw = resp.read().decode("utf-8", "replace")
                j = json.loads(raw)
                if j.get("code") != 10000:
                    last = "code=%s msg=%s" % (j.get("code"), j.get("msg") or j.get("message"))
                    continue
                return j.get("data") or {}
            except Exception as e:  # noqa
                last = "%s: %s" % (type(e).__name__, e)
        if attempt < 2:
            time.sleep(1.5 * (attempt + 1))
    die("2130 接口失败 (%s): %s" % (path, last))


def parse_cn_date(s):
    s = str(s or "").strip()
    if not s:
        return ""
    if "-" in s and len(s) >= 10:
        return s[:10]
    try:
        y, m, d = s.replace("年", "-").replace("月", "-").replace("日", "").split("-")
        return "%04d-%02d-%02d" % (int(y), int(m), int(d))
    except Exception:
        return ""


def record_to_draw(rec):
    nl = rec.get("numberList") or []
    nums = []
    for it in nl:
        try:
            nums.append(int(str(it.get("number")).strip()))
        except Exception:
            nums.append(None)
    if len(nums) != 7 or any(n is None or not 1 <= n <= 49 for n in nums):
        raise ValueError("numberList 不是 6 正码 + 1 特码: %r" % (nums,))
    if len(set(nums)) != 7:
        raise ValueError("重复号码: %r" % (nums,))
    p = rec.get("period")
    if p is None:
        raise ValueError("缺少期号")
    if rec.get("year") and str(p).isdigit() and int(p) < 10000:
        issue = "%d%03d" % (int(rec["year"]), int(p))
    else:
        issue = str(p)
    return issue, {
        "issue": issue,
        "regular": sorted(nums[:6]),
        "special": nums[6],
        "date": parse_cn_date(rec.get("lotteryTime")),
        "recorded": datetime.now().isoformat(timespec="seconds"),
        "source": "2130API",
    }


def latest_from_unite():
    data = fetch_json("/index/uniteInfo")
    for u in data.get("uniteInfos") or []:
        if int(u.get("lotteryType") or 0) == 2:
            rec = u.get("lastLotteryRecord") or {}
            return record_to_draw(rec)
    raise ValueError("uniteInfo 找不到 lotteryType=2")


def history(year, stop_issue=None, max_pages=20):
    out, seen = [], set()
    for page in range(1, max_pages + 1):
        data = fetch_json("/lottery/search", {"pageNum": page, "pageSize": 10,
                                              "lotteryType": 2, "year": year})
        recs = data.get("recordList") or []
        if not recs:
            break
        added, stop = 0, False
        for rec in recs:
            try:
                issue, d = record_to_draw(rec)
            except ValueError as e:
                print("跳过无法解析的记录: %s" % e, file=sys.stderr)
                continue
            if issue not in seen:
                seen.add(issue)
                out.append((issue, d))
                added += 1
            if stop_issue and int(issue) <= int(stop_issue):
                stop = True
        if stop or added == 0:
            break
    return out


def main():
    ap = argparse.ArgumentParser(description="2130 H5 API 自动补录开奖")
    ap.add_argument("--dir", default=None, help="数据目录（默认 /workspace/qmx 或随包）")
    ap.add_argument("--dry-run", action="store_true")
    ap.add_argument("--check", action="store_true")
    args = ap.parse_args()

    out_path = workspace_file(args.dir)
    rows = []
    if os.path.exists(out_path):
        try:
            rows = json.load(open(out_path, encoding="utf-8"))
        except Exception as e:
            die("本地 draws.json 读不了: %s" % e)
    if not isinstance(rows, list):
        die("本地 draws.json 不是数组")
    if not rows:
        sp = seed_path()
        if os.path.exists(sp):
            rows = json.load(open(sp, encoding="utf-8"))
    rows = [r for r in rows if isinstance(r, dict) and r.get("issue") is not None
            and r.get("regular") is not None and r.get("special") is not None]
    by_issue = {str(r["issue"]): r for r in rows}
    local_latest = max(by_issue, key=int) if by_issue else ""

    api_issue, api_latest = latest_from_unite()
    print("2130 API 最新: %s（%s） %s + %s" % (
        api_issue, api_latest["date"],
        " ".join("%02d" % x for x in api_latest["regular"]), "%02d" % api_latest["special"]))

    y = int(api_issue[:4])
    hist = history(y, stop_issue=local_latest)
    hit = [d for iss, d in hist if iss == api_issue]
    if not hit:
        die("历史接口里找不到最新期 %s" % api_issue)
    if hit[0]["regular"] != api_latest["regular"] or hit[0]["special"] != api_latest["special"]:
        die("两个接口互校不一致")

    for iss, d in hist:
        old = by_issue.get(iss)
        if old:
            old_set = sorted([int(x) for x in old["regular"]] + [int(old["special"])])
            api_set = sorted(d["regular"] + [d["special"]])
            if old_set != api_set:
                die("期 %s 号码集合与本地不一致，拒绝写入" % iss)

    missing = [(iss, d) for iss, d in hist
               if iss not in by_issue and (not local_latest or int(iss) > int(local_latest))]
    missing.sort(key=lambda x: int(x[0]))

    if args.check:
        print("CHECK OK: 本地 %d 期，最新 %s，缺 %d 期" % (len(by_issue), local_latest or "-", len(missing)))
        return
    if not missing:
        print("NOOP: 本地已是最新（%d 期，最新 %s）" % (len(by_issue), local_latest))
        return
    if args.dry_run:
        print("DRY-RUN 将补 %d 期: %s" % (len(missing), ", ".join(i for i, _ in missing)))
        return

    for iss, d in missing:
        by_issue[iss] = d
    allrows = sorted(by_issue.values(), key=lambda r: int(r["issue"]))
    os.makedirs(os.path.dirname(out_path), exist_ok=True)
    tmp = out_path + ".tmp"
    json.dump(allrows, open(tmp, "w", encoding="utf-8"), ensure_ascii=False)
    os.replace(tmp, out_path)
    print("OK: 补录 %d 期 -> %d 期，最新 %s，已写 %s" % (
        len(missing), len(allrows), max(by_issue, key=int), out_path))


if __name__ == "__main__":
    main()
