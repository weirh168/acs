#!/usr/bin/env python3
# SPDX-License-Identifier: Apache-2.0
"""ACS workflow execution engine: sequential, resumable, confirmation-gated.

Usage: workflow_exec.py execute --file workflow.json [--run id] [--approved]
       workflow_exec.py status --run id
       workflow_exec.py selftest
"""
import argparse
import json
import os
import shutil
import subprocess
import sys
import time

DEFAULT_HOME = "/workspace/.acs/workflows"
DEFAULT_RUN = "/opt/mika/skills/skills/creator/scripts/plugin_runtime.py"


def out(payload, code=0):
    print(json.dumps(payload, ensure_ascii=False, indent=2))
    return code


def run_dir(args):
    return os.path.join(args.home or DEFAULT_HOME, args.run or "run")


def load(path):
    with open(path, "r", encoding="utf-8") as f:
        return json.load(f)


def save(path, value):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "w", encoding="utf-8") as f:
        json.dump(value, f, ensure_ascii=False, indent=2)


def execute_step(step, args):
    kind = step.get("type", "shell")
    if kind == "shell":
        cmd = step.get("command")
        if not isinstance(cmd, list) or not cmd:
            return {"ok": False, "error": "command must be a non-empty array"}
        p = subprocess.run(cmd, capture_output=True, text=True, encoding="utf-8",
                           timeout=int(step.get("timeout", 30)))
        return {"ok": p.returncode == 0, "exitCode": p.returncode,
                "output": (p.stdout or "").strip(), "stderr": (p.stderr or "").strip()}
    if kind == "plugin":
        runtime = step.get("runtime") or DEFAULT_RUN
        cmd = [sys.executable, runtime, "run", "--name", step["plugin"],
               "--tool", step["tool"], "--args-json", json.dumps(step.get("args", {}), ensure_ascii=False)]
        p = subprocess.run(cmd, capture_output=True, text=True, encoding="utf-8",
                           timeout=int(step.get("timeout", 30)))
        return {"ok": p.returncode == 0, "output": (p.stdout or "").strip(), "stderr": (p.stderr or "").strip()}
    if kind == "confirm":
        step_id = step.get("id")
        approved = bool(step_id) and step_id in (getattr(args, "approve", None) or [])
        if not args.approved and not approved:
            return {"ok": False, "waiting": True, "message": step.get("message", "需人工确认")}
        return {"ok": True, "approved": True, "message": step.get("message", "已确认")}
    if kind == "note":
        return {"ok": True, "message": step.get("text", "")}
    return {"ok": False, "error": "unknown_step_type", "type": kind}


def execute(args):
    spec = load(args.file)
    run = args.run or spec.get("id") or "run"
    directory = run_dir(args)
    os.makedirs(directory, exist_ok=True)
    state_path = os.path.join(directory, "state.json")
    state = load(state_path) if os.path.isfile(state_path) else {
        "id": run, "status": "running", "steps": [], "startedAt": int(time.time()),
        "file": os.path.abspath(args.file)}
    if state.get("status") == "done":
        # A completed run is immutable. A new execute without --run gets a fresh
        # run id instead of silently returning stale state.
        if args.run:
            return out({"ok": True, "status": "done", "run": run, "steps": state["steps"]})
        run = f"{run}-{int(time.time())}"
        args.run = run
        directory = run_dir(args)
        os.makedirs(directory, exist_ok=True)
        state_path = os.path.join(directory, "state.json")
        state = {"id": run, "status": "running", "steps": [], "startedAt": int(time.time())}
    if state.get("status") == "waiting_confirmation" and state.get("steps"):
        # The waiting step was recorded only as a marker. Remove it and evaluate
        # it again so approving one step cannot skip it.
        state["steps"].pop()
        state["status"] = "running"
    for index, step in enumerate(spec.get("steps", [])):
        if index < len(state["steps"]):
            continue
        result = execute_step(step, args)
        state["steps"].append({"index": index, "id": step.get("id", str(index)),
                               "type": step.get("type", "shell"), "result": result})
        if result.get("waiting"):
            state["status"] = "waiting_confirmation"
            save(state_path, state)
            return out({"ok": False, "status": state["status"], "run": run,
                        "waitingAt": index, "steps": state["steps"]}, 2)
        if not result.get("ok"):
            state["status"] = "failed"
            state["failedAt"] = index
            save(state_path, state)
            return out({"ok": False, "status": "failed", "run": run,
                        "failedAt": index, "steps": state["steps"]}, 1)
        save(state_path, state)
    state["status"] = "done"
    state["finishedAt"] = int(time.time())
    save(state_path, state)
    return out({"ok": True, "status": "done", "run": run, "steps": state["steps"]})


def status(args):
    path = os.path.join(run_dir(args), "state.json")
    if not os.path.isfile(path):
        return out({"ok": False, "error": "run_not_found"}, 1)
    return out({"ok": True, "run": args.run, "state": load(path)})


