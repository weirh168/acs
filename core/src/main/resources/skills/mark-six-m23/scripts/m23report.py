# SPDX-License-Identifier: Apache-2.0
# Usage: python3 scripts/m23report.py [--last N] [--top-k N] [--dir DIR] [--out FILE]
# -*- coding: utf-8 -*-
"""导出「热榜TOP23 × S4 top-k 交集」对比表为彩色 DOCX。

配色逻辑（一眼看出命中）：
  · 热榜TOP23 单元格里，特码加粗标红
  · 交集号码 单元格里，特码黄底加粗标红
  · 结果列：热榜中 = 绿底；热榜未 = 浅红底
  · 行底色：交集命中 ★ 整行淡黄；否则隔行浅灰
"""
import sys, io, json, os, math
from datetime import date
sys.stdout.reconfigure(encoding="utf-8", errors="replace")
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import m23data as D_
import m23zodiac as ZP

from docx import Document
from docx.shared import Pt, Cm, RGBColor
from docx.enum.text import WD_ALIGN_PARAGRAPH
from docx.enum.table import WD_ALIGN_VERTICAL
from docx.enum.section import WD_ORIENT
from docx.enum.text import WD_COLOR_INDEX
from docx.oxml.ns import qn
from docx.oxml import OxmlElement

import argparse
_ap = argparse.ArgumentParser()
_ap.add_argument("--last", type=int, default=30)
_ap.add_argument("--top-k", type=int, default=5)
_ap.add_argument("--out", default=None)
_ap.add_argument("--dir", default=None)
_ap.add_argument("--period", default=None, help="目标期号（待开奖那期）")
_a = _ap.parse_args()

DDIR = _a.dir or D_.base_dir()
def _writable_out_dir():
    """挑一个真能写进去的目录：手机上是 /workspace/qmx，其余用当前目录/qmx。

    判据不是「目录存在」，而是「能建目录且能写探针文件」——避免在 Windows 上
    因为 C:\workspace 存在而写到盘根，也避免写进只读的技能目录。
    """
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


OUT = _a.out or os.path.join(_writable_out_dir(),
                             "report_%s_S4top%d_对比.docx" % ((_a.period or "next"), _a.top_k))
TOPK = _a.top_k
_rows = D_.load(DDIR)
draws = {str(r["issue"]): {"date": r.get("date"), "reg": r["regular"], "special": r["special"]}
         for r in _rows}
ks = sorted(draws, key=int)
if not _a.out and "_next_" in OUT:
    OUT = OUT.replace("_next_", str(int(ks[-1]) + 1))   # 不传 --period 就用「下一期」
z, ZNUMS = ZP.z, ZP.ZNUMS
tail = ks[-_a.last:]

FONT = "微软雅黑"



def _s4_topk(draws, period, k=3):
    """S4 前 k 个肖：返回 (topk, scores_ordered, asof, err)。

    m23zodiac.s4_score 吃「行数组 + 下标」；这里只用目标期之前的行（无前视）。
    """
    asof = [q for q in ks_sorted(draws) if int(q) < int(period)]
    if len(asof) < 120:
        return None, None, asof, "S4 需要 ≥120 期历史，当前 %d 期" % len(asof)
    rows = [{"issue": q,
             "regular": [int(x) for x in draws[q]["reg"]],
             "special": int(draws[q]["special"])} for q in asof]
    score = ZP.s4_score(rows, list(range(len(rows))))
    order = sorted(score.items(), key=lambda x: -x[1])
    return [s for s, _ in order[:k]], order, asof, None


def _s4_top3(draws, period):
    return _s4_topk(draws, period, 3)


def ks_sorted(draws):
    return sorted(draws, key=int)


def _s4_fill(draws, period, codes, cnt, win):
    """用 S4 top3 补生肖覆盖：缺肖补该肖最热码、砍集合内最冷码。"""
    top3, _sc, _a, err = _s4_top3(draws, period)
    if err or not top3:
        return set(codes), []
    cur = set(codes)
    used_drop = set()
    filled = []
    for s in top3:
        if any(x in cur for x in ZNUMS[s]):
            continue
        pool = [n for n in ZNUMS[s] if n not in cur]
        cands = [n for n in cur if n not in used_drop]
        if not pool or not cands:
            continue
        add_c = max(pool, key=lambda n: (cnt[n], -n))
        drop_c = min(cands, key=lambda n: (cnt[n], n))
        used_drop.add(drop_c)
        cur.discard(drop_c)
        cur.add(add_c)
        filled.append({"zodiac": s, "add": add_c, "drop": drop_c})
    return cur, filled


