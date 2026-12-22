#!/usr/bin/env python3
# SPDX-License-Identifier: Apache-2.0
"""ACS backup runtime: full backup, preview, restore, optional password encryption.

Usage: backup_runtime.py create --file backup.acs [--password p]
       backup_runtime.py preview --file backup.acs [--password p]
       backup_runtime.py restore --file backup.acs --confirm [--password p]
       backup_runtime.py selftest
"""
import argparse
import glob
import hashlib
import hmac
import json
import os
import shutil
import struct
import tempfile
import zipfile

LEGACY_MAGIC = b"ACSB1"
MAGIC = b"ACSB2"
ROOTS = [("plugins", "/opt/mika/plugins"), ("presets", "/opt/mika/presets")]


def out(payload, code=0):
    print(json.dumps(payload, ensure_ascii=False, indent=2))
    return code


def _key(password, salt):
    return hashlib.scrypt(password, salt=salt, n=2**14, r=8, p=1, dklen=32)


def _keystream(key, nonce, size):
    out = bytearray()
    counter = 0
    while len(out) < size:
        out.extend(hmac.new(key, nonce + struct.pack(">I", counter), hashlib.sha256).digest())
        counter += 1
    return bytes(out[:size])


def _xtime(a):
    a <<= 1
    if a & 0x100:
        a ^= 0x11B
    return a & 0xFF


def _gmul(a, b):
    p = 0
    for _ in range(8):
        if b & 1:
            p ^= a
        a = _xtime(a)
        b >>= 1
    return p


def _ginv(a):
    if a == 0:
        return 0
    r, base, e = 1, a, 254
    while e:
        if e & 1:
            r = _gmul(r, base)
        base = _gmul(base, base)
        e >>= 1
    return r


def _rotl8(x, n):
    return ((x << n) | (x >> (8 - n))) & 0xFF


def _make_sbox():
    out = []
    for x in range(256):
        y = _ginv(x)
        out.append(y ^ _rotl8(y, 1) ^ _rotl8(y, 2) ^ _rotl8(y, 3) ^ _rotl8(y, 4) ^ 0x63)
    return out


_SBOX = _make_sbox()
_RCON = [0x01, 0x02, 0x04, 0x08, 0x10, 0x20, 0x40, 0x80, 0x1B, 0x36]


