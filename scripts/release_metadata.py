#!/usr/bin/env python3
"""Collect reproducible release metadata without mutating build artifacts."""
import argparse
import hashlib
import json
import subprocess
from datetime import datetime, timezone
from pathlib import Path


def git(*args):
    try:
        return subprocess.check_output(["git", *args], text=True).strip()
    except Exception:
        return ""


def main():
    p = argparse.ArgumentParser()
    p.add_argument("--apk", required=True)
    p.add_argument("--out", default="release-metadata.json")
    p.add_argument("--ci-run", default="")
    p.add_argument("--commit", default="")
    p.add_argument("--tag", default="")
    a = p.parse_args()
    apk = Path(a.apk)
    digest = hashlib.sha256(apk.read_bytes()).hexdigest()
    meta = {
        "generated_at": datetime.now(timezone.utc).isoformat(),
        "commit": a.commit or git("rev-parse", "HEAD"),
        "tag": a.tag or git("describe", "--tags", "--exact-match"),
        "apk": apk.name,
        "bytes": apk.stat().st_size,
        "sha256": digest,
        "ci_run": a.ci_run,
    }
    Path(a.out).write_text(json.dumps(meta, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(json.dumps(meta, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