def _hot_from(draws, periods, window):
    """只从给定期号列表里算热度排名（严格无前视）。"""
    win = periods[-window:] if window else periods
    cnt = {n: 0 for n in range(1, 50)}
    for p in win:
        v = draws[p]
        for n in [int(x) for x in v["reg"]]:
            cnt[n] += 1
        cnt[int(v["special"])] += 1
    order = sorted(range(1, 50), key=lambda n: (-cnt[n], n))
    return cnt, order, win
def keep_next(par):
    par.paragraph_format.keep_with_next = True
    return par


def _row_keep(row, header=False):
    trPr = row._tr.get_or_add_trPr()
    trPr.append(OxmlElement("w:cantSplit"))
    if header:
        trPr.append(OxmlElement("w:tblHeader"))


def set_font(run, size=9, bold=False, color=None, font=FONT):
    run.font.size = Pt(size)
    run.font.bold = bold
    run.font.name = font
    run._element.rPr.rFonts.set(qn("w:eastAsia"), font)
    if color:
        run.font.color.rgb = RGBColor.from_string(color)


def shade(cell, hex_color):
    tcPr = cell._tc.get_or_add_tcPr()
    shd = OxmlElement("w:shd")
    shd.set(qn("w:val"), "clear")
    shd.set(qn("w:color"), "auto")
    shd.set(qn("w:fill"), hex_color)
    tcPr.append(shd)


def hot23(p, W=120):
    prior = [q for q in ks if int(q) < int(p)]
    win = prior[-W:]
    c = {n: 0 for n in range(1, 50)}
    for q in win:
        for x in [int(y) for y in draws[q]["reg"]]:
            c[x] += 1
        c[int(draws[q]["special"])] += 1
    return sorted(sorted(range(1, 50), key=lambda n: (-c[n], n))[:23])


def _cold26(p, W=120):
    """冷榜 26 码：窗口内出现次数最少的 26 个（与热榜 23 无重叠，合起来铺满 49）"""
    prior_ = [q for q in ks if int(q) < int(p)]
    win_ = prior_[-W:]
    c_ = {nn: 0 for nn in range(1, 50)}
    for q in win_:
        for x in draws[q]["reg"]:
            c_[int(x)] += 1
        c_[int(draws[q]["special"])] += 1
    _ord = sorted(range(1, 50), key=lambda nn: (-c_[nn], nn))
    return set(_ord[-26:])   # 与热榜同排序取尾部，保证与 hot23 不相交、合起来 49 码

    return None

rows = []
for p in tail:
    asof = [q for q in ks if int(q) < int(p)]
    # 电脑版 draws 用字段 reg，手机模块读 regular —— 先转成行数组再算，别让热榜项被算成 0
    _s4rows = [{"issue": q, "regular": [int(x) for x in draws[q]["reg"]],
                "special": int(draws[q]["special"])} for q in asof]
    sc = ZP.s4_score(_s4rows, list(range(len(_s4rows))))
    _order = [s for s, _ in sorted(sc.items(), key=lambda x: -x[1])]
    top5 = _order[:TOPK]
    h = hot23(p)
    t5 = set(x for s in top5 for x in ZNUMS[s])
    inter = sorted(set(h) & t5)
    sp = int(draws[p]["special"])
    _c26 = _cold26(p)
    rows.append({"p": p, "d": str(draws[p].get("date")), "sp": sp, "zs": z(sp),
                 "hot": h, "top5": top5, "inter": inter,
                                  "in_hot": sp in h, "in_inter": sp in inter,
                 "zs_in_topk": z(sp) in top5,
                 "in3": z(sp) in _order[:3], "in5": z(sp) in _order[:5],
                 "s4nums": sorted(x for s in top5 for x in ZNUMS[s]),
                 "top3nums": sorted(x for s in _order[:3] for x in ZNUMS[s]),
                 "tri": sorted(set(h) & set(x for s in _order[:3] for x in ZNUMS[s])),
                 "s4nums_in_hot": len(set(h) & set(x for s in top5 for x in ZNUMS[s])),
                 "coldnums": sorted(_c26), "cold_hit": sp in _c26,
                 "inter_n": len(inter),
                 "inter2": sorted(_c26 & set(x for s in top5 for x in ZNUMS[s])),
                 "inter2_n": len(_c26 & set(x for s in top5 for x in ZNUMS[s])),
                 "sp2": sp in (_c26 & set(x for s in top5 for x in ZNUMS[s]))})

COMBOS = {}
def _combo(r):
    hi, i3, i5 = r["in_hot"], r["in3"], r["in5"]
    if hi and i3:
        return "三全中"
    if hi and i5:
        return "热+top5"
    if hi:
        return "仅热榜"
    if i3:
        return "top3+5"
    if i5:
        return "仅5独中"
    return "都没中"

for _r in rows:
    _r["combo"] = _combo(_r)
    COMBOS[_r["combo"]] = COMBOS.get(_r["combo"], 0) + 1

