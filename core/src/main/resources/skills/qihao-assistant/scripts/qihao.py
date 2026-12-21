#!/usr/bin/env python3
# SPDX-License-Identifier: Apache-2.0
# Usage: python3 qihao.py [--state PATH] <command> [--json JSON | --json-file PATH]
"""起号助手：账号档案、起号方案、选题评分、内容日历、发布适配、月度复盘。

所有状态存在 /workspace/起号助手/state.json（可用 --state 覆盖）。
每个子命令输出 JSON；出错时退出码非 0，并在标准错误写一句原因。
"""

from __future__ import annotations

import argparse
import datetime as dt
import json
import math
import os
import random
import re
import sys
import time
from pathlib import Path

DEFAULT_STATE = "/workspace/起号助手/state.json"

PLATFORMS = {
    "douyin": {
        "label": "抖音",
        "bioMax": 242,
        "nickname": "2-5 汉字最佳；180 天限改 1 次；头像/简介每天最多改 5 次",
        "form": "竖屏短视频",
        "ratio": "9:16",
        "freq": {"starting": 4, "growing": 7, "mature": 14},
    },
    "xiaohongshu": {
        "label": "小红书",
        "bioMax": 100,
        "nickname": "改名需审核；简介禁留联系方式",
        "form": "图文笔记",
        "ratio": "3:4",
        "freq": {"starting": 3, "growing": 6, "mature": 7},
    },
    "shipinhao": {
        "label": "视频号",
        "bioMax": 200,
        "nickname": "名称与简介相符；一年改 3 次",
        "form": "竖屏短视频",
        "ratio": "9:16",
        "freq": {"starting": 3, "growing": 7, "mature": 14},
    },
    "bilibili": {
        "label": "B站",
        "bioMax": 120,
        "nickname": "认证昵称 2-10 字符；签名 ≤100 字符",
        "form": "中长视频",
        "ratio": "16:9",
        "freq": {"starting": 1, "growing": 2, "mature": 3},
    },
    "kuaishou": {
        "label": "快手",
        "bioMax": 100,
        "nickname": "接地气、有信任感优先",
        "form": "竖屏短视频",
        "ratio": "9:16",
        "freq": {"starting": 4, "growing": 7, "mature": 10},
    },
    "toutiao": {
        "label": "头条号",
        "bioMax": 60,
        "nickname": "领域垂直",
        "form": "图文/微头条",
        "ratio": "16:9",
        "freq": {"starting": 3, "growing": 5, "mature": 7},
    },
    "gongzhonghao": {
        "label": "公众号",
        "bioMax": 120,
        "bioMin": 4,
        "weighted": True,
        "nickname": "注册即定，改名成本高；4-120 字符（中文按 2 位计）",
        "form": "长图文",
        "ratio": "16:9",
        "freq": {"starting": 1, "growing": 2, "mature": 3},
    },
}

CREATOR_TYPES = {
    "ip": {
        "label": "个人 IP / 知识博主",
        "pillars": [
            ("干货教程", 30),
            ("个人故事", 25),
            ("用户案例", 20),
            ("热点观点", 15),
            ("推广引流", 10),
        ],
    },
    "goods": {
        "label": "好物推荐 / 测评博主",
        "pillars": [
            ("产品测评", 35),
            ("使用教程", 20),
            ("开箱好物", 20),
            ("个人日常", 15),
            ("促销合作", 10),
        ],
    },
    "food": {
        "label": "美食 / 生活方式",
        "pillars": [
            ("食谱技巧", 30),
            ("探店好物", 25),
            ("日常 Vlog", 20),
            ("节令特辑", 15),
            ("互动投票", 10),
        ],
    },
    "fashion": {
        "label": "穿搭 / 美妆",
        "pillars": [
            ("OOTD 教程", 35),
            ("好物测评", 25),
            ("趋势灵感", 15),
            ("个人风格", 15),
            ("合作福利", 10),
        ],
    },
    "career": {
        "label": "职场 / 副业",
        "pillars": [
            ("技能教程", 30),
            ("收入案例", 25),
            ("个人成长", 20),
            ("行业洞察", 15),
            ("推广课程", 10),
        ],
    },
}

DIM_WEIGHTS = {
    "flow": 0.25,
    "fit": 0.20,
    "diff": 0.15,
    "monetize": 0.15,
    "evergreen": 0.10,
    "cost": 0.08,
    "risk": 0.07,
}

DIM_LABELS = {
    "flow": "流量潜力",
    "fit": "账号匹配",
    "diff": "竞争差异化",
    "evergreen": "时效价值",
    "monetize": "变现潜力",
    "cost": "制作成本（反向）",
    "risk": "合规风险（反向）",
}

STAGES = ["starting", "growing", "mature"]
STAGE_LABELS = {"starting": "起步期", "growing": "成长期", "mature": "成熟期"}
TOPIC_STATUS = ["pool", "planned", "done"]
POST_STATUS = ["draft", "adapted", "shipped"]

# 发布队列的平台约束。publisher 是 ACS-8 里对应的本机发布工具；manual 表示用手机/网页工具手动发布。
CONTENT_RULES = {
    "xiaohongshu": {
        "label": "小红书",
        "publisher": "xiaohongshu_publish",
        "types": ["image", "video"],
        "titleMax": 20,
        "tagsMax": 10,
        "aspect": "3:4/9:16",
        "note": "标题≤20字；图 3:4 或 1:1，视频竖版；话题#放正文",
    },
    "douyin": {
        "label": "抖音",
        "publisher": "douyin_publish_via_app",
        "types": ["video", "image"],
        "titleMax": 30,
        "tagsMax": 5,
        "aspect": "9:16",
        "note": "作品标题≤30字（发布脚本硬限）；文案/简介另计；竖版 9:16；话题# 3-5 个",
    },
    "gongzhonghao": {
        "label": "公众号",
        "publisher": "gongzhonghao_publish",
        "types": ["article"],
        "titleMax": 64,
        "tagsMax": 0,
        "aspect": "2.35:1",
        "note": "公众号图文；首图 2.35:1；正文富文本",
    },
    "bilibili": {
        "label": "B站",
        "publisher": "bilibili_publish",
        "types": ["video"],
        "titleMax": 80,
        "tagsMax": 10,
        "aspect": "16:9",
        "note": "标题≤80字；横版 16:9 为主；分区+标签必填",
    },
    "kuaishou": {
        "label": "快手",
        "publisher": "kuaishou_publish",
        "types": ["video", "image"],
        "titleMax": 500,
        "tagsMax": 5,
        "aspect": "9:16",
        "note": "竖版 9:16；描述含话题#",
    },
    "shipinhao": {
        "label": "视频号",
        "publisher": "shipinhao_publish",
        "types": ["video"],
        "titleMax": 22,
        "tagsMax": 5,
        "aspect": "9:16",
        "note": "视频号；标题短≤22字；竖版；可带话题与位置",
    },
    "zhihu": {
        "label": "知乎",
        "publisher": "manual",
        "types": ["article", "answer"],
        "titleMax": 100,
        "tagsMax": 5,
        "aspect": "-",
        "note": "文章/回答；专业排版；话题标签；用手机或网页工具手动发布",
    },
}

