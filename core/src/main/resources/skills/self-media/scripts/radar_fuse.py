#!/usr/bin/env python3
# SPDX-License-Identifier: Apache-2.0
"""Usage: python3 radar_fuse.py --items hot.json rss.json ugc.json [--profile profile.json] [--out topics.md]

Cluster normalized radar items and score topic cards. This is an offline
helper for the ACS self-media discovery layer; the model still reviews facts
and writes the final article or short-video plan.
"""

import argparse
import json
import os
import re
import sys
from collections import Counter, defaultdict
from difflib import SequenceMatcher


SOURCE_ALIASES = {
    "hot": "hot",
    "trending": "hot",
    "rss": "rss",
    "ugc": "ugc",
}
DEFAULT_WEIGHTS = {
    "heat": 0.25,
    "fit": 0.25,
    "authority": 0.20,
    "audience": 0.20,
    "feasibility": 0.10,
}
DEFAULT_ALIASES = {
    "ai": ["人工智能", "大模型", "智能体", "claude", "gpt", "chatgpt", "openai", "anthropic", "gemini", "deepseek", "模型"],
    "人工智能": ["ai", "大模型", "智能体", "claude", "gpt", "chatgpt", "openai", "anthropic", "gemini", "deepseek", "模型"],
    "自媒体": ["内容创作", "博主", "公众号", "短视频", "小红书", "抖音", "运营"],
}


def normalize_title(text):
    text = (text or "").lower()
    return re.sub(r"[^\w\u4e00-\u9fff]+", "", text)


def tokens(text):
    text = (text or "").lower()
    words = re.findall(r"[a-z0-9_]{2,}", text)
    chinese = re.findall(r"[\u4e00-\u9fff]{2,}", text)
    return set(words + chinese)


def read_json(path):
    with open(path, "r", encoding="utf-8") as handle:
        return json.load(handle)


def load_items(paths):
    items = []
    for path in paths:
        data = read_json(path)
        if isinstance(data, dict):
            data = data.get("items", [])
        for raw in data or []:
            if not isinstance(raw, dict):
                continue
            item = dict(raw)
            item["source"] = SOURCE_ALIASES.get(str(item.get("source", "")).lower(), str(item.get("source", "unknown")))
            item["title"] = str(item.get("title", "")).strip()
            if item["title"]:
                items.append(item)
    return items


def similarity(a, b):
    na, nb = normalize_title(a), normalize_title(b)
    if not na or not nb:
        return 0.0
    return SequenceMatcher(None, na, nb).ratio()


def make_clusters(items):
    clusters = []
    for item in items:
        title_tokens = tokens(item["title"])
        owner = None
        for cluster in clusters:
            ratio = similarity(item["title"], cluster["title"])
            shared = len(title_tokens & cluster["tokens"])
            if ratio >= 0.60 or (shared >= 2 and ratio >= 0.30):
                owner = cluster
                break
        if owner is None:
            owner = {
                "title": item["title"],
                "items": [],
                "tokens": set(title_tokens),
            }
            clusters.append(owner)
        owner["items"].append(item)
        owner["tokens"] |= title_tokens
    return clusters


def keyword_groups(profile):
    """把画像关键词扩展成同义词组；长度单位是“匹配到几个画像关键词”。"""
    keywords = [str(word).strip() for word in (profile.get("keywords") or []) if str(word).strip()]
    aliases = {
        str(key).lower(): [str(value).lower() for value in (values or [])]
        for key, values in (profile.get("keyword_aliases") or {}).items()
    }
    groups = []
    for word in keywords:
        key = word.lower()
        members = {key}
        members.update(aliases.get(key, []))
        for default_key, values in DEFAULT_ALIASES.items():
            if default_key in key or key in default_key:
                members.update(value.lower() for value in values)
        groups.append(members)
    return groups