n = len(rows)
n_hot = sum(1 for r in rows if r["in_hot"])
n_cold = sum(1 for r in rows if r["cold_hit"])
n_cold_codes = sum(len(r["coldnums"]) for r in rows)
n_topk = sum(1 for r in rows if r["zs_in_topk"])
_b = sum(1 for r in rows if r["in_hot"] and not r["zs_in_topk"])
_c = sum(1 for r in rows if not r["in_hot"] and r["zs_in_topk"])
if _b + _c:
    _chi = (abs(_b - _c) - 1) ** 2 / (_b + _c)
    _pval = math.erfc(math.sqrt(_chi / 2))
else:
    _pval = 1.0
n_int = sum(1 for r in rows if r["in_inter"])
sum_hot_codes = sum(len(r["hot"]) for r in rows)
sum_int_codes = sum(len(r["inter"]) for r in rows)
t5codes = sum(len(set(x for s in r["top5"] for x in ZNUMS[s])) for r in rows)

doc = Document()
sec = doc.sections[0]
sec.orientation = WD_ORIENT.LANDSCAPE
sec.page_width, sec.page_height = Cm(29.7), Cm(21.0)
sec.left_margin = sec.right_margin = Cm(1.2)
sec.top_margin = sec.bottom_margin = Cm(1.2)

st = doc.styles["Normal"]
st.font.name = FONT
st.font.size = Pt(9)
st.element.rPr.rFonts.set(qn("w:eastAsia"), FONT)

# ---------- 标题 ----------
t = doc.add_paragraph()
t.alignment = WD_ALIGN_PARAGRAPH.CENTER
set_font(t.add_run(f"热榜 TOP23 × S4 top{TOPK} 交集对比"), 18, True, "1F3864")
sub = doc.add_paragraph()
sub.alignment = WD_ALIGN_PARAGRAPH.CENTER
set_font(sub.add_run(
    f"最近 {n} 期（{tail[0]} → {tail[-1]}）　每期 ¥230 · 赔付 47 倍 · 覆盖 23/49 = 46.94%"
    f"　生成于 {date.today().isoformat()}"),
    9, False, "595959")

# ---------- 汇总表 ----------
doc.add_paragraph()
h = doc.add_paragraph()
keep_next(h); set_font(h.add_run("一、汇总"), 13, True, "1F3864")

summ = [
    ("买法", "平均码数", "单期投入", "命中", "命中率", "单期期望", "底色"),
    ("冷榜 TOP26", f"{n_cold_codes/n:.1f}", f"¥{n_cold_codes/n*10:.0f}",
     f"{n_cold}/{n}", f"{n_cold/n*100:.1f}%", f"−¥{0.0408*(n_cold_codes/n)*10:.1f}", "8FA9C4"),
    ("热榜 TOP23", f"{sum_hot_codes/n:.1f}", f"¥{sum_hot_codes/n*10:.0f}",
     f"{n_hot}/{n}", f"{n_hot/n*100:.1f}%", f"−¥{0.0408*(sum_hot_codes/n)*10:.1f}", "4A7EBB"),
    (f"S4 top{TOPK}", f"{t5codes/n:.1f}", f"¥{t5codes/n*10:.0f}",
     f"{n_topk}/{n}", f"{n_topk/n*100:.1f}%", f"−¥{0.0408*(t5codes/n)*10:.1f}", "7B8FA6"),
    ("交集（★）", f"{sum_int_codes/n:.1f}", f"¥{sum_int_codes/n*10:.0f}",
     f"{n_int}/{n}", f"{n_int/n*100:.1f}%", f"−¥{0.0408*(sum_int_codes/n)*10:.1f}", "C9A227"),
]
tb = doc.add_table(rows=len(summ), cols=6)
tb.style = "Table Grid"
tb.autofit = False
_p2 = tb._tbl.tblPr
_l2 = OxmlElement("w:tblLayout")
_l2.set(qn("w:type"), "fixed")
_p2.append(_l2)
widths = [Cm(6.0), Cm(3.2), Cm(3.2), Cm(3.0), Cm(3.2), Cm(3.6)]
for _i, _w in enumerate(widths):
    tb.columns[_i].width = _w
for ri, row in enumerate(summ):
    for ci in range(6):
        cell = tb.cell(ri, ci)
        cell.width = widths[ci]
        cell.vertical_alignment = WD_ALIGN_VERTICAL.CENTER
        p_ = cell.paragraphs[0]
        p_.alignment = WD_ALIGN_PARAGRAPH.CENTER if ci else WD_ALIGN_PARAGRAPH.LEFT
        set_font(p_.add_run(str(row[ci])), 9.5, ri == 0 or ci == 0,
                 "FFFFFF" if ri == 0 else "000000")
        if ri == 0:
            shade(cell, "1F3864")
        else:
            shade(cell, "F7F9FC" if ri % 2 else "FFFFFF")
