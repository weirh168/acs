#!/usr/bin/env python3
# SPDX-License-Identifier: Apache-2.0
"""Usage: python3 workflow.py {validate,start,status,check,review-request,record-review,confirm,reopen,finish,draft,extract,selftest} ...

Workflow Skill runner for ACS. It fixes the stage order, checks acceptance
fields and refuses to advance when a stage is incomplete. It does not call
models and does not publish anything by itself.
"""

import argparse
import json
import os
import re
import subprocess
import sys
import tempfile
import time


DEFAULT_WORKDIR = "/workspace/内容草稿"
SPEC_PATH = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "data", "workflow.json")
STEP_ALIASES = {
    "fact-table": "fact_table",
    "facttable": "fact_table",
    "facts": "fact_table",
    "article-check": "article_check",
    "articlecheck": "article_check",
    "content-brief": "brief",
    "contentbrief": "brief",
    "publish-confirmation": "publish_confirmation",
    "publish": "publish_confirmation",
}
UUID_RE = re.compile(r"^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[1-8][0-9a-fA-F]{3}-[89abAB][0-9a-fA-F]{3}-[0-9a-fA-F]{12}$")
SPEC_MARKER = "<!-- workflow-spec -->"
CHECK_TYPES = {"file", "text", "json", "fact_table", "article_check", "review", "confirm"}
LEGACY_CHECKS = {
    "radar": {"type": "json", "path": "radar.json", "value_path": "summary.items", "min": 1,
              "requires": ["summary.by_source"]},
    "brief": {"type": "text", "path": "content-brief.md", "min_chars": 200, "contains": ["来源", "事实"]},
    "fact_table": {"type": "fact_table", "path": "fact-table.md"},
    "article": {"type": "file", "path": "article.md", "min_chars": 200},
    "article_check": {"type": "article_check", "article": "article.md"},
    "review": {"type": "review", "path": "review.json"},
    "publish_confirmation": {"type": "confirm", "path": "publish-confirmation.json"},
}


def now():
    return time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime())


def load_spec(path):
    with open(path, "r", encoding="utf-8") as handle:
        return json.load(handle)


def validate_spec(spec, capabilities=None):
    """Return a list of structural problems; execution-time checks stay in check()."""
    problems = []
    if not isinstance(spec, dict):
        return ["spec must be a JSON object"]
    name = spec.get("name", "")
    if not isinstance(name, str) or not re.fullmatch(r"[A-Za-z0-9_.-]+", name or ""):
        problems.append("name must contain only letters, digits, dot, underscore or hyphen")
    steps = spec.get("steps")
    if not isinstance(steps, list) or not steps:
        return problems + ["steps must be a non-empty list"]
    seen = set()
    for index, step in enumerate(steps):
        if not isinstance(step, dict):
            problems.append("step[%d] must be an object" % index)
            continue
        step_id = step.get("id")
        if not isinstance(step_id, str) or not re.fullmatch(r"[A-Za-z0-9_.-]+", step_id):
            problems.append("step[%d].id is missing or unsafe" % index)
        elif step_id in seen:
            problems.append("duplicate step id: %s" % step_id)
        else:
            seen.add(step_id)
        check = step.get("check")
        if check is None:
            if step_id not in LEGACY_CHECKS:
                problems.append("step %s needs an explicit check" % step_id)
            continue
        if not isinstance(check, dict):
            problems.append("step %s check must be an object" % step_id)
            continue
        kind = check.get("type")
        if kind not in CHECK_TYPES:
            problems.append("step %s has unsupported check type: %s" % (step_id, kind))
            continue
        path = check.get("path") or check.get("article")
        if kind in ("file", "text", "json", "fact_table", "confirm") and not path:
            problems.append("step %s check needs path" % step_id)
        if path and (os.path.isabs(str(path)) or ".." in str(path).split("/")):
            problems.append("step %s artifact path must stay inside the run directory" % step_id)
        if kind == "text" and check.get("contains") is not None and not isinstance(check["contains"], list):
            problems.append("step %s contains must be a list" % step_id)
        if kind == "json":
            if check.get("requires") is not None and not isinstance(check["requires"], list):
                problems.append("step %s requires must be a list" % step_id)
            if check.get("min") is not None and not isinstance(check["min"], (int, float)):
                problems.append("step %s min must be a number" % step_id)
    requires = spec.get("requires")
    if requires is not None and not isinstance(requires, dict):
        problems.append("requires must be an object")
    elif isinstance(requires, dict):
        if capabilities is None:
            problems.append("requires is present but capabilities were not supplied")
        else:
            tools = {t.get("name") for t in capabilities.get("tools", []) if isinstance(t, dict)}
            scripts = set()
            for skill in capabilities.get("skills", []):
                if not isinstance(skill, dict):
                    continue
                source = skill.get("scriptSource")
                for script in skill.get("scripts", []):
                    if isinstance(script, dict) and script.get("runnable"):
                        scripts.add((source, script.get("file")))
            for tool in requires.get("tools", []):
                if tool not in tools:
                    problems.append("unknown required tool: %s" % tool)
            for item in requires.get("scripts", []):
                if isinstance(item, str):
                    pair = (None, item)
                else:
                    pair = (item.get("source"), item.get("script"))
                if pair not in scripts and pair[1] not in {p[1] for p in scripts}:
                    problems.append("unknown required script: %s" % (item,))
    return problems


