#!/usr/bin/env python3
# SPDX-License-Identifier: Apache-2.0
# Usage: python3 scripts/m23report.py [--last 30] [--window 90] [--period P] [--out FILE] [--dir DIR]
# -*- coding: utf-8 -*-
"""小大 TOP5 五项对比报告（2026-12-25 起）

五项（W 默认 90）：
  1. 小数              —— 小码 1-24（24 码，固定）
  2. 小数∩TOP5         —— 小码 ∩ S4 前 5 肖覆盖的号码
  3. 小数12~24         —— 12 到 24 的号码（13 码，固定）
  4. 小数∩TOP5∩12~24   —— 上述两者交集
  5. 大数40~47         —— 40 到 47 的号码（8 码，固定）

输出：<数据目录>/report_W{W}小大TOP5_{PEND}期.docx + 控制台文本摘要（五项号码全部列出）。
数据口径与电脑版 build_smallbig_t5_report.py 同一版式；本脚本只做覆盖面与历史命中统计，不预测。
"""
import argparse
import os
import sys
sys.dont_write_bytecode = True  # 不在技能目录生成 __pycache__（会被打包并让知识索引校验失败）
from collections import Counter

sys.stdout.reconfigure(encoding="utf-8", errors="replace")
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import m23data as D_
import m23zodiac as ZP

try:
    from docx import Document
    from docx.shared import Pt, Cm, RGBColor
    from docx.enum.text import WD_ALIGN_PARAGRAPH, WD_COLOR_INDEX
    from docx.enum.section import WD_ORIENT
    from docx.oxml.ns import qn
    from docx.oxml import OxmlElement
except ImportError:
    sys.exit("缺少 python-docx，请先安装：pip install python-docx")

FONT = "微软雅黑"
GREEN = "00B050"
RED = "C00000"


def zs_of(n):
    return ZP.z(int(n))


def _writable_out_dir():
    """挑一个真能写进去的目录：手机上是 /workspace/qmx，其余用当前目录/qmx。"""
    cands = []
    if os.sep == "/":
        cands.append("/workspace/qmx")
    cands.append(os.path.join(os.getcwd(), "qmx"))
    cands.append(os.getcwd())
    for d in cands:
        if os.path.abspath(d) == os.path.abspath(DDIR):
            continue
        try:
            os.makedirs(d, exist_ok=True)
            probe = os.path.join(d, ".probe_write")
            open(probe, "w").close()
            os.remove(probe)
            return d
        except OSError:
            continue
    return os.getcwd()


_ap = argparse.ArgumentParser(description="W90 小大 TOP5 五项对比报告生成器")
_ap.add_argument("--last", type=int, default=30, help="逐期明细期数（默认 30）")
_ap.add_argument("--window", type=int, default=90, help="窗口（默认 90）")
_ap.add_argument("--top-k", type=int, default=5, help=argparse.SUPPRESS)  # 兼容旧调用，不再参与计算
_ap.add_argument("--period", default=None, help="指定待开奖期号，默认=最新已开+1")
_ap.add_argument("--out", default=None, help="输出 docx 路径")
_ap.add_argument("--dir", default=None, help="数据目录（默认同出号：/workspace/qmx 优先）")
_a = _ap.parse_args()

DDIR = _a.dir or D_.base_dir()
_rows = D_.load(DDIR)
if not _rows:
    sys.exit("没有开奖数据（%s/draws.json 也没有随包快照），无法生成报告" % DDIR)

draws = {}
for r in _rows:
    issue = str(r["issue"])
    draws[issue] = {
        "date": str(r.get("date", "")),
        "regular": [int(x) for x in r["regular"]],
        "special": int(r["special"]),
    }
ks = sorted(draws, key=int)

if len(ks) < _a.window:
    sys.exit("数据不足：只有 %d 期，不足 %d 期窗口，无法计算热榜" % (len(ks), _a.window))
if _a.last <= 0:
    _a.last = len(ks)

