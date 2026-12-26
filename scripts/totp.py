"""Prints the current one-time code for a demo staff account:  python scripts/totp.py kabir

These secrets belong to the synthetic demo users only. You can also add them to an authenticator app.
"""

import base64
import hashlib
import hmac
import struct
import sys
import time

SECRETS = {
    "riya": "JBSWY3DPEHPK3PXA",
    "arjun": "JBSWY3DPEHPK3PXB",
    "sana": "JBSWY3DPEHPK3PXC",
    "kabir": "JBSWY3DPEHPK3PXD",
    "leela": "JBSWY3DPEHPK3PXE",
}


def code(secret: str, at: float) -> str:
    digest = hmac.new(base64.b32decode(secret), struct.pack(">Q", int(at // 30)), hashlib.sha1).digest()
    offset = digest[-1] & 0xF
    return f"{(struct.unpack('>I', digest[offset:offset + 4])[0] & 0x7FFFFFFF) % 1_000_000:06d}"


if __name__ == "__main__":
    if len(sys.argv) != 2 or sys.argv[1] not in SECRETS:
        sys.exit(f"Usage: python scripts/totp.py [{'|'.join(SECRETS)}]")
    print(f"{code(SECRETS[sys.argv[1]], time.time())}  (valid for {30 - int(time.time() % 30)} more seconds)")