def spec_for_run(workdir, run):
    directory = run_dir(workdir, run)
    copied = os.path.join(directory, "spec.json")
    if os.path.exists(copied):
        return read_json(copied)
    return load_spec(SPEC_PATH)


def get_dotted(data, dotted):
    value = data
    for part in str(dotted).split("."):
        if not isinstance(value, dict) or part not in value:
            return None
        value = value[part]
    return value


def check_path(directory, relative):
    path = os.path.join(directory, relative)
    return path, os.path.exists(path)


def run_check(check, directory, state):
    """Return (error, report) for one generic step check."""
    kind = check.get("type")
    if kind is None:
        return "check type is missing", None
    if kind == "review":
        path, exists = check_path(directory, check.get("path") or "review.json")
    elif kind == "confirm":
        path, exists = check_path(directory, check.get("path") or "publish-confirmation.json")
    else:
        path, exists = check_path(directory, check.get("path") or check.get("article") or "")
    if kind == "file":
        if not exists:
            return "missing artifact: %s" % check.get("path"), None
        length = len(read_text(path).strip())
        minimum = int(check.get("min_chars", 0))
        if length < minimum:
            return "file_too_short: %s 有 %d 字符，至少需要 %d" % (check.get("path"), length, minimum), None
        return None, {"ok": True, "chars": length}
    if kind == "text":
        if not exists:
            return "missing artifact: %s" % check.get("path"), None
        text = read_text(path)
        minimum = int(check.get("min_chars", 0))
        if len(text) < minimum:
            return "text_too_short: %s 少于 %d 字符" % (check.get("path"), minimum), None
        missing = [word for word in check.get("contains", []) if word not in text]
        if missing:
            return "text_missing: %s 缺少 %s" % (check.get("path"), "、".join(missing)), None
        return None, {"ok": True, "chars": len(text)}
    if kind == "json":
        if not exists:
            return "missing artifact: %s" % check.get("path"), None
        data = read_json(path)
        if check.get("value_path"):
            value = get_dotted(data, check["value_path"])
            if value is None:
                return "json_missing_path: %s 缺少 %s" % (check.get("path"), check["value_path"]), None
            if check.get("min") is not None:
                try:
                    if float(value) < float(check["min"]):
                        return "json_below_min: %s 小于 %s" % (check["value_path"], check["min"]), None
                except (TypeError, ValueError):
                    return "json_not_number: %s 不是数值" % check["value_path"], None
        missing = [name for name in check.get("requires", []) if get_dotted(data, name) is None]
        if missing:
            return "json_missing_required: %s" % "、".join(missing), None
        return None, {"ok": True}
    if kind == "fact_table":
        if not exists:
            return "missing artifact: %s" % check.get("path"), None
        return check_fact_table(path), None
    if kind == "article_check":
        article = os.path.join(directory, check.get("article", "article.md"))
        if not os.path.exists(article):
            return "missing artifact: %s" % check.get("article", "article.md"), None
        report, error = run_article_check(article, check.get("platform", state.get("platform", "toutiao")),
                                          bool(check.get("factual", state.get("factual"))),
                                          os.path.join(directory, "article-check.json"))
        return error, report
    if kind == "review":
        if not exists:
            return "missing artifact: %s" % check.get("path", "review.json"), None
        return check_review(path), None
    if kind == "confirm":
        if not exists:
            return "missing artifact: %s" % check.get("path", "publish-confirmation.json"), None
        return check_confirmation(path, state.get("platform", "toutiao")), None
    return "unknown check type: %s" % kind, None


