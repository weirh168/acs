#!/usr/bin/env python3
# SPDX-License-Identifier: Apache-2.0
"""Usage: python3 plugin_runtime.py {install,list,run,host,info,export,import,rollback,logs,remove,validate,hook,selftest} ...

Controlled Python script/plugin runtime for ACS-10 Creator Runtime.
Plugins run inside the ACS sandbox; this runtime only executes Python entries
declared by a plugin.json and never loads native libraries or DEX.
"""

import argparse
import hashlib
import json
import os
import shutil
import subprocess
import sys
import tempfile
import time
import zipfile


# 全局插件目录：预设和任务可以跨对话引用同一个已安装插件。
DEFAULT_HOME = "/opt/mika/plugins"
ID_RE = __import__("re").compile(r"^[a-z][a-z0-9-]{0,39}$")
ALLOWED_PERMISSIONS = {"workspace_read", "workspace_write"}
MAX_TIMEOUT_MS = 60_000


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


def manifest_problems(package):
    path = os.path.join(package, "plugin.json")
    if not os.path.isfile(path):
        return ["plugin.json is missing"], None
    try:
        manifest = read_json(path)
    except Exception as exc:
        return ["plugin.json is not valid JSON: %s" % exc], None
    if not isinstance(manifest, dict):
        return ["plugin.json must be an object"], None
    problems = []
    plugin_id = manifest.get("id")
    if not isinstance(plugin_id, str) or not ID_RE.fullmatch(plugin_id):
        problems.append("id must match [a-z][a-z0-9-]{0,39}")
    if not isinstance(manifest.get("name"), str) or not manifest["name"].strip():
        problems.append("name is required")
    if not isinstance(manifest.get("version"), str) or not manifest["version"].strip():
        problems.append("version is required")
    if manifest.get("runtime") != "python3":
        problems.append("runtime must be python3 in Creator Runtime v0.1")
    entry = manifest.get("entry")
    if not isinstance(entry, str) or not entry.endswith(".py") or os.path.isabs(entry) or ".." in entry.split("/"):
        problems.append("entry must be a relative .py path")
    else:
        entry_path = os.path.realpath(os.path.join(package, entry))
        package_real = os.path.realpath(package)
        if os.path.commonpath([entry_path, package_real]) != package_real or not os.path.isfile(entry_path):
            problems.append("entry must exist inside the plugin package")
    permissions = manifest.get("permissions", [])
    if not isinstance(permissions, list) or any(not isinstance(p, str) for p in permissions):
        problems.append("permissions must be a string array")
    else:
        unknown = sorted(set(permissions) - ALLOWED_PERMISSIONS)
        if unknown:
            problems.append("unsupported permissions: %s" % ", ".join(unknown))
    timeout = manifest.get("timeout_ms", 10_000)
    if not isinstance(timeout, int) or isinstance(timeout, bool) or timeout < 100 or timeout > MAX_TIMEOUT_MS:
        problems.append("timeout_ms must be an integer in 100..60000")
    if any(os.path.islink(os.path.join(root, name)) for root, _, names in os.walk(package) for name in names):
        problems.append("plugin packages must not contain symlinks")
    return problems, manifest


def plugin_home(args):
    return os.path.abspath(args.home or DEFAULT_HOME)


def install(args):
    package = os.path.abspath(args.package)
    home = plugin_home(args)
    if not os.path.isdir(package):
        return output({"ok": False, "error": "package_not_found", "package": package}, 1)
    problems, manifest = manifest_problems(package)
    if problems:
        return output({"ok": False, "error": "invalid_manifest", "problems": problems}, 1)
    target = os.path.join(home, manifest["id"])
    if os.path.exists(target) and not args.force:
        return output({"ok": False, "error": "plugin_exists", "id": manifest["id"]}, 1)
    history = None
    try:
        if os.path.exists(target):
            history = os.path.join(home, ".history", manifest["id"], str(int(time.time() * 1000)))
            os.makedirs(os.path.dirname(history), exist_ok=True)
            shutil.copytree(target, history)
            shutil.rmtree(target)
        os.makedirs(home, exist_ok=True)
        shutil.copytree(package, target)
    except Exception as exc:
        return output({"ok": False, "error": "install_failed", "detail": str(exc)}, 1)
    hook = run_hook_event(home, manifest["id"], "activate")
    return output({"ok": True, "id": manifest["id"], "name": manifest["name"], "path": target,
                   "permissions": manifest.get("permissions", []),
                   "previous": history,
                   "hook": hook,
                   "note": "脚本插件已复制到沙箱插件目录；不会加载原生代码"})


