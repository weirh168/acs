#!/usr/bin/env python3
# SPDX-License-Identifier: Apache-2.0
"""Usage: python3 preset_runtime.py {validate,save,list,get,resolve,remove,selftest} ...

Creator Runtime P1: register and resolve named agent presets.
A preset only carries a prompt and an allowed tool list; applying that list is
a later runtime step, and this script never executes plugin or native code.
"""

import argparse
import json
import os
import re
import subprocess
import sys
import tempfile


DEFAULT_HOME = "/opt/mika/presets"
ID_RE = re.compile(r"^[a-z][a-z0-9-]{0,39}$")


def output(payload, code=0):
    print(json.dumps(payload, ensure_ascii=False, indent=2))
    return code


def read_json(path):
    with open(path, "r", encoding="utf-8") as handle:
        return json.load(handle)


def write_json(path, payload):
    parent = os.path.dirname(os.path.abspath(path))
    if parent:
        os.makedirs(parent, exist_ok=True)
    with open(path, "w", encoding="utf-8") as handle:
        json.dump(payload, handle, ensure_ascii=False, indent=2)


def problems_for(preset, capabilities=None):
    if not isinstance(preset, dict):
        return ["preset must be an object"]
    problems = []
    pid = preset.get("id")
    if not isinstance(pid, str) or not ID_RE.fullmatch(pid):
        problems.append("id must match [a-z][a-z0-9-]{0,39}")
    if not isinstance(preset.get("name"), str) or not preset["name"].strip():
        problems.append("name is required")
    if not isinstance(preset.get("system_prompt"), str) or not preset["system_prompt"].strip():
        problems.append("system_prompt is required")
    tools = preset.get("allowed_tools")
    if not isinstance(tools, list) or any(not isinstance(t, str) or not t for t in tools):
        problems.append("allowed_tools must be a string array")
    elif len(tools) != len(set(tools)):
        problems.append("allowed_tools must not contain duplicates")
    if "default" in preset and not isinstance(preset["default"], bool):
        problems.append("default must be boolean")
    if "enabled" in preset and not isinstance(preset["enabled"], bool):
        problems.append("enabled must be boolean")
    if "compose_host" in preset and not isinstance(preset["compose_host"], bool):
        problems.append("compose_host must be boolean")
    for linked in ("plugins", "workflows"):
        value = preset.get(linked)
        if value is not None and (not isinstance(value, list) or any(not isinstance(x, str) or not x for x in value)):
            problems.append("%s must be a string array" % linked)
    if capabilities is not None and isinstance(tools, list):
        available = {item.get("name") for item in capabilities.get("tools", []) if isinstance(item, dict)}
        unknown = [t for t in tools if t not in available]
        if unknown:
            problems.append("unknown tools: %s" % ", ".join(unknown))
    return problems


def home_of(args):
    return os.path.abspath(args.home or DEFAULT_HOME)


def capabilities_of(args):
    return read_json(args.capabilities) if getattr(args, "capabilities", None) else None


def validate(args):
    preset = read_json(args.file)
    problems = problems_for(preset, capabilities_of(args))
    return output({"ok": not problems, "file": args.file, "problems": problems,
                   "preset": preset if not problems else None}, 0 if not problems else 1)


def save(args):
    preset = read_json(args.file)
    problems = problems_for(preset, capabilities_of(args))
    if problems:
        return output({"ok": False, "error": "invalid_preset", "problems": problems}, 1)
    home = home_of(args)
    os.makedirs(home, exist_ok=True)
    if preset.get("default"):
        for name in os.listdir(home):
            if not name.endswith(".json"):
                continue
            path = os.path.join(home, name)
            try:
                other = read_json(path)
            except Exception:
                continue
            if other.get("default"):
                other["default"] = False
                write_json(path, other)
    write_json(os.path.join(home, preset["id"] + ".json"), preset)
    return output({"ok": True, "id": preset["id"], "path": os.path.join(home, preset["id"] + ".json"),
                   "default": bool(preset.get("default"))})


def export_preset(args):
    home = home_of(args)
    source = os.path.join(home, args.id + ".json")
    if not os.path.isfile(source):
        return output({"ok": False, "error": "preset_not_found", "id": args.id}, 1)
    target = os.path.abspath(args.file)
    os.makedirs(os.path.dirname(target), exist_ok=True)
    shutil.copyfile(source, target)
    return output({"ok": True, "id": args.id, "file": target})


def import_preset(args):
    return save(argparse.Namespace(file=args.file, capabilities=None, home=args.home))


def list_presets(args):
    home = home_of(args)
    items = []
    if os.path.isdir(home):
        for name in sorted(os.listdir(home)):
            if not name.endswith(".json"):
                continue
            try:
                preset = read_json(os.path.join(home, name))
            except Exception:
                continue
            items.append({"id": preset.get("id", name[:-5]), "name": preset.get("name", ""),
                          "default": bool(preset.get("default")),
                          "allowed_tools": preset.get("allowed_tools", [])})
    return output({"ok": True, "home": home, "count": len(items), "items": items})