PLATFORM_ALIASES = {
    "douyin": "douyin",
    "抖音": "douyin",
    "xiaohongshu": "xiaohongshu",
    "xhs": "xiaohongshu",
    "小红书": "xiaohongshu",
    "gongzhonghao": "gongzhonghao",
    "wechat": "gongzhonghao",
    "gzh": "gongzhonghao",
    "mp": "gongzhonghao",
    "公众号": "gongzhonghao",
    "微信公众号": "gongzhonghao",
    "bilibili": "bilibili",
    "bili": "bilibili",
    "b站": "bilibili",
    "哔哩哔哩": "bilibili",
    "kuaishou": "kuaishou",
    "快手": "kuaishou",
    "shipinhao": "shipinhao",
    "weixin-channels": "shipinhao",
    "channels": "shipinhao",
    "视频号": "shipinhao",
    "zhihu": "zhihu",
    "知乎": "zhihu",
    "toutiao": "toutiao",
    "头条": "toutiao",
    "头条号": "toutiao",
    "tieba": "tieba",
    "贴吧": "tieba",
    "weibo": "weibo",
    "微博": "weibo",
    "baijiahao": "baijiahao",
    "百家号": "baijiahao",
}

REVIEW_WEIGHTS = {
    "engagement_vs_benchmark": 0.25,
    "follower_growth": 0.20,
    "top_post": 0.20,
    "schedule_execution": 0.15,
    "reach_trend": 0.20,
}

REVIEW_DIM_LABELS = {
    "engagement_vs_benchmark": "互动率 vs 基准",
    "follower_growth": "粉丝增长",
    "top_post": "最佳帖子",
    "schedule_execution": "排期执行率",
    "reach_trend": "触达趋势",
}


class QihaoError(Exception):
    pass


# ---------------------------- 基础工具 ----------------------------


def base36(n: int) -> str:
    digits = "0123456789abcdefghijklmnopqrstuvwxyz"
    if n == 0:
        return "0"
    out = []
    while n:
        n, r = divmod(n, 36)
        out.append(digits[r])
    return "".join(reversed(out))


def uid(prefix: str) -> str:
    rnd = "".join(random.choice("abcdefghijklmnopqrstuvwxyz0123456789") for _ in range(4))
    return f"{prefix}-{base36(int(time.time() * 1000))}-{rnd}"


def now_iso() -> str:
    return dt.datetime.now(dt.timezone.utc).isoformat(timespec="milliseconds").replace("+00:00", "Z")


def today_str() -> str:
    return dt.date.today().isoformat()


def js_round(x: float) -> int:
    return int(math.floor(x + 0.5)) if x >= 0 else int(math.ceil(x - 0.5))


def round_js(n, digits: int = 2):
    if n is None:
        return None
    factor = 10 ** digits
    return js_round(float(n) * factor) / factor


def num_or_none(v):
    if v is None or v == "":
        return None
    try:
        n = float(v)
    except (TypeError, ValueError):
        return None
    if not math.isfinite(n):
        return None
    if n.is_integer():
        return int(n)
    return n


def text(v, default: str = "") -> str:
    if v is None:
        return default
    return str(v).strip()


def clamp(v, lo, hi):
    try:
        n = float(v)
    except (TypeError, ValueError):
        return lo
    if not math.isfinite(n):
        return lo
    return min(hi, max(lo, n))


def measure(s, weighted: bool) -> int:
    s = "" if s is None else str(s)
    if not weighted:
        return len(s)
    n = 0
    for ch in s:
        n += 2 if re.match(r"[\u3400-\u9fff\uf900-\ufaff]", ch) else 1
    return n


def fit_to(s, max_len: int, weighted: bool):
    s = text(s)
    if measure(s, weighted) <= max_len:
        return s, False
    out = ""
    for ch in s:
        if measure(out + ch, weighted) > max_len - 1:
            break
        out += ch
    return out + "…", True


def normalize_platform(raw) -> str:
    s = text(raw)
    if not s:
        return ""
    return PLATFORM_ALIASES.get(s, PLATFORM_ALIASES.get(s.lower(), s.lower()))


# ---------------------------- 状态读写 ----------------------------


def empty_state() -> dict:
    return {
        "version": 2,
        "updatedAt": now_iso(),
        "activeAccountId": None,
        "accounts": [],
        "topics": [],
        "calendar": [],
        "posts": [],
    }


def normalize_state(input_obj) -> dict:
    base = empty_state()
    if not isinstance(input_obj, dict):
        return base
    out = {
        "version": 2,
        "updatedAt": input_obj.get("updatedAt") or base["updatedAt"],
        "activeAccountId": input_obj.get("activeAccountId") if isinstance(input_obj.get("activeAccountId"), str) else None,
        "accounts": input_obj.get("accounts") if isinstance(input_obj.get("accounts"), list) else [],
        "topics": input_obj.get("topics") if isinstance(input_obj.get("topics"), list) else [],
        "calendar": input_obj.get("calendar") if isinstance(input_obj.get("calendar"), list) else [],
        "posts": input_obj.get("posts") if isinstance(input_obj.get("posts"), list) else [],
    }
    return out


def read_state(path: str) -> dict:
    p = Path(path)
    if not p.exists():
        return empty_state()
    try:
        raw = p.read_text(encoding="utf-8")
        return normalize_state(json.loads(raw))
    except json.JSONDecodeError as e:
        raise QihaoError(f"状态文件不是合法 JSON：{path}（{e}）")
    except OSError as e:
        raise QihaoError(f"读不了状态文件：{path}（{e}）")