# 用行底色标记买法
for ri in range(1, len(summ)):
    shade(tb.cell(ri, 0), summ[ri][6])

p = doc.add_paragraph()
set_font(p.add_run(
    f"交集捕获热榜命中 {n_int}/{n_hot} = {n_int/n_hot*100:.0f}%，"
    f"而码数只占热榜的 {sum_int_codes/sum_hot_codes*100:.1f}%（{sum_int_codes}/{sum_hot_codes}）。"),
    9, False, "C00000")
p2 = doc.add_paragraph()
set_font(p2.add_run(
    "四种买法 Edge 完全相同（−4.08%），命中率差异只反映买入覆盖面，不代表准确率。"),
    9, False, "595959")



# ---------- 命中组合分布 ----------
doc.add_paragraph()
h1c = doc.add_paragraph()
keep_next(h1c); set_font(h1c.add_run("二、三集合命中组合"), 13, True, "1F3864")

_order_c = ["三全中", "热+top5", "仅热榜", "top3+5", "仅5独中", "都没中"]
_desc_c = {
    "三全中": "热榜 / top3 / top5 全中",
    "热+top5": "热榜中、top3未中，top5 的第4/5名肖补上",
    "仅热榜": "只有热榜中，S4 top5 也没中",
    "top3+5": "S4 中、热榜未中",
    "仅5独中": "★ 热榜与 top3 都漏，仅第4/5名肖抓到",
    "都没中": "三集合全未中",
}
_fill = {"三全中": "2E7D32", "热+top5": "4A7EBB", "仅热榜": "E8F5E9",
         "top3+5": "6A4C93", "仅5独中": "FFD966", "都没中": "FFC7CE"}
_txt = {"三全中": "FFFFFF", "热+top5": "FFFFFF", "仅热榜": "1B5E20",
        "top3+5": "FFFFFF", "仅5独中": "7A4B00", "都没中": "9C0006"}
_ct = doc.add_table(rows=1, cols=4)
_ct.style = "Table Grid"
_ct.autofit = False
_pc = _ct._tbl.tblPr
_lc = OxmlElement("w:tblLayout")
_lc.set(qn("w:type"), "fixed")
_pc.append(_lc)
_cw = [Cm(3.0), Cm(2.6), Cm(3.2), Cm(13.5)]
for _i, _w in enumerate(_cw):
    _ct.columns[_i].width = _w
for _i, _h in enumerate(["命中组合", "期数", "占比", "说明"]):
    _cell = _ct.rows[0].cells[_i]
    _cell.width = _cw[_i]
    _p = _cell.paragraphs[0]
    _p.alignment = WD_ALIGN_PARAGRAPH.CENTER
    set_font(_p.add_run(_h), 9, True, "FFFFFF")
    shade(_cell, "1F3864")
for _k in _order_c:
    _v = COMBOS.get(_k, 0)
    if not _v:
        continue
    _row = _ct.add_row()
    _cells = _row.cells
    _c0 = _cells[0]
    _c0.width = _cw[0]
    _p0 = _c0.paragraphs[0]
    _p0.alignment = WD_ALIGN_PARAGRAPH.CENTER
    set_font(_p0.add_run(_k), 9, True, _txt[_k])
    shade(_c0, _fill[_k])
    for _ci, _txtv in ((1, str(_v)), (2, f"{_v/n*100:.1f}%")):
        _cells[_ci].width = _cw[_ci]
        _pp = _cells[_ci].paragraphs[0]
        _pp.alignment = WD_ALIGN_PARAGRAPH.CENTER
        set_font(_pp.add_run(_txtv), 9)
    _cells[3].width = _cw[3]
    set_font(_cells[3].paragraphs[0].add_run(_desc_c[_k]), 9, False, "333333")

_solo = COMBOS.get("仅5独中", 0)
_add5 = COMBOS.get("热+top5", 0) + _solo
_pc2 = doc.add_paragraph()
set_font(_pc2.add_run(
    f"top3 → top5 多命中 {_add5} 期：其中 {COMBOS.get('热+top5', 0)} 期热榜本来就中（冗余），"
    f"{_solo} 期是 top5 独中（真正增量）—— 有效率仅 {_solo/_add5*100:.0f}%。" if _add5 else ""),
    9.5, True, "C00000")

# 号码分区统计
_zs = sum(len(r["s4nums"]) for r in rows) / n
_zb = sum(r["s4nums_in_hot"] for r in rows) / n
_zo = _zs - _zb
_hb = sum(1 for r in rows if r["in_inter"])
_ho = sum(1 for r in rows if r["zs_in_topk"] and not r["in_inter"])
_hh = sum(1 for r in rows if r["in_hot"] and not r["zs_in_topk"])
_hn = n - _hb - _ho - _hh
_zh = doc.add_paragraph()
_zh.paragraph_format.page_break_before = True
keep_next(_zh)
set_font(_zh.add_run(f"三、S4 top{TOPK} 号码分区"), 13, True, "1F3864")

