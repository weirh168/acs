#!/usr/bin/env python3
# SPDX-License-Identifier: Apache-2.0
"""Usage: python3 radar_fetch.py {rss,hot,selftest} [options]

Fetch RSS/Atom feeds or public hot lists for the ACS self-media radar.
Only Python standard library is used. Output is JSON by default; pass an
output path ending in .md to get Markdown.
"""

import argparse
import json
import os
import random
import re
import sys
import threading
import time
import urllib.error
import urllib.request
import xml.etree.ElementTree as ET
from concurrent.futures import ThreadPoolExecutor, as_completed
from datetime import datetime, timezone, timedelta
from email.utils import parsedate_to_datetime
from html import unescape
from urllib.parse import quote_plus, urlparse


USER_AGENT = "Mozilla/5.0 (ACS self-media radar; +https://mika.local)"
HOT_ENDPOINTS = {
    "weibo": ("微博", "https://60s.viki.moe/v2/weibo", "https://v2.xxapi.cn/api/weibohot"),
    "douyin": ("抖音", "https://60s.viki.moe/v2/douyin", "https://v2.xxapi.cn/api/douyinhot"),
    "zhihu": ("知乎", "https://60s.viki.moe/v2/zhihu", None),
    "toutiao": ("头条", "https://60s.viki.moe/v2/toutiao", None),
    "baidu": ("百度", "https://60s.viki.moe/v2/baidu/hot", "https://v2.xxapi.cn/api/baiduhot"),
    "rednote": ("小红书", "https://60s.viki.moe/v2/rednote", None),
    "bilibili": ("B站", None, "https://v2.xxapi.cn/api/bilibilihot"),
}
SEARCH_URLS = {
    "weibo": "https://s.weibo.com/weibo?q={}",
    "douyin": "https://www.douyin.com/search/{}",
    "zhihu": "https://www.zhihu.com/search?type=content&q={}",
    "toutiao": "https://so.toutiao.com/search?keyword={}",
    "baidu": "https://www.baidu.com/s?wd={}",
    "rednote": "https://www.xiaohongshu.com/search_result?keyword={}",
    "bilibili": "https://search.bilibili.com/all?keyword={}",
}
_HOST_SEMS = {}
_HOST_GUARD = threading.Lock()


def host_semaphore(url):
    host = urlparse(url).netloc
    with _HOST_GUARD:
        if host not in _HOST_SEMS:
            _HOST_SEMS[host] = threading.Semaphore(2)
        return _HOST_SEMS[host]


def now_iso():
    return datetime.now(timezone.utc).isoformat(timespec="seconds")


def local(tag):
    return tag.rsplit("}", 1)[-1]


def strip_html(text):
    text = unescape(text or "")
    text = re.sub(r"<[^>]+>", " ", text)
    return re.sub(r"\s+", " ", text).strip()


def text_of(element):
    return strip_html("".join(element.itertext()))


def parse_dt(value):
    value = (value or "").strip()
    if not value:
        return None
    try:
        parsed = parsedate_to_datetime(value)
    except Exception:
        try:
            parsed = datetime.fromisoformat(value.replace("Z", "+00:00"))
        except Exception:
            return None
    if parsed.tzinfo is None:
        parsed = parsed.replace(tzinfo=timezone.utc)
    return parsed


def iso(value):
    return value.astimezone(timezone.utc).isoformat(timespec="seconds") if value else None


def fetch_bytes(url, timeout=10, attempts=2):
    last = None
    for attempt in range(attempts):
        try:
            request = urllib.request.Request(url, headers={"User-Agent": USER_AGENT})
            with host_semaphore(url):
                with urllib.request.urlopen(request, timeout=timeout) as response:
                    return response.read()
        except urllib.error.HTTPError as exc:
            last = exc
            if exc.code not in (429, 500, 502, 503, 504) or attempt + 1 >= attempts:
                raise
            retry_after = exc.headers.get("Retry-After", "") if exc.headers else ""
            try:
                delay = float(retry_after)
            except (TypeError, ValueError):
                delay = 0.7 * (attempt + 1)
            time.sleep(min(3.0, max(0.5, delay)))
        except Exception as exc:
            last = exc
            if attempt + 1 >= attempts:
                raise
            time.sleep(0.5 + random.random() * 0.5)
    raise last