def run_dir(workdir, run):
    if not re.fullmatch(r"[A-Za-z0-9_.-]+", run):
        raise ValueError("run id must contain only letters, digits, dot, underscore or hyphen")
    return os.path.join(workdir, "workflows", run)


def state_path(run_dir_path):
    return os.path.join(run_dir_path, "state.json")


def read_json(path):
    with open(path, "r", encoding="utf-8") as handle:
        return json.load(handle)


def write_json(path, payload):
    parent = os.path.dirname(os.path.abspath(path))
    if parent:
        os.makedirs(parent, exist_ok=True)
    with open(path, "w", encoding="utf-8") as handle:
        json.dump(payload, handle, ensure_ascii=False, indent=2)


def load_state(workdir, run):
    path = state_path(run_dir(workdir, run))
    if not os.path.exists(path):
        raise ValueError("workflow run not found: %s" % run)
    return read_json(path)


def save_state(workdir, run, state):
    write_json(state_path(run_dir(workdir, run)), state)


def output(payload, code=0):
    print(json.dumps(payload, ensure_ascii=False, indent=2))
    return code


def start(args):
    spec = load_spec(args.spec or SPEC_PATH)
    capabilities = read_json(args.capabilities) if getattr(args, "capabilities", None) else None
    problems = validate_spec(spec, capabilities)
    if problems:
        return output({"ok": False, "error": "invalid_spec", "problems": problems}, 1)
    directory = run_dir(args.workdir, args.run)
    if os.path.exists(state_path(directory)) and not args.force:
        return output({"ok": False, "error": "run_exists", "run": args.run}, 1)
    os.makedirs(directory, exist_ok=True)
    write_json(os.path.join(directory, "spec.json"), spec)
    state = {
        "run": args.run,
        "skill": spec.get("name", "self-media"),
        "title": spec.get("title", ""),
        "protocol": "workflow-skill-v1",
        "platform": args.platform,
        "factual": bool(args.factual),
        "created_at": now(),
        "current": 0,
        "status": "running",
        "steps": [
            {
                "id": step["id"],
                "title": step.get("title", step["id"]),
                "status": "pending",
                "optional": bool(step.get("optional", False)),
                "acceptance": step.get("acceptance", ""),
            }
            for step in spec.get("steps", [])
        ],
        "checks": {},
    }
    save_state(args.workdir, args.run, state)
    return output({"ok": True, "run": args.run, "run_dir": directory, "state": state})


def status(args):
    state = load_state(args.workdir, args.run)
    current = state["steps"][state["current"]] if state["current"] < len(state["steps"]) else None
    return output({"ok": True, "run": args.run, "run_dir": run_dir(args.workdir, args.run),
                   "current": current, "state": state})


def validate(args):
    spec = load_spec(args.spec)
    capabilities = read_json(args.capabilities) if args.capabilities else None
    problems = validate_spec(spec, capabilities)
    return output({"ok": not problems, "spec": args.spec, "problems": problems,
                   "steps": [s.get("id") for s in spec.get("steps", [])]}, 0 if not problems else 1)


def check_radar(path):
    data = read_json(path)
    summary = data.get("summary") or {}
    items = data.get("items") or data.get("data") or []
    count = summary.get("items", len(items))
    if count <= 0:
        return "radar_empty: summary.items 必须大于 0"
    if summary and not summary.get("by_source"):
        return "radar_no_sources: summary.by_source 为空"
    return None


def check_brief(path):
    with open(path, "r", encoding="utf-8") as handle:
        text = handle.read()
    if len(text) < 200:
        return "brief_too_short: ContentBrief 少于 200 字"
    for word in ("来源", "事实"):
        if word not in text:
            return "brief_missing_%s: ContentBrief 缺少%s信息" % (word, word)
    return None


