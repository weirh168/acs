#!/usr/bin/env python3
# -*- coding: utf-8 -*-
# SPDX-License-Identifier: Apache-2.0
# Usage: python3 huangli.py <day|month|hours|search|festivals|explain|image|selftest> [options]
"""老黄历离线引擎。

数据与算法逆向自安卓应用「老黄历万年历顺历」(oms.mmc.app.almanac_inland 6.8.1)：
- 农历/干支：com.mmc.alg.lunar.Lunar + v7.c（lunarInfo 表、节气表）
- 每日黄历：com.mmc.alg.huangli.core.HuangLiFactory + 内置 huangli_cn 表（12×60）
- 节日：内置 festival_cn 表
- 解释：almanac_* / alc_* 资源数组
不含原应用的会员、登录、支付、广告、联网运势等模块。

用法:
  python3 huangli.py day [--date YYYY-MM-DD] [--time HH:MM] [--json]
  python3 huangli.py month --month YYYY-MM [--json]
  python3 huangli.py hours [--date YYYY-MM-DD] [--time HH:MM] [--json]
  python3 huangli.py search --start YYYY-MM-DD --end YYYY-MM-DD --event 搬家 [--zodiac 猴] [--json]
  python3 huangli.py festivals --year YYYY [--month M] [--json]
  python3 huangli.py explain --topic jianchu --index 1
  python3 huangli.py selftest
"""
import argparse
import datetime as _dt
import json
import os
import sys
import tempfile

BASE_DIR = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
DATA_DIR = os.path.join(BASE_DIR, "data")


def _load(name):
    with open(os.path.join(DATA_DIR, name), "r", encoding="utf-8") as f:
        return json.load(f)


_LUNAR_INFO = _load("lunar_info.json")
_SOLAR_TERMS = _load("solar_terms.json")
_HUANGLI_CN = _load("huangli_cn.json")
_FESTIVALS = _load("festivals_cn.json")
_REF = _load("ref.json")

# 以下常量逆向自 HuangLiFactory 静态初始化
DATA_SHICHEN_XIONGJI = [
    [1, 1, -1, 1, -1, -1, -1, -1, 1, 1, -1, -1],
    [-1, -1, 1, 1, -1, 1, -1, -1, 1, -1, 1, 1],
    [1, 1, -1, -1, 1, 1, -1, 1, -1, -1, 1, -1],
    [1, -1, 1, 1, -1, -1, 1, 1, -1, -1, -1, -1],
    [-1, -1, 1, -1, 1, 1, -1, -1, 1, 1, -1, 1],
    [-1, 1, -1, -1, 1, -1, 1, 1, -1, -1, 1, -1],
    [-1, 1, -1, 1, -1, -1, 1, -1, 1, 1, -1, -1],
    [-1, -1, 1, 1, -1, 1, -1, -1, 1, -1, 1, 1],
    [1, 1, -1, -1, 1, 1, -1, 1, -1, -1, 1, -1],
    [1, -1, 1, -1, -1, -1, 1, 1, -1, 1, -1, -1],
    [-1, -1, 1, -1, -1, 1, -1, -1, 1, 1, -1, 1],
    [-1, 1, -1, -1, 1, -1, 1, 1, -1, -1, 1, 1],
]
DATA_SHANGSHUORI = [59, 5, 11, 17, 23, 29, 35, 41, 47, 53]
DATA_ZERI_RUZHAI = [
    [6, 7, 23, 15, 18, 27, 30, 47, 48, 52, 54, 42, 28, 43],
    [1, 7, 23, 47, 55, 40, 43, 13, 35, 3, 37, 40, 49],
    [12, 13, 14, 18, 21, 23, 24, 26, 36, 48, 50, 53],
    [1, 9, 12, 30, 21, 26, 27, 32, 33, 34, 36, 41, 45, 46, 51, 56, 57],
    [2, 4, 7, 16, 20, 22, 28, 26, 32, 34, 38, 40, 43, 44, 52, 55, 56],
    [3, 7, 14, 15, 20, 27, 35, 39, 40, 50, 51, 55],
    [0, 3, 5, 8, 12, 18, 23, 24, 29, 34, 36, 39, 44, 48, 54, 53],
    [1, 5, 7, 11, 17, 19, 23, 29, 31, 35, 41, 46, 47, 49, 53, 55],
    [6, 8, 14, 17, 18, 20, 22, 27, 29, 30, 32, 39, 42, 44, 46, 47, 54, 56, 58],
    [2, 3, 6, 12, 14, 15, 16, 20, 21, 26, 27, 30, 36, 38, 39, 40, 50, 51, 56],
    [1, 8, 16, 13, 20, 25, 28, 32, 40, 44, 49, 56],
    [2, 5, 9, 17, 20, 21, 26, 33, 41, 45, 50, 51, 38, 14, 56, 57],
]
DATA_FANWEI = [
    [5, 4, 5, 1, 5],
    [3, 1, 5, 1, 4],
    [1, 3, 2, 2, 3],
    [0, 0, 2, 3, 2],
    [7, 5, 4, 5, 1],
    [5, 4, 4, 4, 1],
    [3, 1, 6, 5, 1],
    [1, 3, 6, 5, 0],
    [0, 0, 0, 6, 7],
    [7, 5, 0, 7, 6],
]
DATA_FANWEI_SHENGMEN = [
    5, 5, 5, 2, 2, 2, 7, 7, 7, 0, 0, 0, 4, 4, 4, 3, 3, 3, 6, 6, 6,
    1, 1, 1, 5, 5, 5, 2, 2, 2, 7, 7, 7, 0, 0, 0, 4, 4, 4, 3, 3, 3,
    6, 6, 6, 1, 1, 1, 5, 5, 5, 2, 2, 2, 7, 7, 7, 0, 0, 0,
]
DATA_XINGSHEN = [
    [8, 9, 10, 11, 0, 1, 2, 3, 4, 5, 6, 7],
    [10, 11, 0, 1, 2, 3, 4, 5, 6, 7, 8, 9],
    [0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11],
    [2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 0, 1],
    [4, 5, 6, 7, 8, 9, 10, 11, 0, 1, 2, 3],
    [6, 7, 8, 9, 10, 11, 0, 1, 2, 3, 4, 5],
    [8, 9, 10, 11, 0, 1, 2, 3, 4, 5, 6, 7],
    [10, 11, 0, 1, 2, 3, 4, 5, 6, 7, 8, 9],
    [0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11],
    [2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 0, 1],
    [4, 5, 6, 7, 8, 9, 10, 11, 0, 1, 2, 3],
    [6, 7, 8, 9, 10, 11, 0, 1, 2, 3, 4, 5],
]
DATA_JIANLU = [[0, 2], [1, 3], [2, 5], [3, 6], [4, 5], [5, 6], [6, 8], [7, 9], [8, 11], [9, 0]]
LUCKY_ZODIAC = [
    [1, 4, 8], [0, 5, 9], [11, 6, 10], [10, 7, 11], [9, 8, 0], [8, 9, 1],
    [7, 10, 2], [6, 11, 3], [5, 0, 4], [4, 1, 5], [3, 2, 6], [2, 3, 7],
]

# 逆推自 AlmanacDataFactory / SpecialDayUtil
WUHOU = _REF["wuhou"]
REN_SHEN = _REF["ren_shen"]
YIJI_AUTO_DATA = _REF["yiji_auto_data"]   # SUIPO, BUYI, SHANGSHUO, WUYONG
YIJI_AUTO_LITE = _REF["yiji_auto_lite"]
YIJI_EXT = _REF["yiji_ext"]              # RUZHAI, SILI, SIJUE, SIFEI
YIJI_EXT_LITE = _REF["yiji_ext_lite"]
YIJI_JI_ITEMS = _REF["yiji_ji_items"]
LITE_JI_ITEMS = _REF["lite_ji_items"]
JIANCHU = _REF["jianchu"]
XINGXIU = _REF["xingxiu"]
XINGXIU_FULL = _REF["xingxiu_full"]
XINGSHEN = _REF["xingshen"]
XINGSHEN_DAO = _REF["xingshen_dao"]
FANWEI = _REF["fanwei"]
CHONGSHA_FANWEI = _REF["chongsha_fanwei"]
GAN = _REF["gan"]
ZHI = _REF["zhi"]
ANIMALS = _REF["animals"]
LUNAR_MONTHS = _REF["lunar_months"]
LEAP_MONTHS = _REF["leap_months"]
LUNAR_DAYS = _REF["lunar_days"]
NAYIN = _REF["nayin"]
WEEK_CN = _REF["week_cn"]
WEEK_EN = _REF["week_en"]
TERM_NAMES = _REF["term_names"]
SPECIAL_NAMES = [x["name"] for x in _REF["special_days"]]
SPECIAL_DESC = {x["id"]: x.get("dec_explain", "") for x in _REF["special_days"]}

MIN_DATE = _dt.date(1900, 1, 31)
MAX_DATE = _dt.date(2099, 12, 31)


class AlmanacError(Exception):
    pass


def _jdiv(a, b):
    """Java 整数除法：向零截断。"""
    return int(a / b)


def _term(year, idx):
    if year < 1900 or year - 1900 >= len(_SOLAR_TERMS):
        raise AlmanacError("节气表只覆盖 1900-2149 年")
    mo, da, hh, mi, ss = _SOLAR_TERMS[year - 1900][idx % 24]
    return _dt.datetime(year, mo + 1, da, hh, mi, ss)


def _term_day(year, idx):
    mo, da, hh, mi, ss = _SOLAR_TERMS[year - 1900][idx % 24]
    return da


def _leap_month(y):
    n = _LUNAR_INFO[y - 1900] & 15
    return 0 if n == 15 else n


def _leap_days(y):
    if _leap_month(y) > 0:
        return 30 if (_LUNAR_INFO[y - 1899] & 15) == 15 else 29
    return 0


def _month_days(y, m):
    return 30 if (_LUNAR_INFO[y - 1900] & (65536 >> m)) != 0 else 29


def _year_days(y):
    s = 348
    for bit in (0x8000, 0x4000, 0x2000, 0x1000, 0x800, 0x400, 0x200, 0x100, 0x80, 0x40, 0x20, 0x10):
        if _LUNAR_INFO[y - 1900] & bit:
            s += 1
    return s + _leap_days(y)


def _cyclical_year(y):
    return abs((y - 1864) % 60)


def _sixty(a, b):
    aa = (a + abs(a) * 10) % 10
    bb = (b + abs(b) * 12) % 12
    return (((_jdiv(aa - bb, 2) + 6) % 6) * 10) + aa


def _cyclical_time(cyclical_day, lunar_time):
    if lunar_time == 12:
        lunar_time = 0
    return _sixty(((cyclical_day % 10) % 5) * 2 + lunar_time, lunar_time)


def _gz(i):
    return GAN[i % 10] + ZHI[i % 12]


def _animal_index(lunar_year):
    return (lunar_year - 4) % 12


def _lunar_month_cn(m):
    if m > 12:
        return LEAP_MONTHS[m - 13]
    return LUNAR_MONTHS[m - 1]


def _lunar_day_cn(d):
    return LUNAR_DAYS[d - 1]


def solar_to_lunar(dt, late_zi=False):
    """公历 -> 农历 + 干支（逆向自 v7.c.solarToLundar + Lunar.setupCyclicalData）。"""
    if dt.date() < MIN_DATE or dt.date() > MAX_DATE:
        raise AlmanacError("仅支持 1900-01-31 至 2099-12-31")
    base = _dt.date(1900, 1, 31)
    diff = (dt.date() - base).days
    hour = dt.hour
    if late_zi and hour == 23:
        diff += 1
    lunar_time = (hour + 1) // 2  # 23 -> 12，0 -> 0
    if lunar_time > 12:
        lunar_time = 12

    y = 1900
    d = diff
    while y < 2100 and d >= _year_days(y):
        d -= _year_days(y)
        y += 1
    leap_m = _leap_month(y)
    m = 1
    is_leap = False
    leap_done = False
    while m <= 12 and d > 0:
        md = _leap_days(y) if is_leap else _month_days(y, m)
        if d < md:
            break
        d -= md
        if is_leap:
            is_leap = False
            leap_done = True
            m += 1
        elif leap_m == m and not leap_done:
            is_leap = True
        else:
            m += 1
    if is_leap and leap_m > 0 and leap_m == m:
        m += 12
    lunar_month = m
    lunar_day = d + 1
    max_days = _leap_days(y) if lunar_month > 12 else _month_days(y, lunar_month)

    solar_month = dt.month - 1
    # 年柱：立春为界（秒归零后比较）
    spring = _term(dt.year, 2).replace(second=0, microsecond=0)
    before_spring = dt < spring
    if solar_month < 1 or (solar_month == 1 and before_spring):
        cy = (dt.year - 1865) % 60
        over_spring = False
    else:
        cy = (dt.year - 1864) % 60
        over_spring = True
    # 月柱：以节气（节）为界
    month_term = _term(dt.year, solar_month * 2).replace(second=0, microsecond=0)
    if dt < month_term:
        cm = (((dt.year - 1900) * 12) + solar_month + 12) % 60
    else:
        cm = (((dt.year - 1900) * 12) + solar_month + 13) % 60
    # 日柱
    cal_date = _dt.date(dt.year, dt.month, dt.day)
    if lunar_time == 12 and late_zi:
        cal_date += _dt.timedelta(days=1)
    cd = ((cal_date - _dt.date(1900, 1, 1)).days + 10) % 60
    ct = _cyclical_time(cd, lunar_time)

    # Gregorian week fields
    week = (dt.weekday() + 1) % 7 + 1  # Calendar: Sunday=1..Saturday=7
    week_of_month = (dt.day - 1) // 7 + 1
    is_last_week = (dt.date() + _dt.timedelta(days=7)).month != dt.month
    is_week_end = week in (1, 7)

    return {
        "solarYear": dt.year,
        "solarMonth": solar_month,  # 0-based, 同原应用
        "solarDay": dt.day,
        "lunarYear": y,
        "lunarMonth": lunar_month,
        "lunarDay": lunar_day,
        "lunarTime": lunar_time,
        "isLeapMonth": lunar_month > 12,
        "maxLunarDays": max_days,
        "isLeapYear": _leap_month(y) > 0,
        "isOverSpring": over_spring,
        "cyclicalYear": cy,
        "cyclicalMonth": cm,
        "cyclicalDay": cd,
        "cyclicalTime": ct,
        "week": week,
        "weekOfMonth": week_of_month,
        "isLastWeek": is_last_week,
        "isWeekEnd": is_week_end,
    }


