#!/usr/bin/env python3
"""检查 APK 里所有原生二进制的 16 KB 页大小支持。

Android 15/16 在 16 KB 页大小的设备上,ELF 可执行文件与 .so 的 PT_LOAD 段必须按
0x4000 (16 KB) 对齐,否则装载失败(沙盒、OCR、proot 全起不来)。

检查对象:
  1. app/src/main/jniLibs/**/*.so
  2. app/src/main/assets/runtime/rootfs.tar.xz 里的每个 ELF 文件
  3. (可选)构建出来的 APK 里 lib/**/*.so —— 传入 APK 路径时一并检查

用法:
  python tools/check-16kb.py [app-acs3.apk]
退出码 0 = 全部 16 KB 对齐;1 = 发现未对齐的 ELF(打印清单)。
说明:32 位 ELF(armeabi-v7a / x86)不在 16 KB 页设备上运行,只报告不判错。
"""
import os
import struct
import sys
import tarfile
import zipfile

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
PAGE = 0x4000


def elf_load_aligns(data):
    """返回 (bitness, [p_align of PT_LOAD...]) 或 None(不是 ELF)"""
    if len(data) < 64 or data[:4] != b"\x7fELF":
        return None
    cls = data[4]
    endian = "<" if data[5] == 1 else ">"
    if cls == 2:
        e_phoff = struct.unpack_from(endian + "Q", data, 32)[0]
        e_phentsize = struct.unpack_from(endian + "H", data, 54)[0]
        e_phnum = struct.unpack_from(endian + "H", data, 56)[0]
        out = []
        for i in range(e_phnum):
            off = e_phoff + i * e_phentsize
            if off + e_phentsize > len(data):
                break
            p_type = struct.unpack_from(endian + "I", data, off)[0]
            p_align = struct.unpack_from(endian + "Q", data, off + 48)[0]
            if p_type == 1:
                out.append(p_align)
        return 64, out
    else:
        e_phoff = struct.unpack_from(endian + "I", data, 28)[0]
        e_phentsize = struct.unpack_from(endian + "H", data, 42)[0]
        e_phnum = struct.unpack_from(endian + "H", data, 44)[0]
        out = []
        for i in range(e_phnum):
            off = e_phoff + i * e_phentsize
            if off + e_phentsize > len(data):
                break
            p_type = struct.unpack_from(endian + "I", data, off)[0]
            p_align = struct.unpack_from(endian + "I", data, off + 28)[0]
            if p_type == 1:
                out.append(p_align)
        return 32, out


def report(name, data):
    parsed = elf_load_aligns(data)
    if parsed is None:
        return None
    bits, aligns = parsed
    if not aligns:
        return None
    ok = all(a >= PAGE for a in aligns)
    return bits, ok, aligns


def main():
    apk = sys.argv[1] if len(sys.argv) > 1 else None
    bad = []
    checked64 = 0
    checked32 = 0

    jni = os.path.join(ROOT, "app", "src", "main", "jniLibs")
    if os.path.isdir(jni):
        for dirpath, _, files in os.walk(jni):
            for name in files:
                if name.endswith(".so"):
                    p = os.path.join(dirpath, name)
                    with open(p, "rb") as f:
                        r = report(p, f.read())
                    if r is None:
                        continue
                    bits, ok, aligns = r
                    if bits == 64:
                        checked64 += 1
                        if not ok:
                            bad.append((os.path.relpath(p, ROOT), aligns))
                    else:
                        checked32 += 1

    rootfs = os.path.join(ROOT, "app", "src", "main", "assets", "runtime", "rootfs.tar.xz")
    if os.path.isfile(rootfs):
        with tarfile.open(rootfs, "r:xz") as t:
            for m in t:
                if not m.isfile() or m.size < 64 or m.size > 200_000_000:
                    continue
                f = t.extractfile(m)
                if f is None:
                    continue
                head = f.read(4096)
                r = report(m.name, head)
                if r is None:
                    continue
                bits, ok, aligns = r
                if bits == 64:
                    checked64 += 1
                    if not ok:
                        bad.append(("rootfs:" + m.name, aligns))
                else:
                    checked32 += 1

    if apk:
        if not os.path.isfile(apk):
            print("APK 不存在: " + apk)
            return 1
        with zipfile.ZipFile(apk) as z:
            for info in z.infolist():
                if info.filename.startswith("lib/") and info.filename.endswith(".so"):
                    r = report(info.filename, z.read(info))
                    if r is None:
                        continue
                    bits, ok, aligns = r
                    if bits == 64:
                        checked64 += 1
                        if not ok:
                            bad.append(("apk:" + info.filename, aligns))
                    else:
                        checked32 += 1

    print("16KB 检查: 64 位 ELF %d 个(含 rootfs / APK), 32 位跳过 %d 个" % (checked64, checked32))
    if bad:
        print("以下 ELF 未按 16 KB 对齐(Android 15/16 的 16KB 页设备上会装载失败):")
        for name, aligns in bad:
            print("  %s  PT_LOAD align=%s" % (name, [hex(a) for a in aligns]))
        return 1
    print("全部 64 位 ELF 已按 16 KB 对齐")
    return 0


if __name__ == "__main__":
    sys.exit(main())