def check_fact_table(path):
    with open(path, "r", encoding="utf-8") as handle:
        text = handle.read()
    if "|" not in text:
        return "fact_table_format: 事实表需要 Markdown 表格"
    rows = [line for line in text.splitlines() if "|" in line and "---" not in line]
    if len(rows) < 2:
        return "fact_table_empty: 事实表至少需要表头和一行内容"
    linked = False
    for line in rows:
        if "已核实" in line:
            if "http" not in line:
                return "fact_missing_source: 已核实事实缺少可点击来源：%s" % line[:80]
            linked = True
        if "待核实" in line:
            linked = True
    if not linked:
        return "fact_no_status: 每条事实施加“已核实”或“待核实”"
    return None


def check_article(path):
    with open(path, "r", encoding="utf-8") as handle:
        text = handle.read()
    if len(text.strip()) < 200:
        return "article_too_short: 文章正文太短"
    return None


def run_article_check(article, platform, factual, report_path):
    script = os.path.join(os.path.dirname(os.path.abspath(__file__)), "article_check.py")
    command = [sys.executable, script, "--article", article, "--platform", platform, "--json"]
    if factual:
        command.append("--factual")
    env = dict(os.environ)
    env["PYTHONIOENCODING"] = "utf-8"
    env["PYTHONUTF8"] = "1"
    proc = subprocess.run(command, capture_output=True, text=True, encoding="utf-8", env=env)
    raw = (proc.stdout or "").strip()
    try:
        report = json.loads(raw)
    except Exception:
        return None, "article_check_unreadable: %s %s" % (proc.returncode, (proc.stderr or raw)[:500])
    write_json(report_path, report)
    if proc.returncode != 0 or not report.get("ok"):
        errors = report.get("errors") or [raw[:500]]
        return report, "article_check_failed: " + "; ".join(errors)
    return report, None


def check_review(path):
    review = read_json(path)
    reviewer = str(review.get("reviewer") or "").strip().lower()
    if not reviewer or reviewer in ("self", "author", "writer"):
        return "review_not_independent: reviewer 必须是独立复核者（如 spawn_agent）"
    if reviewer == "spawn_agent":
        child = str(review.get("child_run_id") or "").strip()
        if not UUID_RE.match(child):
            return "review_missing_child_run: spawn_agent 复核必须带真实的 child_run_id（UUID，来自 spawn_agent 返回值）"
    if review.get("verdict") != "pass":
        return "review_not_pass: verdict 必须是 pass"
    checked = review.get("checked")
    if not isinstance(checked, list) or not checked:
        return "review_no_checks: checked 至少列一条复核项"
    if review.get("issues"):
        return "review_has_issues: issues 非空，必须修正后再复核"
    return None


def check_confirmation(path, platform):
    data = read_json(path)
    if data.get("user_confirmed") is not True:
        return "publish_not_confirmed: user_confirmed 必须为 true"
    if not str(data.get("confirmed_by") or "").strip():
        return "publish_missing_confirmer: confirmed_by 不能为空"
    if not str(data.get("user_quote") or "").strip():
        return "publish_missing_quote: 必须记录用户确认的原话"
    if data.get("platform") and data.get("platform") != platform:
        return "publish_platform_mismatch: 确认的平台与运行平台不一致"
    return None


def check(args):
    state = load_state(args.workdir, args.run)
    if state.get("status") != "running":
        return output({"ok": False, "error": "run_not_running", "status": state.get("status")}, 1)
    if state["current"] >= len(state["steps"]):
        return output({"ok": False, "error": "workflow_already_finished"}, 1)
    requested = STEP_ALIASES.get(args.step, args.step)
    step = state["steps"][state["current"]]
    if step["id"] != requested:
        return output({"ok": False, "error": "step_out_of_order", "expected": step["id"], "got": args.step}, 1)
    directory = run_dir(args.workdir, args.run)
    spec = spec_for_run(args.workdir, args.run)
    current_spec = next((s for s in spec.get("steps", []) if s.get("id") == step["id"]), None)
    check = (current_spec or {}).get("check") or LEGACY_CHECKS.get(step["id"])
    if check is None:
        return output({"ok": False, "step": step["id"], "error": "no check definition"}, 1)
    error, report = run_check(check, directory, state)
    if error:
        return output({"ok": False, "step": step["id"], "error": error, "report": report}, 1)
    step["status"] = "done"
    step["completed_at"] = now()
    state["checks"][step["id"]] = report or {"ok": True}
    state["current"] += 1
    save_state(args.workdir, args.run, state)
    next_step = state["steps"][state["current"]]["id"] if state["current"] < len(state["steps"]) else None
    return output({"ok": True, "step": step["id"], "next": next_step, "state": state})


