#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
探测百炼实时同传（qwen3.8-livetranslate-flash-realtime）实际支持哪些目标语言。

不抄文档，只信服务端的回答。判据来自实测：
  * 接受        → 回 session.created/updated，无 error            → 文本 + 译文语音
  * 仅文本      → error: "Target language 'xx' only supports text output"
  * 不支持      → error: "Invalid translation target language parameter"

用法：
  DASHSCOPE_API_KEY=sk-... python probe_live_translate_langs.py out.json

注意：
  * 服务端对**快速连续建连**会直接掐线（recv 到空串），所以每个语言之间要留间隔；
  * 被掐线的语言会自动重试一次，仍失败记为 retry，不硬判成"不支持"。
"""
import json
import os
import sys
import time

import websocket  # websocket-client

ENDPOINT = ("wss://dashscope.aliyuncs.com/api-ws/v1/realtime"
            "?model=qwen3.8-livetranslate-flash-realtime")

CANDIDATES = [
    "zh", "zh-CN", "zh-TW", "yue", "ja", "ko", "vi", "th", "id", "ms", "tl", "fil",
    "km", "lo", "my", "jv", "su", "hi", "bn", "ur", "ta", "te", "ml", "kn", "gu",
    "mr", "pa", "ne", "si", "bo", "ug", "mn", "kk", "uz", "ky", "tg", "tk", "az",
    "hy", "ka", "en", "es", "fr", "de", "it", "pt", "pt-BR", "ru", "uk", "be",
    "pl", "cs", "sk", "sl", "hr", "sr", "bs", "mk", "bg", "ro", "hu", "el", "nl",
    "da", "sv", "no", "nb", "is", "fi", "et", "lv", "lt", "ga", "cy", "gd", "mt",
    "sq", "eu", "ca", "gl", "lb", "fo", "ar", "fa", "he", "tr", "ku", "ps", "sd",
    "am", "sw", "ha", "yo", "ig", "zu", "af", "so", "mg", "rw", "sn", "st", "tn",
    "xh", "eo", "la",
]

GAP_SEC = 1.6       # 每个语言之间留的间隔（太快会被服务端掐线）
RETRY_GAP_SEC = 12  # 被掐线后重试前的等待


def classify(key, code, timeout=8.0):
    """返回 ('ok'|'text'|'no'|'retry', err)。"""
    try:
        ws = websocket.create_connection(
            ENDPOINT, header=[f"Authorization: Bearer {key}"], timeout=timeout)
    except Exception as e:  # noqa: BLE001
        return "retry", f"connect {type(e).__name__}: {e}"[:160]
    try:
        ws.send(json.dumps({
            "type": "session.update",
            "session": {
                "translation": {"language": code},
                "output_modalities": ["text", "audio"],
                "input_modalities": ["audio"],
                "audio": {"input": {"format": {"type": "pcm16", "sample_rate": 16000}}},
            },
        }))
        t0 = time.time()
        while time.time() - t0 < timeout:
            try:
                raw = ws.recv()
            except Exception:
                raw = ""
            if not raw:
                return "retry", "closed before verdict"
            try:
                msg = json.loads(raw)
            except Exception:
                continue
            t = msg.get("type", "")
            # 实测：合法的语言会回 session.updated；不合法的会回 error。
            # 只看 session.created 会被误判成可用，所以必须等这两者之一。
            if t == "session.updated":
                return "ok", ""
            if t == "error":
                text = json.dumps(msg.get("error", {}), ensure_ascii=False)
                if "only supports text" in text:
                    return "text", text[:160]
                return "no", text[:160]
        return "retry", "timeout"
    finally:
        try:
            ws.close()
        except Exception:
            pass


def main():
    key = os.environ.get("DASHSCOPE_API_KEY", "").strip()
    if not key:
        print("缺 DASHSCOPE_API_KEY", file=sys.stderr)
        return 2
    out_path = sys.argv[1] if len(sys.argv) > 1 else "langs.json"
    done = {}
    if os.path.exists(out_path):
        try:
            for r in json.load(open(out_path, encoding="utf-8")):
                if r.get("state") in ("ok", "text", "no"):
                    done[r["code"]] = r
        except Exception:
            pass

    rows = list(done.values())
    for i, code in enumerate(CANDIDATES, 1):
        if code in done:
            continue
        state, err = classify(key, code)
        if state == "retry":
            time.sleep(RETRY_GAP_SEC)
            state2, err2 = classify(key, code)
            if state2 != "retry":
                state, err = state2, err2
        rows.append({"code": code, "state": state, "err": err})
        print(f"[{i}/{len(CANDIDATES)}] {code:8s} {state:5s} {err[:70]}", flush=True)
        with open(out_path, "w", encoding="utf-8") as f:
            json.dump(rows, f, ensure_ascii=False, indent=1)
        time.sleep(GAP_SEC)

    ok = [r["code"] for r in rows if r["state"] == "ok"]
    txt = [r["code"] for r in rows if r["state"] == "text"]
    retry = [r["code"] for r in rows if r["state"] == "retry"]
    print(f"\n可出声 {len(ok)}: {' '.join(ok)}")
    print(f"仅文本 {len(txt)}: {' '.join(txt)}")
    print(f"待定   {len(retry)}: {' '.join(retry)}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
