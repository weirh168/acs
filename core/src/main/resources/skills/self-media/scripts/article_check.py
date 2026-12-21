#!/usr/bin/env python3
# SPDX-License-Identifier: Apache-2.0
"""Usage: python3 article_check.py --article FILE --platform wechat [--factual] [--out FILE]

Validate an ACS self-media article before delivery: length, title, tags,
structure, source links, and unsourced factual/numeric claims. This script
does not decide whether a source is true; it catches missing-source and
unverified factual wording so the model can revise before publishing.
"""

import argparse
import json
import os
import re
import sys


PLATFORM_RULES = {
    "wechat": {"min_chars": 1200, "max_chars": 3000, "title_max": 64, "min_headings": 3, "tags": (0, 8)},
    "xiaohongshu": {"min_chars": 300, "max_chars": 800, "title_max": 20, "min_headings": 0, "tags": (3, 8)},
    "toutiao": {"min_chars": 800, "max_chars": 2500, "title_min": 20, "title_max": 30, "min_headings": 3, "tags": (0, 8)},
    "zhihu": {"min_chars": 800, "max_chars": 3000, "title_max": 100, "min_headings": 3, "tags": (0, 8)},
    "bilibili": {"min_chars": 800, "max_chars": 3000, "title_max": 80, "min_headings": 3, "tags": (0, 10)},
    "generic": {"min_chars": 800, "max_chars": 5000, "title_max": 100, "min_headings": 0, "tags": (0, 10)},
}

RISK_PATTERNS = [
    (r"20\d{2}\s*年", "年份断言"),
    (r"\d+(?:\.\d+)?\s*%", "百分比数据"),
    (r"据.{0,20}(?:官方|公告|数据|报告|统计|研究|调查)", "模糊来源表述"),
    (r"(?:官方|平台|公开).{0,12}(?:公告|数据|报告|政策|计划|推出|发布)", "官方/平台断言"),
    (r"(?:研究|调查|报告|统计)显示", "研究/统计断言"),
    (r"(?:亲测|实测|我试过)", "个人体验断言"),
]


def content_chars(text):
    clean = re.sub(r"```.*?```", " ", text, flags=re.S)
    clean = re.sub(r"!\[.*?\]\(.*?\)", " ", clean)
    clean = re.sub(r"\[([^\]]+)\]\([^)]+\)", r"\1", clean)
    clean = re.sub(r"https?://\S+", " ", clean)
    clean = re.sub(r"[#*_>`~|]", " ", clean)
    cjk = len(re.findall(r"[\u4e00-\u9fff]", clean))
    latin = len(re.findall(r"[A-Za-z0-9]+", clean))
    return cjk + latin, cjk, latin


def title_of(text):
    lines = [line.strip() for line in text.splitlines() if line.strip()]
    for line in lines:
        if line.startswith("# "):
            heading = line[2:].strip()
            if re.match(r"^(封面标题|标题|题目|Title|正文|内容|导语)\s*(?:[（(:：]|$)", heading):
                continue
            return heading
        match = re.fullmatch(r"\*\*(.+?)\*\*", line)
        if match:
            return match.group(1).strip()
    return lines[0][:120] if lines else ""


def tags_of(text):
    return sorted(set(re.findall(r"#([A-Za-z0-9_\u4e00-\u9fff]+)", text)))


def heading_count(text):
    return len(re.findall(r"^#{2,3}\s+\S", text, flags=re.M))


def sources_of(text):
    return sorted(set(re.findall(r"https?://[^\s)\]\"'>]+", text)))


def risky_lines(text, factual):
    findings = []
    for number, line in enumerate(text.splitlines(), 1):
        has_link = bool(re.search(r"https?://", line))
        if has_link:
            continue
        for pattern, label in RISK_PATTERNS:
            match = re.search(pattern, line)
            if match:
                findings.append("%s（第%d行，附近没有来源链接：%s）" % (label, number, line.strip()[:80]))
                break
        if "案例" in line and "示例" not in line:
            findings.append("案例断言（第%d行，案例必须有真实来源：%s）" % (number, line.strip()[:80]))
    return findings