def review_request(args):
    state = load_state(args.workdir, args.run)
    directory = run_dir(args.workdir, args.run)
    article = os.path.join(directory, args.file or "article.md")
    facts = os.path.join(directory, args.facts) if args.facts else os.path.join(directory, "fact-table.md")
    if not os.path.exists(article):
        return output({"ok": False, "error": "missing review target: %s" % (args.file or "article.md")}, 1)
    body = read_text(article)
    fact_text = read_text(facts) if os.path.exists(facts) else "(没有 fact-table.md)"
    text = (
        "# 独立复核请求\n\n"
        "运行：%s\n平台：%s\n\n"
        "请只读复核：事实是否有来源、标题是否被正文兑现、是否有夸大或绝对化、结构是否符合平台。\n"
        "不要改文章；只返回 JSON：\n"
        "{\"reviewer\":\"spawn_agent\",\"child_run_id\":\"<spawn_agent 返回的 childRunId>\",\"verdict\":\"pass|fail\",\"checked\":[\"...\"],\"issues\":[\"...\"]}\n\n"
        "## 待复核材料\n\n%s\n\n## 事实表/参考\n\n%s\n" % (
            args.run, state.get("platform", "toutiao"), body, fact_text)
    )
    path = os.path.join(directory, "review-request.md")
    with open(path, "w", encoding="utf-8") as handle:
        handle.write(text)
    return output({"ok": True, "request": path, "hint": "让 spawn_agent 读取此文件并返回复核 JSON；作者不能自审"})


def read_text(path):
    with open(path, "r", encoding="utf-8") as handle:
        return handle.read()


def record_review(args):
    payload = read_json(args.file)
    if not isinstance(payload, dict):
        return output({"ok": False, "error": "review_not_object"}, 1)
    directory = run_dir(args.workdir, args.run)
    write_json(os.path.join(directory, "review.json"), payload)
    return output({"ok": True, "review": os.path.join(directory, "review.json"), "note": "复核记录已写入；仍要通过 check review"})


def confirm(args):
    state = load_state(args.workdir, args.run)
    directory = run_dir(args.workdir, args.run)
    payload = {
        "user_confirmed": True,
        "confirmed_by": args.confirmed_by,
        "user_quote": args.quote,
        "platform": state.get("platform", "toutiao"),
        "at": now(),
    }
    write_json(os.path.join(directory, "publish-confirmation.json"), payload)
    return output({"ok": True, "confirmation": os.path.join(directory, "publish-confirmation.json"),
                   "note": "只记录确认；实际发布仍由平台工具执行，并受发布前确认约束"})


def reopen(args):
    state = load_state(args.workdir, args.run)
    directory = run_dir(args.workdir, args.run)
    ids = [step["id"] for step in state["steps"]]
    requested = STEP_ALIASES.get(args.to, args.to)
    if requested not in ids:
        return output({"ok": False, "error": "unknown_step", "steps": ids}, 1)
    target = ids.index(requested)
    if target > state["current"]:
        return output({"ok": False, "error": "cannot_reopen_forward", "current": state["steps"][state["current"]]["id"]}, 1)
    if target >= len(state["steps"]):
        return output({"ok": False, "error": "nothing_to_reopen"}, 1)
    # 保留失败复核作为审计记录，避免旧的 review.json 被当成新复核。
    stamp = time.strftime("%Y%m%dT%H%M%SZ", time.gmtime())
    archive = None
    review_file = os.path.join(directory, "review.json")
    if target <= ids.index("review") and os.path.exists(review_file):
        archive = os.path.join(directory, "review-failed-%s.json" % stamp)
        os.replace(review_file, archive)
    for step_id, name in (("article_check", "article-check.json"),
                          ("publish_confirmation", "publish-confirmation.json")):
        if target <= ids.index(step_id):
            path = os.path.join(directory, name)
            if os.path.exists(path):
                os.remove(path)
    for step in state["steps"][target:]:
        step["status"] = "pending"
        step.pop("completed_at", None)
        state["checks"].pop(step["id"], None)
    state["current"] = target
    state["status"] = "running"
    state["reopen_count"] = int(state.get("reopen_count", 0)) + 1
    state.setdefault("reopens", []).append({
        "to": requested, "reason": args.reason, "at": now(), "archived_review": archive,
    })
    save_state(args.workdir, args.run, state)
    return output({"ok": True, "to": requested, "archived_review": archive, "state": state,
                   "note": "已退回到该步骤；从该步骤开始重新检查，之前的复核不再生效"})