def get_preset(args):
    home = home_of(args)
    path = os.path.join(home, args.id + ".json")
    if not os.path.isfile(path):
        return output({"ok": False, "error": "preset_not_found", "id": args.id}, 1)
    return output({"ok": True, "preset": read_json(path)})


def resolve(args):
    home = home_of(args)
    target = args.id
    if not target:
        for name in sorted(os.listdir(home)) if os.path.isdir(home) else []:
            if name.endswith(".json"):
                try:
                    candidate = read_json(os.path.join(home, name))
                except Exception:
                    continue
                if candidate.get("default"):
                    if candidate.get("enabled", True) is False:
                        continue
                    target = candidate.get("id")
                    break
    if not target:
        return output({"ok": False, "error": "no_default_preset"}, 1)
    path = os.path.join(home, target + ".json")
    if not os.path.isfile(path):
        return output({"ok": False, "error": "preset_not_found", "id": target}, 1)
    preset = read_json(path)
    if preset.get("enabled", True) is False:
        return output({"ok": False, "error": "preset_disabled", "id": preset.get("id")}, 1)
    return output({"ok": True, "id": preset.get("id"), "system_prompt": preset.get("system_prompt"),
                   "allowed_tools": preset.get("allowed_tools", []),
                   "plugins": preset.get("plugins", []), "workflows": preset.get("workflows", []),
                   "compose_host": preset.get("compose_host", False),
                   "note": "该结果供后续运行时应用；本脚本不更改当前任务的工具列表"})


def remove(args):
    path = os.path.join(home_of(args), args.id + ".json")
    if not os.path.isfile(path):
        return output({"ok": False, "error": "preset_not_found", "id": args.id}, 1)
    os.remove(path)
    return output({"ok": True, "removed": args.id})


def selftest():
    with tempfile.TemporaryDirectory() as tmp:
        home = os.path.join(tmp, "presets")
        file = os.path.join(tmp, "preset.json")
        write_json(file, {
            "id": "code-review", "name": "代码审查",
            "system_prompt": "优先检查潜在错误和测试缺口。",
            "allowed_tools": ["read_file", "search_files"], "default": True,
        })
        caps = os.path.join(tmp, "caps.json")
        write_json(caps, {"tools": [{"name": "read_file"}, {"name": "search_files"}]})
        base = [sys.executable, os.path.abspath(__file__)]
        env = dict(os.environ, PYTHONIOENCODING="utf-8")
        def call(command, *args):
            return subprocess.run(base + [command, "--home", home] + list(args),
                                  capture_output=True, text=True, encoding="utf-8", env=env)
        assert call("validate", "--file", file, "--capabilities", caps).returncode == 0
        assert call("save", "--file", file, "--capabilities", caps).returncode == 0
        assert call("list").returncode == 0
        assert call("get", "--id", "code-review").returncode == 0
        resolved = call("resolve")
        assert resolved.returncode == 0, resolved.stdout + resolved.stderr
        assert "优先检查潜在错误" in resolved.stdout
        assert call("remove", "--id", "code-review").returncode == 0
        bad = os.path.join(tmp, "bad.json")
        write_json(bad, {"id": "bad", "name": "Bad", "system_prompt": "x",
                         "allowed_tools": ["not_a_tool"]})
        assert call("validate", "--file", bad, "--capabilities", caps).returncode != 0
        print("OK: preset runtime selftest passed")


def common(parser):
    parser.add_argument("--home", default=DEFAULT_HOME)


def main():
    parser = argparse.ArgumentParser(prog="preset_runtime.py", description=__doc__)
    sub = parser.add_subparsers(dest="command", required=True)
    p = sub.add_parser("validate")
    common(p)
    p.add_argument("--file", required=True)
    p.add_argument("--capabilities", default=None)
    p = sub.add_parser("save")
    common(p)
    p.add_argument("--file", required=True)
    p.add_argument("--capabilities", default=None)
    p = sub.add_parser("list")
    common(p)
    p = sub.add_parser("get")
    common(p)
    p.add_argument("--id", required=True)
    p = sub.add_parser("resolve")
    common(p)
    p.add_argument("--id", default=None)
    p = sub.add_parser("remove")
    common(p)
    p.add_argument("--id", required=True)
    p = sub.add_parser("export")
    common(p)
    p.add_argument("--id", required=True)
    p.add_argument("--file", required=True)
    p = sub.add_parser("import")
    common(p)
    p.add_argument("--file", required=True)
    sub.add_parser("selftest")
    args = parser.parse_args()
    if args.command == "selftest":
        selftest()
        return 0
    if args.command == "validate":
        return validate(args)
    if args.command == "save":
        return save(args)
    if args.command == "list":
        return list_presets(args)
    if args.command == "get":
        return get_preset(args)
    if args.command == "resolve":
        return resolve(args)
    if args.command == "remove":
        return remove(args)
    if args.command == "export":
        return export_preset(args)
    if args.command == "import":
        return import_preset(args)
    return 2


if __name__ == "__main__":
    raise SystemExit(main())
