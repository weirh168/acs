#!/usr/bin/env python3
"""Generate ACS-6 offline license codes with the ECDSA signing key.

The private key never enters the APK. Keep it offline and backed up; the app
only embeds the corresponding P-256 public key.
"""

import argparse
import base64
import datetime as dt
import pathlib
import re
import secrets

from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec


ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"


def signing_key(path: pathlib.Path):
    data = path.read_bytes()
    return serialization.load_pem_private_key(data, password=None)


def sign_payload(key, payload: str) -> str:
    sig = key.sign(payload.encode("utf-8"), ec.ECDSA(hashes.SHA256()))
    return base64.urlsafe_b64encode(sig).rstrip(b"=").decode("ascii")


def main() -> None:
    default_key = pathlib.Path(__file__).resolve().parent.parent / "license-signing-private.pem"
    parser = argparse.ArgumentParser(description="Generate ACS-6 offline activation code")
    parser.add_argument("--plan", choices=["T", "M", "P"], default="T")
    parser.add_argument("--days", type=int, default=0)
    parser.add_argument("--device", required=True, help="6-hex device fingerprint")
    parser.add_argument("--count", type=int, default=1)
    parser.add_argument("--key", type=pathlib.Path, default=default_key)
    args = parser.parse_args()

    device = args.device.strip().upper()
    if not re.fullmatch(r"[0-9A-F]{6}", device):
        raise SystemExit("设备码必须是 6 位十六进制,例如 7A3F21")
    days = args.days
    if days <= 0:
        days = 3 if args.plan == "T" else 30
    if args.count <= 0:
        raise SystemExit("--count 必须大于 0")

    key = signing_key(args.key)
    expiry = (dt.datetime.now() + dt.timedelta(days=days)).strftime("%Y%m%d")
    plan_name = {"T": "Trial 3d", "M": "Monthly 10", "P": "Pro 30"}[args.plan]

    for _ in range(args.count):
        rand = "".join(secrets.choice(ALPHABET) for _ in range(4))
        payload = f"{args.plan}{expiry}{rand}{device}"
        code = f"{payload}.{sign_payload(key, payload)}"
        print(f"{code}   [{plan_name} | expires {expiry} | device {device}]")


if __name__ == "__main__":
    main()