def scan(args):
    root = args.home or DEFAULT_HOME
    pending = []
    if os.path.isdir(root):
        for entry in sorted(os.listdir(root)):
            path = os.path.join(root, entry, "state.json")
            if not os.path.isfile(path):
                continue
            try:
                state = load(path)
            except Exception:
                continue
            if state.get("status") in ("running", "waiting_confirmation"):
                pending.append({
                    "run": entry,
                    "status": state.get("status"),
                    "file": state.get("file"),
                    "steps": len(state.get("steps", [])),
                })
    return out({"ok": True, "pending": pending})


def recover(args):
    """Resume every pending run that still has its workflow file.

    A confirmation step remains a waiting state; no global approval is invented
    during recovery. This is safe to call on every app start.
    """
    scanned = scan(args)
    # scan() prints; recover needs the same data, so recompute from disk silently.
    root = args.home or DEFAULT_HOME
    resumed = []
    for entry in sorted(os.listdir(root)) if os.path.isdir(root) else []:
        state_path = os.path.join(root, entry, "state.json")
        if not os.path.isfile(state_path):
            continue
        state = load(state_path)
        if state.get("status") not in ("running", "waiting_confirmation"):
            continue
        file = state.get("file")
        if not file or not os.path.isfile(file):
            continue
        ns = argparse.Namespace(file=file, home=root, run=entry, approved=False, approve=[])
        resumed.append({"run": entry, "status": state.get("status")})
        execute(ns)
    return out({"ok": True, "resumed": resumed})


def selftest():
    import tempfile
    with tempfile.TemporaryDirectory() as tmp:
        spec = os.path.join(tmp, "workflow.json")
        save(spec, {"id": "selftest", "steps": [
            {"id": "hello", "type": "note", "text": "ok"},
            {"id": "stop", "type": "confirm", "message": "confirm"},
            {"id": "after", "type": "note", "text": "done"},
        ]})
        ns = argparse.Namespace(file=spec, home=tmp, run="t", approved=False)
        import io, contextlib
        buf = io.StringIO()
        with contextlib.redirect_stdout(buf):
            assert execute(ns) == 2
        ns.approved = True
        buf = io.StringIO()
        with contextlib.redirect_stdout(buf):
            assert execute(ns) == 0
        state = load(os.path.join(tmp, "t", "state.json"))
        assert state["status"] == "done" and len(state["steps"]) == 3
        # per-step approval, and a new run after done must not reuse done state
        spec2 = os.path.join(tmp, "workflow2.json")
        save(spec2, {"id": "selftest2", "steps": [
            {"id": "one", "type": "confirm"},
            {"id": "two", "type": "confirm"},
        ]})
        ns2 = argparse.Namespace(file=spec2, home=tmp, run="p", approved=False, approve=["one"])
        buf = io.StringIO()
        with contextlib.redirect_stdout(buf):
            assert execute(ns2) == 2
        state2 = load(os.path.join(tmp, "p", "state.json"))
        assert state2["status"] == "waiting_confirmation" and len(state2["steps"]) == 2
        # Recovery must keep a confirmation pending; it must never invent approval.
        buf = io.StringIO()
        with contextlib.redirect_stdout(buf):
            recover(argparse.Namespace(home=tmp))
        state2 = load(os.path.join(tmp, "p", "state.json"))
        assert state2["status"] == "waiting_confirmation" and len(state2["steps"]) == 2
        ns2.approve = ["two"]
        buf = io.StringIO()
        with contextlib.redirect_stdout(buf):
            assert execute(ns2) == 0
        state2 = load(os.path.join(tmp, "p", "state.json"))
        assert state2["status"] == "done" and len(state2["steps"]) == 2
    print("OK: workflow executor selftest passed")


def main():
    p = argparse.ArgumentParser(prog="workflow_exec.py", description=__doc__)
    sub = p.add_subparsers(dest="command", required=True)
    for name in ("execute",):
        q = sub.add_parser(name)
        q.add_argument("--file", required=True)
        q.add_argument("--home", default=DEFAULT_HOME)
        q.add_argument("--run", default=None)
        q.add_argument("--approved", action="store_true", help="Legacy global approval; prefer --approve <step-id>.")
        q.add_argument("--approve", action="append", default=[], metavar="STEP", help="Approve only this confirm step id; repeatable.")
    q = sub.add_parser("status")
    q.add_argument("--home", default=DEFAULT_HOME)
    q.add_argument("--run", required=True)
    q = sub.add_parser("scan")
    q.add_argument("--home", default=DEFAULT_HOME)
    q = sub.add_parser("recover")
    q.add_argument("--home", default=DEFAULT_HOME)
    sub.add_parser("selftest")
    args = p.parse_args()
    if args.command == "selftest":
        selftest()
        return 0
    if args.command == "execute":
        return execute(args)
    if args.command == "scan":
        return scan(args)
    if args.command == "recover":
        return recover(args)
    return status(args)


if __name__ == "__main__":
    raise SystemExit(main())