_zt = doc.add_table(rows=1, cols=5)
_zt.style = "Table Grid"
_zt.autofit = False
_zp = _zt._tbl.tblPr
_zl = OxmlElement("w:tblLayout")
_zl.set(qn("w:type"), "fixed")
_zp.append(_zl)
_zw = [Cm(4.6), Cm(2.4), Cm(2.6), Cm(2.4), Cm(13.0)]
for _i, _w in enumerate(_zw):
    _zt.columns[_i].width = _w
for _i, _hd in enumerate(["号码分区", "单期码数", "特码落入", "占 30 期", "说明"]):
    _zcell = _zt.rows[0].cells[_i]
    _zcell.width = _zw[_i]
    _zp2 = _zcell.paragraphs[0]
    _zp2.alignment = WD_ALIGN_PARAGRAPH.CENTER
    set_font(_zp2.add_run(_hd), 9, True, "FFFFFF")
    shade(_zcell, "1F3864")

_zrows = [
    ("双信号区（S4∩热榜）", f"{_zb:.1f}", _hb, "FFE699",
     "★ 两套信号同时指向；交集命中即此区"),
    ("仅 S4 区（S4 不在热榜）", f"{_zo:.1f}", _ho, "F3E8FF",
     "只有 S4 选中；热榜漏掉的那部分"),
    ("仅热榜区（热榜不在S4）", f"{23 - _zb:.1f}", _hh, "DCE6F1",
     "只有热榜选中；S4 漏掉的那部分"),
    ("三区都没有", "—", _hn, "FFC7CE", "号码全部落空"),
]
for _name, _cnt, _hit, _bg, _desc in _zrows:
    _row = _zt.add_row()
    _row_keep(_row)
    _cells = _row.cells
    for _i in range(5):
        _cells[_i].width = _zw[_i]
    _p0 = _cells[0].paragraphs[0]
    set_font(_p0.add_run(_name), 8.5, True, "000000")
    shade(_cells[0], _bg)
    for _i, _v in ((1, _cnt), (2, f"{_hit} 期"), (3, f"{_hit/n*100:.1f}%")):
        _pp = _cells[_i].paragraphs[0]
        _pp.alignment = WD_ALIGN_PARAGRAPH.CENTER
        set_font(_pp.add_run(str(_v)), 9, _i == 2)
    set_font(_cells[4].paragraphs[0].add_run(_desc), 8.5, False, "333333")

_znote = doc.add_paragraph()
set_font(_znote.add_run(
    f"S4 top{TOPK} 每期 {_zs:.1f} 码，其中 {_zb:.1f} 码（{_zb/_zs*100:.0f}%）落在热榜里（双信号区），"
    f"{_zo:.1f} 码（{_zo/_zs*100:.0f}%）是 S4 独有。"
    f"S4 命中 {_hb + _ho} 期里，「双信号区」贡献 {_hb} 期（{_hb/(_hb+_ho)*100:.0f}%），"
    f"「仅S4区」贡献 {_ho} 期（{_ho/(_hb+_ho)*100:.0f}%）——"
    f"后者的单位命中率是 {_ho/_zo/1:.2f} 期/码，与双信号区的 {_hb/_zb:.2f} 期/码 "
    f"{'基本持平' if abs(_ho/_zo - _hb/_zb) < 0.15 else '有明显差异'}。"),
    9, False, "C00000")


# ---------- 说明 ----------
_lg = doc.add_paragraph()
_lg.paragraph_format.space_before = Pt(2)
_r1 = _lg.add_run("  17  ")
set_font(_r1, 9, True, "C00000")
_r1.font.highlight_color = WD_COLOR_INDEX.YELLOW
set_font(_lg.add_run("特码在热榜TOP23里　"), 9, False, "595959")
_r2 = _lg.add_run("  17  ")
set_font(_r2, 9, True, "C00000")
_r2.font.highlight_color = WD_COLOR_INDEX.PINK
set_font(_lg.add_run("特码在交集里　"), 9, False, "595959")
_r3 = _lg.add_run("  17  ")
set_font(_r3, 9, True, "C00000")
_r3.font.highlight_color = WD_COLOR_INDEX.TEAL
set_font(_lg.add_run("特码在三交集（热榜∩top3）里　整行淡黄 = 交集命中", ), 9, False, "595959")

