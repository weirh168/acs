#!/usr/bin/env python3
# SPDX-License-Identifier: Apache-2.0
"""ACS 随包脚本技能的功能冒烟（不进 APK，供开发/发版前手动或 CI 跑）。

每个带清单的技能都走一遍真实入口：
  construction-scheme   classify + new（生成 DOCX，自检 9/9）
  documents             extract_pdf（用临时 PDF 提取文字；需要 pypdf）
  fuyuntang-bazi        fuyuntang.py selftest
  mark-six-m23          selftest + fetch_2130.py --check（--network 时才联网）
  mark-six-zodiac       map / quota / audit / s4
  office-docx/pptx/xlsx write + read 往返
  sanliao-fengshui      list / shan / sanhe

随后对全部 23 个内置技能检查 SKILL.md/front matter、references 路径、风水图片同名说明与
00-index 收录（docs.skills）。

用法：
  python tools/skills_smoke.py [--network] [--py PYTHON]
退出码 0 表示全部通过；任何失败会打印输出尾部并以非 0 结束。
"""
import argparse
import json
import os
import re
import shutil
import subprocess
import sys
import tempfile

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SKILLS = os.path.join(ROOT, "core", "src", "main", "resources", "skills")
PY = sys.executable
RESULTS = []


def run(name, cwd, args, expect=0, check=None, timeout=180, env=None):
    e = os.environ.copy()
    e["PYTHONIOENCODING"] = "utf-8"
    e["PYTHONDONTWRITEBYTECODE"] = "1"
    if env:
        e.update(env)
    try:
        r = subprocess.run([PY] + args, cwd=cwd, capture_output=True, text=True,
                           encoding="utf-8", errors="replace", timeout=timeout, env=e)
        ok, why = (r.returncode == expect), "rc=%s" % r.returncode
        if ok and check:
            ok, why = check(r.stdout or "", r.stderr or "", r)
    except Exception as ex:  # noqa
        r, ok, why = None, False, "%s: %s" % (type(ex).__name__, ex)
    RESULTS.append((name, ok, why))
    print(("PASS " if ok else "FAIL ") + name + "  " + str(why))
    if not ok and r is not None:
        print("  out: " + (r.stdout or "")[-400:].replace("\n", " | "))
        print("  err: " + (r.stderr or "")[-400:].replace("\n", " | "))
    return r