def list_plugins(args):
    home = plugin_home(args)
    items = []
    if os.path.isdir(home):
        for plugin_id in sorted(os.listdir(home)):
            package = os.path.join(home, plugin_id)
            if not os.path.isdir(package):
                continue
            problems, manifest = manifest_problems(package)
            if manifest is None:
                continue
            items.append({
                "id": plugin_id,
                "name": manifest.get("name", plugin_id),
                "version": manifest.get("version"),
                "description": manifest.get("description", ""),
                "runtime": manifest.get("runtime"),
                "permissions": manifest.get("permissions", []),
                "valid": not problems,
                "problems": problems,
            })
    return output({"ok": True, "home": home, "count": len(items), "items": items})


def info_plugin(args):
    home = plugin_home(args)
    package = os.path.join(home, args.name)
    problems, manifest = manifest_problems(package)
    if problems:
        return output({"ok": False, "error": "invalid_plugin", "problems": problems}, 1)
    files = []
    for name in sorted(os.listdir(package)):
        path = os.path.join(package, name)
        if os.path.isfile(path):
            digest = hashlib.sha256(open(path, "rb").read()).hexdigest()
            files.append({"name": name, "sha256": digest, "bytes": os.path.getsize(path)})
    return output({"ok": True, "id": args.name, "path": package, "manifest": manifest, "files": files})


def export_plugin(args):
    home = plugin_home(args)
    package = os.path.join(home, args.name)
    if not os.path.isdir(package):
        return output({"ok": False, "error": "plugin_not_found", "id": args.name}, 1)
    out = os.path.abspath(args.file)
    os.makedirs(os.path.dirname(out), exist_ok=True)
    with zipfile.ZipFile(out, "w", zipfile.ZIP_DEFLATED) as zf:
        for root, _, files in os.walk(package):
            for name in files:
                full = os.path.join(root, name)
                zf.write(full, os.path.relpath(full, package))
    return output({"ok": True, "id": args.name, "file": out, "bytes": os.path.getsize(out)})


def import_plugin(args):
    source = os.path.abspath(args.file)
    if not os.path.isfile(source):
        return output({"ok": False, "error": "archive_not_found", "file": source}, 1)
    with tempfile.TemporaryDirectory() as tmp:
        try:
            with zipfile.ZipFile(source) as zf:
                if any(n.startswith("/") or ".." in n.replace("\\", "/").split("/") for n in zf.namelist()):
                    return output({"ok": False, "error": "unsafe_archive"}, 1)
                zf.extractall(tmp)
        except zipfile.BadZipFile:
            return output({"ok": False, "error": "bad_archive"}, 1)
        return install(argparse.Namespace(package=tmp, home=args.home, force=args.force))


def rollback_plugin(args):
    home = plugin_home(args)
    root = os.path.join(home, ".history", args.name)
    if not os.path.isdir(root):
        return output({"ok": False, "error": "no_history", "id": args.name}, 1)
    versions = sorted(os.listdir(root))
    if not versions:
        return output({"ok": False, "error": "no_history", "id": args.name}, 1)
    target = os.path.join(home, args.name)
    if os.path.exists(target):
        shutil.rmtree(target)
    shutil.copytree(os.path.join(root, versions[-1]), target)
    return output({"ok": True, "id": args.name, "restored": versions[-1]})