_pz = doc.add_paragraph()
set_font(_pz.add_run(
    "说明：四种买法的 Edge 完全相同（−4.08%，即每投入 ¥100 期望回本 ¥95.92）。"
    f"命中率差异只反映买入覆盖面大小，不代表选号更准。"
    f"S4 top{TOPK} 与热榜 TOP23 在本样本的配对检验 p={_pval:.2f}（分歧 {_b + _c} 期），无显著差异。"),
    9, False, "C00000")


# ---------- 明细表 ----------
# 追加「待开奖」行：用同样口径算出下一期的热榜/冷榜/S4/交集，供出号前对比
_PEND = None
try:
    _np = str(int(ks[-1]) + 1)
    _approx_hot = hot23(_np)
    _c26p = _cold26(_np)
    _scp = ZP.s4_score([{"issue": q, "regular": [int(x) for x in draws[q]["reg"]],
                         "special": int(draws[q]["special"])} for q in ks],
                       list(range(len(ks))))
    _zp = [s for s, _ in sorted(_scp.items(), key=lambda x: -x[1])][:TOPK]
    _s4p = sorted(x for s in _zp for x in ZNUMS[s])
    _interp = sorted(set(_approx_hot) & set(_s4p))
    _PEND = {"p": _np, "d": "待开奖", "sp": None, "zs": "", "hot": sorted(_approx_hot),
             "coldnums": sorted(_c26p), "top5": _zp, "s4nums": _s4p,
             "inter": _interp, "inter_n": len(_interp),
             "in_hot": False, "in_inter": False, "cold_hit": False, "sp2": False,
             "in3": False, "in5": False, "combo": "待开奖", "zs_in_topk": False,
             "top3nums": sorted(x for s in _zp[:3] for x in ZNUMS[s]),
             "tri": sorted(set(_approx_hot) & set(x for s in _zp[:3] for x in ZNUMS[s])),
             "s4nums_in_hot": len(_interp), "pending": True}
except Exception:
    _PEND = None

h2 = doc.add_paragraph()
keep_next(h2); set_font(h2.add_run("四、逐期明细"), 13, True, "1F3864")
if _PEND:
    _pn = doc.add_paragraph()
    set_font(_pn.add_run(
        f"末行 {_PEND['p']} 为待开奖：号码按当前热榜窗口与 S4 口径算出，仅供出号前对比，不构成预测。"),
        8.5, False, "C00000")

cols = ["期号", "日期", "特肖", "热榜 TOP23", "冷榜 TOP26", f"S4 top{TOPK} 肖",
        "三交集∩top3", f"S4 top{TOPK} 号码", "交集号码", "数", "命中组合"]
cw = [Cm(1.7), Cm(2.0), Cm(1.1), Cm(4.2), Cm(4.4), Cm(1.35),
      Cm(2.85), Cm(3.3), Cm(2.7), Cm(1.3), Cm(1.4)]
dt = doc.add_table(rows=1, cols=len(cols))
dt.style = "Table Grid"
dt.autofit = False
_tblPr = dt._tbl.tblPr
_layout = OxmlElement("w:tblLayout")
_layout.set(qn("w:type"), "fixed")
_tblPr.append(_layout)
for _i, _w in enumerate(cw):
    dt.columns[_i].width = _w
_row_keep(dt.rows[0], header=True)
hdr = dt.rows[0].cells
for i, c in enumerate(cols):
    hdr[i].width = cw[i]
    hdr[i].vertical_alignment = WD_ALIGN_VERTICAL.CENTER
    pp = hdr[i].paragraphs[0]
    pp.alignment = WD_ALIGN_PARAGRAPH.CENTER
    set_font(pp.add_run(c), 9, True, "FFFFFF")
    shade(hdr[i], "1F3864")