SMALL = set(range(1, 25))
BIG = set(range(25, 50))
ITEMS = ["小数", "小数∩TOP5", "小数12~24", "小数∩TOP5∩12~24", "大数40~47"]
DESC = {
    "小数": "小码 1-24（24 码，固定）",
    "小数∩TOP5": "小码 ∩ S4前5肖 覆盖的号码",
    "小数12~24": "12 到 24 的号码（13 码，固定）",
    "小数∩TOP5∩12~24": "小码∩S4前5肖 ∩ 12-24 的号码",
    "大数40~47": "40 到 47 的号码（8 码，固定）",
}
ICOL = {"小数": "FFF9E6", "小数∩TOP5": "FFF2CC", "小数12~24": "FDE9D9",
        "小数∩TOP5∩12~24": "FFF0CC", "大数40~47": "E2EFDA"}
CMBG = {"小∩top5": "A9D08E", "仅小": "E8F5E9", "大∩top5": "DDEBF7", "仅大": "EAF1F8"}


# ---------- 数据与集合 ----------
class Engine:
    def __init__(self, draws, window=90):
        self.d = draws
        self.ks = sorted(draws, key=int)
        self.W = window
        self._hc = {}
        self._zo = {}

    def prior(self, period):
        return [q for q in self.ks if int(q) < int(period)]

    def hot_cold(self, period):
        """返回 (热榜23集合, 冷榜26集合)；只用 period 之前的数据（严格无前视）"""
        if period in self._hc:
            return self._hc[period]
        prior = self.prior(period)
        if len(prior) < self.W:
            r = (None, None)
        else:
            c = Counter()
            for q in prior[-self.W:]:
                for x in self.d[q]["regular"]:
                    c[int(x)] += 1
                c[int(self.d[q]["special"])] += 1
            order = sorted(range(1, 50), key=lambda n: (-c.get(n, 0), n))
            r = (set(order[:23]), set(order[23:]))
        self._hc[period] = r
        return r

    def s4_order(self, period):
        """S4 生肖得分降序列表（m23zodiac.s4_score 需要行数组 regular）"""
        if period in self._zo:
            return self._zo[period]
        prior = self.prior(period)
        s4rows = [{"issue": q, "regular": [int(x) for x in self.d[q]["regular"]],
                   "special": int(self.d[q]["special"])} for q in prior]
        sc = ZP.s4_score(s4rows, list(range(len(s4rows))))
        r = [s for s, _ in sorted(sc.items(), key=lambda x: -x[1])]
        self._zo[period] = r
        return r

    def sets(self, period):
        o = self.s4_order(period)
        t5 = set(x for s in o[:5] for x in ZP.ZNUMS[s])
        b3 = set(x for s in o[-3:] for x in ZP.ZNUMS[s])
        small = SMALL
        return {
            "小数": set(small),
            "小数∩TOP5": small & t5,
            "大数∩TOP5": BIG & t5,   # 仅用于命中组合归类，不是对比项
            "小数12~24": set(range(12, 25)),
            "小数∩TOP5∩12~24": (small & t5) & set(range(12, 25)),
            "大数40~47": set(range(40, 48)),
            "top5肖": o[:5],
            "倒3肖": o[-3:],
            "top5码": t5,
            "倒3码": b3,
        }


# ---------- docx 小工具 ----------
def sf(run, size=9, bold=False, color=None):
    run.font.size = Pt(size)
    run.font.bold = bold
    run.font.name = FONT
    run._element.rPr.rFonts.set(qn("w:eastAsia"), FONT)
    if color:
        run.font.color.rgb = RGBColor.from_string(color)


def shade(cell, hexcolor):
    tcPr = cell._tc.get_or_add_tcPr()
    s = OxmlElement("w:shd")
    s.set(qn("w:val"), "clear")
    s.set(qn("w:color"), "auto")
    s.set(qn("w:fill"), hexcolor)
    tcPr.append(s)


def fixed(tb, widths):
    tb.autofit = False
    lay = OxmlElement("w:tblLayout")
    lay.set(qn("w:type"), "fixed")
    tb._tbl.tblPr.append(lay)
    for i, w in enumerate(widths):
        tb.columns[i].width = w
        for r in tb.rows:
            r.cells[i].width = w


def nosplit(tb, header_rows=1):
    for i, r in enumerate(tb.rows):
        trPr = r._tr.get_or_add_trPr()
        trPr.append(OxmlElement("w:cantSplit"))
        if i < header_rows:
            trPr.append(OxmlElement("w:tblHeader"))


