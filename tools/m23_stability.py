# -*- coding: utf-8 -*-
"""新澳六合23码技能 · 稳定性矩阵（开发用，不进 APK）。

对每个脚本跑一组正常/边界/异常输入，只判断：退出码合理、输出是 JSON、关键字段在。
"""
import json, os, shutil, subprocess, sys, tempfile

PY = r"E:\Python311\python.exe"
SK = r"E:\hermes-data\workspace\acs-src\core\src\main\resources\skills\mark-six-m23\scripts"
DATA = r"E:\hermes-data\workspace\acs-tmp2"
rows, bad = [], []

def run(script, args, cwd=None, expect_json=True, want_ok=True):
    cmd = [PY, os.path.join(SK, script)] + args
    env = dict(os.environ, PYTHONIOENCODING="utf-8", PYTHONDONTWRITEBYTECODE="1")
    r = subprocess.run(cmd, capture_output=True, text=True, encoding="utf-8",
                       errors="replace", cwd=cwd, env=env, timeout=300)
    tag = "%s %s" % (script, " ".join(args) or "(无参数)")
    problem = None
    if want_ok and r.returncode != 0:
        problem = "退出码 %d: %s" % (r.returncode, (r.stderr or r.stdout).strip()[-160:])
    if expect_json and r.returncode == 0:
        try:
            blob = r.stdout.strip()
            # 允许前面有非 JSON 行（比如报表的号码块）
            start = blob.find("{")
            json.loads(blob[start:])
        except Exception as e:
            problem = "输出不是 JSON: %s" % str(e)[:80]
    rows.append((tag, "PASS" if not problem else "FAIL", problem or ""))
    if problem:
        bad.append(tag + " → " + problem)
    return r

empty = tempfile.mkdtemp(prefix="m23empty-")
os.makedirs(os.path.join(empty, "qmx"), exist_ok=True)

# --- A. 正常流程 ---
run("m23.py", ["pick", "--period", "2026340", "--dir", DATA])
run("m23.py", ["pick", "--dir", DATA, "--rule", "frozen"])
run("m23.py", ["bill", "--period", "2026340", "--dir", DATA])
run("m23.py", ["stats", "--dir", DATA])
run("m23data.py", ["status", "--dir", DATA])
run("m23data.py", ["combo", "--k", "23", "--dir", DATA])
run("m23zodiac.py", ["map", "--period", "2026340", "--dir", DATA])
run("m23zodiac.py", ["audit", "--period", "2026340", "--dir", DATA])
run("m23zodiac.py", ["s4", "--period", "2026340", "--dir", DATA])
run("m23zodiac.py", ["cover", "--top3", "兔,虎,鸡", "--period", "2026340", "--dir", DATA])
run("m23zodiac.py", ["guard", "--text", "帮我换几个号加仓", "--period", "2026340", "--dir", DATA])
run("m23verify.py", ["--last", "30", "--dir", DATA])
run("m23verify.py", ["--last", "5", "--dir", DATA])

# --- B. 无数据/只有快照 ---
run("m23.py", ["pick", "--period", "2026340", "--dir", empty], expect_json=True)
run("m23data.py", ["combo", "--dir", empty])
run("m23verify.py", ["--last", "10", "--dir", empty])

# --- C. 异常输入：应该干净报错，不该崩栈 ---
for args, name in [(["--last", "0"], "verify --last 0"),
                   (["--last", "99999"], "verify --last 99999")]:
    r = subprocess.run([PY, os.path.join(SK, "m23verify.py")] + args + ["--dir", DATA],
                       capture_output=True, text=True, encoding="utf-8", errors="replace", timeout=300)
    ok = r.returncode in (0, 1, 2) and "Traceback" not in (r.stderr or "")
    rows.append(("边界 " + name, "PASS" if ok else "FAIL",
                 "" if ok else (r.stderr or "")[-140:]))
r = subprocess.run([PY, os.path.join(SK, "m23.py"), "pick", "--period", "abc", "--dir", DATA],
                   capture_output=True, text=True, encoding="utf-8", errors="replace", timeout=300)
ok = "Traceback" not in (r.stderr or "")
rows.append(("异常 pick --period abc", "PASS" if ok else "FAIL", "" if ok else (r.stderr or "")[-140:]))

# --- D. 报表：默认路径必须可写、必须打出五组号码 ---
cwd = tempfile.mkdtemp(prefix="m23rep-")
r = subprocess.run([PY, os.path.join(SK, "m23report.py"), "--last", "30", "--top-k", "5"],
                   capture_output=True, text=True, encoding="utf-8", errors="replace", cwd=cwd, timeout=600)
need = ["小/大 · TOP5 对比", "小数", "小数∩TOP5", "小数12~24", "小数∩TOP5∩12~24", "大数40~47", "S4 top5", "已生成"]
missing = [k for k in need if k not in r.stdout]
ok = r.returncode == 0 and not missing
rows.append(("报表 默认输出+五组号码", "PASS" if ok else "FAIL",
             "" if ok else ("缺 " + ",".join(missing) or (r.stderr or "")[-140:])))
import re as _re
_m = _re.search(r"已生成：(\S.*\.docx)", r.stdout)
_out = _m.group(1).strip() if _m else ""
made = []
if _out:
    _full = _out if os.path.isabs(_out) else os.path.join(cwd, _out)
    if os.path.exists(_full):
        made = [_full]
rows.append(("报表 docx 落盘", "PASS" if made else "FAIL", "" if made else "没生成文件"))
if made:
    from docx import Document
    d = Document(made[0])
    rows.append(("报表 结构 4 表/段落", "PASS" if len(d.tables) == 4 else "FAIL",
                 "" if len(d.tables) == 4 else "表数 %d" % len(d.tables)))

# --- E. 自检 ---
r = subprocess.run([PY, os.path.join(SK, "selftest.py"), "--dir", DATA],
                   capture_output=True, text=True, encoding="utf-8", errors="replace", timeout=900)
ok = r.returncode == 0 and "0 失败" in r.stdout
rows.append(("selftest 45 项", "PASS" if ok else "FAIL", "" if ok else r.stdout[-160:]))

print("%-42s %-5s %s" % ("场景", "结果", "说明"))
print("-" * 78)
for tag, st, why in rows:
    print("%-42s %-5s %s" % (tag[:42], st, why[:70]))
print("-" * 78)
print("合计 %d 项，失败 %d 项" % (len(rows), len(bad)))
for b in bad:
    print("  · " + b)
shutil.rmtree(empty, ignore_errors=True)
shutil.rmtree(cwd, ignore_errors=True)
sys.exit(1 if bad else 0)