def heat_percentiles(items):
    by_platform = defaultdict(list)
    for item in items:
        if item.get("source") == "hot" and item.get("heat") is not None:
            by_platform[item.get("platform", "")].append(item)
    result = {}
    for platform, rows in by_platform.items():
        ordered = sorted(rows, key=lambda x: x.get("heat") or 0)
        total = max(1, len(ordered) - 1)
        for index, row in enumerate(ordered):
            result[id(row)] = index / total
    return result


def score_cluster(cluster, profile, weights, percentiles):
    items = cluster["items"]
    text = " ".join(
        (item.get("title", "") + " " + item.get("summary", "") + " " + " ".join(item.get("keywords", []) or []))
        for item in items
    ).lower()
    sources = {item.get("source") for item in items}
    platforms = sorted({item.get("platform", "") for item in items if item.get("platform")})
    heat_values = [percentiles.get(id(item)) for item in items if percentiles.get(id(item)) is not None]
    heat = sum(heat_values) / len(heat_values) if heat_values else 0.0

    groups = keyword_groups(profile)
    if groups:
        hits = sum(1 for group in groups if any(word in text for word in group))
        fit = min(1.0, hits / max(1, len(groups)))
    else:
        fit = 0.5

    has_rss = "rss" in sources
    authority = 1.0 if has_rss else (0.35 if "hot" in sources else 0.15)
    authority = min(1.0, authority + 0.08 * max(0, len(platforms) - 1))

    ugc_count = sum(1 for item in items if item.get("source") == "ugc")
    audience = (0.65 + min(0.25, 0.08 * ugc_count)) if ugc_count else 0.35
    feasibility = 0.80
    components = {
        "heat": heat,
        "fit": fit,
        "authority": authority,
        "audience": audience,
        "feasibility": feasibility,
    }
    score = 100 * sum(weights.get(key, DEFAULT_WEIGHTS[key]) * value for key, value in components.items())

    risks = []
    if not has_rss and len(sources) < 2:
        score -= 10
        risks.append("缺少原文或权威来源，事实待核实")
    if len(sources) == 1:
        score -= 5
    if any(word in text for word in ("网传", "爆料", "据传", "听说")):
        score -= 8
        risks.append("含传闻措辞，需核实")
    banned = [str(word) for word in (profile.get("banned_topics") or []) if str(word)]
    for word in banned:
        if word.lower() in text:
            score -= 30
            risks.append("触及画像禁区：%s" % word)
    if any(item.get("sentiment") == "negative" for item in items):
        risks.append("含负面反馈，回应时对事不对人")
    score = max(0, min(100, round(score)))

    angles = []
    if has_rss:
        angles.append("深度解读：用原文补齐背景、时间线和影响")
    if "hot" in sources:
        angles.append("热点快评：先核实再跟进，突出为什么现在值得看")
    if ugc_count:
        angles.append("受众视角：从评论区的真实痛点或争议切入")
    if not angles:
        angles.append("先补来源和证据，再决定角度")

    return {
        "title": cluster["title"],
        "score": score,
        "components": {key: round(value, 3) for key, value in components.items()},
        "source_counts": dict(Counter(item.get("source") for item in items)),
        "platforms": platforms,
        "sources": [
            {
                "source": item.get("source"),
                "platform": item.get("platform"),
                "title": item.get("title"),
                "url": item.get("url"),
                "published_at": item.get("published_at"),
            }
            for item in items[:8]
        ],
        "angles": angles,
        "risks": risks,
        "summary": (items[0].get("summary") or items[0].get("title") or "")[:300],
    }