for r in (rows + ([_PEND] if _PEND else [])):
    _nr = dt.add_row()
    _row_keep(_nr)
    cells = _nr.cells
    _pend = r.get("pending", False)
    base = "FFF2CC" if _pend else ("FFF9E0" if r["in_inter"] else "FFFFFF")
    sp_s = f"{r['sp']:02d}" if r["sp"] is not None else "——"

    def put(ci, text, bold=False, color=None, align=WD_ALIGN_PARAGRAPH.CENTER, size=8.5,
            bg=None):
        c = cells[ci]
        c.width = cw[ci]
        c.vertical_alignment = WD_ALIGN_VERTICAL.CENTER
        pp = c.paragraphs[0]
        pp.alignment = align
        set_font(pp.add_run(text), size, bold, color)
        shade(c, bg or base)

    put(0, r["p"], align=WD_ALIGN_PARAGRAPH.LEFT, size=6.5)
    put(1, r["d"], size=7)
    # 特肖：命中交集则黄底
    put(2, "—" if _pend else (sp_s + r["zs"]), bold=r["in_inter"] or _pend, size=7,
        color="C00000" if r["in_inter"] else None,
        bg="FFE699" if r["in_inter"] else base)

    # 热榜 TOP23：特码在其中的号标红加粗
    c = cells[3]
    c.width = cw[3]
    c.vertical_alignment = WD_ALIGN_VERTICAL.CENTER
    pp = c.paragraphs[0]
    pp.alignment = WD_ALIGN_PARAGRAPH.LEFT
    for j, num in enumerate(r["hot"]):
        if j and j % 8 == 0:
            pp.add_run().add_break()
        elif j:
            set_font(pp.add_run(" "), 7)
        is_sp = num == r["sp"]
        run = pp.add_run(f"{num:02d}")
        set_font(run, 6.5, is_sp, "C00000" if is_sp else "333333")
        if is_sp:
            run.font.highlight_color = WD_COLOR_INDEX.YELLOW
    shade(c, base if not r["in_hot"] else ("E8F5E9" if not r["in_inter"] else base))

    # 冷榜 TOP26：出现次数最少的 26 码（与热榜互补铺满 49）
    c = cells[4]
    c.width = cw[4]
    c.vertical_alignment = WD_ALIGN_VERTICAL.CENTER
    pp = c.paragraphs[0]
    pp.alignment = WD_ALIGN_PARAGRAPH.LEFT
    _cn = r.get("coldnums") or []
    if not _cn:
        set_font(pp.add_run("—"), 8)
    for j, num in enumerate(_cn):
        if j and j % 9 == 0:
            pp.add_run().add_break()
        elif j:
            set_font(pp.add_run(" "), 6)
        is_sp = (num == r["sp"])
        run = pp.add_run(f"{num:02d}")
        set_font(run, 6, is_sp, "C00000" if is_sp else "666666")
        if is_sp:
            run.font.highlight_color = WD_COLOR_INDEX.TURQUOISE
    shade(c, "EBF5FB" if r.get("cold_hit") else base)

    put(5, "/".join(r["top5"]), size=7)

    # 三交集 = 热榜 ∩ top3（因 top3 ⊂ top5，等同三集合交集）：特码青色高亮
    _tril = r.get("tri") or []
    _trin = len(_tril)
    _trihit = (r["sp"] in _tril) if r.get("sp") is not None else False
    c = cells[6]
    c.width = cw[6]
    c.vertical_alignment = WD_ALIGN_VERTICAL.CENTER
    pp = c.paragraphs[0]
    pp.alignment = WD_ALIGN_PARAGRAPH.LEFT
    if not _tril:
        set_font(pp.add_run("—"), 8)
    for j, num in enumerate(_tril):
        if j and j % 5 == 0:
            pp.add_run().add_break()
        elif j:
            set_font(pp.add_run(" "), 7.5)
        is_sp = num == r["sp"]
        run = pp.add_run(f"{num:02d}")
        set_font(run, 7.5, is_sp, "C00000" if is_sp else "1F3864")
        if is_sp:
            run.font.highlight_color = WD_COLOR_INDEX.TEAL
    shade(c, "D9F2F2" if _trihit else base)

    # S4 topK 号码（该 k 个生肖的全部号码）：特码标红加粗
    c = cells[7]
    c.width = cw[7]
    c.vertical_alignment = WD_ALIGN_VERTICAL.CENTER
    pp = c.paragraphs[0]
    pp.alignment = WD_ALIGN_PARAGRAPH.LEFT
    for j, num in enumerate(r["s4nums"]):
        if j and j % 6 == 0:
            pp.add_run().add_break()
        elif j:
            set_font(pp.add_run(" "), 7.5)
        is_sp = num == r["sp"]
        run = pp.add_run(f"{num:02d}")
        set_font(run, 7.5, is_sp, "C00000" if is_sp else "333333")
        if is_sp:
            run.font.highlight_color = WD_COLOR_INDEX.BRIGHT_GREEN
    shade(c, base)

    # 交集号码：特码标红加粗
    c = cells[8]
    c.width = cw[8]
    c.vertical_alignment = WD_ALIGN_VERTICAL.CENTER
    pp = c.paragraphs[0]
    pp.alignment = WD_ALIGN_PARAGRAPH.LEFT
    if not r["inter"]:
        set_font(pp.add_run("—"), 8)
    for j, num in enumerate(r["inter"]):
        if j and j % 5 == 0:
            pp.add_run().add_break()
        elif j:
            set_font(pp.add_run(" "), 7.5)
        is_sp = num == r["sp"]
        run = pp.add_run(f"{num:02d}")
        set_font(run, 7.5, is_sp, "C00000" if is_sp else "333333")
        if is_sp:
            run.font.highlight_color = WD_COLOR_INDEX.PINK
    shade(c, base)

    _cb = r["combo"]
    _style = {
        "三全中":   ("FFFFFF", "2E7D32"),
        "热+top5":  ("FFFFFF", "4A7EBB"),
        "仅热榜":   ("1B5E20", "E8F5E9"),
        "top3+5":   ("FFFFFF", "6A4C93"),
        "仅5独中":  ("7A4B00", "FFD966"),
        "都没中":   ("9C0006", "FFC7CE"),
    }.get(_cb, ("FFFFFF", "BFBFBF"))
    put(9, f'{r["inter_n"]}/{_trin}' + ("★" if (r["in_inter"] or _trihit) else ""),
        bold=(r["in_inter"] or _trihit),
        color="C00000" if (r["in_inter"] or _trihit) else None,
        bg="FFE699" if (r["in_inter"] or _trihit) else base, size=7.5)
    put(10, _cb, bold=True, color=_style[0], bg=_style[1], size=7)