def finish(args):
    state = load_state(args.workdir, args.run)
    required_pending = [s["id"] for s in state["steps"] if not s.get("optional") and s.get("status") != "done"]
    if required_pending:
        return output({"ok": False, "error": "required_steps_pending", "pending": required_pending}, 1)
    state["status"] = "completed"
    state["finished_at"] = now()
    save_state(args.workdir, args.run, state)
    return output({"ok": True, "run": args.run, "status": "completed", "publish_confirmed": any(
        s["id"] == "publish_confirmation" and s.get("status") == "done" for s in state["steps"])})


def draft(args):
    state = load_state(args.workdir, args.run)
    if state.get("status") != "completed":
        return output({"ok": False, "error": "finish_before_draft"}, 1)
    spec = spec_for_run(args.workdir, args.run)
    base = re.sub(r"[^a-z0-9-]", "-", str(spec.get("name") or state.get("skill") or "workflow").lower()).strip("-") or "workflow"
    name = "%s-workflow-%s" % (base, re.sub(r"[^a-z0-9-]", "-", args.run.lower()))
    title = spec.get("title") or state.get("title") or "Workflow"
    steps = "\n".join("%d. %s：%s" % (i + 1, s["title"], s.get("acceptance", "")) for i, s in enumerate(state["steps"]))
    md = (
        "---\nname: %s\ndisplay: %s（草稿）\n"
        "description: 按固定验收流程完成任务（来自一次成功运行）\n"
        "aliases: [\"Workflow Skill\"]\n---\n"
        "## 入口\n\n用 `run_bundled_script` 运行 `skills/self-media` 的 `scripts/workflow.py`；先读取流程定义 `workflow.json`，完整说明见 `skills/self-media/references/workflow-skill.md`。\n\n"
        "## 步骤\n\n%s\n\n"
        "## 容易出错的地方\n\n- 不能跳步；每步必须通过 check。\n"
        "- 独立复核必须用 `spawn_agent`，作者不能自审。\n\n"
        "## 怎样算办成\n\n`workflow.py finish` 返回 completed；所有必需步骤 check 通过，复核 pass。\n\n"
        "## 什么时候停下交给用户\n\n发布、付款、删除前必须让用户确认；确认原话写入 `workflow.py confirm`。\n"
    ) % (name, title, steps)
    md += "\n## 流程定义\n\n" + SPEC_MARKER + "\n```json\n" + json.dumps(spec, ensure_ascii=False, indent=2) + "\n```\n"
    path = os.path.join(run_dir(args.workdir, args.run), "skill-draft.md")
    with open(path, "w", encoding="utf-8") as handle:
        handle.write(md)
    return output({"ok": True, "draft": path, "name": name, "note": "草稿未启用；用户确认后才用 skill_save 转正"})


def extract(args):
    text = read_text(args.markdown)
    pattern = re.compile(re.escape(SPEC_MARKER) + r"\s*```(?:json)?\s*(.*?)```", re.S)
    match = pattern.search(text)
    if not match:
        return output({"ok": False, "error": "workflow_spec_block_not_found"}, 1)
    try:
        spec = json.loads(match.group(1))
    except Exception as exc:
        return output({"ok": False, "error": "workflow_spec_invalid_json", "detail": str(exc)}, 1)
    capabilities = read_json(args.capabilities) if getattr(args, "capabilities", None) else None
    problems = validate_spec(spec, capabilities)
    if problems:
        return output({"ok": False, "error": "workflow_spec_invalid", "problems": problems}, 1)
    write_json(args.out, spec)
    return output({"ok": True, "spec": args.out, "name": spec.get("name"), "steps": [s["id"] for s in spec["steps"]]})