def fetch_json(url, timeout=10):
    return json.loads(fetch_bytes(url, timeout=timeout).decode("utf-8", "replace"))


def feed_title(root):
    for child in root:
        if local(child.tag) in ("channel", "feed"):
            for part in child:
                if local(part.tag) == "title":
                    title = text_of(part)
                    if title:
                        return title
    for part in root:
        if local(part.tag) == "title":
            return text_of(part)
    return ""


def parse_feed(data, source_name=""):
    root = ET.fromstring(data)
    display = feed_title(root)
    name = display or source_name or "RSS"
    source_label = source_name or display or "RSS"
    items = []
    for entry in root.iter():
        if local(entry.tag) not in ("item", "entry"):
            continue
        title = ""
        link = ""
        summary = ""
        guid = ""
        published = None
        for part in entry:
            tag = local(part.tag)
            if tag == "title" and not title:
                title = text_of(part)
            elif tag == "link" and not link:
                if part.attrib.get("href"):
                    link = part.attrib["href"].strip()
                elif (part.text or "").strip():
                    link = part.text.strip()
            elif tag in ("description", "summary", "content") and not summary:
                summary = text_of(part)
            elif tag in ("guid", "id") and not guid:
                guid = text_of(part)
            elif tag in ("pubDate", "published", "updated") and published is None:
                published = parse_dt(text_of(part))
        if not title:
            continue
        items.append({
            "source": "rss",
            "platform": name,
            "source_name": source_label,
            "title": title,
            "url": link,
            "guid": guid,
            "summary": summary[:600],
            "published_at": iso(published),
            "heat": None,
            "keywords": [],
            "sentiment": None,
            "evidence_level": "source",
        })
    return items


def parse_heat(value):
    if value is None or value == "":
        return None
    if isinstance(value, (int, float)):
        return int(value)
    match = re.match(r"([0-9.]+)\s*(万|亿)?", str(value).replace(",", "").strip())
    if not match:
        return None
    multiplier = 10000 if match.group(2) == "万" else 100000000 if match.group(2) == "亿" else 1
    return int(float(match.group(1)) * multiplier)


def extract_hot_items(payload):
    data = payload.get("data", payload) if isinstance(payload, dict) else payload
    if isinstance(data, dict):
        data = data.get("data", data.get("list", data.get("items", [])))
    if not isinstance(data, list):
        return []
    result = []
    for raw in data:
        if isinstance(raw, str):
            title = raw
            raw_heat = None
            raw_url = ""
            raw_summary = ""
        elif isinstance(raw, dict):
            title = raw.get("title") or raw.get("name") or raw.get("word")
            raw_heat = (raw.get("hot_value") or raw.get("hotValue") or raw.get("hot_value_desc")
                        or raw.get("hot") or raw.get("num") or raw.get("heat"))
            raw_url = str(raw.get("url") or raw.get("link") or "")
            raw_summary = str(raw.get("detail") or raw.get("desc") or raw.get("description")
                              or raw.get("summary") or "")
        else:
            continue
        if not title:
            continue
        heat = parse_heat(raw_heat)
        result.append({
            "title": str(title).strip(),
            "url": raw_url,
            "summary": raw_summary[:300],
            "heat": heat,
        })
    return result


def cache_path(cache_dir, key, failure=False):
    suffix = ".error.json" if failure else ".json"
    return os.path.join(cache_dir, "hot-%s%s" % (key, suffix))


def read_cache_file(path):
    try:
        with open(path, "r", encoding="utf-8") as handle:
            return json.load(handle)
    except Exception:
        return None