def plugin_logs(args):
    home = plugin_home(args)
    package = os.path.join(home, args.name)
    candidates = [os.path.join(package, "events.log"), os.path.join(package, "work", "events.log")]
    path = next((p for p in candidates if os.path.isfile(p)), None)
    if path is None:
        return output({"ok": False, "error": "no_logs", "id": args.name}, 1)
    lines = open(path, "r", encoding="utf-8", errors="replace").read().splitlines()
    return output({"ok": True, "id": args.name, "file": path, "lines": lines[-args.lines:]})


def validate(args):
    package = os.path.abspath(args.package)
    problems, manifest = manifest_problems(package)
    return output({"ok": not problems, "package": package, "problems": problems,
                   "manifest": manifest if not problems else None}, 0 if not problems else 1)


def run_plugin(args):
    home = plugin_home(args)
    plugin_id = args.name
    package = os.path.join(home, plugin_id)
    problems, manifest = manifest_problems(package)
    if problems:
        return output({"ok": False, "error": "invalid_plugin", "id": plugin_id, "problems": problems}, 1)
    work = os.path.join(package, "work")
    os.makedirs(work, exist_ok=True)
    entry = os.path.join(package, manifest["entry"])
    timeout_ms = manifest.get("timeout_ms", 10_000)
    env = os.environ.copy()
    env["PYTHONIOENCODING"] = "utf-8"
    env["PYTHONUTF8"] = "1"
    env["ACS_PLUGIN_HOME"] = work
    env["ACS_HOST_API"] = "1"
    env["ACS_PLUGIN_ID"] = plugin_id
    env["ACS_WORKSPACE"] = os.environ.get("ACS_WORKSPACE", "/workspace")
    env["ACS_HOST_API_VERSION"] = "1"
    env["ACS_PLUGIN_RUNTIME"] = os.path.abspath(__file__)
    env["ACS_EVENT"] = "run"
    tool_name = getattr(args, "tool", None)
    if tool_name:
        env["ACS_TOOL_NAME"] = tool_name
        env["ACS_TOOL_ARGS"] = getattr(args, "args_json", None) or "{}"
    started = time.time()
    try:
        proc = subprocess.run([sys.executable, entry] + list(args.extra or []), cwd=work,
                              capture_output=True, text=True, encoding="utf-8", env=env,
                              timeout=timeout_ms / 1000.0)
        duration = int((time.time() - started) * 1000)
        return output({
            "ok": proc.returncode == 0,
            "id": plugin_id,
            "tool": tool_name,
            "exitCode": proc.returncode,
            "timedOut": False,
            "durationMs": duration,
            "output": (proc.stdout or "").strip(),
            "stderr": (proc.stderr or "").strip(),
        }, 0 if proc.returncode == 0 else 1)
    except subprocess.TimeoutExpired:
        return output({"ok": False, "id": plugin_id, "error": "timeout", "timeout_ms": timeout_ms}, 1)
    except Exception as exc:
        return output({"ok": False, "id": plugin_id, "error": "run_failed", "detail": str(exc)}, 1)


def remove(args):
    home = plugin_home(args)
    target = os.path.join(home, args.name)
    if not os.path.isdir(target):
        return output({"ok": False, "error": "plugin_not_found", "id": args.name}, 1)
    hook = run_hook_event(home, args.name, "deactivate")
    shutil.rmtree(target)
    return output({"ok": True, "removed": args.name, "hook": hook})