def markdown(topics):
    lines = ["# 内容雷达选题卡", ""]
    for index, topic in enumerate(topics, 1):
        lines += [
            "## %d. %s（%s 分）" % (index, topic["title"], topic["score"]),
            "",
            "- 来源：%s" % "，".join("%s×%d" % (k, v) for k, v in topic["source_counts"].items()),
            "- 平台：%s" % "、".join(topic["platforms"]),
            "- 为什么现在写：%s" % topic["summary"],
            "- 建议角度：%s" % "；".join(topic["angles"]),
        ]
        if topic["risks"]:
            lines.append("- 风险：%s" % "；".join(topic["risks"]))
        lines.append("")
        for source in topic["sources"][:4]:
            if source.get("url"):
                lines.append("  - [%s](%s) — %s" % (source.get("title", ""), source["url"], source.get("platform", "")))
        lines.append("")
    return "\n".join(lines) + "\n"


def selftest():
    items = [
        {"source": "hot", "platform": "微博", "title": "某 AI 产品发布新功能", "heat": 100, "url": "a"},
        {"source": "rss", "platform": "媒体", "title": "某AI产品发布新功能：官方说明", "url": "b"},
        {"source": "ugc", "platform": "小红书", "title": "某 AI 产品新功能体验吐槽", "url": "c", "sentiment": "negative"},
        {"source": "hot", "platform": "微博", "title": "完全不相关的体育新闻", "heat": 10, "url": "d"},
    ]
    clusters = make_clusters(items)
    assert len(clusters) >= 2, len(clusters)
    assert any(len(cluster["items"]) >= 2 for cluster in clusters), clusters
    profile = {"keywords": ["AI"], "weights": DEFAULT_WEIGHTS}
    assert any("claude" in group for group in keyword_groups(profile)), profile
    claude_cluster = make_clusters([{"source": "rss", "platform": "媒体", "title": "Claude 提出 270 项生物学猜想", "url": "e"}])[0]
    assert score_cluster(claude_cluster, profile, DEFAULT_WEIGHTS, {})["components"]["fit"] > 0
    scored = [score_cluster(cluster, profile, DEFAULT_WEIGHTS, heat_percentiles(items)) for cluster in clusters]
    assert max(score["score"] for score in scored) > 0, scored
    print("OK: radar_fuse selftest passed")


def main():
    parser = argparse.ArgumentParser(prog="radar_fuse.py", description=__doc__)
    parser.add_argument("--items", nargs="+", default=[], help="normalized JSON files")
    parser.add_argument("--profile", help="profile JSON with keywords/weights/banned_topics")
    parser.add_argument("--top", type=int, default=5)
    parser.add_argument("--out")
    parser.add_argument("--json", action="store_true")
    parser.add_argument("--selftest", action="store_true")
    args = parser.parse_args()

    if args.selftest:
        selftest()
        return 0

    items = load_items(args.items)
    if not items:
        print("no radar items", file=sys.stderr)
        return 2
    profile = read_json(args.profile) if args.profile else {}
    weights = dict(DEFAULT_WEIGHTS)
    weights.update({key: float(value) for key, value in (profile.get("weights") or {}).items() if key in weights})
    percentiles = heat_percentiles(items)
    clusters = make_clusters(items)
    topics = [score_cluster(cluster, profile, weights, percentiles) for cluster in clusters]
    topics.sort(key=lambda topic: topic["score"], reverse=True)
    topics = topics[:max(1, args.top)]

    payload = {"items": len(items), "clusters": len(clusters), "topics": topics}
    if args.out and args.out.lower().endswith(".md") and not args.json:
        parent = os.path.dirname(os.path.abspath(args.out))
        if parent:
            os.makedirs(parent, exist_ok=True)
        with open(args.out, "w", encoding="utf-8") as handle:
            handle.write(markdown(topics))
        print("wrote %s" % args.out)
    else:
        text = json.dumps(payload, ensure_ascii=False, indent=2)
        if args.out:
            parent = os.path.dirname(os.path.abspath(args.out))
            if parent:
                os.makedirs(parent, exist_ok=True)
            with open(args.out, "w", encoding="utf-8") as handle:
                handle.write(text + "\n")
            print("wrote %s" % args.out)
        else:
            print(text)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