def read_cache(cache_dir, key, ttl, failure_ttl=60):
    if not cache_dir:
        return None
    data = read_cache_file(cache_path(cache_dir, key))
    if data:
        age = time.time() - float(data.get("fetched_at", 0))
        if bool(data.get("ok", bool(data.get("items")))) and age <= ttl:
            return data.get("items", []), data.get("errors", [])
    failure = read_cache_file(cache_path(cache_dir, key, failure=True))
    if failure:
        age = time.time() - float(failure.get("fetched_at", 0))
        if age <= failure_ttl:
            return failure.get("items", []), failure.get("errors", [])
    return None


def read_stale_cache(cache_dir, key, stale_ttl):
    if not cache_dir:
        return None
    data = read_cache_file(cache_path(cache_dir, key))
    if not data or not bool(data.get("ok", bool(data.get("items")))):
        return None
    age = time.time() - float(data.get("fetched_at", 0))
    if age <= stale_ttl:
        return data.get("items", []), age
    return None


def write_cache(cache_dir, key, items, errors, ok=True):
    if not cache_dir:
        return
    try:
        os.makedirs(cache_dir, exist_ok=True)
        path = cache_path(cache_dir, key, failure=not ok)
        with open(path, "w", encoding="utf-8") as handle:
            json.dump({"fetched_at": time.time(), "ok": ok, "items": items, "errors": errors}, handle, ensure_ascii=False)
    except Exception:
        pass


def fetch_hot(platforms, limit, errors, cache_dir=None, cache_ttl=300, failure_cache_ttl=60, stale_ttl=21600):
    def fetch_one(key):
        key = key.strip().lower()
        local_items = []
        local_errors = []
        if key not in HOT_ENDPOINTS:
            return local_items, ["unknown platform: %s" % key]
        cached = read_cache(cache_dir, key, cache_ttl, failure_cache_ttl)
        if cached is not None:
            return cached
        display, primary, fallback = HOT_ENDPOINTS[key]
        fetched = False
        for source_name, url in [("60s", primary), ("xxapi", fallback)]:
            if not url:
                continue
            try:
                payload = fetch_json(url, timeout=8)
                rows = extract_hot_items(payload)
                if not rows:
                    raise ValueError("empty list")
                for row in rows:
                    link = row["url"] or SEARCH_URLS.get(key, "").format(quote_plus(row["title"]))
                    local_items.append({
                        "source": "hot",
                        "platform": display,
                        "source_name": source_name,
                        "title": row["title"],
                        "url": link,
                        "summary": row.get("summary", ""),
                        "published_at": now_iso(),
                        "heat": row["heat"],
                        "keywords": [],
                        "sentiment": None,
                        "evidence_level": "signal",
                    })
                fetched = True
                break
            except Exception as exc:
                local_errors.append("%s/%s: %s" % (display, source_name, exc))
        if not fetched:
            local_errors.append("%s: all endpoints failed" % display)
            write_cache(cache_dir, key, local_items, local_errors, ok=False)
            stale = read_stale_cache(cache_dir, key, stale_ttl)
            if stale is not None:
                stale_items, age = stale
                for item in stale_items:
                    item["stale"] = True
                local_errors.append("%s: using stale cache (%.0f minutes old)" % (display, age / 60.0))
                return stale_items, local_errors
        else:
            write_cache(cache_dir, key, local_items, local_errors)
        return local_items, local_errors

    items = []
    keys = [key.strip().lower() for key in platforms if key and key.strip()]
    if keys:
        with ThreadPoolExecutor(max_workers=min(8, len(keys))) as pool:
            futures = [pool.submit(fetch_one, key) for key in keys]
            for future in as_completed(futures):
                local_items, local_errors = future.result()
                items.extend(local_items)
                errors.extend(local_errors)
    seen = set()
    deduped = []
    for item in items:
        key = (item["platform"], item["title"].lower())
        if key in seen:
            continue
        seen.add(key)
        deduped.append(item)
    deduped.sort(key=lambda item: item.get("heat") or 0, reverse=True)
    return deduped[:limit]


def read_feed_urls(feeds_path, urls):
    result = list(urls or [])
    if feeds_path:
        with open(feeds_path, "r", encoding="utf-8") as handle:
            for line in handle:
                line = line.strip()
                if line and not line.startswith("#"):
                    result.append(line)
    return result