def selftest():
    with tempfile.TemporaryDirectory() as workdir:
        base = [sys.executable, os.path.abspath(__file__)]
        env = dict(os.environ)
        env["PYTHONIOENCODING"] = "utf-8"
        env["PYTHONUTF8"] = "1"
        def call(*args):
            return subprocess.run(base + list(args) + ["--workdir", workdir],
                                  capture_output=True, text=True, encoding="utf-8", env=env)
        assert call("start", "--run", "selftest", "--platform", "toutiao").returncode == 0
        directory = run_dir(workdir, "selftest")
        write_json(os.path.join(directory, "radar.json"), {
            "kind": "hot", "summary": {"items": 1, "by_source": {"hot": 1}, "errors": 0},
            "items": [{"source": "hot", "title": "AI 测试", "url": "https://example.test/a"}]})
        assert call("check", "--run", "selftest", "--step", "brief").returncode != 0
        assert call("check", "--run", "selftest", "--step", "radar").returncode == 0
        with open(os.path.join(directory, "content-brief.md"), "w", encoding="utf-8") as handle:
            handle.write("来源：https://example.test/a\n事实：AI 测试。\n" + "内容" * 100)
        assert call("check", "--run", "selftest", "--step", "brief").returncode == 0
        with open(os.path.join(directory, "fact-table.md"), "w", encoding="utf-8") as handle:
            handle.write("| 断言 | 来源 | 状态 |\n|---|---|---|\n| AI 测试 | https://example.test/a | 已核实 |\n")
        assert call("check", "--run", "selftest", "--step", "fact-table").returncode == 0
        title = "# 这是一条用于自检的今日头条标题测试文章完整\n\n"
        body = "这是用于自检的正文，说明方法和步骤。" * 30
        article = title + "## 一\n\n" + body + "\n\n## 二\n\n" + body + "\n\n## 三\n\n" + body
        with open(os.path.join(directory, "article.md"), "w", encoding="utf-8") as handle:
            handle.write(article)
        assert call("check", "--run", "selftest", "--step", "article").returncode == 0
        assert call("check", "--run", "selftest", "--step", "article_check").returncode == 0
        write_json(os.path.join(directory, "review.json"), {
            "reviewer": "spawn_agent", "child_run_id": "00000000-0000-4000-8000-000000000001", "verdict": "pass",
            "checked": ["facts", "title"], "issues": []})
        # 复核不通过 → 退回 article_check → 修改后重跑 → 通过
        write_json(os.path.join(directory, "review.json"), {
            "reviewer": "spawn_agent", "child_run_id": "00000000-0000-4000-8000-000000000001", "verdict": "fail",
            "checked": ["facts"], "issues": ["标题夸大"]})
        assert call("check", "--run", "selftest", "--step", "review").returncode != 0
        assert call("reopen", "--run", "selftest", "--to", "article-check", "--reason", "复核不通过，标题夸大").returncode == 0
        assert call("check", "--run", "selftest", "--step", "article_check").returncode == 0
        write_json(os.path.join(directory, "review.json"), {
            "reviewer": "spawn_agent", "child_run_id": "00000000-0000-4000-8000-000000000002", "verdict": "pass",
            "checked": ["facts", "title"], "issues": []})
        assert call("check", "--run", "selftest", "--step", "review").returncode == 0
        assert call("finish", "--run", "selftest").returncode == 0
        assert call("draft", "--run", "selftest").returncode == 0
        generic = {
            "name": "generic-test", "title": "通用流程测试",
            "steps": [
                {"id": "input", "title": "输入", "acceptance": "包含 hello",
                 "check": {"type": "text", "path": "input.md", "min_chars": 10, "contains": ["hello"]}},
                {"id": "output", "title": "输出", "acceptance": "存在输出",
                 "check": {"type": "file", "path": "output.md", "min_chars": 3}},
            ],
        }
        generic_spec = os.path.join(workdir, "generic.workflow.json")
        write_json(generic_spec, generic)
        assert call("start", "--run", "generic", "--spec", generic_spec).returncode == 0
        generic_dir = run_dir(workdir, "generic")
        with open(os.path.join(generic_dir, "input.md"), "w", encoding="utf-8") as handle:
            handle.write("hello workflow\n")
        assert call("check", "--run", "generic", "--step", "input").returncode == 0
        with open(os.path.join(generic_dir, "output.md"), "w", encoding="utf-8") as handle:
            handle.write("done\n")
        assert call("check", "--run", "generic", "--step", "output").returncode == 0
        assert call("finish", "--run", "generic").returncode == 0
        assert call("draft", "--run", "generic").returncode == 0
        caps = {"tools": [{"name": "read_file"}],
                "skills": [{"scriptSource": "skills/self-media",
                            "scripts": [{"file": "scripts/workflow.py", "runnable": True}]}]}
        required = dict(generic)
        required["requires"] = {"tools": ["read_file"],
                                "scripts": [{"source": "skills/self-media", "script": "scripts/workflow.py"}]}
        assert not validate_spec(required, caps)
        assert validate_spec(required, {"tools": [], "skills": []})
        draft_file = os.path.join(directory, "skill-draft.md")
        restored = os.path.join(workdir, "restored.json")
        proc = subprocess.run(base + ["extract", "--markdown", draft_file, "--out", restored],
                              capture_output=True, text=True, encoding="utf-8", env=env)
        assert proc.returncode == 0, proc.stdout + proc.stderr
        assert read_json(restored).get("name") == "self-media"
        print("OK: workflow selftest passed")