def run_hook_event(home, plugin_id, event, tool=None, args_json=None):
    package = os.path.join(home, plugin_id)
    problems, manifest = manifest_problems(package)
    if problems:
        return {"ok": False, "error": "invalid_plugin", "problems": problems}
    work = os.path.join(package, "work")
    os.makedirs(work, exist_ok=True)
    entry = os.path.join(package, manifest["entry"])
    timeout_ms = manifest.get("timeout_ms", 10_000)
    env = os.environ.copy()
    env.update({
        "PYTHONIOENCODING": "utf-8", "PYTHONUTF8": "1",
        "ACS_PLUGIN_HOME": work, "ACS_HOST_API": "1",
        "ACS_PLUGIN_ID": plugin_id, "ACS_EVENT": event,
        "ACS_WORKSPACE": os.environ.get("ACS_WORKSPACE", "/workspace"),
        "ACS_HOST_API_VERSION": "1", "ACS_PLUGIN_RUNTIME": os.path.abspath(__file__),
    })
    if tool:
        env["ACS_TOOL_NAME"] = tool
        env["ACS_TOOL_ARGS"] = args_json or "{}"
    try:
        proc = subprocess.run([sys.executable, entry], cwd=work, capture_output=True,
                              text=True, encoding="utf-8", env=env, timeout=timeout_ms / 1000.0)
        return {"ok": proc.returncode == 0, "event": event, "exitCode": proc.returncode,
                "output": (proc.stdout or "").strip(), "stderr": (proc.stderr or "").strip()}
    except subprocess.TimeoutExpired:
        return {"ok": False, "event": event, "error": "timeout"}
    except Exception as exc:
        return {"ok": False, "event": event, "error": str(exc)}


def run_hook(args):
    return output({"ok": True, "plugin": args.name, "hook": run_hook_event(
        plugin_home(args), args.name, args.event, getattr(args, "tool", None),
        getattr(args, "args_json", None))})


def run_host_call(args):
    home = plugin_home(args)
    package = os.path.join(home, args.name)
    problems, manifest = manifest_problems(package)
    if problems:
        return output({"ok": False, "error": "invalid_plugin", "id": args.name, "problems": problems}, 1)
    work = os.path.join(package, "work")
    os.makedirs(work, exist_ok=True)
    env = os.environ.copy()
    env.update({
        "PYTHONIOENCODING": "utf-8", "PYTHONUTF8": "1",
        "ACS_HOST_API": "1", "ACS_HOST_API_VERSION": "1",
        "ACS_PLUGIN_HOME": work, "ACS_PLUGIN_ID": args.name,
        "ACS_HOST_SERVICE": args.service, "ACS_HOST_METHOD": args.method,
        "ACS_HOST_ARGS": args.args_json or "{}",
        "ACS_WORKSPACE": os.environ.get("ACS_WORKSPACE", "/workspace"),
        "ACS_PLUGIN_RUNTIME": os.path.abspath(__file__),
    })
    try:
        proc = subprocess.run(
            [sys.executable, os.path.join(package, manifest["entry"])],
            cwd=work, capture_output=True, text=True, encoding="utf-8", env=env,
            timeout=manifest.get("timeout_ms", 10_000) / 1000.0,
        )
        return output({
            "ok": proc.returncode == 0, "id": args.name,
            "service": args.service, "method": args.method,
            "exitCode": proc.returncode, "output": (proc.stdout or "").strip(),
            "stderr": (proc.stderr or "").strip(),
        }, 0 if proc.returncode == 0 else 1)
    except subprocess.TimeoutExpired:
        return output({"ok": False, "error": "timeout", "id": args.name}, 1)
    except Exception as exc:
        return output({"ok": False, "error": "host_call_failed", "detail": str(exc)}, 1)


