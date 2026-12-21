"""ACS-6 发码工具(Windows 图形界面)。

只负责把设备码交给 make-license.py 并用现有私钥签名；
私钥不写进本文件，默认读项目根目录的 license-signing-private.pem。
"""

from __future__ import annotations

import pathlib
import re
import subprocess
import sys
import tkinter as tk
from tkinter import filedialog, messagebox, ttk


TOOLS = pathlib.Path(__file__).resolve().parent
PROJECT = TOOLS.parent
CLI = TOOLS / "make-license.py"
DESKTOP_BACKUP = pathlib.Path.home() / "Desktop" / "ACS-6签名备份" / "license-signing-private.pem"

PLANS = [
    ("T", "T - 3 天试用"),
    ("M", "M - 月付（10 元/月）"),
    ("P", "P - Pro（30 元/月）"),
]


def default_key_path() -> pathlib.Path:
    for p in (PROJECT / "license-signing-private.pem", DESKTOP_BACKUP):
        if p.is_file():
            return p
    return PROJECT / "license-signing-private.pem"


class LicenseTool:
    def __init__(self, root: tk.Tk) -> None:
        self.root = root
        root.title("ACS-6 激活码生成器")
        root.geometry("760x540")
        root.minsize(640, 440)

        self.device = tk.StringVar()
        self.plan = tk.StringVar(value=PLANS[1][1])
        self.days = tk.StringVar(value="30")
        self.count = tk.StringVar(value="1")
        self.key_path = tk.StringVar(value=str(default_key_path()))
        self.status = tk.StringVar(value="填写设备码后点「生成」。")

        outer = ttk.Frame(root, padding=14)
        outer.pack(fill="both", expand=True)
        outer.columnconfigure(1, weight=1)

        ttk.Label(outer, text="设备码（6 位十六进制）").grid(row=0, column=0, sticky="w", pady=4)
        device_entry = ttk.Entry(outer, textvariable=self.device, width=24)
        device_entry.grid(row=0, column=1, sticky="w", pady=4)
        ttk.Label(outer, text="在 ACS-6 会员弹窗里复制设备码").grid(row=0, column=2, sticky="w", padx=(8, 0))

        ttk.Label(outer, text="授权档位").grid(row=1, column=0, sticky="w", pady=4)
        plan_box = ttk.Combobox(outer, textvariable=self.plan, values=[p[1] for p in PLANS], state="readonly", width=24)
        plan_box.grid(row=1, column=1, sticky="w", pady=4)
        plan_box.bind("<<ComboboxSelected>>", self._plan_changed)

        ttk.Label(outer, text="有效天数").grid(row=2, column=0, sticky="w", pady=4)
        ttk.Spinbox(outer, from_=1, to=3650, textvariable=self.days, width=8).grid(row=2, column=1, sticky="w", pady=4)

        ttk.Label(outer, text="生成数量").grid(row=3, column=0, sticky="w", pady=4)
        ttk.Spinbox(outer, from_=1, to=100, textvariable=self.count, width=8).grid(row=3, column=1, sticky="w", pady=4)

        ttk.Label(outer, text="签名私钥").grid(row=4, column=0, sticky="w", pady=4)
        ttk.Entry(outer, textvariable=self.key_path).grid(row=4, column=1, sticky="ew", pady=4)
        ttk.Button(outer, text="选择…", command=self._choose_key).grid(row=4, column=2, sticky="w", padx=(8, 0))

        ttk.Button(outer, text="生成激活码", command=self.generate).grid(
            row=5, column=0, columnspan=3, sticky="ew", pady=(12, 8)
        )

        ttk.Label(outer, text="激活码（已自动复制到剪贴板）").grid(row=6, column=0, columnspan=3, sticky="w")
        self.output = tk.Text(outer, height=9, wrap="word", font=("Consolas", 10))
        self.output.grid(row=7, column=0, columnspan=3, sticky="nsew", pady=(4, 8))
        outer.rowconfigure(7, weight=1)

        buttons = ttk.Frame(outer)
        buttons.grid(row=8, column=0, columnspan=3, sticky="ew")
        ttk.Button(buttons, text="复制全部", command=self.copy_all).pack(side="left")
        ttk.Button(buttons, text="清空", command=self.clear).pack(side="left", padx=(8, 0))
        ttk.Label(buttons, textvariable=self.status).pack(side="left", padx=(14, 0))

        device_entry.focus_set()
        root.bind("<Return>", lambda _e: self.generate())

    def _plan_code(self) -> str:
        selected = self.plan.get()
        return next((code for code, label in PLANS if label == selected), "M")

    def _plan_changed(self, _event=None) -> None:
        self.days.set("3" if self._plan_code() == "T" else "30")

    def _choose_key(self) -> None:
        picked = filedialog.askopenfilename(
            title="选择 license-signing-private.pem",
            initialdir=str(pathlib.Path(self.key_path.get()).parent),
            filetypes=[("PEM 私钥", "*.pem"), ("所有文件", "*.*")],
        )
        if picked:
            self.key_path.set(picked)

    def _run_cli(self) -> tuple[list[str], str]:
        device = self.device.get().strip().upper()
        if not re.fullmatch(r"[0-9A-F]{6}", device):
            raise ValueError("设备码必须是 6 位十六进制，例如 BE1CF3")
        try:
            days = int(self.days.get().strip())
            count = int(self.count.get().strip())
        except ValueError:
            raise ValueError("有效天数和生成数量必须是整数")
        if days <= 0 or count <= 0 or count > 100:
            raise ValueError("有效天数必须 > 0，生成数量必须在 1~100 之间")
        key = pathlib.Path(self.key_path.get().strip())
        if not key.is_file():
            raise FileNotFoundError(f"找不到签名私钥：{key}")

        args = [
            sys.executable,
            str(CLI),
            "--plan", self._plan_code(),
            "--device", device,
            "--days", str(days),
            "--count", str(count),
            "--key", str(key),
        ]
        kwargs = {"capture_output": True, "text": True, "encoding": "utf-8", "errors": "replace"}
        if sys.platform == "win32":
            kwargs["creationflags"] = 0x08000000  # 不闪黑框
        result = subprocess.run(args, **kwargs)
        if result.returncode != 0:
            raise RuntimeError(result.stderr.strip() or result.stdout.strip() or "发码脚本执行失败")
        codes = []
        for line in result.stdout.splitlines():
            first = line.strip().split(maxsplit=1)[0] if line.strip() else ""
            if first and "." in first:
                codes.append(first)
        if not codes:
            raise RuntimeError("发码脚本没有返回激活码")
        return codes, device

    def generate(self) -> None:
        try:
            codes, device = self._run_cli()
        except Exception as exc:  # 界面直接显示可操作错误
            self.status.set("生成失败")
            messagebox.showerror("生成失败", str(exc))
            return
        self.output.delete("1.0", "end")
        self.output.insert("1.0", "\n".join(codes))
        self.copy_all()
        self.status.set(f"已生成 {len(codes)} 枚（设备 {device}），已复制到剪贴板。")

    def copy_all(self) -> None:
        text = self.output.get("1.0", "end-1c").strip()
        if not text:
            return
        self.root.clipboard_clear()
        self.root.clipboard_append(text)
        self.status.set("已复制到剪贴板。")

    def clear(self) -> None:
        self.output.delete("1.0", "end")
        self.status.set("已清空。")


def main() -> None:
    root = tk.Tk()
    LicenseTool(root)
    root.mainloop()


if __name__ == "__main__":
    main()