def _interval_days(a, b):
    """(a - b) 的整天数，向零截断（同 s7.a.getInterval）。"""
    delta = a - b
    secs = delta.days * 86400 + delta.seconds
    return int(secs / 86400)


# ---------------------------------------------------------------------------
# 神煞/特殊日（逆向自 zk.c.SpecialDayUtil）
# ---------------------------------------------------------------------------

def is_chikou(lunar):
    lm = lunar["lunarMonth"]
    ld = lunar["lunarDay"]
    if lm > 12:
        return False
    groups = {
        0: (3, 9, 15, 21, 27), 6: (3, 9, 15, 21, 27),
        1: (2, 8, 14, 20, 26), 7: (2, 8, 14, 20, 26),
        2: (1, 7, 13, 19, 25), 8: (1, 7, 13, 19, 25),
        3: (6, 12, 18, 24, 30), 9: (6, 12, 18, 24, 30),
        4: (5, 11, 17, 23, 29), 10: (5, 11, 17, 23, 29),
        5: (4, 10, 16, 22, 28), 11: (4, 10, 16, 22, 28),
    }
    return ld in groups.get(lm - 1, ())


def is_da_kongwang(lunar):
    lm = lunar["lunarMonth"] - 1
    ld = lunar["lunarDay"]
    table = {
        0: (6, 14, 23, 30), 8: (6, 14, 23, 30),
        1: (5, 13, 21, 29), 9: (5, 13, 21, 29),
        2: (4, 12, 20, 28), 10: (4, 12, 20, 28),
        3: (3, 11, 19, 27), 11: (3, 11, 19, 27),
        4: (2, 10, 18, 26), 5: (1, 9, 17, 25),
        6: (8, 16, 24), 7: (7, 15, 23),
    }
    return ld in table.get(lm, ())


def is_xiao_kongwang(lunar):
    lm = lunar["lunarMonth"] - 1
    ld = lunar["lunarDay"]
    table = {
        0: (2, 10, 18, 26), 8: (2, 10, 18, 26),
        1: (1, 9, 17, 25), 9: (1, 9, 17, 25),
        2: (8, 16, 24), 10: (8, 16, 24),
        3: (7, 15, 23), 11: (7, 15, 23),
        4: (6, 14, 22, 30), 5: (5, 13, 21, 29),
        6: (4, 12, 20, 28), 7: (3, 11, 19, 27),
    }
    return ld in table.get(lm, ())


def is_si_fang_hao(lunar):
    lm = lunar["lunarMonth"] - 1
    ld = lunar["lunarDay"]
    table = {0: 2, 4: 2, 8: 2, 1: 3, 5: 3, 9: 3, 2: 4, 6: 4, 10: 4, 3: 5, 7: 5, 11: 5}
    return table.get(lm) == ld


def is_tian_xiu_fei(lunar):
    lm = lunar["lunarMonth"] - 1
    ld = lunar["lunarDay"]
    table = {0: (4, 9), 3: (4, 9), 6: (4, 9), 9: (4, 9),
             1: (13, 18), 4: (13, 18), 7: (13, 18), 10: (13, 18),
             2: (22, 27), 5: (22, 27), 8: (22, 27), 11: (22, 27)}
    return ld in table.get(lm, ())


def is_chang_duan_xing(lunar):
    lm = lunar["lunarMonth"] - 1
    ld = lunar["lunarDay"]
    table = {0: (7, 27), 1: (4, 19), 2: (1, 16), 3: (9, 25), 4: (15, 25), 5: (10, 20),
             6: (8, 22), 7: (2, 5, 18, 19), 8: (3, 4, 16, 17), 9: (1, 14), 10: (12, 22), 11: (9, 25)}
    return ld in table.get(lm, ())


def is_fu_duan(lunar):
    m = {0: 10, 1: 7, 2: 12, 3: 9, 4: 6, 5: 3, 6: 0, 7: 25, 8: 22, 9: 19, 10: 16, 11: 13}
    return lunar["xingxiu"] == m.get(lunar["cyclicalDay"] % 12)


def is_gui_ku(lunar):
    m = [7, 10, 4, 2, 6, 0, 9, 8, 5, 11, 1, 3]
    lm = lunar["lunarMonth"] - 1
    if lm < 0 or lm > 11:
        return False
    return lunar["cyclicalDay"] % 12 == m[lm]


def is_shen_hao(lunar):
    m = [10, 11, 0, 1, 2, 3, 4, 5, 6, 7, 8, 9]
    lm = lunar["lunarMonth"] - 1
    if lm < 0 or lm > 11:
        return False
    return lunar["cyclicalDay"] % 12 == m[lm]


def is_huo_xing(lunar):
    lm = lunar["lunarMonth"] - 1
    s = lunar["cyclicalDay"] % 10
    b = lunar["cyclicalDay"] % 12
    groups = {
        (0, 3, 6, 9): [(1, 1), (0, 10), (9, 7), (8, 4), (7, 1), (6, 10), (5, 7)],
        (1, 4, 7, 10): [(0, 0), (9, 9), (8, 6), (7, 3), (6, 0), (5, 9), (4, 6)],
        (2, 5, 8, 11): [(8, 8), (7, 5), (6, 2), (5, 11), (4, 8), (3, 5)],
    }
    for key, vals in groups.items():
        if lm in key:
            return (s, b) in vals
    return False


def is_jiu_tu_gui(lunar):
    s = lunar["cyclicalDay"] % 10
    b = lunar["cyclicalDay"] % 12
    return (s, b) in [(1, 9), (9, 5), (0, 6), (7, 1), (8, 2), (5, 9), (6, 10), (3, 5), (4, 6)]


def is_mie_mo(lunar):
    ld = lunar["lunarDay"]
    xx = lunar["xingxiu"]
    md = lunar["maxLunarDays"]
    if ld == 1:
        return xx == 0
    if ld in (7, 8, 22, 23):
        return xx == 10
    if ld == 15:
        return xx == 1
    if ld == md:
        return xx == 15
    if 9 <= ld <= 14:
        return xx == 8
    if 16 <= ld <= 21:
        return xx == 22
    return False


def is_shang_shuo(lunar):
    y = lunar["cyclicalYear"] % 10
    s = lunar["cyclicalDay"] % 10
    b = lunar["cyclicalDay"] % 12
    table = {0: (9, 11), 1: (5, 5), 2: (1, 11), 3: (7, 5), 4: (3, 11),
             5: (9, 5), 6: (5, 11), 7: (1, 5), 8: (7, 11), 9: (3, 5)}
    return table.get(y) == (s, b)


def is_shi_e_da_bai(lunar):
    s = lunar["cyclicalDay"] % 10
    b = lunar["cyclicalDay"] % 12
    return (s, b) in [(0, 4), (1, 5), (2, 8), (3, 11), (4, 10), (5, 1), (6, 4), (7, 5), (8, 8), (9, 11)]


def is_shui_hen(lunar):
    ld = lunar["lunarDay"]
    if lunar["maxLunarDays"] > 29:
        return ld in (1, 7, 11, 17, 23, 30)
    return ld in (3, 7, 12, 26)


def is_si_bu_xiang(lunar):
    return lunar["lunarDay"] in (4, 7, 16, 19, 28)


def is_tanbing(lunar):
    return lunar["cyclicalDay"] in (38, 18, 6, 51, 15)


def is_tian_she(lunar, dt):
    s = lunar["cyclicalDay"] % 10
    b = lunar["cyclicalDay"] % 12
    idx = _next_term_index(dt, inclusive=False)
    if 3 <= idx < 9:
        return s == 4 and b == 2
    if 9 <= idx < 15:
        return s == 0 and b == 6
    if 15 <= idx < 21:
        return s == 4 and b == 8
    return s == 0 and b == 0


def is_xian_xian_si_zang(lunar):
    s = lunar["cyclicalDay"] % 10
    b = lunar["cyclicalDay"] % 12
    if (s, b) in ((1, 1), (2, 2), (7, 7)):
        return True
    return lunar["lunarMonth"] == 4 and lunar["lunarDay"] == 18


def is_yang_gong_ji(lunar):
    lm = lunar["lunarMonth"] - 1
    ld = lunar["lunarDay"]
    table = {0: 13, 1: 11, 2: 9, 3: 7, 4: 5, 5: 3, 6: (1, 29), 7: 27, 8: 25, 9: 23, 10: 21, 11: 19}
    v = table.get(lm)
    if isinstance(v, tuple):
        return ld in v
    return ld == v


def is_yue_ji(lunar):
    return lunar["lunarDay"] in (5, 14, 23)


def is_shang_wu(lunar):
    y = lunar["cyclicalYear"] % 10
    lm = lunar["lunarMonth"] - 1
    ld = lunar["lunarDay"]
    if lm < 0 or lm > 11:
        return False
    if y in (0, 2, 4, 6, 8):
        table = {
            0: (4, 10, 16, 22, 28), 6: (4, 10, 16, 22, 28),
            1: (3, 9, 15, 21, 27), 7: (3, 9, 15, 21, 27),
            2: (2, 8, 14, 20, 29), 8: (2, 8, 14, 20, 29),
            3: (1, 7, 13, 19, 25), 9: (1, 7, 13, 19, 25),
            4: (6, 12, 18, 24, 30), 10: (6, 12, 18, 24, 30),
            5: (5, 11, 17, 23, 29), 11: (5, 11, 17, 23, 29),
        }
    else:
        table = {
            0: (1, 7, 13, 19, 25), 6: (1, 7, 13, 19, 25),
            1: (6, 12, 18, 24, 30), 7: (6, 12, 18, 24, 30),
            2: (5, 11, 17, 23, 29), 8: (5, 11, 17, 23, 29),
            3: (4, 10, 16, 22, 28), 9: (4, 10, 16, 22, 28),
            4: (3, 9, 15, 21, 27), 10: (3, 9, 15, 21, 27),
            5: (2, 8, 14, 20, 26), 11: (2, 8, 14, 20, 26),
        }
    return ld in table[lm]


def is_xia_wu(lunar):
    y = lunar["cyclicalYear"] % 10
    lm = lunar["lunarMonth"] - 1
    ld = lunar["lunarDay"]
    if lm < 0 or lm > 11:
        return False
    if y in (0, 2, 4, 6, 8):
        table = {
            0: (6, 12, 18, 24, 30), 6: (6, 12, 18, 24, 30),
            1: (5, 11, 17, 23, 29), 7: (5, 11, 17, 23, 29),
            2: (4, 10, 16, 22, 28), 8: (4, 10, 16, 22, 28),
            3: (3, 9, 15, 21, 27), 9: (3, 9, 15, 21, 27),
            4: (2, 8, 14, 20, 26), 10: (2, 8, 14, 20, 26),
            5: (1, 7, 13, 19, 25), 11: (1, 7, 13, 19, 25),
        }
    else:
        table = {
            0: (3, 9, 15, 21, 27), 6: (3, 9, 15, 21, 27),
            1: (2, 8, 14, 20, 26), 7: (2, 8, 14, 20, 26),
            2: (1, 7, 13, 19, 25), 8: (1, 7, 13, 19, 25),
            3: (6, 12, 18, 24, 30), 9: (6, 12, 18, 24, 30),
            4: (5, 11, 17, 23, 29), 10: (5, 11, 17, 23, 29),
            5: (4, 10, 16, 22, 28), 11: (4, 10, 16, 22, 28),
        }
    return ld in table[lm]


# ---------------------------------------------------------------------------
# 节日
# ---------------------------------------------------------------------------