def add_common(parser):
    parser.add_argument("--run", required=True)
    parser.add_argument("--workdir", default=DEFAULT_WORKDIR)


def main():
    parser = argparse.ArgumentParser(prog="workflow.py", description=__doc__)
    sub = parser.add_subparsers(dest="command", required=True)
    p = sub.add_parser("validate")
    p.add_argument("--spec", required=True)
    p.add_argument("--capabilities", default=None)
    p = sub.add_parser("start")
    add_common(p)
    p.add_argument("--platform", default="toutiao")
    p.add_argument("--factual", action="store_true")
    p.add_argument("--force", action="store_true")
    p.add_argument("--spec", default=SPEC_PATH)
    p.add_argument("--capabilities", default=None)
    p = sub.add_parser("status")
    add_common(p)
    p = sub.add_parser("check")
    add_common(p)
    p.add_argument("--step", required=True)
    p = sub.add_parser("review-request")
    add_common(p)
    p.add_argument("--file", default="article.md")
    p.add_argument("--facts", default=None)
    p = sub.add_parser("record-review")
    add_common(p)
    p.add_argument("--file", required=True)
    p = sub.add_parser("confirm")
    add_common(p)
    p.add_argument("--confirmed-by", default="user")
    p.add_argument("--quote", required=True)
    p = sub.add_parser("reopen")
    add_common(p)
    p.add_argument("--to", required=True)
    p.add_argument("--reason", required=True)
    p = sub.add_parser("finish")
    add_common(p)
    p = sub.add_parser("draft")
    add_common(p)
    p = sub.add_parser("extract")
    p.add_argument("--markdown", required=True)
    p.add_argument("--out", required=True)
    p.add_argument("--capabilities", default=None)
    sub.add_parser("selftest")
    args = parser.parse_args()
    if args.command == "selftest":
        selftest()
        return 0
    try:
        if args.command == "start":
            return start(args)
        if args.command == "validate":
            return validate(args)
        if args.command == "status":
            return status(args)
        if args.command == "check":
            return check(args)
        if args.command == "review-request":
            return review_request(args)
        if args.command == "record-review":
            return record_review(args)
        if args.command == "confirm":
            return confirm(args)
        if args.command == "reopen":
            return reopen(args)
        if args.command == "finish":
            return finish(args)
        if args.command == "draft":
            return draft(args)
        if args.command == "extract":
            return extract(args)
    except Exception as exc:
        return output({"ok": False, "error": str(exc)}, 1)
    return 2


if __name__ == "__main__":
    raise SystemExit(main())