def check(article, platform, factual, min_chars=None, max_chars=None, title_max=None,
          min_headings=None, min_sources=2, title_min=None):
    rules = dict(PLATFORM_RULES.get(platform, PLATFORM_RULES["generic"]))
    if min_chars is not None:
        rules["min_chars"] = min_chars
    if max_chars is not None:
        rules["max_chars"] = max_chars
    if title_max is not None:
        rules["title_max"] = title_max
    if title_min is not None:
        rules["title_min"] = title_min
    if min_headings is not None:
        rules["min_headings"] = min_headings

    title = title_of(article)
    chars, cjk, latin = content_chars(article)
    tags = tags_of(article)
    sources = sources_of(article)
    headings = heading_count(article)
    risks = risky_lines(article, factual)
    errors = []
    warnings = []

    if not title:
        errors.append("找不到标题（请用 # 标题 或 **标题**）")
    elif rules.get("title_min", 0) and len(title) < rules["title_min"]:
        errors.append("标题 %d 字，低于建议下限 %d 字：%s" % (len(title), rules["title_min"], title))
    elif len(title) > rules["title_max"]:
        errors.append("标题 %d 字，超过上限 %d 字：%s" % (len(title), rules["title_max"], title))
    if chars < rules["min_chars"]:
        errors.append("正文 %d 字，低于下限 %d 字" % (chars, rules["min_chars"]))
    if chars > rules["max_chars"]:
        errors.append("正文 %d 字，超过上限 %d 字" % (chars, rules["max_chars"]))
    if headings < rules["min_headings"]:
        errors.append("小标题 %d 个，少于要求的 %d 个" % (headings, rules["min_headings"]))
    tag_min, tag_max = rules["tags"]
    if len(tags) < tag_min or len(tags) > tag_max:
        errors.append("话题标签 %d 个，超出范围 %d-%d" % (len(tags), tag_min, tag_max))
    if factual and len(sources) < min_sources:
        errors.append("事实型文章只有 %d 个可点击来源，至少需要 %d 个" % (len(sources), min_sources))
    if factual and risks:
        errors.extend(risks)
    elif risks:
        warnings.extend(risks)

    return {
        "ok": not errors,
        "platform": platform,
        "factual": factual,
        "title": title,
        "title_length": len(title),
        "content_chars": chars,
        "chinese_chars": cjk,
        "latin_words": latin,
        "min_chars": rules["min_chars"],
        "max_chars": rules["max_chars"],
        "headings": headings,
        "min_headings": rules["min_headings"],
        "tags": tags,
        "source_count": len(sources),
        "sources": sources,
        "errors": errors,
        "warnings": warnings,
    }


def markdown(result):
    lines = [
        "# 文章自检",
        "",
        "- 平台：%s" % result["platform"],
        "- 标题：%s（%d 字）" % (result["title"], result["title_length"]),
        "- 正文：%d 字（汉字 %d，英文/数字词 %d）" % (
            result["content_chars"], result["chinese_chars"], result["latin_words"]),
        "- 小标题：%d 个" % result["headings"],
        "- 话题标签：%d 个" % len(result["tags"]),
        "- 可点击来源：%d 个" % result["source_count"],
        "- 结论：%s" % ("通过" if result["ok"] else "需要修改"),
        "",
    ]
    if result["errors"]:
        lines += ["## 必须修改", ""] + ["- " + item for item in result["errors"]]
    if result["warnings"]:
        lines += ["", "## 提醒", ""] + ["- " + item for item in result["warnings"]]
    return "\n".join(lines) + "\n"


def selftest():
    body = (
        "# 标题\n\n" + ("这是一段用于自检的正文，说明方法和步骤。" * 80)
        + "\n\n## 一\n\n" + ("内容。" * 60)
        + "\n\n## 二\n\n" + ("内容。" * 60)
        + "\n\n## 三\n\n" + ("内容。" * 60)
    )
    good = check(body, "wechat", factual=False, min_chars=100, max_chars=5000)
    assert good["ok"], good
    bad = check("# 标题\n\n据官方公告，2025 年 10 月发布，数据增长 30%。", "wechat", factual=True, min_chars=0, max_chars=5000, min_headings=0)
    assert not bad["ok"], bad
    assert any("年份" in item or "百分比" in item or "来源" in item for item in bad["errors"]), bad
    print("OK: article_check selftest passed")


def main():
    parser = argparse.ArgumentParser(prog="article_check.py", description=__doc__)
    parser.add_argument("--article", required=False)
    parser.add_argument("--platform", default="wechat", choices=sorted(PLATFORM_RULES))
    parser.add_argument("--factual", action="store_true")
    parser.add_argument("--min-chars", type=int)
    parser.add_argument("--max-chars", type=int)
    parser.add_argument("--title-max", type=int)
    parser.add_argument("--title-min", type=int)
    parser.add_argument("--min-headings", type=int)
    parser.add_argument("--min-sources", type=int, default=2)
    parser.add_argument("--json", action="store_true")
    parser.add_argument("--out")
    parser.add_argument("--selftest", action="store_true")
    args = parser.parse_args()

    if args.selftest:
        selftest()
        return 0
    if not args.article:
        print("--article is required (or use --selftest)", file=sys.stderr)
        return 2
    with open(args.article, "r", encoding="utf-8") as handle:
        article = handle.read()
    result = check(article, args.platform, args.factual, args.min_chars, args.max_chars,
                   args.title_max, args.min_headings, args.min_sources, args.title_min)
    if args.out and args.out.lower().endswith(".md") and not args.json:
        parent = os.path.dirname(os.path.abspath(args.out))
        if parent:
            os.makedirs(parent, exist_ok=True)
        with open(args.out, "w", encoding="utf-8") as handle:
            handle.write(markdown(result))
    else:
        text = json.dumps(result, ensure_ascii=False, indent=2)
        if args.out:
            parent = os.path.dirname(os.path.abspath(args.out))
            if parent:
                os.makedirs(parent, exist_ok=True)
            with open(args.out, "w", encoding="utf-8") as handle:
                handle.write(text + "\n")
        else:
            print(text)
    return 0 if result["ok"] else 1


if __name__ == "__main__":
    raise SystemExit(main())