def _easter(y):
    """zk.b.c(int) 的原样移植。"""
    i11 = y - 1900
    i12 = i11 % 19
    i13 = 4
    i14 = (((i12 * 11) + 4) - (((i12 * 7) + 1) // 19)) % 29
    i15 = 31
    i16 = (25 - i14) - ((((i11 + (i11 // 4)) + 31) - i14) % 7)
    if i16 == 0:
        i13 = 3
    elif i16 < 0:
        i15 = i16 + 31
        i13 = 3
    else:
        i15 = i16
    return i13, i15


def festivals_for(lunar, dt):
    """节日列表（原应用国内版：全类别开启）。返回 [{'id','name','type','level','date_type'}]"""
    y = dt.year
    m0 = dt.month - 1
    d = dt.day
    is_weekend = lunar["isWeekEnd"]
    week = lunar["week"]
    week_of_month = lunar["weekOfMonth"]
    is_last_week = lunar["isLastWeek"]
    y_cycle = lunar["cyclicalYear"]
    max_day = (dt.replace(day=28) + _dt.timedelta(days=4))
    max_day = (max_day - _dt.timedelta(days=max_day.day)).day
    is_last_day = d == max_day

    out = []

    def add(row):
        fid, month, day_w, level, f_type, d_type, begin, end, name = row
        if not name:
            return
        if y < begin or y > end:
            return
        out.append({"id": fid, "name": name, "type": f_type, "level": level, "date_type": d_type})

    for row in _FESTIVALS:
        fid, month, day_w, level, f_type, d_type, begin, end, name = row
        if not name or y < begin or y > end:
            continue
        if d_type == 0:
            if f_type == 0:
                ok = (month - 1 == m0) and (d == day_w or (is_last_day and day_w >= max_day))
            else:
                ok = (month - 1 == m0) and (d == day_w or (is_last_day and day_w >= max_day))
            if ok:
                add(row)
        elif d_type == 1:
            if lunar["isLeapMonth"]:
                continue
            ok = False
            if month == lunar["lunarMonth"]:
                if lunar["lunarDay"] == day_w:
                    ok = True
                elif lunar["maxLunarDays"] == lunar["lunarDay"] and day_w // 10 == 3:
                    ok = True
            if ok:
                if f_type in (2, 3, 4):
                    add(row)
                elif f_type in (0, 1):
                    add(row)
        elif d_type == 2:
            if f_type == 0 and False:
                continue
            if (month - 1) == m0:
                if week == day_w % 10 and (week_of_month == day_w // 10 or (is_weekend and day_w // 10 == 5 and is_last_week)):
                    if f_type == 0:
                        add(row)
                    elif f_type == 1:
                        add(row)
                    else:
                        add(row)
        elif d_type == 3:
            # 节气节日：仅当今天正好是“节”(非中气)
            if lunar.get("jie", -1) != -1 and day_w == lunar["jie"]:
                add(row)
    # 复活节
    if m0 in (2, 3):
        em, ed = _easter(y)
        if em == m0 + 1 and ed == d:
            out.append({"id": 180, "name": "复活节", "type": 0, "level": 3, "date_type": 0})

    order = {2: 0, 1: 1, 4: 2, 3: 3, 0: 4}
    out.sort(key=lambda x: (x["level"], order.get(x["type"], 5), x["id"]))
    return out


# ---------------------------------------------------------------------------
# 宜忌/黄历主计算
# ---------------------------------------------------------------------------

def _parse_yiji(raw):
    labels = []
    notes = []
    if not raw:
        return labels, notes
    for part in raw.split("#"):
        if not part:
            continue
        if "-" in part:
            lab, note = part.split("-", 1)
        else:
            lab, note = part, ""
        labels.append(lab)
        notes.append(note)
    return labels, notes


def _next_term_index(dt, inclusive):
    """返回当前/下一个节气在 0..23 的下标（同 getNextSolarTerms 的日期判定）。"""
    y = dt.year
    m0 = dt.month - 1
    jie_idx = m0 * 2
    qi_idx = jie_idx + 1
    jie_t = _term(y, jie_idx)
    qi_t = _term(y, qi_idx)
    next_y = y
    next_m = m0 + 1
    if next_m > 11:
        next_m = 0
        next_y += 1
    next_jie_t = _term(next_y, next_m * 2)
    if inclusive and same_day(dt, jie_t):
        return jie_idx
    if inclusive and same_day(dt, qi_t):
        return qi_idx
    if dt < jie_t:
        return jie_idx
    if dt < qi_t:
        return qi_idx
    return next_m * 2


def same_day(a, b):
    return a.year == b.year and a.month == b.month and a.day == b.day


def _yi_ext(lunar, dt):
    """四离/四绝/四废（a() 的原样逻辑）。返回 'SILI'/'SIJUE'/'SIFEI'/None。"""
    y = dt.year
    d0 = _dt.date(y, dt.month, dt.day)
    # 四废：按季节查日干支
    season = _season_index(dt)
    s = lunar["cyclicalDay"] % 10
    b = lunar["cyclicalDay"] % 12
    if season == 0 and ((s == 6 and b == 8) or (s == 7 and b == 9)):
        return "SIFEI"
    if season == 1 and ((s == 8 and b == 0) or (s == 9 and b == 11)):
        return "SIFEI"
    if season == 2 and ((s == 0 and b == 2) or (s == 1 and b == 3)):
        return "SIFEI"
    if season == 3 and ((s == 2 and b == 6) or (s == 3 and b == 5)):
        return "SIFEI"
    # 四离：春分/夏至/秋分/冬至前一日（term 5,11,17,23）
    for idx in (5, 11, 17, 23):
        t = _term(y, idx)
        if (d0 + _dt.timedelta(days=1)) == _dt.date(t.year, t.month, t.day):
            return "SILI"
    # 四绝：立春/立夏/立秋/立冬前一日（term 2,8,14,20）
    for idx in (2, 8, 14, 20):
        t = _term(y, idx)
        if (d0 + _dt.timedelta(days=1)) == _dt.date(t.year, t.month, t.day):
            return "SIJUE"
    return None


def _season_index(dt):
    """d(HuangLi)：0春 1夏 2秋 3冬。"""
    idx = _next_term_index(dt, inclusive=True)
    if 3 <= idx <= 8:
        return 0
    if 9 <= idx <= 14:
        return 1
    if 15 <= idx <= 20:
        return 2
    return 3


def _animal_ns(lunar_year, day_stem, day_branch):
    # b(int,int,int)：找最近的 c(干)/f(支) 年份
    target_stem = day_stem + 4
    if target_stem > 9:
        target_stem = day_stem - 6
    target_branch = day_branch + 6
    if target_branch > 11:
        target_branch = day_branch - 6
    e = lunar_year
    for yy in range(lunar_year, 0, -1):
        cy = _cyclical_year(yy)
        if target_stem == cy % 10 and target_branch == cy % 12:
            e = yy
            break
    delta = lunar_year - e + 1
    return delta if delta >= 10 else delta + 60


def _fujiu_info(y, m0, d, dt):
    """三伏/数九：返回 (fujiu, fujiu2)。"""
    fujiu = ""
    fujiu2 = ""
    # 数九：11月(Dec, m0=11)或 0..2月(Jan-Mar)
    if m0 <= 2 or m0 == 11:
        if m0 == 11:
            winter = _term(y, 23)
            if d < winter.day:
                return "", ""
        else:
            winter = _term(y - 1, 23)
        diff = (dt.date() - _dt.date(winter.year, winter.month, winter.day)).days
        if diff < 81:
            n = diff // 9
            dn = diff % 9 + 1
            names = ["一", "二", "三", "四", "五", "六", "七", "八", "九"]
            name = names[n] + "九"
            fujiu = "%s第%d天" % (name, dn)
            start = _dt.date(winter.year, winter.month, winter.day) + _dt.timedelta(days=n * 9)
            end = start + _dt.timedelta(days=8)
            fujiu2 = "%s第%d天(%d月%d日-%d月%d日)" % (name, dn, start.month, start.day, end.month, end.day)
        return fujiu, fujiu2

    # 三伏：6..9月（m0 5..8，同原应用）
    if 5 <= m0 <= 8:
        xiazhi = _term(y, 11)  # 夏至
        if m0 == 5 and d < xiazhi.day:
            return "", ""
        base_date = _dt.date(xiazhi.year, xiazhi.month, xiazhi.day)
        base_lunar = solar_to_lunar(_dt.datetime(xiazhi.year, xiazhi.month, xiazhi.day, 12, 0, 0))
        cd = base_lunar["cyclicalDay"]
        stem = cd % 10
        offset = 6 - stem
        if offset < 0:
            offset = 16 - stem
        start1 = offset + 20  # 初伏起（距夏至天数）
        diff = (dt.date() - base_date).days
        # 立秋
        liqiu = _term(y, 14)
        liqiu_date = _dt.date(liqiu.year, liqiu.month, liqiu.day)
        d3 = (liqiu_date - base_date).days
        liqiu_lunar = solar_to_lunar(_dt.datetime(liqiu.year, liqiu.month, liqiu.day, 12, 0, 0))
        stem2 = liqiu_lunar["cyclicalDay"] % 10
        off2 = 6 - stem2
        if off2 < 0:
            off2 = 16 - stem2
        end_mofu = d3 + off2  # 末伏起（距夏至天数）

        if start1 <= diff < offset + 30:
            dn = diff - start1 + 1
            fujiu = "初伏第%d天" % dn
            s = base_date + _dt.timedelta(days=start1)
            e = s + _dt.timedelta(days=9)
            fujiu2 = "初伏第%d天(%d月%d日-%d月%d日)" % (dn, s.month, s.day, e.month, e.day)
        elif offset + 30 <= diff < end_mofu:
            dn = diff - start1 - 9
            fujiu = "中伏第%d天" % dn
            s = base_date + _dt.timedelta(days=offset + 30)
            e = base_date + _dt.timedelta(days=end_mofu - 1)
            fujiu2 = "中伏第%d天(%d月%d日-%d月%d日)" % (dn, s.month, s.day, e.month, e.day)
        elif end_mofu <= diff:
            dn = diff - end_mofu + 1
            if dn <= 10:
                fujiu = "末伏第%d天" % dn
                s = base_date + _dt.timedelta(days=end_mofu)
                e = s + _dt.timedelta(days=9)
                fujiu2 = "末伏第%d天(%d月%d日-%d月%d日)" % (dn, s.month, s.day, e.month, e.day)
    return fujiu, fujiu2


def build_day(date_obj, time_obj=None):
    if date_obj < MIN_DATE or date_obj > MAX_DATE:
        raise AlmanacError("仅支持 1900-01-31 至 2099-12-31 的公历日期")
    dt = _dt.datetime(date_obj.year, date_obj.month, date_obj.day, 23, 59, 59)
    lunar = solar_to_lunar(dt, False)
    y = dt.year
    m0 = dt.month - 1
    d = dt.day
    jie_idx = m0 * 2
    qi_idx = jie_idx + 1
    jie_t = _term(y, jie_idx)
    qi_t = _term(y, qi_idx)
    jie = jie_idx if same_day(dt, jie_t) else -1
    qi = qi_idx if same_day(dt, qi_t) else -1
    jieqi = jie if jie != -1 else qi
    lunar["jie"] = jie
    lunar["qi"] = qi
    lunar["jieqi"] = jieqi

    # 物候
    interval = _interval_days(dt, jie_t)
    if dt < jie_t:
        i14 = jie_idx - 1
        if i14 < 0:
            i14 = 23
        interval2 = _jdiv(_interval_days(dt, _term(y, i14)), 5)
        if interval2 == 0:
            wuhou = i14
        elif interval2 == 1:
            wuhou = i14 + 24
        else:
            wuhou = i14 + 48
    elif dt < qi_t:
        i15 = _jdiv(interval, 5)
        if i15 == 0:
            wuhou = jie_idx
        elif i15 == 1:
            wuhou = jie_idx + 24
        else:
            wuhou = jie_idx + 48
    else:
        interval3 = _jdiv(_interval_days(dt, qi_t), 5)
        if interval3 == 0:
            wuhou = qi_idx
        elif interval3 == 1:
            wuhou = qi_idx + 24
        else:
            wuhou = qi_idx + 48
    wuhou = max(0, min(71, wuhou))

    # 建除/二十八宿
    days_1901 = (date_obj - _dt.date(1901, 1, 1)).days
    i13 = days_1901 - ((y - 1901) * 12) - m0
    if d >= _term_day(y, jie_idx):
        i13 -= 1
    jianchu = (i13 + 3) % 12
    i14 = (days_1901 % 28) + 5
    xingxiu = (i14 + abs(i14) * 28) % 28
    lunar["xingxiu"] = xingxiu
    lunar["jianchu"] = jianchu

    # 值神
    month_branch = lunar["cyclicalMonth"] % 12
    day_branch = lunar["cyclicalDay"] % 12
    xingshen = 0
    for i, v in enumerate(DATA_XINGSHEN[month_branch]):
        if v == day_branch:
            xingshen = i
            break

    # 冲煞/幸运生肖
    animal = day_branch
    animalzc = day_branch - 6 if day_branch >= 6 else day_branch + 6
    animalfw = day_branch % 4
    animalns = _animal_ns(lunar["lunarYear"], lunar["cyclicalDay"] % 10, day_branch)
    luckyzodiac = LUCKY_ZODIAC[lunar["cyclicalDay"] % 12]

    # 十二时辰吉凶
    row = DATA_SHICHEN_XIONGJI[lunar["cyclicalDay"] % 12]
    year_branch = lunar["cyclicalYear"] % 12
    clash_year = year_branch - 6 if year_branch >= 6 else year_branch + 6
    shichen_ji = [-1 if i == clash_year else row[i] for i in range(12)]
    shichen_gans = []
    for i in range(12):
        gz = _cyclical_time(lunar["cyclicalDay"], i)
        shichen_gans.append(GAN[gz % 10])

    # 宜忌
    yi_labels = []
    yi_notes = []
    ji_labels = []
    ji_notes = []
    yi_obj = None
    ji_obj = None
    # 岁破/上朔优先
    if lunar["cyclicalYear"] % 12 == animalzc:
        yi_labels = [YIJI_AUTO_DATA[0]]
        ji_labels = [YIJI_AUTO_DATA[1]]
        yi_notes = [YIJI_AUTO_LITE[0]]
        ji_notes = [YIJI_AUTO_LITE[1]]
    elif DATA_SHANGSHUORI[lunar["cyclicalYear"] % 10] == lunar["cyclicalDay"]:
        yi_labels = [YIJI_AUTO_DATA[2]]
        ji_labels = [YIJI_AUTO_DATA[3]]
        yi_notes = [YIJI_AUTO_LITE[2]]
        ji_notes = [YIJI_AUTO_LITE[3]]
    else:
        row_hl = _HUANGLI_CN.get("%02d" % month_branch, {}).get("%02d" % lunar["cyclicalDay"])
        if row_hl:
            taishen, jishen_raw, xiongshen_raw, yi_raw, ji_raw = row_hl
            yi_labels, yi_notes = _parse_yiji(yi_raw)
            ji_labels, ji_notes = _parse_yiji(ji_raw)
        else:
            taishen, jishen_raw, xiongshen_raw = "", "", ""
        # 入宅（择日入宅日）
        lm = lunar["lunarMonth"]
        if lm > 12:
            lm -= 12
        yi_ext = None
        if lunar["cyclicalDay"] in DATA_ZERI_RUZHAI[lm - 1]:
            yi_ext = "RUZHAI"
            # 若 yidata 不在“日值月破/日值四废/诸事不宜/大事勿用”里，追加“入宅”
            if not any(x in YIJI_JI_ITEMS for x in yi_labels[:1]):
                yi_labels = yi_labels + ["入宅"]
                yi_notes = yi_notes + ["入宅"]
        # 四离/四绝/四废
        ext2 = _yi_ext(lunar, dt)
        if ext2:
            yi_ext = ext2
        if yi_ext == "RUZHAI":
            pass
        elif yi_ext == "SILI":
            yi_labels = [YIJI_EXT[1]]
            ji_labels = [_REF["ji_ext"][0]]
            yi_notes = [YIJI_EXT_LITE[1]]
            ji_notes = [_REF["ji_ext"][0]]
        elif yi_ext == "SIJUE":
            yi_labels = [YIJI_EXT[2]]
            ji_labels = [_REF["ji_ext"][0]]
            yi_notes = [YIJI_EXT_LITE[2]]
            ji_notes = [_REF["ji_ext"][0]]
        elif yi_ext == "SIFEI":
            yi_labels = [YIJI_EXT[3]]
            ji_labels = [_REF["ji_ext"][0]]
            yi_notes = [YIJI_EXT_LITE[3]]
            ji_notes = [_REF["ji_ext"][0]]

    if not yi_labels:
        # 没有匹配行（极少见）
        yi_labels, ji_labels = [], []

    # 吉神/凶煞
    row_j = _HUANGLI_CN.get("%02d" % month_branch, {}).get("%02d" % lunar["cyclicalDay"])
    if row_j:
        taishen = row_j[0]
        jishen_list = [x for x in row_j[1].split("#") if x]
        xiongshen_list = [x for x in row_j[2].split("#") if x]
    else:
        taishen = ""
        jishen_list = []
        xiongshen_list = []

    # 方位
    fw = DATA_FANWEI[lunar["cyclicalDay"] % 10]
    directions = {
        "喜神": FANWEI[fw[0]],
        "福神": FANWEI[fw[1]],
        "财神": FANWEI[fw[2]],
        "贵神": FANWEI[fw[3]],
        "阴贵神": FANWEI[fw[4]],
        "生门": FANWEI[DATA_FANWEI_SHENGMEN[lunar["cyclicalDay"]]],
    }

    # 彭祖百忌
    stem = lunar["cyclicalDay"] % 10
    branch = lunar["cyclicalDay"] % 12
    pengzu = {
        "gan_label": _REF["pz_gan_label"][stem],
        "gan_desc": _REF["pz_gan_desc"][stem],
        "zhi_label": _REF["pz_zhi_label"][branch],
        "zhi_desc": _REF["pz_zhi_desc"][branch],
        "jianchu_label": _REF["pz_jianchu_label"][jianchu],
        "jianchu_desc": _REF["pz_jianchu_desc"][jianchu],
    }
    # 日禄
    lu_hu = -1
    lu_jin = -1
    for a_, b_ in DATA_JIANLU:
        if a_ == stem:
            lu_hu = b_
        if b_ == branch:
            lu_jin = a_
    rilu = (ZHI[lu_hu] + "命互禄") if lu_hu >= 0 else ""

    # 金符经
    jinfujing_idx = ((((month_branch % 3) + 1) % 3) + lunar["cyclicalDay"]) % 9
    jinfujing_name = _REF["jinfujing_names"][jinfujing_idx]
    jinfujing_desc = _REF["jinfujing_desc"][jinfujing_idx]

    # 六曜
    liuyao_idx = (((lunar["lunarMonth"] - 1) % 6) + (lunar["lunarDay"] - 1)) % 6
    liuyao_name = _REF["liuyao_names"][liuyao_idx]

    # 三伏/数九
    fujiu, fujiu2 = _fujiu_info(y, m0, d, dt)

    # 节日（需要 jie 字段）
    festivals = festivals_for(lunar, dt)

    # 特殊日
    specials = _special_days(lunar, dt)
    if JIANCHU[jianchu] == "破" and not any(x["name"] == "破日" for x in specials):
        specials.append({
            "id": 0,
            "name": "破日",
            "detail": "忌",
            "explain": "建除十二神中的破日，传统上忌行大事。",
        })
    season = _season_index(dt)
    is_qilin = xingxiu == [21, 5, 8, 13][season]
    is_fenghuang = xingxiu == [11, 17, 16, 18][season]

    # 五行
    rigan = _REF["rigan_wuxing"][stem]
    rizhi = _REF["rizhi_wuxing"][branch]
    nayin = NAYIN[((lunar["cyclicalDay"] % 60) - (lunar["cyclicalDay"] % 60) % 2) // 2]

    # 四柱（按查询时间；默认当前时钟）
    if time_obj is None:
        now = _dt.datetime.now()
        hour = now.hour
        minute = now.minute
    else:
        hour = time_obj.hour
        minute = time_obj.minute
    qdt = _dt.datetime(y, dt.month, d, hour, minute, 0)
    ql = solar_to_lunar(qdt, False)
    sizhu = {
        "year": _gz(ql["cyclicalYear"]),
        "month": _gz(ql["cyclicalMonth"]),
        "day": _gz(ql["cyclicalDay"]),
        "hour": _gz(ql["cyclicalTime"]),
        "hour_zhi": ZHI[(hour + 1) // 2 if hour != 23 else 0] + "时",
        "time": "%02d:%02d" % (hour, minute),
    }
    # 当前时辰（按查询时间）
    lt = 12 if hour == 23 else (hour + 1) // 2
    lt_disp = 0 if lt == 12 else lt
    hour_xs_row = DATA_XINGSHEN[lunar["cyclicalDay"] % 12]
    def _hour_xingshen(branch_idx):
        pos = hour_xs_row.index(branch_idx)
        return {"name": XINGSHEN[pos], "type": XINGSHEN_DAO[pos]}
    cur_shichen = {
        "zhi": ZHI[lt_disp],
        "gan": shichen_gans[lt_disp],
        "ganzhi": shichen_gans[lt_disp] + ZHI[lt_disp],
        "ji": shichen_ji[lt_disp] == 1,
        "label": "吉" if shichen_ji[lt_disp] == 1 else "凶",
        "range": "%02d:00-%02d:59" % (23 if lt_disp == 0 else lt_disp * 2 - 1, lt_disp * 2),
        "zhishen": _hour_xingshen(lt_disp),
    }
    shichen = []
    for i in range(12):
        xs = _hour_xingshen(i)
        shichen.append({
            "zhi": ZHI[i],
            "gan": shichen_gans[i],
            "ganzhi": shichen_gans[i] + ZHI[i],
            "ji": shichen_ji[i] == 1,
            "label": "吉" if shichen_ji[i] == 1 else "凶",
            "range": "%02d:00-%02d:59" % (23 if i == 0 else i * 2 - 1, i * 2),
            "zhishen": xs["name"],
            "zhishen_type": xs["type"],
        })

    # 文本型字段
    week_cn = WEEK_CN[lunar["week"] - 1]
    week_en = WEEK_EN[lunar["week"] - 1]
    lunar_month_cn = _lunar_month_cn(lunar["lunarMonth"])
    lunar_day_cn = _lunar_day_cn(lunar["lunarDay"])
    lunar_year_gz = _gz(lunar["cyclicalYear"])
    lunar_date_str = "%s年%s%s" % (lunar_year_gz, lunar_month_cn, lunar_day_cn)
    zodiac = ANIMALS[_animal_index(lunar["lunarYear"])]
    lunar_str = "%s年%s%s" % (zodiac, lunar_month_cn, "大" if lunar["maxLunarDays"] == 30 else "小")
    jieqi_name = TERM_NAMES[jieqi] if jieqi != -1 else ""
    jieqi_time_str = ""
    if jieqi != -1:
        tcal = jie_t if jie != -1 else qi_t
        jieqi_time_str = "%s(%02d/%02d %02d:%02d:%02d)" % (
            TERM_NAMES[jieqi], tcal.month, tcal.day, tcal.hour, tcal.minute, tcal.second)
    chong_text = "%s日冲%s" % (ANIMALS[animal], ANIMALS[animalzc])
    sha_text = "煞%s%s岁" % (CHONGSHA_FANWEI[animalfw], animalns)
    chongsha_text = "%s %s" % (chong_text, sha_text)

    # 下一个节气（给“距X天”）
    next_idx = _next_term_index(dt, inclusive=False)
    if next_idx == jie_idx:
        next_t = jie_t
    elif next_idx == qi_idx:
        next_t = qi_t
    else:
        ny = y
        nm = m0 + 1
        if nm > 11:
            nm = 0
            ny += 1
        next_t = _term(ny, nm * 2)
    days_to_next = (next_t.date() - date_obj).days
    if days_to_next < 0:
        days_to_next = 0
    # 上一个已过的节气（用于“当日节气：X已过（M/D X）”）
    prev_idx = None
    prev_t = None
    for yy in (y - 1, y):
        for i in range(24):
            t = _term(yy, i)
            if t.date() <= date_obj and (prev_t is None or t > prev_t):
                prev_idx = i
                prev_t = t

    result = {
        "date": date_obj.isoformat(),
        "weekday": week_cn,
        "weekday_en": week_en,
        "weekday_index": lunar["week"],
        "week_of_year": date_obj.isocalendar()[1],
        "is_weekend": lunar["isWeekEnd"],
        "lunar": {
            "year": lunar["lunarYear"],
            "month": lunar["lunarMonth"],
            "day": lunar["lunarDay"],
            "is_leap_month": lunar["isLeapMonth"],
            "month_cn": lunar_month_cn,
            "day_cn": lunar_day_cn,
            "year_ganzhi": lunar_year_gz,
            "zodiac": zodiac,
            "month_days": lunar["maxLunarDays"],
            "month_size": "大" if lunar["maxLunarDays"] == 30 else "小",
            "full": lunar_date_str,
            "summary": lunar_str,
        },
        "ganzhi": {
            "year": _gz(lunar["cyclicalYear"]),
            "month": _gz(lunar["cyclicalMonth"]),
            "day": _gz(lunar["cyclicalDay"]),
            "year_index": lunar["cyclicalYear"],
            "month_index": lunar["cyclicalMonth"],
            "day_index": lunar["cyclicalDay"],
        },
        "sizhu": sizhu,
        "wuxing": {
            "day_gan": GAN[stem],
            "day_gan_wuxing": rigan,
            "day_zhi": ZHI[branch],
            "day_zhi_wuxing": rizhi,
            "nayin": nayin,
            "summary": "天干%s%s 地支%s%s 纳音%s" % (GAN[stem], rigan, ZHI[branch], rizhi, nayin),
        },
        "yi": yi_labels,
        "yi_notes": yi_notes,
        "ji": ji_labels,
        "ji_notes": ji_notes,
        "chongsha": {
            "chong": ANIMALS[animalzc],
            "sha": CHONGSHA_FANWEI[animalfw],
            "age": animalns,
            "chong_text": chong_text,
            "sha_text": sha_text,
            "text": chongsha_text,
            "day_zodiac": ANIMALS[animal],
        },
        "zhishen": {
            "name": XINGSHEN[xingshen],
            "type": XINGSHEN_DAO[xingshen],
            "analysis": _REF["xingshen_analysis"][xingshen],
        },
        "jianchu": {
            "index": jianchu,
            "name": JIANCHU[jianchu],
            "day": JIANCHU[jianchu] + "日",
            "analysis": _REF["jianchu_analysis"][jianchu],
            "pengzu": _REF["pz_jianchu_label"][jianchu],
            "pengzu_desc": _REF["pz_jianchu_desc"][jianchu],
        },
        "xingxiu": {
            "index": xingxiu,
            "short": XINGXIU[xingxiu],
            "full": XINGXIU_FULL[xingxiu],
            "yi": _REF["xingxiu_yi"][xingxiu],
            "ji": _REF["xingxiu_ji"][xingxiu],
            "analysis": _REF["xingxiu_analysis"][xingxiu],
        },
        "jishen": jishen_list,
        "jishen_notes": [_jishen_note(x) for x in jishen_list],
        "xiongshen": xiongshen_list,
        "xiongshen_notes": [_xiongshen_note(x) for x in xiongshen_list],
        "taishen": taishen,
        "pengzu": pengzu,
        "directions": directions,
        "lucky_zodiac": [ANIMALS[i] for i in luckyzodiac],
        "shichen": shichen,
        "current_shichen": cur_shichen,
        "special_days": specials,
        "is_qilin": is_qilin,
        "is_fenghuang": is_fenghuang,
        "festivals": festivals,
        "is_holiday": bool(lunar["isWeekEnd"] or any(x["level"] == 0 for x in festivals)),
        "wuhou": WUHOU[wuhou],
        "wuhou_index": wuhou,
        "jinfujing": {"name": jinfujing_name, "desc": jinfujing_desc},
        "liuyao": liuyao_name,
        "rilu": rilu,
        "fujiu": fujiu,
        "fujiu_range": fujiu2,
        "jieqi": {
            "today": jieqi_name,
            "today_index": jieqi,
            "today_time": jieqi_time_str,
            "prev": ({
                "name": TERM_NAMES[prev_idx],
                "time": prev_t.strftime("%Y-%m-%d %H:%M:%S"),
                "days_ago": (date_obj - prev_t.date()).days,
            } if prev_idx is not None else None),
            "next": {
                "name": TERM_NAMES[next_idx],
                "time": next_t.strftime("%Y-%m-%d %H:%M:%S"),
                "days": days_to_next,
            },
        },
    }
    return result


def _jishen_note(name):
    try:
        i = _REF["jishen_key"].index(name)
        return _REF["jishen_value"][i]
    except ValueError:
        return ""


def _xiongshen_note(name):
    try:
        i = _REF["xiongshen_key"].index(name)
        return _REF["xiongshen_value"][i]
    except ValueError:
        return ""


def _special_days(lunar, dt):
    out = []

    def add(i, name, detail=None):
        out.append({
            "id": i,
            "name": name,
            "detail": detail if detail is not None else SPECIAL_DESC.get(i, ""),
            "explain": SPECIAL_DESC.get(i, ""),
        })

    if is_chikou(lunar):
        add(1, SPECIAL_NAMES[0])
    if is_da_kongwang(lunar):
        add(2, "大空亡日")
    elif is_xiao_kongwang(lunar):
        add(2, "小空亡日")
    if is_si_fang_hao(lunar):
        add(3, SPECIAL_NAMES[2])
    if is_tian_xiu_fei(lunar):
        add(4, SPECIAL_NAMES[3])
    if is_si_bu_xiang(lunar):
        add(5, SPECIAL_NAMES[4])
    if is_shi_e_da_bai(lunar):
        add(6, SPECIAL_NAMES[5])
    if is_fu_duan(lunar):
        add(7, SPECIAL_NAMES[6])
    if is_shang_wu(lunar):
        add(8, "上兀日")
    elif is_xia_wu(lunar):
        add(8, "下兀日")
    if is_shang_shuo(lunar):
        add(9, SPECIAL_NAMES[8])
    if is_huo_xing(lunar):
        add(10, SPECIAL_NAMES[9])
    if is_chang_duan_xing(lunar):
        add(11, SPECIAL_NAMES[10])
    if is_jiu_tu_gui(lunar):
        add(12, SPECIAL_NAMES[11])
    if is_mie_mo(lunar):
        add(13, SPECIAL_NAMES[12])
    if is_shui_hen(lunar):
        add(14, SPECIAL_NAMES[13])
    # 15 人神所在日：每天都有
    add(15, SPECIAL_NAMES[14], REN_SHEN[lunar["lunarDay"] - 1])
    if is_xian_xian_si_zang(lunar):
        add(16, SPECIAL_NAMES[15])
    if is_yang_gong_ji(lunar):
        add(17, SPECIAL_NAMES[16])
    if is_yue_ji(lunar):
        add(18, SPECIAL_NAMES[17])
    if is_tanbing(lunar):
        add(19, SPECIAL_NAMES[18])
    if is_shen_hao(lunar):
        add(20, "神号日")
    elif is_gui_ku(lunar):
        add(20, "鬼哭日")
    if is_tian_she(lunar, dt):
        add(21, SPECIAL_NAMES[20])
    return out


# ---------------------------------------------------------------------------
# 格式化
# ---------------------------------------------------------------------------

def format_day_text(d):
    lines = []

    def bullet(label, value):
        lines.append("• %s：%s" % (label, value))

    def join(items, empty="无"):
        return "、".join(items) if items else empty

    lines.append("农历：%s（%s）" % (d["lunar"]["full"], d["lunar"]["summary"]))
    sz = d["sizhu"]
    bullet("干支", "%s年 %s月 %s日；当前 %s 时柱 %s" % (
        sz["year"], sz["month"], sz["day"], sz["time"], sz["hour"]))
    bullet("值神", "%s（%s）｜建除：%s｜星宿：%s" % (
        d["zhishen"]["name"], d["zhishen"]["type"], d["jianchu"]["day"], d["xingxiu"]["full"]))
    chong = d["chongsha"]
    bullet("冲煞", "%s，煞%s，%s 岁" % (chong["chong_text"], chong["sha"], chong["age"]))
    bullet("宜", join(d["yi"]))
    bullet("忌", join(d["ji"]))
    bullet("吉神宜趋", join(d["jishen"]))
    bullet("凶煞宜忌", join(d["xiongshen"]))
    bullet("胎神", d["taishen"] or "无")
    pz = []
    for x in (d["pengzu"]["gan_label"], d["pengzu"]["zhi_label"]):
        pz.append(x.replace(" ", "，", 1) if " " in x else x)
    bullet("彭祖百忌", "；".join(pz))
    dirs = d["directions"]
    bullet("方位", "、".join("%s%s" % (k, dirs[k]) for k in (
        "喜神", "福神", "财神", "贵神", "阴贵神", "生门")))
    wx = d["wuxing"]
    bullet("五行/纳音", "天干%s%s，地支%s%s，%s" % (
        wx["day_gan"], wx["day_gan_wuxing"], wx["day_zhi"], wx["day_zhi_wuxing"], wx["nayin"]))
    bullet("日禄/金符经", "%s｜%s" % (d["rilu"] or "无", d["jinfujing"]["name"]))
    bullet("物候", "%s｜六曜：%s" % (d["wuhou"], d["liuyao"]))
    bullet("幸运生肖", join(d["lucky_zodiac"]))
    jq = d["jieqi"]
    nxt = jq["next"]
    if jq["today"]:
        term_part = "今日%s" % jq["today"]
    elif jq.get("prev"):
        prev = jq["prev"]
        md = prev["time"][5:10].replace("-", "/")
        term_part = "%s已过（%s %s）" % (prev["name"], md, prev["name"])
    else:
        term_part = "无"
    bullet("当日节气", "%s｜下一节气：%s，%s，%d 天后" % (
        term_part, nxt["name"], nxt["time"], nxt["days"]))
    bullet("节日", join([x["name"] for x in d["festivals"]]))

    def special_label(x):
        if x["name"] == "人神所在日" and x.get("detail"):
            return "%s（%s）" % (x["name"], x["detail"])
        if x["name"] == "破日":
            return "破日（忌）"
        return x["name"]

    bullet("特殊日", join([special_label(x) for x in d["special_days"]]))
    lines.append("")
    cs = d["current_shichen"]
    lines.append("当前时辰：%s（%s，%s）" % (cs["ganzhi"], cs["range"], cs["label"]))
    lines.append("")
    lines.append("时辰吉凶：" + "、".join(
        "%s%s%s" % (x["gan"], x["zhi"], x["label"]) for x in d["shichen"]))
    return "\n".join(lines)


def format_month_text(month_str):
    y, m = _parse_month(month_str)
    first = _dt.date(y, m, 1)
    next_month = _dt.date(y + 1, 1, 1) if m == 12 else _dt.date(y, m + 1, 1)
    days = (next_month - first).days
    lines = ["%04d年%02d月" % (y, m), "日  星期  农历/节日/节气          日干支  宜(前6)  忌(前6)  冲煞"]
    for i in range(days):
        d = first + _dt.timedelta(days=i)
        a = build_day(d)
        label = _calendar_label(a)
        yi6 = " ".join(a["yi"][:6])
        ji6 = " ".join(a["ji"][:6])
        lines.append("%02d  %s  %-18s  %s  %s  %s  %s" % (
            d.day, a["weekday"][-2:], label, a["ganzhi"]["day"], yi6, ji6, a["chongsha"]["text"]))
    return "\n".join(lines)


_IMG_BG = (246, 241, 230)
_IMG_CARD = (255, 253, 247)
_IMG_BORDER = (226, 214, 190)
_IMG_RED = (181, 58, 49)
_IMG_DARK_RED = (150, 43, 36)
_IMG_GOLD = (196, 155, 75)
_IMG_GREEN = (47, 122, 69)
_IMG_TEXT = (45, 42, 36)
_IMG_MUTED = (128, 112, 88)


def _find_cjk_font():
    declared = os.environ.get("HUANGLI_FONT")
    candidates = []
    if declared:
        candidates.append(declared)
    candidates += [
        "/usr/share/fonts/wqy-zenhei/wqy-zenhei.ttc",
        "/usr/share/fonts/truetype/wqy/wqy-zenhei.ttc",
        "/usr/share/fonts/wqy-zenhei/wqy-zenhei.ttf",
        "C:/Windows/Fonts/msyh.ttc",
        "C:/Windows/Fonts/msyhbd.ttc",
        "C:/Windows/Fonts/simhei.ttf",
    ]
    for path in candidates:
        if os.path.isfile(path):
            return path
    roots = ["/usr/share/fonts", "/usr/local/share/fonts", "C:/Windows/Fonts"]
    for root in roots:
        if not os.path.isdir(root):
            continue
        for dirpath, _dirs, files in os.walk(root):
            for name in files:
                low = name.lower()
                if low.endswith((".ttf", ".ttc", ".otf")) and any(
                        k in low for k in ("wqy", "noto", "sourcehan", "simhei", "msyh", "simsun", "droidsansfallback")):
                    return os.path.join(dirpath, name)
    return None


def _wrap_px(draw, text, font, max_width):
    """按像素宽度折行；有空格分隔的词（如宜忌项）尽量整词换行，空行保留。"""
    lines = []
    for para in text.split("\n"):
        if not para:
            lines.append("")
            continue
        tokens = para.split(" ")
        cur = ""
        for tok in tokens:
            trial = tok if not cur else cur + " " + tok
            if draw.textlength(trial, font=font) <= max_width:
                cur = trial
                continue
            if cur:
                lines.append(cur)
                cur = ""
            if draw.textlength(tok, font=font) <= max_width:
                cur = tok
            else:
                for ch in tok:
                    trial = cur + ch
                    if cur and draw.textlength(trial, font=font) > max_width:
                        lines.append(cur)
                        cur = ch
                    else:
                        cur = trial
        if cur:
            lines.append(cur)
    return lines


def _draw_lines(draw, lines, x, y, font, fill, line_height):
    for line in lines:
        draw.text((x, y), line, font=font, fill=fill)
        y += line_height
    return y


def _render_procedural_image(day, out_path):
    """备用：完全由程序和字体渲染的卡片式黄历。"""
    try:
        from PIL import Image, ImageDraw, ImageFont
    except Exception as exc:
        raise AlmanacError("生成图片需要 Pillow（ACS 沙箱自带 py3-pillow）：%s" % exc)
    font_path = _find_cjk_font()
    if not font_path:
        raise AlmanacError("找不到中文字体（需要 WQY Zen Hei 或 Noto CJK）")

    def font(size):
        return ImageFont.truetype(font_path, size)

    W, H = 1080, 2320
    img = Image.new("RGB", (W, H), _IMG_BG)
    draw = ImageDraw.Draw(img)

    # ---------------- 顶部红色信息区 ----------------
    draw.rectangle([0, 0, W, 400], fill=_IMG_RED)
    draw.rectangle([0, 0, W, 10], fill=_IMG_DARK_RED)
    draw.ellipse([760, -120, 1250, 370], fill=(191, 76, 63))
    draw.text((50, 38), "老黄历", font=font(44), fill=(250, 222, 160))
    year_month = day["date"][:7].replace("-", "年") + "月"
    draw.text((W - 60, 50), year_month, font=font(30), fill=(255, 235, 220), anchor="ra")

    draw.text((50, 120), "%02d" % int(day["date"][8:10]), font=font(170), fill=(255, 250, 238))
    hx = 260
    draw.text((hx, 140), day["weekday"], font=font(44), fill=(255, 245, 225))
    draw.text((hx, 205), day["lunar"]["full"], font=font(36), fill=(255, 245, 225))
    draw.text((hx, 262), "%s年 %s月 %s日" % (
        day["ganzhi"]["year"], day["ganzhi"]["month"], day["ganzhi"]["day"]),
        font=font(27), fill=(255, 232, 214))
    fest = "、".join(x["name"] for x in day["festivals"][:2])
    tail = "距%s%d天" % (day["jieqi"]["next"]["name"], day["jieqi"]["next"]["days"])
    if fest:
        tail += " · " + fest
    draw.text((hx, 305), tail, font=font(24), fill=(255, 225, 205))

    # ---------------- 第一行：值神 / 方位罗盘 / 冲煞 ----------------
    y0 = 420
    # 值神
    draw.rounded_rectangle([40, y0, 310, y0 + 260], radius=22, fill=_IMG_CARD, outline=_IMG_BORDER, width=2)
    draw.text((62, y0 + 20), "值神", font=font(24), fill=_IMG_GOLD)
    draw.text((175, y0 + 52), day["zhishen"]["type"], font=font(28), fill=_IMG_GREEN if day["zhishen"]["type"] == "黄道" else _IMG_RED, anchor="ma")
    draw.text((175, y0 + 92), day["zhishen"]["name"], font=font(62), fill=_IMG_TEXT, anchor="ma")
    draw.text((175, y0 + 185), "%s日 · %s" % (day["jianchu"]["name"], day["xingxiu"]["full"]),
              font=font(23), fill=_IMG_MUTED, anchor="ma")
    draw.text((175, y0 + 220), "建除 / 星宿", font=font(20), fill=_IMG_MUTED, anchor="ma")

    # 方位罗盘
    draw.rounded_rectangle([330, y0, 770, y0 + 260], radius=22, fill=_IMG_CARD, outline=_IMG_BORDER, width=2)
    cx, cy, rr = 550, y0 + 95, 66
    draw.ellipse([cx - rr, cy - rr, cx + rr, cy + rr], fill=(250, 242, 222), outline=_IMG_GOLD, width=5)
    draw.ellipse([cx - rr + 12, cy - rr + 12, cx + rr - 12, cy + rr - 12], outline=(190, 70, 60), width=2)
    for ang, lab in ((0, "北"), (90, "东"), (180, "南"), (270, "西")):
        import math
        rad = math.radians(ang)
        tx = cx + math.sin(rad) * (rr - 20)
        ty = cy - math.cos(rad) * (rr - 20)
        draw.text((tx, ty), lab, font=font(17), fill=(120, 95, 65), anchor="mm")
    draw.text((cx, cy), "吉方", font=font(26), fill=_IMG_RED, anchor="mm")
    d = day["directions"]
    compass_items = [("喜", d["喜神"]), ("财", d["财神"]), ("贵", d["贵神"]), ("生", d["生门"])]
    for i, (lab, direction) in enumerate(compass_items):
        col = i % 2
        row = i // 2
        bx = 350 + col * 210
        by = y0 + 180 + row * 36
        draw.ellipse([bx, by + 2, bx + 28, by + 30], fill=_IMG_GOLD)
        draw.text((bx + 14, by + 16), lab, font=font(18), fill=(255, 255, 255), anchor="mm")
        draw.text((bx + 36, by + 2), direction, font=font(24), fill=_IMG_TEXT)

    # 冲煞
    draw.rounded_rectangle([790, y0, 1040, y0 + 260], radius=22, fill=_IMG_CARD, outline=_IMG_BORDER, width=2)
    draw.text((915, y0 + 20), "冲煞", font=font(24), fill=_IMG_GOLD, anchor="ma")
    draw.text((915, y0 + 62), day["chongsha"]["chong_text"], font=font(38), fill=_IMG_RED, anchor="ma")
    draw.text((915, y0 + 114), day["chongsha"]["sha_text"], font=font(30), fill=_IMG_TEXT, anchor="ma")
    draw.text((915, y0 + 180), "幸运生肖", font=font(22), fill=_IMG_MUTED, anchor="ma")
    draw.text((915, y0 + 210), " ".join(day["lucky_zodiac"]), font=font(30), fill=_IMG_GREEN, anchor="ma")

    # ---------------- 宜 / 忌 ----------------
    def list_card(y, label, items, color):
        body_font = font(30)
        lines = _wrap_px(draw, " ".join(items) if items else "（无）", body_font, 840)
        line_h = 40
        card_h = 90 + len(lines) * line_h
        draw.rounded_rectangle([40, y, 1040, y + card_h], radius=22, fill=_IMG_CARD, outline=_IMG_BORDER, width=2)
        draw.rounded_rectangle([40, y, 52, y + card_h], radius=6, fill=color)
        draw.ellipse([68, y + 24, 128, y + 84], fill=color)
        draw.text((98, y + 54), label, font=font(32), fill=(255, 255, 255), anchor="mm")
        _draw_lines(draw, lines, 150, y + 26, body_font, _IMG_TEXT, line_h)
        return y + card_h

    y1 = list_card(700, "宜", day["yi"], _IMG_GREEN)
    y2 = list_card(y1 + 20, "忌", day["ji"], _IMG_RED)

    # ---------------- 五行 / 方位明细 ----------------
    y3 = y2 + 20
    draw.rounded_rectangle([40, y3, 510, y3 + 300], radius=22, fill=_IMG_CARD, outline=_IMG_BORDER, width=2)
    draw.text((62, y3 + 18), "今日五行", font=font(24), fill=_IMG_GOLD)
    wx = day["wuxing"]
    wuxing_rows = [
        ("天干", wx["day_gan"] + wx["day_gan_wuxing"]),
        ("地支", wx["day_zhi"] + wx["day_zhi_wuxing"]),
        ("纳音", wx["nayin"]),
        ("廿八宿", day["xingxiu"]["short"]),
        ("十二神", day["jianchu"]["name"]),
        ("日禄", day["rilu"] or "—"),
        ("金符经", day["jinfujing"]["name"]),
    ]
    for i, (k, v) in enumerate(wuxing_rows):
        yy = y3 + 54 + i * 34
        draw.text((64, yy), k, font=font(23), fill=_IMG_MUTED)
        draw.text((160, yy - 2), v, font=font(25), fill=_IMG_TEXT)

    draw.rounded_rectangle([530, y3, 1040, y3 + 300], radius=22, fill=_IMG_CARD, outline=_IMG_BORDER, width=2)
    draw.text((552, y3 + 18), "吉神方位", font=font(24), fill=_IMG_GOLD)
    direction_rows = [
        ("喜神", d["喜神"]), ("福神", d["福神"]),
        ("财神", d["财神"]), ("贵神", d["贵神"]),
        ("阴贵神", d["阴贵神"]), ("生门", d["生门"]),
    ]
    for i, (k, v) in enumerate(direction_rows):
        col = i % 2
        row = i // 2
        xx = 556 + col * 240
        yy = y3 + 58 + row * 58
        draw.text((xx, yy), k, font=font(23), fill=_IMG_MUTED)
        draw.text((xx + 82, yy - 4), v, font=font(30), fill=_IMG_TEXT)
    draw.text((552, y3 + 238), "物候  " + day["wuhou"], font=font(24), fill=_IMG_TEXT)
    draw.text((552, y3 + 270), "六曜  " + day["liuyao"], font=font(22), fill=_IMG_MUTED)

    # ---------------- 四柱 / 彭祖 ----------------
    y4 = y3 + 320
    draw.rounded_rectangle([40, y4, 510, y4 + 250], radius=22, fill=_IMG_CARD, outline=_IMG_BORDER, width=2)
    draw.text((62, y4 + 18), "今日四柱  " + day["sizhu"]["time"], font=font(24), fill=_IMG_GOLD)
    pillars = [
        ("年", day["sizhu"]["year"]),
        ("月", day["sizhu"]["month"]),
        ("日", day["sizhu"]["day"]),
        ("时", day["sizhu"]["hour"]),
    ]
    for i, (lab, gz) in enumerate(pillars):
        xx = 95 + i * 105
        draw.text((xx, y4 + 68), lab, font=font(22), fill=_IMG_MUTED, anchor="ma")
        draw.text((xx, y4 + 102), gz[0], font=font(50), fill=_IMG_TEXT, anchor="ma")
        draw.text((xx, y4 + 162), gz[1], font=font(50), fill=_IMG_TEXT, anchor="ma")

    draw.rounded_rectangle([530, y4, 1040, y4 + 250], radius=22, fill=_IMG_CARD, outline=_IMG_BORDER, width=2)
    draw.text((552, y4 + 18), "彭祖百忌", font=font(24), fill=_IMG_GOLD)
    p_font = font(28)
    p_lines = _wrap_px(draw, day["pengzu"]["gan_label"], p_font, 450) + _wrap_px(draw, day["pengzu"]["zhi_label"], p_font, 450)
    _draw_lines(draw, p_lines, 552, y4 + 64, p_font, _IMG_TEXT, 38)

    # ---------------- 吉星 / 凶煞 ----------------
    y5 = y4 + 270
    draw.rounded_rectangle([40, y5, 660, y5 + 220], radius=22, fill=_IMG_CARD, outline=_IMG_BORDER, width=2)
    draw.text((62, y5 + 18), "每日吉星", font=font(24), fill=_IMG_GOLD)
    j_font = font(26)
    j_lines = _wrap_px(draw, " ".join(day["jishen"]) if day["jishen"] else "（无）", j_font, 570)
    _draw_lines(draw, j_lines, 62, y5 + 62, j_font, _IMG_GREEN, 36)

    draw.rounded_rectangle([680, y5, 1040, y5 + 220], radius=22, fill=_IMG_CARD, outline=_IMG_BORDER, width=2)
    draw.text((702, y5 + 18), "凶煞宜忌", font=font(24), fill=_IMG_GOLD)
    x_font = font(24)
    x_lines = _wrap_px(draw, " ".join(day["xiongshen"]) if day["xiongshen"] else "（无）", x_font, 310)
    _draw_lines(draw, x_lines, 702, y5 + 62, x_font, _IMG_RED, 32)

    # ---------------- 十二时辰 ----------------
    y6 = y5 + 240
    draw.rounded_rectangle([40, y6, 1040, y6 + 180], radius=22, fill=_IMG_CARD, outline=_IMG_BORDER, width=2)
    draw.text((62, y6 + 16), "十二时辰吉凶", font=font(24), fill=_IMG_GOLD)
    cur_zhi = day["current_shichen"]["zhi"]
    for i, h in enumerate(day["shichen"]):
        xx = 95 + i * 79
        if h["zhi"] == cur_zhi:
            draw.rounded_rectangle([xx - 34, y6 + 52, xx + 34, y6 + 166], radius=14, fill=(251, 238, 220), outline=_IMG_GOLD, width=2)
        draw.text((xx, y6 + 58), h["zhi"], font=font(30), fill=_IMG_TEXT, anchor="ma")
        draw.text((xx, y6 + 98), h["gan"], font=font(24), fill=_IMG_MUTED, anchor="ma")
        draw.text((xx, y6 + 132), h["label"], font=font(26), fill=_IMG_GREEN if h["ji"] else _IMG_RED, anchor="ma")

    # ---------------- 页脚 ----------------
    draw.text((W // 2, 2242), "老黄历技能 · 离线数据 · 仅供传统民俗参考", font=font(20), fill=_IMG_MUTED, anchor="ma")

    os.makedirs(os.path.dirname(os.path.abspath(out_path)) or ".", exist_ok=True)
    img.save(out_path, "PNG", optimize=True)
    return os.path.abspath(out_path)


def render_almanac_image(day, out_path):
    """按原应用黄历页版式渲染图片：以页面模板为底，动态重绘日期与黄历数据。"""
    template = os.path.join(DATA_DIR, "page_template.jpg")
    if not os.path.isfile(template):
        return _render_procedural_image(day, out_path)
    try:
        from PIL import Image, ImageDraw, ImageFont
    except Exception as exc:
        raise AlmanacError("生成图片需要 Pillow（ACS 沙箱自带 py3-pillow）：%s" % exc)
    font_path = _find_cjk_font()
    if not font_path:
        raise AlmanacError("找不到中文字体（需要 WQY Zen Hei 或 Noto CJK）")
    img = Image.open(template).convert("RGB")
    if img.size != (1080, 2400):
        img = img.resize((1080, 2400))
    draw = ImageDraw.Draw(img)

    RED = (207, 88, 82)
    BG = (248, 245, 240)
    BEIGE = (232, 217, 198)
    WHITE = (255, 255, 255)
    GREEN = (58, 128, 55)
    DARK = (31, 31, 31)
    BROWN = (146, 110, 70)
    PILL = (255, 251, 235)

    def F(size):
        return ImageFont.truetype(font_path, size)

    def fit(text, size, max_width, min_size=12):
        while size > min_size:
            f = F(size)
            if draw.textlength(text, font=f) <= max_width:
                return f
            size -= 1
        return F(min_size)

    def clear(x0, y0, x1, y1, color):
        draw.rectangle([x0, y0, x1, y1], fill=color)

    def put(text, x, y, size, color, max_width=None, anchor="mm", stroke=0):
        f = fit(text, size, max_width) if max_width else F(size)
        draw.text((x, y), text, font=f, fill=color, anchor=anchor, stroke_width=stroke)

    # 顶部状态栏时间
    clear(60, 25, 195, 80, RED)
    draw.text((68, 52), day["sizhu"]["time"], font=F(34), fill=(255, 255, 255), anchor="lm", stroke_width=1)

    # 年月胶囊
    clear(340, 312, 740, 390, BG)
    draw.rounded_rectangle([360, 318, 722, 378], radius=28, fill=PILL)
    y, m = day["date"][0:4], int(day["date"][5:7])
    put("%s年%d月" % (y, m), 520, 348, 46, BROWN, max_width=280)
    draw.polygon([(668, 340), (690, 340), (679, 355)], fill=BROWN)

    # 大号日期
    clear(330, 390, 760, 700, BG)
    date_digits = str(int(day["date"][8:10]))
    big_font = F(400)
    bbox = draw.textbbox((0, 0), date_digits, font=big_font)
    glyph = Image.new("RGBA", (bbox[2] - bbox[0], bbox[3] - bbox[1]), (0, 0, 0, 0))
    ImageDraw.Draw(glyph).text((-bbox[0], -bbox[1]), date_digits, font=big_font, fill=GREEN)
    glyph = glyph.crop(glyph.getbbox())
    gw, gh = glyph.size
    target_h = 274
    target_w = int(gw * target_h / gh)
    if len(date_digits) >= 2:
        target_w = 359
    glyph = glyph.resize((target_w, target_h), Image.LANCZOS)
    img.paste(glyph, (555 - target_w // 2, 538 - target_h // 2), glyph)

    # 右侧竖排节日
    clear(995, 296, 1078, 680, BG)
    fest_name = day["festivals"][0]["name"] if day["festivals"] else ""
    if len(fest_name) <= 6:
        v_size, v_step, v_start = 38, 52, 316
    else:
        v_size, v_step, v_start = 30, 43, 320
    for i, ch in enumerate(fest_name[:9]):
        put(ch, 1035, v_start + i * v_step, v_size, DARK)

    # 农历信息行
    clear(0, 845, 322, 968, BG)
    lun_text = "%s(%s)%s" % (day["lunar"]["month_cn"], day["lunar"]["month_size"], day["lunar"]["day_cn"])
    put(lun_text, 161, 884, 46, GREEN, max_width=318, stroke=1)
    put(day["lunar"]["year_ganzhi"] + "年", 161, 940, 36, BROWN)
    clear(326, 845, 752, 968, BEIGE)
    put("距%s%d天" % (day["jieqi"]["next"]["name"], day["jieqi"]["next"]["days"]),
        539, 908, 46, BROWN, max_width=410)
    clear(756, 845, 1080, 968, BG)
    put(day["weekday"], 918, 887, 46, GREEN, max_width=318, stroke=1)
    put(day["weekday_en"].upper(), 918, 938, 40, BROWN)

    # 第一行：值神 / 冲煞
    clear(2, 978, 340, 1173, WHITE)
    put(day["zhishen"]["type"], 171, 1043, 40, GREEN, max_width=300, stroke=1)
    put(day["zhishen"]["name"], 171, 1107, 42, DARK, max_width=300)

    # 冲煞：模板里的虎/猴图标仅在当天正好是虎日冲猴时保留
    icons_match = day["chongsha"]["day_zodiac"] == "虎" and day["chongsha"]["chong"] == "猴"
    if not icons_match:
        clear(739, 990, 832, 1150, WHITE)
        for i, animal in enumerate((day["chongsha"]["day_zodiac"], day["chongsha"]["chong"])):
            cx = 764 + i * 40
            cy = 1055 + i * 36
            draw.ellipse([cx - 22, cy - 22, cx + 22, cy + 22], outline=BROWN, width=2, fill=WHITE)
            put(animal, cx, cy, 24, BROWN)
    clear(842, 990, 1075, 1150, WHITE)
    put(day["chongsha"]["chong_text"], 966, 1043, 42, GREEN, max_width=228, stroke=1)
    put(day["chongsha"]["sha_text"], 966, 1106, 38, DARK, max_width=228)

    # 第二行：宜 / 忌 / 方位
    clear(4, 1270, 338, 1405, WHITE)
    yi6 = day["yi"][:6]
    put(" ".join(yi6[:3]), 171, 1310, 40, DARK, max_width=318)
    put(" ".join(yi6[3:]), 171, 1365, 40, DARK, max_width=318)
    clear(741, 1270, 1078, 1405, WHITE)
    ji4 = day["ji"][:4]
    put(" ".join(ji4[:3]), 908, 1310, 40, DARK, max_width=318)
    put(" ".join(ji4[3:]), 908, 1365, 40, DARK, max_width=318)
    d = day["directions"]
    for key, x, yy in (("喜神", 460, 1296), ("财神", 620, 1296), ("贵神", 460, 1366), ("生门", 620, 1366)):
        clear(x - 2, yy - 35, x + 85, yy + 35, WHITE)
        put(d[key], x, yy, 38, DARK, anchor="lm")

    # 第三行：今日五行 / 十二时辰 / 今日四柱
    wx_values = [
        day["wuxing"]["day_gan"] + day["wuxing"]["day_gan_wuxing"][-1],
        day["wuxing"]["day_zhi"] + day["wuxing"]["day_zhi_wuxing"][-1],
        day["wuxing"]["nayin"][-1],
        day["xingxiu"]["short"],
        day["jianchu"]["name"],
    ]
    for idx, (yy, val) in enumerate(zip((1540, 1594, 1648, 1702, 1756), wx_values)):
        clear(105 if idx < 3 else 143, yy - 24, 216, yy + 24, WHITE)
        put(val, 191, yy, 36, GREEN, anchor="rm", stroke=1)

    clear(224, 1413, 855, 1607, WHITE)
    for i, h in enumerate(day["shichen"]):
        xx = 220 + (638.0 / 12.0) * (i + 0.5)
        col = GREEN if h["zhi"] == day["current_shichen"]["zhi"] else DARK
        put(h["gan"], xx, 1440, 36, col)
        put(h["zhi"], xx, 1500, 36, col)
        put(h["label"], xx, 1578, 36, col)

    clear(862, 1485, 1075, 1610, WHITE)
    pillars = [day["sizhu"]["year"], day["sizhu"]["month"], day["sizhu"]["day"], day["sizhu"]["hour"]]
    for i, gz in enumerate(pillars):
        xx = 885 + i * 55
        put(gz[0], xx, 1514, 36, DARK)
        put(gz[1], xx, 1574, 36, DARK)

    # 彭祖 / 幸运生肖 / 胎神
    clear(224, 1698, 635, 1828, WHITE)
    put(day["pengzu"]["gan_label"], 428, 1729, 38, DARK, max_width=400)
    put(day["pengzu"]["zhi_label"], 428, 1790, 38, DARK, max_width=400)
    clear(640, 1698, 856, 1828, WHITE)
    lucky = day["lucky_zodiac"]
    put(lucky[0] if lucky else "", 747, 1729, 36, DARK)
    put(" ".join(lucky[1:]), 747, 1790, 36, DARK, max_width=200)
    clear(861, 1698, 1075, 1828, WHITE)
    taishen = day["taishen"]
    if len(taishen) > 3:
        put(taishen[:-2], 969, 1729, 36, DARK, max_width=200)
        put(taishen[-2:], 969, 1790, 36, DARK, max_width=200)
    else:
        put(taishen, 969, 1760, 36, DARK, max_width=200)

    # 物候 / 每日吉星 / 日禄 / 金符经
    clear(2, 1940, 218, 2005, WHITE)
    put(day["wuhou"], 110, 1973, 36, DARK, max_width=200)
    clear(224, 1890, 635, 2048, WHITE)
    items = day["jishen"]
    if len(items) <= 12:
        groups = [items[i:i + 4] for i in range(0, len(items), 4)]
        size, ys = 38, [1920, 1970, 2024]
        if len(groups) > 3:
            size, ys = 32, [1905, 1942, 1979, 2016]
        if not groups:
            groups = [[]]
            ys = [1920]
    else:
        groups = [items[i:i + 5] for i in range(0, len(items), 5)]
        size, ys = 28, [1908, 1940, 1972, 2004]
    for line, yy in zip(groups, ys):
        put(" ".join(line), 428, yy, size, DARK, max_width=390)
    clear(640, 1940, 856, 2005, WHITE)
    put(day["rilu"] or "—", 747, 1973, 36, DARK, max_width=200)
    clear(861, 1940, 1075, 2005, WHITE)
    put(day["jinfujing"]["name"], 969, 1973, 36, DARK, max_width=200)

    # 只保留黄历内容区（去掉顶部标签/状态栏和底部导航），与“附件1”版式一致。
    img = img.crop((0, 275, 1080, 2077))
    os.makedirs(os.path.dirname(os.path.abspath(out_path)) or ".", exist_ok=True)
    img.save(out_path, "PNG", optimize=True)
    return os.path.abspath(out_path)


def _workspace_image_path(day, out_path=None):
    if out_path:
        return out_path
    name = "laohuangli-%s.png" % day["date"]
    if os.path.isdir("/workspace"):
        return "/workspace/" + name
    return name


def _auto_share(path, name):
    """在 ACS 沙箱里用 mika share 自动导出；不在沙箱时返回原因。"""
    if not os.environ.get("MIKA_BRIDGE") or not os.environ.get("MIKA_TOKEN"):
        return False, "未在 ACS 沙箱中运行（缺少 MIKA_BRIDGE/MIKA_TOKEN）"
    try:
        import subprocess
        proc = subprocess.run(
            ["mika", "share", os.path.abspath(path), name],
            stdout=subprocess.PIPE, stderr=subprocess.PIPE,
            universal_newlines=True, timeout=120)
        msg = (proc.stdout or proc.stderr or "").strip()
        return proc.returncode == 0, msg
    except Exception as exc:
        return False, str(exc)


def attach_day_image(day, out_path=None, no_image=False):
    """生成当日图片并自动分享；失败时返回错误，不影响文本查询。"""
    if no_image:
        return None
    try:
        path = render_almanac_image(day, _workspace_image_path(day, out_path))
        name = "老黄历-%s.png" % day["date"]
        shared, msg = _auto_share(path, name)
        return {"path": path, "name": name, "shared": shared, "message": msg}
    except Exception as exc:
        return {"path": None, "name": None, "shared": False, "error": str(exc)}


def _print_image_status(info):
    if not info:
        return
    if info.get("error"):
        print("\n⚠️ 图片生成失败：%s（文本结果仍可用）" % info["error"])
        return
    if not info.get("shared"):
        print("\n🖼 已生成当日老黄历图片：%s" % info["path"])
        print("自动分享未成功：%s" % info.get("message", ""))
        print("请用 share_file 发送这个路径给用户。")


def _attachment_line(path):
    """给对话窗口内联显示图片用的附件行（格式与核心 AttachmentLines 一致）。"""
    if not path or not path.startswith("/workspace/"):
        return None
    try:
        size = os.path.getsize(path)
    except OSError:
        return None
    if size < 1024:
        label = "%d B" % size
    elif size < 1024 * 1024:
        label = "%d KB" % ((size + 512) // 1024)
    else:
        label = "%.1f MB" % (size / (1024.0 * 1024.0))
    return "附件:%s(%s)" % (path, label)


def _calendar_label(a):
    jieqi = a["jieqi"]["today"]
    festivals = a["festivals"]
    traditional = [x["name"] for x in festivals if x["type"] == 2]
    if jieqi:
        if traditional:
            return jieqi + "/" + traditional[0]
        if festivals:
            return jieqi + "/" + festivals[0]["name"]
        return jieqi
    if traditional:
        return traditional[0]
    if festivals:
        return festivals[0]["name"]
    if a["lunar"]["day"] == 1:
        return a["lunar"]["month_cn"]
    return a["lunar"]["day_cn"]


def _parse_date(s):
    try:
        return _dt.datetime.strptime(s, "%Y-%m-%d").date()
    except ValueError:
        raise AlmanacError("日期格式应为 YYYY-MM-DD：%s" % s)


def _parse_month(s):
    try:
        parts = s.split("-")
        y = int(parts[0])
        m = int(parts[1])
        if not (1 <= m <= 12):
            raise ValueError
        return y, m
    except Exception:
        raise AlmanacError("月份格式应为 YYYY-MM：%s" % s)


def _parse_time(s):
    try:
        h, mi = s.split(":")[:2]
        return _dt.time(int(h), int(mi))
    except Exception:
        raise AlmanacError("时间格式应为 HH:MM：%s" % s)


# ---------------------------------------------------------------------------
# 择日
# ---------------------------------------------------------------------------

EVENT_ALIASES = {
    "搬家": ["搬家"], "入宅": ["入宅", "搬家"], "迁居": ["搬家"],
    "结婚": ["结婚", "嫁娶"], "嫁娶": ["结婚", "嫁娶"],
    "领证": ["合婚订婚"], "订婚": ["商定亲事", "合婚订婚"], "相亲": ["探亲访友"],
    "开业": ["开市"], "开市": ["开市"], "开张": ["开市"],
    "交易": ["交易", "契约买卖"], "签约": ["签订合同", "契约买卖"],
    "求财": ["纳财", "交易"], "出货": ["出货", "取粮出货"], "发货": ["出货", "取粮出货"],
    "出行": ["旅游出行"], "旅游": ["旅游出行"], "返乡": ["返乡"],
    "祭祀": ["祭祀"], "祈福": ["祈福"], "求子": ["拜神求子"], "求嗣": ["拜神求子"],
    "求医": ["求医治病"], "看病": ["求医治病"], "手术": ["求医治病"],
    "动土": ["动土"], "装修": ["动土", "修理仓库", "翻修屋顶", "修饰垣墙"],
    "修造": ["动土", "修理仓库", "翻修屋顶", "修饰垣墙"],
    "安葬": ["安葬", "破土", "启攒"], "破土": ["破土"], "修坟": ["修坟"], "启攒": ["启攒"],
    "求职": ["求职应聘", "就职典礼", "调职上任"], "面试": ["求职应聘"],
    "上任": ["就职典礼", "调职上任"], "就职": ["就职典礼"],
    "买车": ["买车交车"], "提车": ["买车交车"], "买车交车": ["买车交车"],
    "理发": ["理发"], "沐浴": ["沐浴"], "洗澡": ["沐浴"],
    "打扫": ["打扫卫生", "清扫房屋"], "大扫除": ["打扫卫生", "清扫房屋"],
    "栽种": ["栽种"], "种植": ["栽种"], "收养": ["收养"], "安床": ["安床"],
    "牧养": ["牧养"], "纳畜": ["纳畜"], "养宠物": ["收养", "纳畜"],
    "买衣": ["逛街买衣"], "逛街": ["逛街买衣"], "美甲": ["美甲浴足"],
    "会友": ["探亲访友"], "访友": ["探亲访友"], "聚会": ["探亲访友"],
    "伐木": ["伐木"], "打猎": ["打猎"], "捕鱼": ["取渔"], "钓鱼": ["取渔"],
    "掘井": ["掘井"], "开渠": ["开渠", "筑堤"], "筑堤": ["筑堤"],
    "上梁": ["竖柱上梁"], "竖柱": ["竖柱上梁"], "定亲": ["商定亲事"],
    "开仓": ["取粮出货"], "进货": ["纳财", "交易"],
}

BAD_MARKERS = ("诸事不宜", "诸事不利", "大事不宜", "大事勿用", "余事勿取",
               "日值月破", "日值四废", "日值岁破", "日值上朔", "日值四离", "日值四绝", "月破日", "岁破日")


def _event_labels(event):
    if event in EVENT_ALIASES:
        return EVENT_ALIASES[event]
    return [event]


def _day_is_bad(a):
    for x in a["yi"][:1] + a["ji"][:1]:
        for m in BAD_MARKERS:
            if x == m:
                return True
    if a["ji"] and any(x in BAD_MARKERS for x in a["ji"]):
        # 忌里有“诸事不宜”等整体性禁项
        return True
    return False


def search_days(start, end, event, zodiac=None, limit=50):
    labels = _event_labels(event)
    out = []
    cur = start
    while cur <= end:
        a = build_day(cur)
        if not _day_is_bad(a):
            matched = [x for x in a["yi"] if x in labels]
            if matched:
                blocked = [x for x in a["ji"] if x in labels]
                if not blocked:
                    if zodiac is None or a["chongsha"]["chong"] != zodiac:
                        out.append({
                            "date": cur.isoformat(),
                            "weekday": a["weekday"],
                            "lunar": a["lunar"]["full"],
                            "matched_yi": matched,
                            "yi": a["yi"],
                            "ji": a["ji"],
                            "chongsha": a["chongsha"]["text"],
                            "zhishen": a["zhishen"]["name"],
                            "zhishen_type": a["zhishen"]["type"],
                            "jianchu": a["jianchu"]["day"],
                            "xingxiu": a["xingxiu"]["full"],
                        })
                        if len(out) >= limit:
                            break
        cur += _dt.timedelta(days=1)
    return out


# ---------------------------------------------------------------------------
# explain
# ---------------------------------------------------------------------------

def explain_topic(topic, name=None, index=None):
    if topic == "jianchu":
        if index is None:
            return [{"index": i, "name": JIANCHU[i], "analysis": _REF["jianchu_analysis"][i],
                     "desc": _REF["jianchu_desc"][i]} for i in range(12)]
        return {"index": index, "name": JIANCHU[index], "analysis": _REF["jianchu_analysis"][index],
                "desc": _REF["jianchu_desc"][index]}
    if topic == "xingxiu":
        if index is None:
            return [{"index": i, "full": XINGXIU_FULL[i], "yi": _REF["xingxiu_yi"][i],
                     "ji": _REF["xingxiu_ji"][i]} for i in range(28)]
        return {"index": index, "full": XINGXIU_FULL[index], "yi": _REF["xingxiu_yi"][index],
                "ji": _REF["xingxiu_ji"][index], "analysis": _REF["xingxiu_analysis"][index]}
    if topic == "xingshen":
        if index is None:
            return [{"index": i, "name": XINGSHEN[i], "type": XINGSHEN_DAO[i],
                     "analysis": _REF["xingshen_analysis"][i]} for i in range(12)]
        return {"index": index, "name": XINGSHEN[index], "type": XINGSHEN_DAO[index],
                "analysis": _REF["xingshen_analysis"][index]}
    if topic == "fanwei":
        names = ["喜神", "贵神", "财神", "生门"]
        return {names[i]: _REF["fanwei_analysis"][i] for i in range(4)}
    if topic in ("jishen", "xiongshen", "吉神", "凶神"):
        is_ji = topic in ("jishen", "吉神")
        keys = _REF["jishen_key"] if is_ji else _REF["xiongshen_key"]
        vals = _REF["jishen_value"] if is_ji else _REF["xiongshen_value"]
        if name:
            hits = [{"name": k, "desc": v} for k, v in zip(keys, vals) if name in k]
            return hits
        return [{"name": k, "desc": v} for k, v in zip(keys, vals)]
    if topic == "pengzu":
        return {
            "gan": [{"label": a, "desc": b} for a, b in zip(_REF["pz_gan_label"], _REF["pz_gan_desc"])],
            "zhi": [{"label": a, "desc": b} for a, b in zip(_REF["pz_zhi_label"], _REF["pz_zhi_desc"])],
            "jianchu": [{"label": a, "desc": b} for a, b in zip(_REF["pz_jianchu_label"], _REF["pz_jianchu_desc"])],
        }
    if topic == "special":
        return _REF["special_days"]
    if topic in ("liuyao", "六曜"):
        return _REF["liuyao_names"]
    if topic == "jinfujing":
        return [{"index": i, "name": _REF["jinfujing_names"][i], "desc": _REF["jinfujing_desc"][i]} for i in range(9)]
    raise AlmanacError("未知主题：%s（可用 jianchu/xingxiu/xingshen/fanwei/jishen/xiongshen/pengzu/special/liuyao/jinfujing）" % topic)


# ---------------------------------------------------------------------------
# selftest
# ---------------------------------------------------------------------------

def selftest():
    errors = []

    def check(cond, msg):
        if not cond:
            errors.append(msg)

    # 锚点 1：2026-12-18 手机截图（应用 6.8.1）
    a = build_day(_dt.date(2026, 12, 18), _dt.time(16, 0))
    check(a["lunar"]["full"] == "丙午年十一月初十", "农历 2026-12-18: %s" % a["lunar"]["full"])
    check(a["lunar"]["month_size"] == "大", "月大小")
    check(a["weekday"] == "星期五", "星期")
    check(a["ganzhi"]["year"] == "丙午", "年柱")
    check(a["ganzhi"]["month"] == "庚子", "月柱")
    check(a["ganzhi"]["day"] == "丙寅", "日柱")
    check(a["sizhu"]["hour"] == "丙申", "申时(16:00)时柱: %s" % a["sizhu"]["hour"])
    check(a["zhishen"]["name"] == "白虎" and a["zhishen"]["type"] == "黑道", "值神")
    check(a["jianchu"]["name"] == "满", "建除")
    check(a["xingxiu"]["full"] == "牛金牛", "星宿: %s" % a["xingxiu"]["full"])
    check(a["chongsha"]["text"] == "虎日冲猴 煞北47岁", "冲煞: %s" % a["chongsha"]["text"])
    check(a["yi"][:6] == ["收养", "动土", "开市", "交易", "纳财", "栽种"], "宜: %s" % a["yi"][:6])
    check(a["ji"][:4] == ["祭祀", "搬家", "返乡", "出货"], "忌: %s" % a["ji"][:4])
    check(a["directions"]["喜神"] == "西南", "喜神")
    check(a["directions"]["财神"] == "正西", "财神")
    check(a["directions"]["贵神"] == "正西", "贵神")
    check(a["directions"]["生门"] == "东北", "生门")
    check(a["jishen"][:4] == ["月空", "天恩", "时德", "相日"], "吉神: %s" % a["jishen"][:4])
    check(a["taishen"] == "厨灶炉外正南", "胎神")
    check(a["pengzu"]["gan_label"] == "丙不修灶 必见灾殃", "彭祖干")
    check(a["pengzu"]["zhi_label"] == "寅不祭祀 神鬼不尝", "彭祖支")
    check(a["lucky_zodiac"] == ["猪", "马", "狗"], "幸运生肖: %s" % a["lucky_zodiac"])
    check(a["rilu"] == "巳命互禄", "日禄: %s" % a["rilu"])
    check(a["jinfujing"]["name"] == "煞贡", "金符经: %s" % a["jinfujing"]["name"])
    check(a["wuhou"] == "荔挺生", "物候: %s" % a["wuhou"])
    check(a["wuxing"]["nayin"] == "炉中火", "纳音: %s" % a["wuxing"]["nayin"])
    check(isinstance(a["festivals"], list), "festivals type")
    # 锚点 2：标准农历/春节
    b = build_day(_dt.date(2026, 2, 17))
    check(b["lunar"]["full"] == "丙午年正月初一", "2026 春节: %s" % b["lunar"]["full"])
    # 锚点 3：闰月 2023 闰二月
    c = build_day(_dt.date(2023, 4, 1))
    check(c["lunar"]["month"] == 14 and c["lunar"]["is_leap_month"] and c["lunar"]["day"] == 11,
          "2023-04-01 闰二月十一: %s" % c["lunar"]["full"])
    # 锚点 4：节气（2026 冬至）
    w = build_day(_dt.date(2026, 12, 22))
    check(w["jieqi"]["today"] == "冬至", "2026-12-22 冬至: %s" % w["jieqi"]["today"])
    # 锚点 5：月破/四离等特殊宜忌测试
    # 2026-12-21 为冬至前一日，应标 日值四离
    e = build_day(_dt.date(2026, 12, 21))
    check(e["yi"] == ["日值四离"] and e["ji"] == ["大事勿用"], "四离日: %s / %s" % (e["yi"], e["ji"]))
    # 锚点 6：节日（对照国内版节日表）
    f1 = [x["name"] for x in build_day(_dt.date(2026, 2, 16))["festivals"]]
    f2 = [x["name"] for x in build_day(_dt.date(2026, 2, 17))["festivals"]]
    f3 = [x["name"] for x in build_day(_dt.date(2026, 5, 10))["festivals"]]
    f4 = [x["name"] for x in build_day(_dt.date(2026, 10, 1))["festivals"]]
    f5 = [x["name"] for x in build_day(_dt.date(2026, 12, 9))["festivals"]]
    check("除夕" in f1, "2026-02-16 除夕: %s" % f1)
    check("春节" in f2, "2026-02-17 春节: %s" % f2)
    check("母亲节" in f3, "2026-05-10 母亲节: %s" % f3)
    check("国庆节" in f4, "2026-10-01 国庆节: %s" % f4)
    check("温府千岁圣诞" in f5, "2026-12-09 温府千岁圣诞: %s" % f5)
    # 锚点 7：岁破（2026-12-04 壬子日，冲太岁午）
    p = build_day(_dt.date(2026, 12, 4))
    check(p["yi"] == ["日值岁破"] and p["ji"] == ["大事不宜"], "岁破日: %s / %s" % (p["yi"], p["ji"]))
    # 锚点 8：四废（2026-12-09 丁巳日，冬）
    s = build_day(_dt.date(2026, 12, 9))
    check(s["yi"] == ["日值四废"] and s["ji"] == ["大事勿用"], "四废日: %s / %s" % (s["yi"], s["ji"]))
    # 锚点 9：择日能找出搬家吉日
    res = search_days(_dt.date(2026, 12, 18), _dt.date(2026, 12, 31), "搬家", limit=10)
    check(len(res) > 0, "择日搬家没有结果")
    # 锚点 10：24 节气表一致性
    check(len(_SOLAR_TERMS) == 250 and len(_SOLAR_TERMS[0]) == 24, "节气表形状")
    # 锚点 11：图片渲染（需要 Pillow 与中文字体；ACS 沙箱自带）
    try:
        tmp_path = os.path.join(tempfile.gettempdir(), "laohuangli-selftest.png")
        render_almanac_image(a, tmp_path)
        check(os.path.getsize(tmp_path) > 10000, "图片文件过小")
        os.remove(tmp_path)
    except Exception as exc:
        errors.append("图片渲染失败: %s" % exc)
    return errors


# ---------------------------------------------------------------------------
# CLI
# ---------------------------------------------------------------------------

def _print_json(obj):
    print(json.dumps(obj, ensure_ascii=False, indent=2))


def main(argv=None):
    parser = argparse.ArgumentParser(description="老黄历离线引擎（逆向自老黄历万年历顺历 6.8.1）")
    sub = parser.add_subparsers(dest="cmd")

    p_day = sub.add_parser("day", help="某日完整黄历")
    p_day.add_argument("--date", default=None)
    p_day.add_argument("--time", default=None)
    p_day.add_argument("--no-image", action="store_true", help="不自动生成/分享当日图片")
    p_day.add_argument("--image-out", default=None, help="自动图片的输出路径；默认 /workspace/laohuangli-日期.png")
    p_day.add_argument("--json", action="store_true")

    p_month = sub.add_parser("month", help="某月每日速览")
    p_month.add_argument("--month", default=None)
    p_month.add_argument("--json", action="store_true")

    p_hours = sub.add_parser("hours", help="十二时辰吉凶")
    p_hours.add_argument("--date", default=None)
    p_hours.add_argument("--time", default=None)
    p_hours.add_argument("--no-image", action="store_true", help="不自动生成/分享当日图片")
    p_hours.add_argument("--image-out", default=None, help="自动图片的输出路径")
    p_hours.add_argument("--json", action="store_true")

    p_img = sub.add_parser("image", help="生成某日黄历图片（PNG，供 share_file 作为附件发送）")
    p_img.add_argument("--date", default=None)
    p_img.add_argument("--time", default=None)
    p_img.add_argument("--out", default=None, help="输出 PNG 路径；ACS 里建议 /workspace/laohuangli-YYYY-MM-DD.png")
    p_img.add_argument("--no-share", action="store_true", help="只生成，不自动用 mika share 分享")
    p_img.add_argument("--json", action="store_true")

    p_search = sub.add_parser("search", help="按事项择吉日")
    p_search.add_argument("--event", required=True)
    p_search.add_argument("--start", default=None)
    p_search.add_argument("--end", default=None)
    p_search.add_argument("--days", type=int, default=30)
    p_search.add_argument("--zodiac", default=None, help="生肖（如 猴），排除当天冲此生肖的日子")
    p_search.add_argument("--limit", type=int, default=50)
    p_search.add_argument("--json", action="store_true")

    p_fest = sub.add_parser("festivals", help="节日与节气")
    p_fest.add_argument("--year", type=int, required=True)
    p_fest.add_argument("--month", type=int, default=None)
    p_fest.add_argument("--json", action="store_true")

    p_exp = sub.add_parser("explain", help="黄历术语解释")
    p_exp.add_argument("--topic", required=True)
    p_exp.add_argument("--name", default=None)
    p_exp.add_argument("--index", type=int, default=None)
    p_exp.add_argument("--json", action="store_true")

    sub.add_parser("selftest", help="内置自检")

    args = parser.parse_args(argv)
    if args.cmd is None:
        return main(["day"])
    try:
        if args.cmd == "day":
            date_obj = _parse_date(args.date) if args.date else _dt.date.today()
            time_obj = _parse_time(args.time) if args.time else None
            d = build_day(date_obj, time_obj)
            d["image"] = attach_day_image(d, args.image_out, args.no_image)
            if getattr(args, "json", False):
                _print_json(d)
            else:
                info = d.get("image")
                if info and info.get("shared"):
                    line = _attachment_line(info.get("path"))
                    if line:
                        print(line)
                    print(format_day_text(d))
                else:
                    line = _attachment_line(info.get("path")) if info else None
                    if line:
                        print(line)
                    print(format_day_text(d))
                    _print_image_status(info)
        elif args.cmd == "month":
            month_str = args.month or _dt.date.today().strftime("%Y-%m")
            y, m = _parse_month(month_str)
            first = _dt.date(y, m, 1)
            next_month = _dt.date(y + 1, 1, 1) if m == 12 else _dt.date(y, m + 1, 1)
            days = (next_month - first).days
            data = []
            for i in range(days):
                dd = first + _dt.timedelta(days=i)
                a = build_day(dd)
                data.append({
                    "date": dd.isoformat(),
                    "weekday": a["weekday"],
                    "label": _calendar_label(a),
                    "lunar": a["lunar"]["full"],
                    "lunar_day": a["lunar"]["day_cn"],
                    "ganzhi_day": a["ganzhi"]["day"],
                    "yi": a["yi"],
                    "ji": a["ji"],
                    "chongsha": a["chongsha"]["text"],
                    "zhishen": a["zhishen"]["name"],
                    "zhishen_type": a["zhishen"]["type"],
                    "jianchu": a["jianchu"]["day"],
                    "jieqi": a["jieqi"]["today"],
                    "festivals": [x["name"] for x in a["festivals"]],
                })
            if args.json:
                _print_json({"month": "%04d-%02d" % (y, m), "days": data})
            else:
                print(format_month_text(month_str))
        elif args.cmd == "hours":
            date_obj = _parse_date(args.date) if args.date else _dt.date.today()
            time_obj = _parse_time(args.time) if args.time else None
            d = build_day(date_obj, time_obj)
            image_info = attach_day_image(d, args.image_out, args.no_image)
            if args.json:
                _print_json({
                    "date": d["date"],
                    "day_ganzhi": d["ganzhi"]["day"],
                    "hours": d["shichen"],
                    "current": d["current_shichen"],
                    "image": image_info,
                })
            else:
                print("%s %s（日柱 %s）" % (d["date"], d["weekday"], d["ganzhi"]["day"]))
                for h in d["shichen"]:
                    mark = "  ← 当前" if h["zhi"] == d["current_shichen"]["zhi"] else ""
                    print("%s %s %s  %s(%s)  %s%s" % (
                        h["gan"], h["zhi"], h["label"], h["zhishen"], h["zhishen_type"], h["range"], mark))
                _print_image_status(image_info)
        elif args.cmd == "image":
            date_obj = _parse_date(args.date) if args.date else _dt.date.today()
            time_obj = _parse_time(args.time) if args.time else None
            d = build_day(date_obj, time_obj)
            out_path = _workspace_image_path(d, args.out)
            path = render_almanac_image(d, out_path)
            name = "老黄历-%s.png" % d["date"]
            shared, msg = (False, "已指定 --no-share") if args.no_share else _auto_share(path, name)
            if args.json:
                _print_json({"path": path, "date": d["date"], "width": 1080, "height": 1802,
                             "name": name, "shared": shared, "message": msg})
            else:
                print("已生成老黄历图片：%s" % path)
                if not shared:
                    print("自动分享未成功：%s" % msg)
                    print("请用 share_file 把这个路径发给用户。")
        elif args.cmd == "search":
            start = _parse_date(args.start) if args.start else _dt.date.today()
            end = _parse_date(args.end) if args.end else start + _dt.timedelta(days=args.days - 1)
            if end < start:
                raise AlmanacError("--end 不能早于 --start")
            if (end - start).days > 366:
                raise AlmanacError("一次最多查询 366 天")
            if args.zodiac and args.zodiac not in ANIMALS:
                raise AlmanacError("--zodiac 需为十二生肖之一：%s" % "、".join(ANIMALS))
            res = search_days(start, end, args.event, args.zodiac, args.limit)
            if args.json:
                _print_json({"event": args.event, "labels": _event_labels(args.event),
                             "start": start.isoformat(), "end": end.isoformat(), "results": res})
            else:
                print("择日：%s（%s 至 %s）匹配宜项：%s" % (
                    args.event, start.isoformat(), end.isoformat(), "、".join(_event_labels(args.event))))
                if not res:
                    print("没有符合条件的日期。")
                for r in res:
                    print("%s %s %s｜%s｜%s｜冲煞：%s｜%s%s" % (
                        r["date"], r["weekday"], r["lunar"], "、".join(r["matched_yi"]),
                        r["zhishen"], r["chongsha"], r["jianchu"], r["xingxiu"]))
        elif args.cmd == "festivals":
            y = args.year
            if y < 1900 or y > 2099:
                raise AlmanacError("年份范围 1900-2099")
            m0 = args.month if args.month else 1
            m1 = args.month if args.month else 12
            out = []
            for m in range(m0, m1 + 1):
                first = _dt.date(y, m, 1)
                nxt = _dt.date(y + 1, 1, 1) if m == 12 else _dt.date(y, m + 1, 1)
                for i in range((nxt - first).days):
                    dd = first + _dt.timedelta(days=i)
                    a = build_day(dd)
                    for f in a["festivals"]:
                        out.append({"date": dd.isoformat(), "name": f["name"], "type": f["type"],
                                    "level": f["level"], "kind": "festival"})
                    if a["jieqi"]["today"]:
                        out.append({"date": dd.isoformat(), "name": a["jieqi"]["today"], "type": 5,
                                    "level": 1, "kind": "jieqi"})
            if args.json:
                _print_json(out)
            else:
                for x in out:
                    print("%s %s%s" % (x["date"], x["name"], "（节气）" if x["kind"] == "jieqi" else ""))
        elif args.cmd == "explain":
            res = explain_topic(args.topic, args.name, args.index)
            if args.json:
                _print_json(res)
            else:
                if isinstance(res, dict):
                    for k, v in res.items():
                        if isinstance(v, list):
                            print("== %s ==" % k)
                            for item in v:
                                if isinstance(item, dict):
                                    print("- %s：%s" % (item.get("label", ""), item.get("desc", "")))
                                else:
                                    print("- %s" % item)
                        else:
                            print("%s：%s" % (k, v))
                elif isinstance(res, list):
                    for item in res:
                        if isinstance(item, dict):
                            keys = list(item.keys())
                            print(" | ".join("%s=%s" % (k, item[k]) for k in keys if k in ("index", "name", "full", "label", "desc", "analysis", "type")))
                        else:
                            print(item)
                else:
                    print(res)
        elif args.cmd == "selftest":
            errors = selftest()
            if errors:
                print("FAIL")
                for e in errors:
                    print(" -", e)
                return 1
            print("OK: all selftest anchors passed")
            return 0
        else:
            parser.print_help()
            return 2
    except AlmanacError as e:
        print("错误：%s" % e, file=sys.stderr)
        return 2
    return 0


if __name__ == "__main__":
    sys.exit(main())