def _aes256_round_keys(key):
    nk, nr = 8, 14
    w = [list(key[i:i + 4]) for i in range(0, 32, 4)]
    for i in range(nk, 4 * (nr + 1)):
        t = w[i - 1][:]
        if i % nk == 0:
            t = [_SBOX[b] for b in t[1:] + t[:1]]
            t[0] ^= _RCON[i // nk - 1]
        elif i % nk == 4:
            t = [_SBOX[b] for b in t]
        w.append([w[i - nk][j] ^ t[j] for j in range(4)])
    return [sum(w[r * 4:r * 4 + 4], []) for r in range(nr + 1)]


def _aes256_encrypt_block(block, round_keys):
    s = list(block)
    def add(rk):
        for i in range(16):
            s[i] ^= rk[i]
    add(round_keys[0])
    for rnd in range(1, 15):
        s = [_SBOX[x] for x in s]
        # ShiftRows in column-major AES state
        s = [s[0], s[5], s[10], s[15],
             s[4], s[9], s[14], s[3],
             s[8], s[13], s[2], s[7],
             s[12], s[1], s[6], s[11]]
        if rnd != 14:
            for c in range(4):
                i = c * 4
                a, b, cc, d = s[i:i + 4]
                t = a ^ b ^ cc ^ d
                s[i] = a ^ t ^ _xtime(a ^ b)
                s[i + 1] = b ^ t ^ _xtime(b ^ cc)
                s[i + 2] = cc ^ t ^ _xtime(cc ^ d)
                s[i + 3] = d ^ t ^ _xtime(d ^ a)
        add(round_keys[rnd])
    return bytes(s)


def _gf128_mul(x, y):
    z, v = 0, y
    for i in range(128):
        if x & (1 << (127 - i)):
            z ^= v
        v = (v >> 1) ^ (0xE1 << 120) if v & 1 else v >> 1
    return z


def _ghash(h, data):
    y = 0
    for i in range(0, len(data), 16):
        block = int.from_bytes(data[i:i + 16].ljust(16, b"\0"), "big")
        y = _gf128_mul(y ^ block, h)
    return y


def _aes_gcm_encrypt(key, nonce, plaintext, aad):
    rk = _aes256_round_keys(key)
    h = int.from_bytes(_aes256_encrypt_block(b"\0" * 16, rk), "big")
    j0 = nonce + b"\0\0\0\1"
    ctr = nonce + b"\0\0\0\2"
    stream = bytearray()
    for i in range(0, len(plaintext), 16):
        stream.extend(_aes256_encrypt_block(ctr, rk))
        n = int.from_bytes(ctr[-4:], "big") + 1
        ctr = ctr[:-4] + n.to_bytes(4, "big")
    ct = bytes(a ^ b for a, b in zip(plaintext, stream[:len(plaintext)]))
    pad = lambda x: x + b"\0" * ((16 - len(x) % 16) % 16)
    lengths = (len(aad) * 8).to_bytes(8, "big") + (len(ct) * 8).to_bytes(8, "big")
    tag = _ghash(h, pad(aad) + pad(ct) + lengths) ^ int.from_bytes(_aes256_encrypt_block(j0, rk), "big")
    return ct + tag.to_bytes(16, "big")


def _aes_gcm_decrypt(key, nonce, payload, aad):
    if len(payload) < 16:
        raise ValueError("truncated backup")
    ct, tag = payload[:-16], payload[-16:]
    rk = _aes256_round_keys(key)
    h = int.from_bytes(_aes256_encrypt_block(b"\0" * 16, rk), "big")
    j0 = nonce + b"\0\0\0\1"
    pad = lambda x: x + b"\0" * ((16 - len(x) % 16) % 16)
    lengths = (len(aad) * 8).to_bytes(8, "big") + (len(ct) * 8).to_bytes(8, "big")
    expected = (_ghash(h, pad(aad) + pad(ct) + lengths) ^ int.from_bytes(
        _aes256_encrypt_block(j0, rk), "big")).to_bytes(16, "big")
    if not hmac.compare_digest(tag, expected):
        raise ValueError("bad password or corrupt backup")
    ctr = nonce + b"\0\0\0\2"
    stream = bytearray()
    for i in range(0, len(ct), 16):
        stream.extend(_aes256_encrypt_block(ctr, rk))
        n = int.from_bytes(ctr[-4:], "big") + 1
        ctr = ctr[:-4] + n.to_bytes(4, "big")
    return bytes(a ^ b for a, b in zip(ct, stream[:len(ct)]))


def encrypt(data, password):
    salt = os.urandom(16)
    nonce = os.urandom(12)
    key = _key(password, salt)
    cipher = _aes_gcm_encrypt(key, nonce, data, MAGIC + salt + nonce)
    return MAGIC + salt + nonce + cipher


def decrypt(data, password):
    if data.startswith(MAGIC):
        if len(data) < len(MAGIC) + 16 + 12 + 16:
            raise ValueError("bad backup format")
        off = len(MAGIC)
        salt, nonce = data[off:off + 16], data[off + 16:off + 28]
        key = _key(password, salt)
        return _aes_gcm_decrypt(key, nonce, data[off + 28:], MAGIC + salt + nonce)
    if data.startswith(LEGACY_MAGIC) and len(data) >= len(LEGACY_MAGIC) + 16 + 16 + 8 + 32:
        # Backward compatibility for backups created before AES-GCM.
        off = len(LEGACY_MAGIC)
        salt, nonce = data[off:off + 16], data[off + 16:off + 32]
        size = struct.unpack(">Q", data[off + 32:off + 40])[0]
        header = data[:off + 40]
        cipher = data[off + 40:off + 40 + size]
        tag = data[off + 40 + size:]
        if len(cipher) != size:
            raise ValueError("truncated backup")
        key = _key(password, salt)
        if not hmac.compare_digest(tag, hmac.new(key, header + cipher, hashlib.sha256).digest()):
            raise ValueError("bad password or corrupt backup")
        return bytes(a ^ b for a, b in zip(cipher, _keystream(key, nonce, size)))
    raise ValueError("bad backup format")


def create(args):
    with tempfile.TemporaryDirectory() as tmp:
        zip_path = os.path.join(tmp, "payload.zip")
        with zipfile.ZipFile(zip_path, "w", zipfile.ZIP_DEFLATED) as zf:
            for name, root in ROOTS:
                if os.path.isdir(root):
                    for directory, _, files in os.walk(root):
                        for filename in files:
                            full = os.path.join(directory, filename)
                            zf.write(full, os.path.join(name, os.path.relpath(full, root)))
        raw = open(zip_path, "rb").read()
        target = os.path.abspath(args.file)
        os.makedirs(os.path.dirname(target), exist_ok=True)
        payload = encrypt(raw, args.password.encode()) if args.password else raw
        tmp_target = target + ".tmp.%d" % os.getpid()
        with open(tmp_target, "wb") as f:
            f.write(payload)
            f.flush()
            os.fsync(f.fileno())
        os.replace(tmp_target, target)
        return out({"ok": True, "file": target, "bytes": len(payload),
                    "encrypted": bool(args.password), "cipher": "aes-256-gcm" if args.password else "none",
                    "files": len(zipfile.ZipFile(zip_path).namelist())})


def payload(args):
    raw = open(args.file, "rb").read()
    return decrypt(raw, args.password.encode()) if args.password else raw


def preview(args):
    raw = open(args.file, "rb").read()
    with tempfile.TemporaryDirectory() as tmp:
        p = os.path.join(tmp, "payload.zip")
        open(p, "wb").write(payload(args))
        with zipfile.ZipFile(p) as zf:
            names = zf.namelist()
            backup = {}
            for info in zf.infolist():
                if info.is_dir():
                    continue
                backup[info.filename] = hashlib.sha256(zf.read(info)).hexdigest()
        live = {}
        for name, root in ROOTS:
            if not os.path.isdir(root):
                continue
            for base, _dirs, files in os.walk(root):
                for filename in files:
                    path = os.path.join(base, filename)
                    rel = os.path.relpath(path, root).replace(os.sep, "/")
                    with open(path, "rb") as f:
                        live[name + "/" + rel] = hashlib.sha256(f.read()).hexdigest()
        added = sorted(set(backup) - set(live))
        missing = sorted(set(live) - set(backup))
        changed = sorted(k for k in set(backup) & set(live) if backup[k] != live[k])
        unchanged = len(set(backup) & set(live)) - len(changed)
        return out({"ok": True, "file": os.path.abspath(args.file), "encrypted": bool(args.password),
                    "cipher": "aes-256-gcm" if args.password and raw.startswith(MAGIC) else ("legacy" if args.password else "none"),
                    "count": len(names), "entries": names[:200],
                    "diff": {"added_in_backup": added[:200], "missing_in_backup": missing[:200],
                             "changed": changed[:200], "unchanged": unchanged}})


def _restore(args):
    if not args.confirm:
        return out({"ok": False, "error": "confirmation_required",
                    "hint": "preview first, then pass --confirm"}, 1)
    # A previous restore may have been killed after moving the live root aside.
    # Recover that root before starting a new restore; never leave a missing
    # plugins/presets directory behind because of process death.
    for _name, root in ROOTS:
        for old in glob.glob(root + ".acs-old.*"):
            if os.path.isdir(root):
                shutil.rmtree(old, ignore_errors=True)
            else:
                shutil.move(old, root)
    with tempfile.TemporaryDirectory() as tmp:
        p = os.path.join(tmp, "payload.zip")
        with open(p, "wb") as f:
            f.write(payload(args))
        staged = os.path.join(tmp, "staged")
        os.makedirs(staged, exist_ok=True)
        staged_hashes = {}
        try:
            with zipfile.ZipFile(p) as zf:
                for name in zf.namelist():
                    if name.startswith("/") or ".." in name.replace("\\", "/").split("/"):
                        return out({"ok": False, "error": "unsafe_archive"}, 1)
                for name, _root in ROOTS:
                    prefix = name + "/"
                    for info in zf.infolist():
                        if info.filename.startswith(prefix) and not info.is_dir():
                            dest = os.path.join(staged, info.filename)
                            os.makedirs(os.path.dirname(dest), exist_ok=True)
                            digest = hashlib.sha256()
                            with zf.open(info) as src, open(dest, "wb") as dst:
                                while True:
                                    chunk = src.read(1024 * 1024)
                                    if not chunk:
                                        break
                                    dst.write(chunk)
                                    digest.update(chunk)
                            staged_hashes[info.filename] = digest.hexdigest()
            # Each root is staged completely before it replaces the live directory.
            # A failure restores the previous directory, so plugin/preset state is never
            # left half-written by an interrupted restore.
            old_paths = {}
            try:
                for name, root in ROOTS:
                    source = os.path.join(staged, name)
                    if not os.path.isdir(source):
                        continue
                    old = root + ".acs-old.%d" % os.getpid()
                    if os.path.exists(root):
                        shutil.move(root, old)
                        old_paths[root] = old
                    shutil.move(source, root)
                # Test-only fault injection: corrupt one restored file after the
                # move so the hash check must fail and roll back the live root.
                if getattr(args, "fault_hash", False) and staged_hashes:
                    filename = next(iter(staged_hashes))
                    name, _, relative = filename.partition("/")
                    root = dict(ROOTS).get(name)
                    if root is not None and relative:
                        with open(os.path.join(root, relative), "ab") as f:
                            f.write(b"fault")
                # Verify every restored file against the bytes read from the
                # archive before dropping the rollback copy.
                for filename, expected in staged_hashes.items():
                    name, _, relative = filename.partition("/")
                    root = dict(ROOTS).get(name)
                    if root is None or not relative:
                        continue
                    live = os.path.join(root, relative)
                    with open(live, "rb") as f:
                        actual = hashlib.sha256()
                        while True:
                            chunk = f.read(1024 * 1024)
                            if not chunk:
                                break
                            actual.update(chunk)
                    if actual.hexdigest() != expected:
                        raise RuntimeError("restore_hash_mismatch:" + filename)
                for old in old_paths.values():
                    shutil.rmtree(old, ignore_errors=True)
            except Exception:
                for root, old in old_paths.items():
                    if os.path.isdir(root):
                        shutil.rmtree(root, ignore_errors=True)
                    if os.path.exists(old):
                        shutil.move(old, root)
                raise
        except zipfile.BadZipFile:
            return out({"ok": False, "error": "invalid_backup"}, 1)
    return out({"ok": True, "restored": [n for n, _ in ROOTS]})


def restore(args):
    """Run one restore at a time; concurrent invocations fail closed."""
    lock_path = ROOTS[0][1] + ".restore.lock"
    os.makedirs(os.path.dirname(lock_path), exist_ok=True)
    lock = open(lock_path, "w")
    try:
        try:
            import fcntl
            try:
                fcntl.flock(lock.fileno(), fcntl.LOCK_EX | fcntl.LOCK_NB)
            except BlockingIOError:
                return out({"ok": False, "error": "restore_in_progress"}, 1)
        except ImportError:
            pass
        return _restore(args)
    finally:
        try:
            import fcntl
            fcntl.flock(lock.fileno(), fcntl.LOCK_UN)
        except Exception:
            pass
        lock.close()


def recover(args):
    """Startup recovery: restore a live root if an interrupted restore left only .acs-old."""
    recovered = []
    for name, root in ROOTS:
        for old in glob.glob(root + ".acs-old.*"):
            if os.path.isdir(root):
                shutil.rmtree(old, ignore_errors=True)
                recovered.append({"root": name, "action": "cleaned_old"})
            else:
                shutil.move(old, root)
                recovered.append({"root": name, "action": "restored_old"})
    return out({"ok": True, "recovered": recovered})


def selftest():
    with tempfile.TemporaryDirectory() as tmp:
        root = os.path.join(tmp, "root")
        os.makedirs(os.path.join(root, "plugins", "demo"))
        open(os.path.join(root, "plugins", "demo", "plugin.json"), "w").write("{}")
        open(os.path.join(root, "plugins", "demo", "large.bin"), "wb").write(os.urandom(2_000_000))
        old = ROOTS
        try:
            ROOTS[:] = [("plugins", os.path.join(root, "plugins")),
                        ("presets", os.path.join(root, "presets"))]
            f = os.path.join(tmp, "b.acs")
            ns = argparse.Namespace(file=f, password="secret")
            import io, contextlib
            captured = io.StringIO()
            with contextlib.redirect_stdout(captured):
                assert create(ns) == 0
                assert preview(ns) == 0
            blob = open(f, "rb").read()
            assert blob.startswith(MAGIC)
            assert len(blob) > 2_000_000
            assert "secret" not in captured.getvalue()
            assert decrypt(blob, b"secret")
            try:
                decrypt(blob, b"wrong")
                raise AssertionError("wrong password accepted")
            except ValueError:
                pass
            bad = os.path.join(tmp, "corrupt.acs")
            open(bad, "wb").write(blob[:-7])
            try:
                decrypt(open(bad, "rb").read(), b"secret")
                raise AssertionError("corrupt archive accepted")
            except ValueError:
                pass
            plugins = os.path.join(root, "plugins")
            old_plugins = plugins + ".acs-old.1"
            os.rename(plugins, old_plugins)
            with contextlib.redirect_stdout(io.StringIO()):
                assert recover(argparse.Namespace()) == 0
            assert os.path.isdir(plugins) and not os.path.exists(old_plugins)
            # A valid restore replaces the live tree; a damaged backup must not touch it.
            restore_ns = argparse.Namespace(file=f, password="secret", confirm=True)
            with contextlib.redirect_stdout(io.StringIO()):
                assert restore(restore_ns) == 0
            marker = os.path.join(plugins, "demo", "large.bin")
            assert os.path.getsize(marker) == 2_000_000
            before_hash_fault = open(marker, "rb").read()
            fault_ns = argparse.Namespace(file=f, password="secret", confirm=True, fault_hash=True)
            try:
                with contextlib.redirect_stdout(io.StringIO()):
                    restore(fault_ns)
                raise AssertionError("hash mismatch accepted")
            except RuntimeError as e:
                assert "restore_hash_mismatch" in str(e)
            assert os.path.exists(marker)
            assert open(marker, "rb").read() == before_hash_fault
            try:
                with contextlib.redirect_stdout(io.StringIO()):
                    restore(argparse.Namespace(file=bad, password="secret", confirm=True))
                raise AssertionError("corrupt restore accepted")
            except ValueError:
                pass
            assert os.path.getsize(marker) == 2_000_000
        finally:
            ROOTS[:] = old
    print("OK: backup runtime selftest passed")


def main():
    p = argparse.ArgumentParser(prog="backup_runtime.py", description=__doc__)
    sub = p.add_subparsers(dest="command", required=True)
    for name in ("create", "preview", "restore"):
        q = sub.add_parser(name)
        q.add_argument("--file", required=True)
        q.add_argument("--password", default=None)
        if name == "restore":
            q.add_argument("--confirm", action="store_true")
    sub.add_parser("recover")
    sub.add_parser("selftest")
    args = p.parse_args()
    if args.command == "selftest":
        selftest()
        return 0
    return {"create": create, "preview": preview, "restore": restore, "recover": recover}[args.command](args)


if __name__ == "__main__":
    raise SystemExit(main())