def hdr_row(tb, names, size=8.0, bg="1F3864", green_cols=()):
    for i, name in enumerate(names):
        c = tb.rows[0].cells[i]
        p = c.paragraphs[0]
        p.alignment = WD_ALIGN_PARAGRAPH.CENTER
        sf(p.add_run(name), size, True, "FFFFFF")
        shade(c, GREEN if i in green_cols else bg)


def stats(eng, periods, item):
    hit = n = net = total_codes = 0
    for p in periods:
        S = eng.sets(p)[item]
        if S is None:
            continue
        sp = int(eng.d[p]["special"])
        stake = len(S) * 10
        n += 1
        total_codes += len(S)
        if sp in S:
            hit += 1
            net += 470 - stake
        else:
            net -= stake
    if n == 0:
        return (0, 0, 0, 0.0, 0.0, 0.0)
    avg = total_codes / n
    p0 = avg / 49
    z = (hit - n * p0) / (n * p0 * (1 - p0)) ** 0.5
    return (hit, n, net, avg, p0, z)


def build(args):
    eng = Engine(draws, window=args.window)
    pend = args.period or str(int(ks[-1]) + 1)
    if not str(pend).isdigit():
        sys.exit("期号必须是纯数字：%s" % pend)
    detail_periods = ks[-args.last:] if args.last <= len(ks) else ks
    if not detail_periods:
        sys.exit("没有可用的逐期明细期数")

    # 待开奖期必须能算出 S4
    try:
        Sp = eng.sets(pend)
    except Exception as e:
        sys.exit("数据不足：无法计算 %s 期的集合：%s" % (pend, e))

    full_periods = ks[180:] if len(ks) > 180 else ks
    summ = {}
    for scope, periods in (("30", detail_periods), ("full", full_periods)):
        for it in ITEMS:
            summ[(scope, it)] = stats(eng, periods, it)

    rows = []
    for p in detail_periods:
        S = eng.sets(p)
        sp = int(draws[p]["special"])
        if sp in S["小数∩TOP5"]:
            combo = "小∩top5"
        elif sp in SMALL:
            combo = "仅小"
        elif sp in S["大数∩TOP5"]:
            combo = "大∩top5"
        else:
            combo = "仅大"
        rows.append(dict(p=p, date=draws[p]["date"], sp=sp, zs=zs_of(sp), S=S, combo=combo))

    n = len(rows)
    combo = Counter(r["combo"] for r in rows)

    # ---------- 生成 docx ----------
    doc = Document()
    sec = doc.sections[0]
    sec.orientation = WD_ORIENT.LANDSCAPE
    sec.page_width, sec.page_height = Cm(29.7), Cm(21.0)
    for m in ("left_margin", "right_margin", "top_margin", "bottom_margin"):
        setattr(sec, m, Cm(1.0))
    st = doc.styles["Normal"]
    st.font.name = FONT
    st.font.size = Pt(9)
    st.element.rPr.rFonts.set(qn("w:eastAsia"), FONT)

    t = doc.add_paragraph()
    t.alignment = WD_ALIGN_PARAGRAPH.CENTER
    sf(t.add_run("小/大 · TOP5 对比 · 待开奖 %s 期" % pend), 16, True, "1F3864")
    s = doc.add_paragraph()
    s.alignment = WD_ALIGN_PARAGRAPH.CENTER
    from datetime import datetime
    sf(s.add_run("明细 %s → %s（%d 期）　S4 前5肖 · 赔付 47 倍　生成于 %s" % (
        detail_periods[0], detail_periods[-1], n, datetime.now().strftime("%Y-%m-%d %H:%M"))),
       8.5, False, "595959")

    def title(txt, sb=8, pb=False):
        p = doc.add_paragraph()
        p.paragraph_format.space_before = Pt(sb)
        p.paragraph_format.space_after = Pt(2)
        p.paragraph_format.keep_with_next = True
        if pb:
            p.paragraph_format.page_break_before = True
        sf(p.add_run(txt), 12.5, True, "1F3864")

    # 一、汇总
    title("一、汇总（明细 %d 期 + 全样本 %d 期）" % (
        n, summ[("full", ITEMS[0])][1]))
    names = ["项目", "说明", "均码数", "单期投入", "%d期命中" % n, "%d期命中率" % n,
             "%d期净额" % n, "全样本命中率", "全样本 z", "全样本净额"]
    ws = [Cm(2.1), Cm(4.9), Cm(1.55), Cm(1.85), Cm(1.9), Cm(2.1), Cm(2.0), Cm(2.3), Cm(1.8), Cm(2.1)]
    tb = doc.add_table(rows=1, cols=len(names))
    tb.style = "Table Grid"
    fixed(tb, ws)
    hdr_row(tb, names, 7.5)
    for it in ITEMS:
        h, m_, net, avg, p0, zz = summ[("30", it)]
        hf, mf, netf, _, _, zzf = summ[("full", it)]
        cells = tb.add_row().cells
        for j in range(len(names)):
            cells[j].width = ws[j]
        vals = [it, DESC[it], "%.1f" % avg, "¥%.0f" % (avg * 10), "%d/%d" % (h, m_),
                "%.1f%%" % (h / m_ * 100) if m_ else "-", "{:+,d}".format(net),
                "%.1f%%" % (hf / mf * 100) if mf else "-",
                "%+.2f" % zzf, "{:+,d}".format(netf)]
        for j, v in enumerate(vals):
            pp = cells[j].paragraphs[0]
            pp.alignment = WD_ALIGN_PARAGRAPH.LEFT if j in (0, 1) else WD_ALIGN_PARAGRAPH.CENTER
            col = RED if j == 9 else None
            sf(pp.add_run(str(v)), 9, j in (2, 5), col)
        shade(cells[0], ICOL[it])
    nosplit(tb)

    # 二、当期
    title("二、待开奖（%s）五项号码" % pend)
    names2 = ["项目", "号码", "码数", "单期投入"]
    ws2 = [Cm(3.8), Cm(19.4), Cm(2.1), Cm(2.7)]
    tb = doc.add_table(rows=1, cols=4)
    tb.style = "Table Grid"
    fixed(tb, ws2)
    hdr_row(tb, names2, 9)
    for it in ITEMS:
        nums = sorted(Sp[it])
        cells = tb.add_row().cells
        for j in range(4):
            cells[j].width = ws2[j]
        pp = cells[0].paragraphs[0]
        pp.alignment = WD_ALIGN_PARAGRAPH.LEFT
        sf(pp.add_run(it), 10, True, None)
        shade(cells[0], ICOL[it])
        q = cells[1].paragraphs[0]
        q.alignment = WD_ALIGN_PARAGRAPH.LEFT
        for j, num in enumerate(nums):
            if j and j % 22 == 0:
                q.add_run().add_break()
            elif j:
                sf(q.add_run(" "), 9)
            sf(q.add_run("%02d" % num), 9 if len(nums) > 10 else 10, True, None)
        for j, v in enumerate((str(len(nums)), "¥%d" % (len(nums) * 10))):
            q = cells[2 + j].paragraphs[0]
            q.alignment = WD_ALIGN_PARAGRAPH.CENTER
            sf(q.add_run(v), 10, False, None)
    nosplit(tb)

    p = doc.add_paragraph()
    p.paragraph_format.space_before = Pt(3)
    p.paragraph_format.space_after = Pt(0)
    sf(p.add_run(
        "S4 top5：%s　｜　S4 倒3（最低3肖）：%s" % (
            "/".join(Sp["top5肖"]), "/".join(Sp["倒3肖"]))),
       9, False, "595959")

    # 三、逐期明细
    title("三、逐期明细（%d 期 + 今晚待开奖 %s）" % (n, pend), pb=True)
    names3 = ["期号", "日期", "特肖", "小数(1-24)", "小数∩TOP5", "小数12~24",
              "小数∩TOP5∩12~24", "大数40~47", "命中组合"]
    ws3 = [Cm(1.15), Cm(1.25), Cm(0.75), Cm(4.40), Cm(3.20), Cm(3.20), Cm(3.20), Cm(3.20), Cm(1.85)]
    tb = doc.add_table(rows=1, cols=9)
    tb.style = "Table Grid"
    fixed(tb, ws3)
    hdr_row(tb, names3, 7.0)
    for r in rows:
        cells = tb.add_row().cells
        for j in range(9):
            cells[j].width = ws3[j]
        pp = cells[0].paragraphs[0]
        pp.alignment = WD_ALIGN_PARAGRAPH.LEFT
        sf(pp.add_run(r["p"]), 7.5)
        pp = cells[1].paragraphs[0]
        pp.alignment = WD_ALIGN_PARAGRAPH.CENTER
        sf(pp.add_run(str(r["date"])[5:]), 7.5)
        pp = cells[2].paragraphs[0]
        pp.alignment = WD_ALIGN_PARAGRAPH.CENTER
        sf(pp.add_run("%02d%s" % (r["sp"], r["zs"])), 7.5, True,
           RED if r["sp"] <= 24 else GREEN)
        spec = (("小数", 14, 5.5, 3),
                ("小数∩TOP5", 10, 6.5, 4), ("小数12~24", 13, 6.5, 5),
                ("小数∩TOP5∩12~24", 8, 6.5, 6), ("大数40~47", 8, 6.5, 7))
        for key, per, fs, col in spec:
            nums = sorted(r["S"][key])
            q = cells[col].paragraphs[0]
            q.alignment = WD_ALIGN_PARAGRAPH.LEFT
            for j, num in enumerate(nums):
                if j and j % per == 0:
                    q.add_run().add_break()
                elif j:
                    sf(q.add_run(" "), fs)
                hit = num == r["sp"]
                run = q.add_run("%02d" % num)
                if hit:
                    sf(run, fs, True, RED if num <= 24 else GREEN)
                    run.font.highlight_color = WD_COLOR_INDEX.YELLOW
                else:
                    sf(run, fs, False, "333333")
        q = cells[8].paragraphs[0]
        q.alignment = WD_ALIGN_PARAGRAPH.CENTER
        sf(q.add_run(r["combo"]), 7.5, True, None)
        shade(cells[8], CMBG[r["combo"]])

    # 今晚待开奖期也放进对比表（只列号码，不判命中）
    cells = tb.add_row().cells
    for j in range(9):
        cells[j].width = ws3[j]
    pp = cells[0].paragraphs[0]
    pp.alignment = WD_ALIGN_PARAGRAPH.LEFT
    sf(pp.add_run(str(pend)), 7.5, True, "1F4E79")
    pp = cells[1].paragraphs[0]
    pp.alignment = WD_ALIGN_PARAGRAPH.CENTER
    sf(pp.add_run("今晚"), 7.5, True, "1F4E79")
    pp = cells[2].paragraphs[0]
    pp.alignment = WD_ALIGN_PARAGRAPH.CENTER
    sf(pp.add_run("待开"), 7.5, True, "1F4E79")
    for key, per, fs, col in (("小数", 14, 5.5, 3),
                              ("小数∩TOP5", 10, 6.5, 4), ("小数12~24", 13, 6.5, 5),
                              ("小数∩TOP5∩12~24", 8, 6.5, 6), ("大数40~47", 8, 6.5, 7)):
        nums = sorted(Sp[key])
        q = cells[col].paragraphs[0]
        q.alignment = WD_ALIGN_PARAGRAPH.LEFT
        for j, num in enumerate(nums):
            if j and j % per == 0:
                q.add_run().add_break()
            elif j:
                sf(q.add_run(" "), fs)
            sf(q.add_run("%02d" % num), fs, True, RED if num <= 24 else GREEN)
    q = cells[8].paragraphs[0]
    q.alignment = WD_ALIGN_PARAGRAPH.CENTER
    sf(q.add_run("待开奖"), 7.5, True, "1F4E79")
    for j in range(9):
        shade(cells[j], "EAF1F8")
    nosplit(tb)

    p = doc.add_paragraph()
    p.paragraph_format.space_before = Pt(3)
    p.paragraph_format.space_after = Pt(0)
    sf(p.add_run(
        "末行蓝底 = 今晚待开奖期。小数 = 1-24 全部；小数∩TOP5 = 小码与 S4 前5肖号码的交集；"
        "小数12~24 = 小码中 12 到 24 的号码；小数∩TOP5∩12~24 = 上述两者的交集；"
        "大数40~47 = 40 到 47 的号码。命中组合四类：小∩top5 / 仅小 / 大∩top5 / 仅大。"),
        8, False, "595959")

    # 四、命中组合分布
    title("四、命中组合分布")
    tb = doc.add_table(rows=1, cols=3)
    tb.style = "Table Grid"
    fixed(tb, [Cm(4.4), Cm(3.2), Cm(3.2)])
    hdr_row(tb, ["组合", "期数", "占比"], 9)
    for k in ("小∩top5", "仅小", "大∩top5", "仅大"):
        v = combo.get(k, 0)
        cells = tb.add_row().cells
        for j in range(3):
            cells[j].width = [Cm(4.4), Cm(3.2), Cm(3.2)][j]
        for j, val in enumerate((k, str(v), "%.1f%%" % (v / n * 100))):
            pp = cells[j].paragraphs[0]
            pp.alignment = WD_ALIGN_PARAGRAPH.LEFT if j == 0 else WD_ALIGN_PARAGRAPH.CENTER
            sf(pp.add_run(val), 9.5, j in (0, 1), None)
        shade(cells[0], CMBG[k])
    nosplit(tb)

    # 五、结论
    title("五、结论", sb=4)

    def fg(it):
        h, m_, _, _, _, zz = summ[("full", it)]
        return "%d/%d（%.1f%%）" % (h, m_, (h / m_ * 100) if m_ else 0)

    bullets = []
    for it in ITEMS:
        h30 = summ[("30", it)][0]
        bullets.append("%s：%d 期 %d/%d（%.1f%%），全样本 %s（z=%+.2f）。" % (
            it, n, h30, n, h30 / n * 100, fg(it), summ[("full", it)][5]))
    bullets += [
        "小数 = 1-24 全码；小数∩TOP5 = 小码中属于 S4 前5肖的号码。",
        "命中组合：小∩top5 %d、仅小 %d、大∩top5 %d、仅大 %d。" % (
            combo.get("小∩top5", 0), combo.get("仅小", 0),
            combo.get("大∩top5", 0), combo.get("仅大", 0)),
        "五项 Edge 全部恒为 −4.08%；命中率差异只反映覆盖面大小。",
    ]
    for b in bullets:
        p = doc.add_paragraph(style="List Bullet")
        p.paragraph_format.space_before = Pt(0)
        p.paragraph_format.space_after = Pt(0)
        p.paragraph_format.line_spacing = 1.0
        sf(p.add_run(b), 9, False, "333333")

    p = doc.add_paragraph()
    p.paragraph_format.space_before = Pt(4)
    p.paragraph_format.space_after = Pt(0)
    sf(p.add_run(
        "说明：S4 固定口径（前5肖），逐期只用该期之前的数据计算，严格无前视。W=%d。"
        "任一档 Edge 恒为 −4.08%%。" % args.window),
        8.5, False, RED)

    out = args.out or os.path.join(_writable_out_dir(),
                                   "report_W%d小大TOP5_%s期.docx" % (args.window, pend))
    os.makedirs(os.path.dirname(out), exist_ok=True)
    doc.save(out)

    # ---------- 文本摘要（任务正文直接引用；五项号码全部逐个数列出来） ----------
    print("=" * 66)
    print("小/大 · TOP5 对比 · 待开奖 %s 期（明细 %s→%s，%d 期）" % (
        pend, detail_periods[0], detail_periods[-1], n))
    print("=" * 66)
    for it in ITEMS:
        nums = sorted(Sp[it])
        print("\n【%s】（%d 码 / ¥%d）" % (it, len(nums), len(nums) * 10))
        print("  " + " ".join("%02d" % x for x in nums))
    print("\nS4 top5 肖：%s　|　S4 倒3 肖：%s" % (
        "/".join(Sp["top5肖"]), "/".join(Sp["倒3肖"])))
    print("\n--- 历史表现 ---")
    for it in ITEMS:
        h, m_, net, avg, p0, zz = summ[("30", it)]
        hf, mf, netf, _, _, zzf = summ[("full", it)]
        print("  %-14s %d期 %2d/%d %5.1f%% 净%+8d | 全样本 %3d/%d %5.1f%% z%+.2f 净%+9d" % (
            it, n, h, m_, h / m_ * 100 if m_ else 0, net,
            hf, mf, hf / mf * 100 if mf else 0, zzf, netf))
    print("\n  组合分布: %s" % dict(combo))
    print("\nDOCX: %s" % out)
    print("已生成：%s" % out)
    print("提醒：任一档 Edge 恒为 −4.08%，命中率差异只反映覆盖面大小。")
    return out


def main():
    build(_a)


if __name__ == "__main__":
    main()