def fetch_rss(urls, keywords, since_days, limit, errors):
    def fetch_one(url):
        local_items = []
        local_errors = []
        try:
            data = fetch_bytes(url)
            parsed = parse_feed(data, source_name=url.split("/")[2] if "//" in url else url)
            if not parsed:
                local_errors.append("%s: no RSS/Atom entries" % url)
            local_items.extend(parsed)
        except Exception as exc:
            local_errors.append("%s: %s" % (url, exc))
        return local_items, local_errors

    items = []
    threshold = None
    if since_days and since_days > 0:
        threshold = datetime.now(timezone.utc) - timedelta(days=since_days)
    if urls:
        with ThreadPoolExecutor(max_workers=min(6, len(urls))) as pool:
            futures = [pool.submit(fetch_one, url) for url in urls]
            for future in as_completed(futures):
                local_items, local_errors = future.result()
                items.extend(local_items)
                errors.extend(local_errors)
    words = [word.strip().lower() for word in (keywords or "").split(",") if word.strip()]
    seen = set()
    result = []
    for item in items:
        haystack = (item.get("title", "") + " " + item.get("summary", "")).lower()
        if words and not any(word in haystack for word in words):
            continue
        published = parse_dt(item.get("published_at"))
        if threshold and published and published < threshold:
            continue
        key = (item.get("url") or "").strip().lower() or item.get("title", "").lower()
        if key in seen:
            continue
        seen.add(key)
        result.append(item)
    result.sort(key=lambda item: item.get("published_at") or "", reverse=True)
    return result[:limit]


def write_result(payload, out_path, markdown=False):
    if out_path and (out_path.lower().endswith(".md") and not payload.get("json")):
        text = payload.get("markdown", "")
        parent = os.path.dirname(os.path.abspath(out_path))
        if parent:
            os.makedirs(parent, exist_ok=True)
        with open(out_path, "w", encoding="utf-8") as handle:
            handle.write(text)
        print("wrote %s" % out_path)
    else:
        data = {key: value for key, value in payload.items() if key not in ("markdown", "json")}
        text = json.dumps(data, ensure_ascii=False, indent=2)
        if out_path:
            parent = os.path.dirname(os.path.abspath(out_path))
            if parent:
                os.makedirs(parent, exist_ok=True)
            with open(out_path, "w", encoding="utf-8") as handle:
                handle.write(text + "\n")
            print("wrote %s" % out_path)
        else:
            print(text)


def summarize(items, errors):
    by_source = {}
    by_platform = {}
    for item in items:
        by_source[item.get("source", "?")] = by_source.get(item.get("source", "?"), 0) + 1
        by_platform[item.get("platform", "?")] = by_platform.get(item.get("platform", "?"), 0) + 1
    return {
        "items": len(items),
        "by_source": by_source,
        "by_platform": by_platform,
        "with_url": sum(1 for item in items if item.get("url")),
        "with_heat": sum(1 for item in items if item.get("heat") is not None),
        "stale": sum(1 for item in items if item.get("stale")),
        "errors": len(errors),
    }


def markdown_rss(items, errors):
    lines = ["# RSS 聚合", "", "共 %d 条。" % len(items), ""]
    for item in items:
        title = item["title"].replace("[", "\\[").replace("]", "\\]")
        link = item.get("url") or ""
        meta = " · ".join(part for part in [item.get("platform"), item.get("published_at")] if part)
        lines.append("- [%s](%s)%s" % (title, link, (" — " + meta) if meta else ""))
        if item.get("summary"):
            lines.append("  %s" % item["summary"])
    if errors:
        lines += ["", "## 抓取失败", ""] + ["- " + error for error in errors]
    return "\n".join(lines) + "\n"


def markdown_hot(items, errors):
    lines = ["# 热点速报", "", "| # | 平台 | 话题 | 热度 | 链接 |", "|---|---|---|---|---|"]
    for index, item in enumerate(items, 1):
        title = item["title"].replace("|", "\\|")
        link = item.get("url") or ""
        heat = item.get("heat")
        lines.append("| %d | %s | %s | %s | %s |" % (
            index, item.get("platform", ""), title, "—" if heat is None else heat, link or "—"))
    if errors:
        lines += ["", "## 抓取失败", ""] + ["- " + error for error in errors]
    return "\n".join(lines) + "\n"