def main():
    global PY
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument("--network", action="store_true", help="连 2130 API 跑 fetch_2130 --check")
    ap.add_argument("--py", default=sys.executable)
    args = ap.parse_args()
    PY = args.py
    tmp = tempfile.mkdtemp(prefix="acs-skills-smoke-")

    # construction-scheme
    cwd = os.path.join(SKILLS, "construction-scheme", "scripts")
    run("construction-scheme.classify", cwd,
        ["scheme.py", "classify", "--depth", "4.8", "--formwork", "6", "--lift-kn", "80", "--scaffold", "15"],
        check=lambda o, e, r: ("专项施工方案" in o, "classify"))
    proj = {
        "name": "测试道路硬化工程", "client": "测试建设单位", "contractor": "测试施工单位",
        "duration_days": 60,
        "segments": [{"name": "K0+000~K1+000", "type": "道路硬化", "length": 1000}],
        "norms": [
            {"code": "GB 50204-2015", "name": "混凝土结构工程施工质量验收规范"},
            {"code": "GB 50268-2008", "name": "给水排水管道工程施工及验收规范"},
            {"code": "JGJ 59-2011", "name": "建筑施工安全检查标准"},
            {"code": "GB 50194-2014", "name": "建设工程施工现场供用电安全规范"},
            {"code": "GB 50026-2020", "name": "工程测量标准"},
        ],
        "output_dir": os.path.join(tmp, "scheme-out"),
    }
    pp = os.path.join(tmp, "project.json")
    json.dump(proj, open(pp, "w", encoding="utf-8"), ensure_ascii=False)
    run("construction-scheme.new", cwd,
        ["scheme.py", "new", "--project", pp, "--type", "道路硬化", "--out", os.path.join(tmp, "scheme-out")],
        check=lambda o, e, r: (json.loads(o)["selfcheck"]["pass"], "9 条自检"))

    # fuyuntang-bazi
    run("fuyuntang-bazi.selftest", os.path.join(SKILLS, "fuyuntang-bazi"),
        ["scripts/fuyuntang.py", "selftest"],
        check=lambda o, e, r: (json.loads(o).get("引擎") == "ok", "引擎 ok"))

    # mark-six-m23
    cwd = os.path.join(SKILLS, "mark-six-m23")
    draws = os.path.join(SKILLS, "mark-six-m23", "data", "draws.json")
    run("mark-six-m23.selftest", cwd, ["scripts/selftest.py"],
        check=lambda o, e, r: ("0 失败" in o, "selftest"))
    # 报告生成：数据/输出都放临时目录，避免在技能目录里留下 qmx/
    mdir = os.path.join(tmp, "m23data")
    os.makedirs(mdir, exist_ok=True)
    shutil.copyfile(draws, os.path.join(mdir, "draws.json"))
    outp = os.path.join(tmp, "report.docx")
    run("mark-six-m23.m23report", cwd, ["scripts/m23report.py", "--last", "30", "--dir", mdir, "--out", outp],
        check=lambda o, e, r: (os.path.isfile(outp) and "待开奖" in o, "DOCX"))
    if args.network:
        run("mark-six-m23.fetch-check", cwd, ["scripts/fetch_2130.py", "--check"],
            check=lambda o, e, r: ("CHECK OK" in o or "NOOP" in o or "OK:" in o, "2130 API"))

    # mark-six-zodiac
    cwd = os.path.join(SKILLS, "mark-six-zodiac")
    for nm, cmd in [
        ("map", ["scripts/zodiac.py", "map"]),
        ("quota", ["scripts/zodiac.py", "quota", "--full", "鸡", "--empty", "马"]),
        ("audit", ["scripts/zodiac.py", "audit", "--codes", "1,2,3,4"]),
        ("s4", ["scripts/zodiac.py", "s4", "--draws", draws]),
    ]:
        run("mark-six-zodiac." + nm, cwd, cmd,
            check=lambda o, e, r: (json.loads(o).get("ok") is True, "ok"))

    # sanliao-fengshui
    cwd = os.path.join(SKILLS, "sanliao-fengshui")
    run("sanliao.list", cwd, ["scripts/sanliao.py", "list"])
    for deg in ("0", "187.5", "352.5"):
        run("sanliao.shan." + deg, cwd, ["scripts/sanliao.py", "shan", "--degree", deg],
            check=lambda o, e, r: ({"shan", "shuangkou", "sanhe_ju", "sanhui_ju"} <= set(json.loads(o)), "fields"))
    run("sanliao.sanhe", cwd, ["scripts/sanliao.py", "sanhe", "--shan", "子"],
        check=lambda o, e, r: (json.loads(o)["shan"] == "子", "ok"))

    # office *
    cwd = os.path.join(SKILLS, "office-docx")
    sp = os.path.join(tmp, "docx.json")
    op = os.path.join(tmp, "test.docx")
    json.dump({"blocks": [{"type": "h1", "text": "标题"}, {"type": "p", "text": "段落内容"},
                          {"type": "table", "header": ["A", "B"], "rows": [["1", "2"]]}]},
              open(sp, "w", encoding="utf-8"), ensure_ascii=False)
    run("office-docx.write", cwd, ["scripts/docx.py", "write", sp, op])
    run("office-docx.read", cwd, ["scripts/docx.py", "read", op],
        check=lambda o, e, r: ("段落内容" in json.dumps(json.loads(o), ensure_ascii=False), "roundtrip"))

    cwd = os.path.join(SKILLS, "office-pptx")
    sp = os.path.join(tmp, "pptx.json")
    op = os.path.join(tmp, "test.pptx")
    json.dump({"title": "演示", "slides": [{"title": "第一页", "bullets": ["要点1", "要点2"], "notes": "备注"}]},
              open(sp, "w", encoding="utf-8"), ensure_ascii=False)
    run("office-pptx.write", cwd, ["scripts/pptx.py", "write", sp, op])
    run("office-pptx.read", cwd, ["scripts/pptx.py", "read", op],
        check=lambda o, e, r: ("要点1" in o, "roundtrip"))

    cwd = os.path.join(SKILLS, "office-xlsx")
    sp = os.path.join(tmp, "xlsx.json")
    op = os.path.join(tmp, "test.xlsx")
    json.dump({"sheets": [{"name": "Sheet1", "rows": [["Name", "Score"], ["A", 1.5], ["B", 2]]}]},
              open(sp, "w", encoding="utf-8"), ensure_ascii=False)
    run("office-xlsx.write", cwd, ["scripts/xlsx.py", "write", sp, op])
    run("office-xlsx.read", cwd, ["scripts/xlsx.py", "read", op],
        check=lambda o, e, r: ("Score" in o and "1.5" in o, "roundtrip"))

    # documents (需要 pypdf；可选用 reportlab 造 PDF，没有就跳过该条)
    try:
        from reportlab.pdfgen import canvas
        pdf = os.path.join(tmp, "test.pdf")
        c = canvas.Canvas(pdf)
        c.drawString(72, 720, "Hello ACS PDF test 123")
        c.showPage()
        c.save()
        run("documents.extract_pdf", os.path.join(SKILLS, "documents"),
            ["scripts/extract_pdf.py", pdf],
            check=lambda o, e, r: ("Hello ACS PDF test 123" in o, "text"))
    except ImportError:
        print("SKIP documents.extract_pdf (未安装 reportlab；需要 pypdf 才能运行)")

    # skill docs：所有内置技能的 front matter、references 路径与图片索引
    doc_errors = []
    skills_dir = SKILLS
    skill_dirs = sorted(d for d in os.listdir(skills_dir) if os.path.isdir(os.path.join(skills_dir, d)))
    for d in skill_dirs:
        base = os.path.join(skills_dir, d)
        md = os.path.join(base, "SKILL.md")
        if not os.path.isfile(md):
            doc_errors.append(d + ": 缺 SKILL.md")
            continue
        text = open(md, encoding="utf-8").read()
        if not text.lstrip().startswith("---"):
            doc_errors.append(d + ": 缺 front matter")
        refs = set(re.findall(r"references/[A-Za-z0-9_./\-]+\.(?:md|jpg|png|json|txt)", text))
        for r in refs:
            if not os.path.exists(os.path.join(base, r)):
                doc_errors.append(d + ": 缺 " + r)
        img = os.path.join(base, "references", "img")
        if os.path.isdir(img) and os.path.isfile(os.path.join(img, "00-index.md")):
            idx = open(os.path.join(img, "00-index.md"), encoding="utf-8").read()
            for f in os.listdir(img):
                stem, ext = os.path.splitext(f)
                if ext.lower() in (".jpg", ".png", ".jpeg"):
                    if not os.path.isfile(os.path.join(img, stem + ".md")):
                        doc_errors.append(d + ": 图片缺同名说明 " + f)
                    if stem not in idx:
                        doc_errors.append(d + ": 图片未进 00-index " + stem)
    RESULTS.append(("docs.skills", not doc_errors, "23 个技能" if not doc_errors else doc_errors[:3]))
    print(("PASS " if not doc_errors else "FAIL ") + "docs.skills  " +
          ("23 个技能" if not doc_errors else str(doc_errors[:3])))

    failed = [n for n, ok, _ in RESULTS if not ok]
    print("\n%d 通过 / %d 失败" % (len(RESULTS) - len(failed), len(failed)))
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())
