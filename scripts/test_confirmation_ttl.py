#!/usr/bin/env python3
"""End-to-end TTL check: a confirmation answered after 30s must not execute."""
import argparse
import json
import subprocess
import sys
import time


def mika(args, cli, device, adb, package):
    cmd = [sys.executable, cli, "--device", device, "--adb", adb,
           "--package", package, "--json"] + args
    out = subprocess.check_output(cmd, text=True, encoding="utf-8")
    return json.loads(out)


def main():
    p = argparse.ArgumentParser()
    p.add_argument("--device", default="AMHV022706000322")
    p.add_argument("--adb", default="adb")
    p.add_argument("--package", default="com.wangzan101.mika.mod.a10")
    p.add_argument("--wait", type=int, default=35)
    p.add_argument("--cli", default="tools/mika/scripts/mika_cli.py")
    a = p.parse_args()
    goal = "调用 phone_share_text，把文本 hello 分享到微信 com.tencent.mm"
    run = mika(["task", "run", "--goal", goal], a.cli, a.device, a.adb, a.package)
    task = run["task_id"]
    deadline = time.time() + 90
    while time.time() < deadline:
        st = mika(["task", "status", task], a.cli, a.device, a.adb, a.package)
        if st.get("status") == "waiting_for_answer":
            print("question:", st.get("question"))
            break
        time.sleep(3)
    else:
        raise SystemExit("confirmation question not reached")
    time.sleep(a.wait)
    mika(["task", "answer", task, "--text", "允许一次"], a.cli, a.device, a.adb, a.package)
    time.sleep(8)
    post = mika(["task", "status", task], a.cli, a.device, a.adb, a.package)
    if post.get("status") == "waiting_for_answer":
        print("TTL_OK: confirmation expired and was not executed")
        return 0
    print("TTL_UNEXPECTED:", post.get("status"))
    return 1


if __name__ == "__main__":
    raise SystemExit(main())