def selftest():
    xml = b"""<?xml version="1.0" encoding="UTF-8"?>
<rss version="2.0"><channel><title>Test Feed</title><item>
<title>AI &#215; Self Media</title><link>https://example.test/a</link>
<description>&lt;p&gt;A test summary.&lt;/p&gt;</description>
<pubDate>Fri, 19 Dec 2026 10:00:00 GMT</pubDate></item></channel></rss>"""
    rows = parse_feed(xml)
    assert len(rows) == 1, rows
    assert rows[0]["title"] == "AI × Self Media", rows[0]
    assert rows[0]["summary"] == "A test summary.", rows[0]
    assert extract_hot_items({"data": [{"title": "测试热点", "hot": "123", "url": "u"}]})[0]["heat"] == 123
    assert parse_heat("888万") == 8880000
    assert parse_heat(None) is None
    assert extract_hot_items({"data": [{"word": "测试", "hot_value": 123}]})[0]["title"] == "测试"
    print("OK: radar_fetch selftest passed")


def main():
    parser = argparse.ArgumentParser(prog="radar_fetch.py", description=__doc__)
    sub = parser.add_subparsers(dest="command", required=True)

    rss = sub.add_parser("rss", help="fetch RSS/Atom feeds")
    rss.add_argument("--url", action="append", default=[])
    rss.add_argument("--feeds", help="file with one feed URL per line")
    rss.add_argument("--keyword", default="", help="comma-separated title/summary keywords")
    rss.add_argument("--ai", action="store_true", help="also read the bundled AI feed list")
    rss.add_argument("--since", type=int, default=0, help="keep items from the last N days")
    rss.add_argument("--limit", type=int, default=30)
    rss.add_argument("--out")
    rss.add_argument("--json", action="store_true")

    hot = sub.add_parser("hot", help="fetch public hot lists")
    hot.add_argument("--platforms", default="weibo,douyin,zhihu,toutiao,bilibili,baidu")
    hot.add_argument("--limit", type=int, default=10)
    hot.add_argument("--cache-dir", help="cache hot lists per platform")
    hot.add_argument("--cache-ttl", type=int, default=300)
    hot.add_argument("--failure-cache-ttl", type=int, default=60)
    hot.add_argument("--stale-ttl", type=int, default=21600)
    hot.add_argument("--out")
    hot.add_argument("--json", action="store_true")

    sub.add_parser("selftest", help="offline self-test")
    args = parser.parse_args()

    if args.command == "selftest":
        selftest()
        return 0

    errors = []
    if args.command == "rss":
        urls = read_feed_urls(args.feeds, args.url)
        if args.ai:
            default_feeds = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "data", "ai-feeds.example.txt")
            urls = read_feed_urls(default_feeds, urls)
        if not urls:
            print("no feed URL; pass --url or --feeds", file=sys.stderr)
            return 2
        items = fetch_rss(urls, args.keyword, args.since, max(1, args.limit), errors)
        write_result({
            "kind": "rss",
            "fetched_at": now_iso(),
            "summary": summarize(items, errors),
            "items": items,
            "errors": errors,
            "json": args.json,
            "markdown": markdown_rss(items, errors),
        }, args.out, markdown=not args.json)
        return 0 if items else 1

    platforms = [part.strip() for part in args.platforms.split(",") if part.strip()]
    items = fetch_hot(platforms, max(1, args.limit), errors, args.cache_dir, args.cache_ttl,
                      args.failure_cache_ttl, args.stale_ttl)
    write_result({
        "kind": "hot",
        "fetched_at": now_iso(),
        "summary": summarize(items, errors),
        "items": items,
        "errors": errors,
        "json": args.json,
        "markdown": markdown_hot(items, errors),
    }, args.out, markdown=not args.json)
    return 0 if items else 1


if __name__ == "__main__":
    raise SystemExit(main())