# ---------- 结论 ----------
doc.add_paragraph()
h1b = doc.add_paragraph()
keep_next(h1b); keep_next(h1b); set_font(h1b.add_run("五、这组数据说明什么"), 13, True, "1F3864")

points = [
    ("交集很省：", f"只买热榜 {sum_int_codes/sum_hot_codes*100:.1f}% 的码（{sum_int_codes/n:.1f} 码 vs 23 码，"
                  f"¥{sum_int_codes/n*10:.0f} vs ¥230），却保住了 {n_int/n_hot*100:.0f}% 的中奖机会"
                  f"（{n_int}/{n_hot} 期）。这是交集唯一的真实价值。", "2E7D32"),
    ("但交集也更漏：", f"有 {n_hot - n_int} 期热榜抓到了、交集却被 top{TOPK} 筛掉。"
                    f"这 {n_hot - n_int} 期的特肖分别是："
                    f"{'、'.join(sorted(set(r['zs'] for r in rows if r['in_hot'] and not r['in_inter'])))}"
                    f"——共 {len(set(r['zs'] for r in rows if r['in_hot'] and not r['in_inter']))} 个不同肖，没有集中规律。", "C00000"),
    (f"S4 top{TOPK} 与热榜命中数：", f"热榜 {n_hot}/30，S4 top{TOPK} {n_topk}/30，top{TOPK} 平均只要 {t5codes/n:.1f} 码（¥{t5codes/n*10:.0f}），"
                            f"比热榜 23 码省 ¥{230 - t5codes/n*10:.0f}/期。"
                            f"注意这 {n_hot} 次里只有 {n_int} 次重合，是「换一条筛选线」而非免费优化。", "1F3864"),
    (f"三者都不更准：", f"Edge 全部为 −4.08%，配对检验 p={_pval:.2f} 无显著差异。"
                  "命中率差异只是买入覆盖面的直接函数，不代表选号更准。", "595959"),
]
for k, v, col in points:
    p_ = doc.add_paragraph()
    p_.paragraph_format.space_after = Pt(4)
    set_font(p_.add_run("■ "), 9, True, col)
    set_font(p_.add_run(k), 9.5, True, "000000")
    set_font(p_.add_run(v), 9.5, False, "333333")

doc.add_paragraph()
doc.save(OUT)
# ---------- 把当期几组号码直接打到标准输出（定时任务要原样念给用户） ----------
def _fmt(cs):
    return " ".join("%02d" % x for x in sorted(cs))


_p = _PEND or {}
_t3nums = _p.get("top3nums") or []
print("=" * 46)
print("第 %s 期（数据截止 %s，共 %d 期，来源：%s）" % (
    _p.get("p") or str(int(ks[-1]) + 1), ks[-1], len(ks),
    "随包快照" if os.path.abspath(DDIR) == os.path.abspath(D_.SEED_DIR) else "现场数据"))
print("热榜 TOP23  ：" + _fmt(_p.get("hot") or []))
print("冷榜 TOP26  ：" + _fmt(_p.get("coldnums") or []))
print("S4 top%d 肖  ：%s" % (TOPK, "/".join(_p.get("top5") or [])))
print("三交集∩top3 ：" + _fmt([x for x in _t3nums if x in (_p.get("hot") or [])]))
print("S4 top%d 号码：%s" % (TOPK, _fmt(_p.get("s4nums") or [])))
print("交集号码    ：" + _fmt(_p.get("inter") or []))
print("每码 ¥10 合计 ¥230 ｜ 命中收回 ¥470 净 +¥240 ｜ 未中 −¥230 ｜ 期望 −¥9.39 ｜ 覆盖 46.94%")
print("=" * 46)
print(f"已生成：{OUT}")
print(f"  期数 {n}   热榜中 {n_hot}   交集中 {n_int}")
print(f"  热榜均 {sum_hot_codes/n:.1f} 码   top{TOPK}均 {t5codes/n:.1f} 码   交集均 {sum_int_codes/n:.1f} 码")