def selftest():
    with tempfile.TemporaryDirectory() as tmp:
        home = os.path.join(tmp, "plugins")
        package = os.path.join(tmp, "echo")
        os.makedirs(package)
        write_json(os.path.join(package, "plugin.json"), {
            "id": "echo", "name": "Echo", "version": "0.1.0", "runtime": "python3",
            "entry": "main.py", "permissions": ["workspace_read"], "timeout_ms": 3000,
        })
        main = os.path.join(package, "main.py")
        with open(main, "w", encoding="utf-8") as handle:
            handle.write("import sys\nprint('echo:' + ' '.join(sys.argv[1:]))\n")
        base = [sys.executable, os.path.abspath(__file__)]
        def call(command, *args):
            return subprocess.run(base + [command, "--home", home] + list(args),
                                  capture_output=True, text=True, encoding="utf-8")
        assert call("validate", "--package", package).returncode == 0
        assert call("install", "--package", package).returncode == 0
        assert call("list").returncode == 0
        result = call("run", "--name", "echo", "hello")
        assert result.returncode == 0, result.stdout + result.stderr
        assert "echo:hello" in result.stdout
        tool = call("run", "--name", "echo", "--tool", "echo", "--args-json", '{"x":1}', "ignored")
        assert tool.returncode == 0, tool.stdout + tool.stderr
        hook = call("hook", "--name", "echo", "--event", "activate")
        assert hook.returncode == 0, hook.stdout + hook.stderr
        assert call("remove", "--name", "echo").returncode == 0
        bad = os.path.join(tmp, "bad")
        os.makedirs(bad)
        write_json(os.path.join(bad, "plugin.json"), {
            "id": "bad", "name": "Bad", "version": "0.1.0", "runtime": "python3",
            "entry": "main.py", "permissions": ["network"],
        })
        open(os.path.join(bad, "main.py"), "w", encoding="utf-8").write("print('bad')\n")
        assert call("validate", "--package", bad).returncode != 0
        print("OK: plugin runtime selftest passed")


def common(parser):
    parser.add_argument("--home", default=DEFAULT_HOME)


def main():
    parser = argparse.ArgumentParser(prog="plugin_runtime.py", description=__doc__)
    sub = parser.add_subparsers(dest="command", required=True)
    p = sub.add_parser("install")
    common(p)
    p.add_argument("--package", required=True)
    p.add_argument("--force", action="store_true")
    p = sub.add_parser("list")
    common(p)
    p = sub.add_parser("run")
    common(p)
    p.add_argument("--name", required=True)
    p.add_argument("--tool", default=None)
    p.add_argument("--args-json", default="{}")
    p.add_argument("extra", nargs=argparse.REMAINDER)
    p = sub.add_parser("host")
    common(p)
    p.add_argument("--name", required=True)
    p.add_argument("--service", required=True)
    p.add_argument("--method", required=True)
    p.add_argument("--args-json", default="{}")
    for name in ("info", "rollback", "logs"):
        p = sub.add_parser(name)
        common(p)
        p.add_argument("--name", required=True)
        if name == "logs":
            p.add_argument("--lines", type=int, default=50)
    p = sub.add_parser("export")
    common(p)
    p.add_argument("--name", required=True)
    p.add_argument("--file", required=True)
    p = sub.add_parser("import")
    common(p)
    p.add_argument("--file", required=True)
    p.add_argument("--force", action="store_true")
    p = sub.add_parser("remove")
    common(p)
    p.add_argument("--name", required=True)
    p = sub.add_parser("validate")
    common(p)
    p.add_argument("--package", required=True)
    p = sub.add_parser("hook")
    common(p)
    p.add_argument("--name", required=True)
    p.add_argument("--event", default="activate")
    p.add_argument("--tool", default=None)
    p.add_argument("--args-json", default="{}")
    sub.add_parser("selftest")
    args = parser.parse_args()
    if args.command == "selftest":
        selftest()
        return 0
    if args.command == "install":
        return install(args)
    if args.command == "list":
        return list_plugins(args)
    if args.command == "run":
        return run_plugin(args)
    if args.command == "remove":
        return remove(args)
    if args.command == "validate":
        return validate(args)
    if args.command == "info":
        return info_plugin(args)
    if args.command == "export":
        return export_plugin(args)
    if args.command == "import":
        return import_plugin(args)
    if args.command == "rollback":
        return rollback_plugin(args)
    if args.command == "logs":
        return plugin_logs(args)
    if args.command == "hook":
        return run_hook(args)
    if args.command == "host":
        return run_host_call(args)
    return 2


if __name__ == "__main__":
    raise SystemExit(main())