def write_state(path: str, state: dict) -> dict:
    state = normalize_state(state)
    state["updatedAt"] = now_iso()
    p = Path(path)
    try:
        p.parent.mkdir(parents=True, exist_ok=True)
        tmp = p.with_name(p.name + f".tmp-{os.getpid()}")
        tmp.write_text(json.dumps(state, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
        os.replace(tmp, p)
    except OSError as e:
        raise QihaoError(f"写不了状态文件：{path}（{e}）")
    return state


# ---------------------------- 账号与方案 ----------------------------


def find_account(state: dict, account_id=None):
    target = text(account_id) or state.get("activeAccountId")
    if not target:
        return None
    for a in state.get("accounts", []):
        if a.get("id") == target:
            return a
    return None


def require_account(state: dict, account_id=None) -> dict:
    account = find_account(state, account_id)
    if not account:
        raise QihaoError("找不到账号；先用 profile.create 建一个（profile.list 可查看现有账号）")
    return account


def account_view(account: dict) -> dict:
    p = PLATFORMS.get(account.get("platform"))
    return {
        "id": account.get("id"),
        "name": account.get("name"),
        "platform": account.get("platform"),
        "platformLabel": p["label"] if p else account.get("platform"),
        "niche": account.get("niche") or "",
        "persona": account.get("persona") or "",
        "audience": account.get("audience") or "",
        "form": account.get("form") or (p["form"] if p else ""),
        "cadence": account.get("cadence") or "",
        "stage": account.get("stage") or "starting",
        "creatorType": account.get("creatorType") or "ip",
        "nicknames": account.get("nicknames") if isinstance(account.get("nicknames"), list) else [],
        "bioA": account.get("bioA") or "",
        "bioB": account.get("bioB") or "",
        "planAt": account.get("planAt") or None,
    }


def upsert_account(state: dict, payload: dict) -> dict:
    account_id = text(payload.get("id"))
    platform = text(payload.get("platform"))
    if platform and platform not in PLATFORMS:
        raise QihaoError("不支持的平台：" + platform + "（可用：" + " / ".join(PLATFORMS.keys()) + "）")
    account = None
    if account_id:
        account = find_account(state, account_id)
        if not account:
            raise QihaoError("找不到账号：" + account_id)
    now = now_iso()
    if account is None:
        name = text(payload.get("name"))
        if not name:
            raise QihaoError("新建账号需要 name")
        if not platform:
            raise QihaoError("新建账号需要 platform")
        account = {
            "id": uid("acct"),
            "name": name,
            "platform": platform,
            "niche": "",
            "persona": "",
            "audience": "",
            "form": PLATFORMS[platform]["form"],
            "cadence": "",
            "stage": "starting",
            "creatorType": "ip",
            "nicknames": [],
            "bioA": "",
            "bioB": "",
            "planAt": None,
            "createdAt": now,
            "updatedAt": now,
        }
        state["accounts"].append(account)

    for f in ["name", "niche", "persona", "audience", "form", "cadence", "creatorType", "stage"]:
        v = text(payload.get(f))
        if v:
            account[f] = v
    if platform:
        account["platform"] = platform
    if account.get("stage") not in STAGES:
        account["stage"] = "starting"
    if account.get("creatorType") not in CREATOR_TYPES:
        account["creatorType"] = "ip"
    account["updatedAt"] = now
    state["activeAccountId"] = account["id"]
    return {"account": account_view(account)}


def build_cold_start(account: dict, start_date=None, days=14) -> list:
    p = PLATFORMS.get(account.get("platform")) or PLATFORMS["douyin"]
    total = int(clamp(days, 3, 60))
    per_week = p.get("freq", {}).get(account.get("stage") or "starting", 4)
    count = max(2, js_round(per_week * total / 7))

    group = CREATOR_TYPES.get(account.get("creatorType")) or CREATOR_TYPES["ip"]
    rows = []
    for pillar, weight in group["pillars"]:
        exact = (weight / 100) * count
        base = int(math.floor(exact))
        rows.append({"pillar": pillar, "weight": weight, "base": base, "frac": exact - base})
    assigned = sum(r["base"] for r in rows)
    rows.sort(key=lambda r: r["frac"], reverse=True)
    i = 0
    while assigned < count:
        rows[i % len(rows)]["base"] += 1
        assigned += 1
        i += 1

    buckets = [{"pillar": r["pillar"], "left": r["base"]} for r in rows]
    ordered = []
    while sum(b["left"] for b in buckets) > 0:
        pick = None
        for b in buckets:
            if b["left"] <= 0:
                continue
            if pick is None or b["left"] > pick["left"]:
                pick = b
        if pick is None:
            break
        ordered.append(pick["pillar"])
        pick["left"] -= 1

    start = parse_date(start_date) if start_date else dt.date.today()
    items = []
    for idx in range(count):
        offset = math.floor(idx * total / count)
        d = start + dt.timedelta(days=offset)
        is_first = idx == 0
        items.append({
            "date": d.isoformat(),
            "pillar": "人设定位" if is_first else (ordered[idx] if idx < len(ordered) else "干货教程"),
            "form": p["form"],
            "title": "第一条：我为什么做这件事（定位 + 我能帮你什么）" if is_first else "",
            "status": "idea",
        })
    return items


def parse_date(s) -> dt.date:
    try:
        return dt.date.fromisoformat(str(s)[:10])
    except (ValueError, TypeError):
        return dt.date.today()


def platform_rules_view(account: dict) -> dict:
    p = PLATFORMS.get(account.get("platform")) or PLATFORMS["douyin"]
    return {
        "label": p["label"],
        "bioMax": p["bioMax"],
        "bioMin": p.get("bioMin", 1),
        "weighted": bool(p.get("weighted")),
        "nickname": p["nickname"],
        "form": p["form"],
        "ratio": p["ratio"],
        "freq": p["freq"],
    }


def pillar_list(account: dict) -> list:
    group = CREATOR_TYPES.get(account.get("creatorType")) or CREATOR_TYPES["ip"]
    return [{"pillar": pillar, "weight": weight} for pillar, weight in group["pillars"]]


PLAN_REQUIREMENTS = {
    "nicknames": "给 3 个候选：品牌词 + 行业词，≤8 字；行业词要用客户自己的说法。",
    "bioA": "A 版走「定位句 → 能力清单（动作词）→ 免费钩子 + 行动指令 → 品牌收尾」，行业词放前部。",
    "bioB": "B 版走「人群痛点 → 我能给什么 → 证据/案例 → 私信关键词」，同样不放站外联系方式。",
    "calendar": "首条讲定位；干货/案例/录屏穿插；最后一条打「首创/唯一」心智；每条先给完整逐字稿。",
    "redlines": [
        "站外导流是红线：简介、字幕、口播不写微信号/手机号/加 V，一律「私信回复关键词」。",
        "不用绝对化承诺（100% 过审 / 保证不返工），用「AI 初稿 + 人工复核」表述。",
        "真实案例必须脱敏：项目名、图纸、金额。",
        "纯 AI 生成画面按平台要求标 AIGC。",
    ],
}


def plan_outline(account: dict, payload: dict) -> dict:
    return {
        "account": account_view(account),
        "platformRules": platform_rules_view(account),
        "pillars": pillar_list(account),
        "requirements": PLAN_REQUIREMENTS,
        "skeleton": build_cold_start(account, payload.get("startDate"), payload.get("days", 14) or 14),
    }


def save_plan(state: dict, payload: dict) -> dict:
    account = require_account(state, payload.get("accountId"))
    p = PLATFORMS.get(account.get("platform")) or PLATFORMS["douyin"]
    weighted = bool(p.get("weighted"))
    warnings = []

    nicknames = [text(n) for n in (payload.get("nicknames") if isinstance(payload.get("nicknames"), list) else [])]
    nicknames = [n for n in nicknames if n][:3]
    if any(len(n) > 8 for n in nicknames):
        warnings.append("昵称建议 ≤8 字，超过会影响主页判断")

    bio_a = fit_to(payload.get("bioA"), p["bioMax"], weighted)
    bio_b = fit_to(payload.get("bioB"), p["bioMax"], weighted)
    if bio_a[1]:
        warnings.append("A 版简介超 " + str(p["bioMax"]) + " 上限，已硬裁剪")
    if bio_b[1]:
        warnings.append("B 版简介超 " + str(p["bioMax"]) + " 上限，已硬裁剪")
    for label, value in [("A 版", bio_a[0]), ("B 版", bio_b[0])]:
        if p.get("bioMin") and measure(value, weighted) < p["bioMin"]:
            warnings.append(label + "简介不足 " + str(p["bioMin"]) + " 位，平台可能存不下")
        if re.search(r"微信|威信|vx|v信|加\s*v|电话|手机号|\d{11}", value, re.IGNORECASE):
            warnings.append(label + "简介含站外导流信息，抖音/小红书属违规红线")

    incoming = payload.get("calendar") if isinstance(payload.get("calendar"), list) else []
    items = []
    for raw in incoming[:60]:
        if not isinstance(raw, dict):
            continue
        items.append({
            "id": uid("cal"),
            "accountId": account["id"],
            "platform": account.get("platform"),
            "date": text(raw.get("date")) or today_str(),
            "pillar": text(raw.get("pillar")) or "干货教程",
            "form": text(raw.get("form")) or p["form"],
            "title": text(raw.get("title")),
            "status": "idea",
        })

    account["nicknames"] = nicknames
    account["bioA"] = bio_a[0]
    account["bioB"] = bio_b[0]
    account["planAt"] = now_iso()
    account["updatedAt"] = account["planAt"]
    if items:
        state["calendar"] = [c for c in state["calendar"] if c.get("accountId") != account["id"]]
        state["calendar"].extend(items)

    return {"account": account_view(account), "calendarCount": len(items), "warnings": warnings}


# ---------------------------- 选题 ----------------------------


def score_dims(dims) -> dict:
    out = {}
    for key in DIM_WEIGHTS:
        raw = dims.get(key) if isinstance(dims, dict) else None
        if raw is None:
            raw = 5
        out[key] = int(clamp(raw, 1, 10))
    score = 0.0
    for key in DIM_WEIGHTS:
        score += (out[key] / 10) * DIM_WEIGHTS[key] * 100
    rounded = js_round(score)
    verdict = "做" if rounded >= 70 else ("改方向" if rounded >= 50 else "不做")
    return {"dims": out, "score": rounded, "verdict": verdict}


def topic_view(topic: dict) -> dict:
    return {
        "id": topic.get("id"),
        "accountId": topic.get("accountId"),
        "title": topic.get("title"),
        "angle": topic.get("angle") or "",
        "source": topic.get("source") or "",
        "dims": topic.get("dims") or None,
        "score": topic.get("score"),
        "verdict": topic.get("verdict"),
        "status": topic.get("status"),
    }


def find_topic(state: dict, topic_id) -> dict:
    target = text(topic_id)
    if not target:
        raise QihaoError("缺少选题 id")
    for t in state["topics"]:
        if t.get("id") == target:
            return t
    raise QihaoError("找不到选题：" + target)


def upsert_topic(state: dict, payload: dict) -> dict:
    account = require_account(state, payload.get("accountId"))
    topic_id = text(payload.get("id"))
    topic = find_topic(state, topic_id) if topic_id else None
    if topic is None:
        title = text(payload.get("title"))
        if not title:
            raise QihaoError("新建选题需要 title")
        topic = {
            "id": uid("topic"),
            "accountId": account["id"],
            "title": title,
            "angle": "",
            "source": "",
            "dims": None,
            "score": None,
            "verdict": None,
            "status": "pool",
            "createdAt": now_iso(),
        }
        state["topics"].append(topic)
    if text(payload.get("title")):
        topic["title"] = text(payload.get("title"))
    if payload.get("angle") is not None:
        topic["angle"] = text(payload.get("angle"))
    if payload.get("source") is not None:
        topic["source"] = text(payload.get("source"))
    status = text(payload.get("status"))
    if status and status in TOPIC_STATUS:
        topic["status"] = status
    dims = payload.get("dims")
    if isinstance(dims, dict) and dims:
        scored = score_dims(dims)
        topic["dims"] = scored["dims"]
        topic["score"] = scored["score"]
        topic["verdict"] = scored["verdict"]
    return {"topic": topic_view(topic)}


def score_topic(state: dict, payload: dict) -> dict:
    topic = find_topic(state, payload.get("id"))
    dims = payload.get("dims")
    if not isinstance(dims, dict) or not dims:
        raise QihaoError("topic.score 需要 dims（七个维度各 1-10）")
    scored = score_dims(dims)
    topic["dims"] = scored["dims"]
    topic["score"] = scored["score"]
    topic["verdict"] = scored["verdict"]
    return {"topic": topic_view(topic)}


# ---------------------------- 内容日历 ----------------------------


def calendar_view(item: dict) -> dict:
    return {
        "id": item.get("id"),
        "accountId": item.get("accountId"),
        "date": item.get("date"),
        "platform": item.get("platform"),
        "pillar": item.get("pillar"),
        "form": item.get("form"),
        "title": item.get("title") or "",
        "status": item.get("status") or "idea",
    }


def find_calendar(state: dict, item_id) -> dict:
    target = text(item_id)
    if not target:
        raise QihaoError("缺少日历条目 id")
    for c in state["calendar"]:
        if c.get("id") == target:
            return c
    raise QihaoError("找不到日历条目：" + target)


def generate_calendar(state: dict, payload: dict) -> dict:
    account = require_account(state, payload.get("accountId"))
    items = build_cold_start(account, payload.get("startDate"), payload.get("days", 14) or 14)
    made = []
    for raw in items:
        item = dict(raw)
        item.update({"id": uid("cal"), "accountId": account["id"], "platform": account.get("platform")})
        made.append(item)
    state["calendar"] = [c for c in state["calendar"] if c.get("accountId") != account["id"]]
    state["calendar"].extend(made)
    return {"added": len(made), "items": [calendar_view(i) for i in made]}


def upsert_calendar(state: dict, payload: dict) -> dict:
    account = require_account(state, payload.get("accountId"))
    item_id = text(payload.get("id"))
    item = find_calendar(state, item_id) if item_id else None
    if item is None:
        p = PLATFORMS.get(account.get("platform")) or PLATFORMS["douyin"]
        item = {
            "id": uid("cal"),
            "accountId": account["id"],
            "platform": account.get("platform"),
            "date": text(payload.get("date")) or today_str(),
            "pillar": text(payload.get("pillar")) or "干货教程",
            "form": text(payload.get("form")) or p["form"],
            "title": text(payload.get("title")),
            "status": "idea",
        }
        state["calendar"].append(item)
    else:
        for f in ["date", "pillar", "form", "title", "status"]:
            v = text(payload.get(f))
            if v:
                item[f] = v
    return {"item": calendar_view(item)}


# ---------------------------- 发布队列 ----------------------------


def post_view(post: dict) -> dict:
    return {
        "id": post.get("id"),
        "accountId": post.get("accountId"),
        "title": post.get("title") or "",
        "body": post.get("body") or "",
        "tags": post.get("tags") if isinstance(post.get("tags"), list) else [],
        "mediaType": post.get("mediaType") or "video",
        "platforms": post.get("platforms") if isinstance(post.get("platforms"), list) else [],
        "scheduledAt": post.get("scheduledAt") or "",
        "status": post.get("status") or "draft",
        "adaptation": post.get("adaptation") or None,
        "shippedAt": post.get("shippedAt") or None,
        "publishedAt": post.get("publishedAt") or None,
        "publishedPlatform": post.get("publishedPlatform") or "",
        "metrics": post.get("metrics") or None,
        "createdAt": post.get("createdAt"),
    }


def find_post(state: dict, post_id) -> dict:
    target = text(post_id)
    if not target:
        raise QihaoError("缺少发布项 id")
    for p in state["posts"]:
        if p.get("id") == target:
            return p
    raise QihaoError("找不到发布项：" + target)


def upsert_post(state: dict, payload: dict) -> dict:
    account = require_account(state, payload.get("accountId"))
    post_id = text(payload.get("id"))
    post = find_post(state, post_id) if post_id else None
    now = now_iso()
    if post is None:
        title = text(payload.get("title"))
        if not title:
            raise QihaoError("新建发布项需要 title")
        post = {
            "id": uid("post"),
            "accountId": account["id"],
            "title": title,
            "body": "",
            "tags": [],
            "mediaType": "video",
            "platforms": [],
            "scheduledAt": "",
            "status": "draft",
            "adaptation": None,
            "shippedAt": None,
            "createdAt": now,
            "updatedAt": now,
        }
        state["posts"].append(post)

    changed = False
    if text(payload.get("title")):
        post["title"] = text(payload.get("title"))
        changed = True
    if payload.get("body") is not None:
        post["body"] = str(payload.get("body"))
        changed = True
    if text(payload.get("mediaType")):
        post["mediaType"] = text(payload.get("mediaType"))
        changed = True
    if payload.get("scheduledAt") is not None:
        post["scheduledAt"] = text(payload.get("scheduledAt"))
    if isinstance(payload.get("tags"), list):
        post["tags"] = [text(t) for t in payload["tags"] if text(t)][:30]
        changed = True
    if isinstance(payload.get("platforms"), list):
        wanted = []
        for raw in payload["platforms"]:
            p = normalize_platform(raw)
            if p in CONTENT_RULES and p not in wanted:
                wanted.append(p)
        post["platforms"] = wanted
        changed = True
    status = text(payload.get("status"))
    if status and status in POST_STATUS:
        post["status"] = status
    if post.get("adaptation") and changed:
        post["adaptation"] = None
        if post.get("status") == "adapted":
            post["status"] = "draft"
    post["updatedAt"] = now
    return {"post": post_view(post)}


def adapt_post(state: dict, payload: dict) -> dict:
    post = find_post(state, payload.get("id"))
    account = find_account(state, post.get("accountId"))
    targets = post.get("platforms") if post.get("platforms") else ([account.get("platform")] if account else [])
    if not targets:
        raise QihaoError("先给这条内容选目标平台（或先建账号）")
    title = str(post.get("title") or "")
    title_len = len(title)
    tags = post.get("tags") if isinstance(post.get("tags"), list) else []
    media_type = post.get("mediaType") or "video"
    dispatch = []
    skipped = []
    for platform in targets:
        pid = normalize_platform(platform)
        rule = CONTENT_RULES.get(pid)
        if not rule:
            skipped.append({"platform": platform, "reason": "该平台没有内置发布约束表；请按平台当前界面核对"})
            continue
        warnings = []
        if title_len > rule["titleMax"]:
            warnings.append("标题 " + str(title_len) + ">" + str(rule["titleMax"]) + " 字，需精简/截断")
        if len(tags) > rule["tagsMax"]:
            warnings.append("标签 " + str(len(tags)) + ">" + str(rule["tagsMax"]) + " 个，需删减")
        if rule["types"] and media_type not in rule["types"]:
            warnings.append(
                "内容类型 " + media_type + " 与该平台支持 " + json.dumps(rule["types"], ensure_ascii=False) + " 不符（需换形式或转制）"
            )
        if rule["publisher"] == "manual":
            action = "用手机或网页工具按平台入口发布（无专用发布工具）"
        else:
            action = "用 " + rule["publisher"] + " 发布（先 publish=false 预填，用户确认后 publish=true）"
        dispatch.append({
            "platform": pid,
            "label": rule["label"],
            "ok": True,
            "publisher": rule["publisher"],
            "recommend_aspect": rule["aspect"],
            "constraints_note": rule["note"],
            "warnings": warnings,
            "action": action,
        })
    adaptation = {
        "engine": "acs-builtin",
        "content_title": title,
        "target_count": len(dispatch),
        "dispatch": dispatch,
        "skipped": skipped,
        "hint": "这是 ACS 内置约束表核对；平台规则变动时以平台当前界面为准。",
        "at": now_iso(),
    }
    post["adaptation"] = adaptation
    if post.get("status") == "draft":
        post["status"] = "adapted"
    post["updatedAt"] = adaptation["at"]
    return {"post": post_view(post), "adaptation": adaptation}


def ship_post(state: dict, payload: dict) -> dict:
    post = find_post(state, payload.get("id"))
    status = text(payload.get("status")) or "shipped"
    if status not in POST_STATUS:
        raise QihaoError("未知状态：" + status)
    post["status"] = status
    if status == "shipped":
        when = text(payload.get("publishedAt")) or now_iso()
        post["shippedAt"] = now_iso()
        post["publishedAt"] = when
        platform = text(payload.get("platform"))
        if platform:
            post["publishedPlatform"] = normalize_platform(platform)
    else:
        post["shippedAt"] = None
        post["publishedAt"] = None
    if isinstance(payload.get("metrics"), dict):
        post["metrics"] = merge_metrics(post.get("metrics"), payload["metrics"])
    post["updatedAt"] = now_iso()
    return {"post": post_view(post)}


def merge_metrics(current, incoming) -> dict:
    out = dict(current) if isinstance(current, dict) else {}
    for key in ["views", "likes", "comments", "shares", "saves"]:
        if key in incoming:
            v = num_or_none(incoming.get(key))
            if v is not None:
                out[key] = v
    return out


def update_metrics(state: dict, payload: dict) -> dict:
    post = find_post(state, payload.get("id"))
    metrics = payload.get("metrics")
    if not isinstance(metrics, dict):
        raise QihaoError("publish.metrics 需要 metrics 对象（views/likes/comments/shares/saves）")
    post["metrics"] = merge_metrics(post.get("metrics"), metrics)
    post["updatedAt"] = now_iso()
    return {"post": post_view(post)}


# ---------------------------- 月度复盘 ----------------------------


def prev_month() -> str:
    first = dt.date.today().replace(day=1)
    last = first - dt.timedelta(days=1)
    return last.strftime("%Y-%m")


def planned_in_month(state: dict, account_id: str, month: str) -> int:
    return sum(
        1
        for c in state["calendar"]
        if c.get("accountId") == account_id and str(c.get("date") or "")[:7] == month
    )


def local_entries(state: dict, account: dict) -> list:
    entries = []
    for p in state["posts"]:
        if p.get("accountId") != account.get("id") or p.get("status") != "shipped":
            continue
        raw_platform = p.get("publishedPlatform") or ((p.get("platforms") or [None])[0]) or account.get("platform")
        date = str(p.get("publishedAt") or p.get("shippedAt") or p.get("updatedAt") or "")[:10]
        m = p.get("metrics") if isinstance(p.get("metrics"), dict) else {}
        entries.append({
            "id": p.get("id"),
            "platform": normalize_platform(raw_platform) or "unknown",
            "title": p.get("title") or "",
            "type": p.get("mediaType") or "",
            "published_at": date,
            "logged_at": date,
            "initial_metrics": {
                "views": num_or_none(m.get("views")),
                "likes": num_or_none(m.get("likes")),
                "comments": num_or_none(m.get("comments")),
                "shares": num_or_none(m.get("shares")),
                "saves": num_or_none(m.get("saves")),
            },
            "tags": p.get("tags") if isinstance(p.get("tags"), list) else [],
        })
    return entries


def normalize_log_entry(entry: dict) -> dict:
    m = entry.get("initial_metrics") or {}
    return {
        "title": str(entry.get("title") or ""),
        "date": str(entry.get("published_at") or entry.get("logged_at") or "")[:10],
        "type": str(entry.get("type") or ""),
        "pillar": str(entry["tags"][0]) if isinstance(entry.get("tags"), list) and entry["tags"] else "",
        "reach": num_or_none(m.get("views")),
        "impressions": None,
        "views": num_or_none(m.get("views")),
        "likes": num_or_none(m.get("likes")),
        "comments": num_or_none(m.get("comments")),
        "saves": num_or_none(m.get("saves")),
        "shares": num_or_none(m.get("shares")),
        "sourceId": entry.get("id"),
        "platform": normalize_platform(entry.get("platform")),
    }


def select_posts(entries: list, month: str, platform: str) -> dict:
    pool = []
    for e in entries:
        if month and str(e.get("published_at") or e.get("logged_at") or "")[:7] != month:
            continue
        if platform and normalize_platform(e.get("platform")) != platform:
            continue
        pool.append(e)
    posts = [normalize_log_entry(e) for e in pool]
    with_data = sum(
        1
        for p in posts
        if any(p.get(k) is not None for k in ("reach", "likes", "comments", "shares", "saves"))
    )
    coverage = js_round((with_data / len(posts)) * 100) if posts else 0
    return {"posts": posts, "raw": pool, "dataCoverage": coverage}


def build_review_input(i: dict) -> dict:
    return {
        "month": str(i.get("month") or ""),
        "platform": str(i.get("platform") or "mixed"),
        "followers": num_or_none(i.get("followers")),
        "followers_change": num_or_none(i.get("followersChange")),
        "previous": i.get("previous") or None,
        "plan": {"planned_posts": num_or_none(i.get("plannedPosts")) if i.get("plannedPosts") is not None else None},
        "benchmark": i.get("benchmark") or None,
        "posts": [
            {k: p.get(k) for k in ("title", "date", "type", "pillar", "reach", "impressions", "views", "likes", "comments", "saves", "shares")}
            for p in (i.get("posts") or [])
        ],
        "options": i.get("options") or {},
    }


def interactions_of(p: dict):
    n = 0
    any_val = False
    for k in ("likes", "comments", "saves", "shares"):
        if p.get(k) is not None:
            n += p[k]
            any_val = True
    return n if any_val else None


def rate_of(p: dict):
    if p.get("reach") is not None:
        denom = p["reach"]
        denom_name = "reach"
    elif p.get("impressions") is not None:
        denom = p["impressions"]
        denom_name = "impressions"
    else:
        denom = p.get("views")
        denom_name = "views"
    inter = interactions_of(p)
    if denom is None or not denom or inter is None:
        return None
    return {"pct": (inter / denom) * 100, "denom": denom_name, "inter": inter}


def avg(values):
    valid = [n for n in values if n is not None and isinstance(n, (int, float)) and math.isfinite(float(n))]
    if not valid:
        return None
    return sum(valid) / len(valid)


def median(values):
    valid = sorted(n for n in values if n is not None and isinstance(n, (int, float)) and math.isfinite(float(n)))
    if not valid:
        return None
    mid = len(valid) // 2
    if len(valid) % 2:
        return valid[mid]
    return (valid[mid - 1] + valid[mid]) / 2


def group_by(posts: list, key: str) -> dict:
    buckets = {}
    for p in posts:
        k = str(p.get(key) or "未分类")
        buckets.setdefault(k, []).append(p)
    out = {}
    for k, items in buckets.items():
        out[k] = {
            "count": len(items),
            "avg_engagement_rate_pct": round_js(avg([p.get("engagement_rate_pct") for p in items]), 2),
            "avg_reach": round_js(avg([p.get("reach") for p in items]), 0),
            "avg_saves": round_js(avg([p.get("saves") for p in items]), 0),
        }
    return out


def dup_titles(posts: list) -> list:
    seen = set()
    dup = []
    for p in posts:
        t = str(p.get("title") or "").strip()
        if not t:
            continue
        if t in seen:
            dup.append(t)
        else:
            seen.add(t)
    return list(dict.fromkeys(dup))


def native_score(raw_input: dict) -> dict:
    input_obj = build_review_input(raw_input)
    posts = list(input_obj["posts"])
    warnings = []

    per_post = []
    for p in posts:
        r = rate_of(p)
        item = dict(p)
        item["interactions"] = r["inter"] if r else interactions_of(p)
        item["engagement_rate_pct"] = round_js(r["pct"], 2) if r else None
        item["er_denominator"] = r["denom"] if r else None
        per_post.append(item)

    rates = [p.get("engagement_rate_pct") for p in per_post]
    reaches = [p.get("reach") for p in per_post]
    interactions = [p.get("interactions") for p in per_post]
    total_reach = sum(n for n in reaches if n is not None)
    total_inter = sum(n for n in interactions if n is not None)
    avg_er = avg(rates)

    ranked = [p for p in per_post if p.get("engagement_rate_pct") is not None]
    ranked.sort(key=lambda p: p["engagement_rate_pct"], reverse=True)

    by_pillar = group_by(per_post, "pillar")
    by_format = group_by(per_post, "type")

    prev = input_obj.get("previous") or {}
    prev_avg = num_or_none(prev.get("avg_engagement_rate_pct"))
    prev_reach = num_or_none(prev.get("reach"))
    mom = {
        "engagement_rate_pct_change": (
            round_js(((avg_er - prev_avg) / prev_avg) * 100, 2)
            if prev_avg is not None and prev_avg != 0 and avg_er is not None
            else None
        ),
        "reach_change_pct": (
            round_js(((total_reach - prev_reach) / prev_reach) * 100, 2)
            if prev_reach is not None and prev_reach != 0 and total_reach
            else None
        ),
        "followers_change": input_obj.get("followers_change"),
    }

    benchmark = input_obj.get("benchmark") or {}
    bench_rate = num_or_none(benchmark.get("engagement_rate_avg")) if isinstance(benchmark, dict) else None
    bench_pct = bench_rate * 100 if bench_rate is not None else None
    followers = input_obj.get("followers")
    planned = input_obj.get("plan", {}).get("planned_posts")
    published = len(posts)

    components = {
        "engagement_vs_benchmark": (
            min(10, (avg_er / bench_pct) * 6)
            if bench_pct is not None and bench_pct != 0 and avg_er is not None
            else None
        ),
        "follower_growth": (
            min(10, (input_obj["followers_change"] / followers) * 100 * 1.5)
            if followers and input_obj.get("followers_change") is not None
            else None
        ),
        "top_post": (
            min(10, ranked[0]["engagement_rate_pct"])
            if ranked and ranked[0].get("engagement_rate_pct") is not None
            else None
        ),
        "schedule_execution": min(10, (published / planned) * 10) if planned else None,
        "reach_trend": (
            min(10, max(0, 5 + mom["reach_change_pct"] / 10))
            if mom.get("reach_change_pct") is not None
            else None
        ),
    }

    used = [k for k in components if components[k] is not None]
    weight_sum = sum(REVIEW_WEIGHTS[k] for k in used)
    weighted = sum(components[k] * REVIEW_WEIGHTS[k] for k in used)
    score = round_js(weighted / weight_sum, 1) if weight_sum > 0 else None

    if len(posts) < 5:
        warnings.append("⚠ 本月帖子不足（" + str(len(posts)) + " < 5），结果可能不具统计意义")
    missing = sum(1 for p in per_post if p.get("engagement_rate_pct") is None)
    if missing:
        warnings.append("⚠ " + str(missing) + " 条缺少触达/互动数据，未计入互动率统计")
    dup = dup_titles(per_post)
    if dup:
        warnings.append("⚠ 疑似重复发布：" + " / ".join(dup[:3]))

    return {
        "engine": "acs-native",
        "month": input_obj.get("month"),
        "platform": input_obj.get("platform"),
        "rank_by": "engagement_rate_pct",
        "account_snapshot": {
            "post_count": len(posts),
            "avg_engagement_rate_pct": round_js(avg_er, 2),
            "median_engagement_rate_pct": round_js(median(rates), 2),
            "total_reach": total_reach if total_reach else None,
            "total_interactions": total_inter if total_inter else None,
            "followers": None if followers is None else followers,
        },
        "per_post": per_post,
        "top3": ranked[:3],
        "bottom3": list(reversed(ranked[-3:])),
        "by_pillar": by_pillar,
        "by_format": by_format,
        "month_over_month": mom,
        "internal_score": {
            "score_1to10": score,
            "components": {k: (None if v is None else round_js(v, 2)) for k, v in components.items()},
            "dimensions_used": used,
            "note": "缺数据的维度已剔除并重新归一化权重" if len(used) < 5 else "五维齐全",
        },
        "warnings": warnings,
    }


def fmt_value(n, suffix: str = "") -> str:
    if n is None:
        return "—"
    if isinstance(n, float) and n.is_integer():
        n = int(n)
    return str(n) + suffix


def clip(s, n: int) -> str:
    s = str(s or "")
    return s if len(s) <= n else s[:n] + "…"


def render_markdown(result: dict, meta: dict) -> str:
    m = meta or {}
    snap = result.get("account_snapshot") or {}
    lines = []
    engine_label = "ACS 内置口径" if result.get("engine") == "acs-native" else str(result.get("engine") or "")
    data_label = "" if m.get("dataCoverage") is None else " · 数据覆盖 " + str(m.get("dataCoverage")) + "%"
    lines.append("# " + str(m.get("accountName") or m.get("platform") or "账号") + " · " + str(result.get("month") or m.get("month") or "") + " 月度复盘")
    lines.append("")
    lines.append("> 数据源：" + str(m.get("source") or "") + " · 口径：" + engine_label + data_label)
    lines.append("")
    lines.append("## 账号快照")
    lines.append("")
    lines.append("| 指标 | 数值 |")
    lines.append("|---|---|")
    lines.append("| 发布条数 | " + fmt_value(snap.get("post_count")) + " |")
    lines.append("| 平均互动率 | " + fmt_value(snap.get("avg_engagement_rate_pct"), "%") + " |")
    lines.append("| 中位互动率 | " + fmt_value(snap.get("median_engagement_rate_pct"), "%") + " |")
    lines.append("| 总触达 | " + fmt_value(snap.get("total_reach")) + " |")
    lines.append("| 总互动 | " + fmt_value(snap.get("total_interactions")) + " |")
    lines.append("| 粉丝 | " + fmt_value(snap.get("followers")) + " |")

    mom = result.get("month_over_month") or {}
    if any(mom.get(k) is not None for k in ("engagement_rate_pct_change", "reach_change_pct", "followers_change")):
        lines.append("")
        lines.append("## 环比")
        lines.append("")
        if mom.get("engagement_rate_pct_change") is not None:
            lines.append("- 互动率：" + str(mom["engagement_rate_pct_change"]) + "%")
        if mom.get("reach_change_pct") is not None:
            lines.append("- 触达：" + str(mom["reach_change_pct"]) + "%")
        if mom.get("followers_change") is not None:
            fc = mom["followers_change"]
            lines.append("- 粉丝：" + ("+" if isinstance(fc, (int, float)) and fc >= 0 else "") + str(fc))

    top = result.get("top3") or []
    if top:
        lines.append("")
        lines.append("## 表现最好的 " + str(len(top)) + " 条")
        lines.append("")
        lines.append("| 标题 | 日期 | 互动率 | 触达 |")
        lines.append("|---|---|---|---|")
        for p in top:
            lines.append("| " + clip(p.get("title"), 30) + " | " + str(p.get("date") or "") + " | " + fmt_value(p.get("engagement_rate_pct"), "%") + " | " + fmt_value(p.get("reach")) + " |")

    pillars = result.get("by_pillar") or {}
    if pillars:
        lines.append("")
        lines.append("## 内容支柱表现")
        lines.append("")
        lines.append("| 支柱 | 条数 | 平均互动率 | 平均触达 |")
        lines.append("|---|---|---|---|")
        for k, v in pillars.items():
            lines.append("| " + k + " | " + str(v.get("count")) + " | " + fmt_value(v.get("avg_engagement_rate_pct"), "%") + " | " + fmt_value(v.get("avg_reach")) + " |")

    internal = result.get("internal_score") or {}
    if internal.get("score_1to10") is not None:
        lines.append("")
        lines.append("## 内部评分：" + str(internal["score_1to10"]) + " / 10")
        lines.append("")
        lines.append("| 维度 | 得分 |")
        lines.append("|---|---|")
        for k in internal.get("dimensions_used") or []:
            lines.append("| " + REVIEW_DIM_LABELS.get(k, k) + " | " + fmt_value((internal.get("components") or {}).get(k)) + " |")
        if internal.get("note"):
            lines.append("")
            lines.append("> " + str(internal["note"]))

    warnings = result.get("warnings") or []
    if warnings:
        lines.append("")
        lines.append("## 数据质量提示")
        lines.append("")
        for w in warnings:
            lines.append("- " + str(w))

    lines.append("")
    lines.append("## 下月建议（待补）")
    lines.append("")
    lines.append("按上面的支柱/格式表现，逐条写成「做什么 / 数据依据 / 如何落地」，3-5 条，按预期影响排序。")
    lines.append("")
    lines.append("> 本报告由起号助手生成；数值来自确定性计算，不要手算覆盖。")
    return "\n".join(lines)


def review_monthly(state: dict, payload: dict, state_path: str) -> dict:
    account = require_account(state, payload.get("accountId"))
    month = text(payload.get("month")) or prev_month()
    if not re.fullmatch(r"\d{4}-\d{2}", month):
        raise QihaoError("month 要写成 YYYY-MM，例如 2026-12")
    platform = normalize_platform(payload.get("platform"))
    entries = local_entries(state, account)
    sel = select_posts(entries, month, platform)
    if not sel["posts"]:
        reason = "该月没有发布记录"
        if platform:
            reason += "（平台筛选：" + platform + "）"
        raise QihaoError(reason + "；先用 publish.ship 记录已发布作品，或去掉平台筛选")

    planned = payload.get("plannedPosts") if payload.get("plannedPosts") is not None else planned_in_month(state, account["id"], month)
    input_obj = {
        "month": month,
        "platform": platform or "mixed",
        "posts": sel["posts"],
        "followers": payload.get("followers"),
        "followersChange": payload.get("followersChange"),
        "previous": payload.get("previous"),
        "plannedPosts": planned,
        "benchmark": payload.get("benchmark") or {"engagement_rate_avg": 0.04},
    }
    result = native_score(input_obj)
    source = "ACS 发布台账（" + state_path + "）"
    markdown = render_markdown(result, {
        "month": month,
        "platform": platform,
        "accountName": account.get("name"),
        "source": source,
        "dataCoverage": sel["dataCoverage"],
    })
    out = {
        "ok": True,
        "month": month,
        "platform": platform or "mixed",
        "accountId": account.get("id"),
        "source": source,
        "dataCoverage": sel["dataCoverage"],
        "postCount": len(sel["posts"]),
        "engine": result.get("engine"),
        "review": result,
        "markdown": markdown,
    }
    if payload.get("save"):
        report_dir = Path(state_path).parent / "reports"
        try:
            report_dir.mkdir(parents=True, exist_ok=True)
            report_path = report_dir / (month + ".md")
            report_path.write_text(markdown + "\n", encoding="utf-8")
            out["reportPath"] = str(report_path)
        except OSError as e:
            raise QihaoError(f"写不了月报文件：{report_dir}（{e}）")
    return out


# ---------------------------- 规则与分发 ----------------------------


def rules_payload() -> dict:
    return {
        "platforms": [dict({"id": k}, **v) for k, v in PLATFORMS.items()],
        "creatorTypes": [dict({"id": k}, **v) for k, v in CREATOR_TYPES.items()],
        "dims": [
            {"id": k, "label": DIM_LABELS[k], "weight": DIM_WEIGHTS[k], "reverse": k in ("cost", "risk")}
            for k in DIM_WEIGHTS
        ],
        "stages": [{"id": k, "label": STAGE_LABELS[k]} for k in STAGES],
        "contentRules": [dict({"id": k}, **v) for k, v in CONTENT_RULES.items()],
    }


def run_command(state_path: str, command: str, payload: dict) -> dict:
    state = read_state(state_path)

    if command == "rules":
        return {"ok": True, "rules": rules_payload()}

    if command == "profile.list":
        return {
            "ok": True,
            "activeAccountId": state.get("activeAccountId"),
            "accounts": [account_view(a) for a in state["accounts"]],
        }

    if command == "profile.show":
        return {"ok": True, "account": account_view(require_account(state, payload.get("id")))}

    if command == "profile.create" or command == "profile.update":
        result = upsert_account(state, payload)
        write_state(state_path, state)
        return dict({"ok": True}, **result)

    if command == "profile.select":
        account = require_account(state, payload.get("id"))
        state["activeAccountId"] = account["id"]
        write_state(state_path, state)
        return {"ok": True, "account": account_view(account)}

    if command == "profile.remove":
        target = text(payload.get("id")) or state.get("activeAccountId")
        if not target or not any(a.get("id") == target for a in state["accounts"]):
            raise QihaoError("找不到账号：" + str(target or ""))
        state["accounts"] = [a for a in state["accounts"] if a.get("id") != target]
        if state.get("activeAccountId") == target:
            state["activeAccountId"] = state["accounts"][0]["id"] if state["accounts"] else None
        for key in ("topics", "calendar", "posts"):
            state[key] = [x for x in state[key] if x.get("accountId") != target]
        write_state(state_path, state)
        return {"ok": True, "removed": target}

    if command == "plan.outline":
        account = require_account(state, payload.get("accountId"))
        return dict({"ok": True}, **plan_outline(account, payload))

    if command == "plan.save":
        result = save_plan(state, payload)
        write_state(state_path, state)
        return dict({"ok": True}, **result)

    if command == "plan.show":
        account = require_account(state, payload.get("accountId"))
        items = [calendar_view(c) for c in state["calendar"] if c.get("accountId") == account["id"]]
        items.sort(key=lambda c: str(c.get("date") or ""))
        return {
            "ok": True,
            "account": account_view(account),
            "platformRules": platform_rules_view(account),
            "pillars": pillar_list(account),
            "requirements": PLAN_REQUIREMENTS,
            "calendar": items,
        }

    if command == "topic.list":
        account = require_account(state, payload.get("accountId"))
        items = [topic_view(t) for t in state["topics"] if t.get("accountId") == account["id"]]
        status = text(payload.get("status"))
        if status:
            items = [t for t in items if t.get("status") == status]
        return {"ok": True, "accountId": account["id"], "topics": items}

    if command in ("topic.add", "topic.update"):
        result = upsert_topic(state, payload)
        write_state(state_path, state)
        return dict({"ok": True}, **result)

    if command == "topic.score":
        result = score_topic(state, payload)
        write_state(state_path, state)
        return dict({"ok": True}, **result)

    if command == "topic.remove":
        target = text(payload.get("id"))
        before = len(state["topics"])
        state["topics"] = [t for t in state["topics"] if t.get("id") != target]
        if len(state["topics"]) == before:
            raise QihaoError("找不到选题：" + str(target or ""))
        write_state(state_path, state)
        return {"ok": True, "removed": target}

    if command == "calendar.list":
        account = require_account(state, payload.get("accountId"))
        items = [calendar_view(c) for c in state["calendar"] if c.get("accountId") == account["id"]]
        month = text(payload.get("month"))
        if month:
            items = [c for c in items if str(c.get("date") or "")[:7] == month]
        items.sort(key=lambda c: str(c.get("date") or ""))
        return {"ok": True, "accountId": account["id"], "calendar": items}

    if command == "calendar.generate":
        result = generate_calendar(state, payload)
        write_state(state_path, state)
        return dict({"ok": True}, **result)

    if command in ("calendar.add", "calendar.update"):
        result = upsert_calendar(state, payload)
        write_state(state_path, state)
        return dict({"ok": True}, **result)

    if command == "calendar.remove":
        target = text(payload.get("id"))
        before = len(state["calendar"])
        state["calendar"] = [c for c in state["calendar"] if c.get("id") != target]
        if len(state["calendar"]) == before:
            raise QihaoError("找不到日历条目：" + str(target or ""))
        write_state(state_path, state)
        return {"ok": True, "removed": target}

    if command == "publish.list":
        account_id = text(payload.get("accountId")) or state.get("activeAccountId")
        items = [
            post_view(p)
            for p in state["posts"]
            if not account_id or p.get("accountId") == account_id
        ]
        items.sort(key=lambda p: str(p.get("scheduledAt") or "9999"))
        return {"ok": True, "posts": items}

    if command in ("publish.add", "publish.update"):
        result = upsert_post(state, payload)
        write_state(state_path, state)
        return dict({"ok": True}, **result)

    if command == "publish.adapt":
        result = adapt_post(state, payload)
        write_state(state_path, state)
        return dict({"ok": True}, **result)

    if command == "publish.ship":
        result = ship_post(state, payload)
        write_state(state_path, state)
        return dict({"ok": True}, **result)

    if command == "publish.metrics":
        result = update_metrics(state, payload)
        write_state(state_path, state)
        return dict({"ok": True}, **result)

    if command == "publish.remove":
        target = text(payload.get("id"))
        before = len(state["posts"])
        state["posts"] = [p for p in state["posts"] if p.get("id") != target]
        if len(state["posts"]) == before:
            raise QihaoError("找不到发布项：" + str(target or ""))
        write_state(state_path, state)
        return {"ok": True, "removed": target}

    if command == "review.monthly":
        return review_monthly(state, payload, state_path)

    if command == "review.status":
        account = find_account(state, payload.get("accountId"))
        if not account:
            return {
                "ok": True,
                "statePath": state_path,
                "activeAccountId": state.get("activeAccountId"),
                "accounts": len(state["accounts"]),
                "note": "还没有账号；先用 profile.create 建档",
            }
        shipped = [p for p in state["posts"] if p.get("accountId") == account["id"] and p.get("status") == "shipped"]
        months = sorted({str(p.get("publishedAt") or p.get("shippedAt") or "")[:7] for p in shipped if p.get("publishedAt") or p.get("shippedAt")})
        return {
            "ok": True,
            "statePath": state_path,
            "account": account_view(account),
            "counts": {
                "accounts": len(state["accounts"]),
                "topics": sum(1 for t in state["topics"] if t.get("accountId") == account["id"]),
                "calendar": sum(1 for c in state["calendar"] if c.get("accountId") == account["id"]),
                "posts": sum(1 for p in state["posts"] if p.get("accountId") == account["id"]),
                "shipped": len(shipped),
            },
            "shippedMonths": months,
        }

    raise QihaoError("未知命令：" + command + "（可用：rules、profile.*、plan.*、topic.*、calendar.*、publish.*、review.*）")


def main(argv=None) -> int:
    # 统一按 UTF-8 输出，沙箱和桌面端调试都读得一样
    for stream in (sys.stdout, sys.stderr):
        try:
            stream.reconfigure(encoding="utf-8")
        except (AttributeError, ValueError):
            pass
    parser = argparse.ArgumentParser(
        description="起号助手：账号档案、起号方案、选题评分、内容日历、发布适配、月度复盘。",
        epilog="示例：python3 qihao.py --state /workspace/起号助手/state.json profile.list --json '{}'",
    )
    parser.add_argument("--state", default=DEFAULT_STATE, help="状态文件路径（默认 " + DEFAULT_STATE + "）")
    parser.add_argument("command", help="子命令，例如 profile.list、plan.outline、topic.score、review.monthly")
    parser.add_argument("--json", dest="payload", default="{}", help="JSON 对象形式的参数，默认 {}")
    parser.add_argument("--json-file", dest="payload_file", default=None, help="从 UTF-8 JSON 文件读取参数（长内容或避免转义问题时用）")
    args = parser.parse_args(argv)

    try:
        raw_payload = Path(args.payload_file).read_text(encoding="utf-8") if args.payload_file else (args.payload or "{}")
        payload = json.loads(raw_payload)
    except OSError as e:
        print("读不了 --json-file：" + str(e), file=sys.stderr)
        return 1
    except json.JSONDecodeError as e:
        print("参数不是合法 JSON：" + str(e), file=sys.stderr)
        return 1
    if not isinstance(payload, dict):
        print("--json 必须是 JSON 对象", file=sys.stderr)
        return 1

    try:
        result = run_command(args.state, args.command, payload)
    except QihaoError as e:
        print(str(e), file=sys.stderr)
        return 1
    except Exception as e:  # 不让脚本以堆栈污染模型输出
        print("运行失败：" + type(e).__name__ + ": " + str(e), file=sys.stderr)
        return 1
    print(json.dumps(result, ensure_ascii=False, indent=2))
    return 0


if __name__ == "__main__":
    sys.exit(main())
