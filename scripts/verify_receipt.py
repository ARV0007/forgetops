#!/usr/bin/env python3
"""ForgetOps receipt verifier (Day 14). Works offline, needs only Python 3, shares no code with ForgetOps.

  verify_receipt.py receipt receipt.json [--key ed25519:...]     check one certificate
  verify_receipt.py consistency proof.json --saved old-head.json [--key ...]  check that the log only grew

--key    the Notary's key id, learnt somewhere else (its website, a saved receipt). Without it, this can only
         say "signed by the key inside this receipt", and anyone can make a key.
--saved  a head YOU kept. Without it, the check compares two heads the company gave you just now.
"""
import argparse
import base64
import hashlib
import json
import sys

# ---- Ed25519 verification, straight from RFC 8032 (slow and simple; fine for a handful of signatures)
P = 2 ** 255 - 19
L = 2 ** 252 + 27742317777372353535851937790883648493
D = -121665 * pow(121666, P - 2, P) % P
SQRT_M1 = pow(2, (P - 1) // 4, P)


def recover_x(y, sign):
    if y >= P:
        return None
    x2 = (y * y - 1) * pow(D * y * y + 1, P - 2, P) % P
    if x2 == 0:
        return None if sign else 0
    x = pow(x2, (P + 3) // 8, P)
    if (x * x - x2) % P:
        x = x * SQRT_M1 % P
    if (x * x - x2) % P:
        return None
    return P - x if (x & 1) != sign else x


def add(a, b):
    e = (a[1] - a[0]) * (b[1] - b[0]) % P
    f = (a[1] + a[0]) * (b[1] + b[0]) % P
    g = 2 * a[3] * b[3] * D % P
    h = 2 * a[2] * b[2] % P
    i, j, k, m = f - e, h - g, h + g, f + e
    return i * j % P, m * k % P, j * k % P, i * m % P


def mul(s, q):
    out = (0, 1, 1, 0)
    while s:
        if s & 1:
            out = add(out, q)
        q = add(q, q)
        s >>= 1
    return out


def decompress(raw):
    y = int.from_bytes(raw, "little")
    sign = y >> 255
    y &= (1 << 255) - 1
    x = recover_x(y, sign)
    return None if x is None else (x, y, 1, x * y % P)


BY = 4 * pow(5, P - 2, P) % P
BX = recover_x(BY, 0)
BASE = (BX, BY, 1, BX * BY % P)


def ed25519_ok(public, message, signature):
    if len(public) != 32 or len(signature) != 64:
        return False
    a, r = decompress(public), decompress(signature[:32])
    s = int.from_bytes(signature[32:], "little")
    if a is None or r is None or s >= L:
        return False
    h = int.from_bytes(hashlib.sha512(signature[:32] + public + message).digest(), "little") % L
    left, right = mul(s, BASE), add(r, mul(h, a))
    return (left[0] * right[2] - right[0] * left[2]) % P == 0 and (left[1] * right[2] - right[1] * left[2]) % P == 0


# ---- Merkle proofs, from RFC 9162 section 2.1
def leaf_hash(data):
    return hashlib.sha256(b"\x00" + data).digest()


def node(left, right):
    return hashlib.sha256(b"\x01" + left + right).digest()


def included(index, size, leaf, proof, root):
    if not 0 <= index < size:
        return False
    fn, sn, r = index, size - 1, leaf
    for p in proof:
        if sn == 0:
            return False
        if fn & 1 or fn == sn:
            r = node(p, r)
            while not fn & 1 and fn:
                fn, sn = fn >> 1, sn >> 1
        else:
            r = node(r, p)
        fn, sn = fn >> 1, sn >> 1
    return sn == 0 and r == root


def consistent(first, second, root1, root2, proof):
    if not 1 <= first <= second:
        return False
    if first == second:
        return not proof and root1 == root2
    path = ([root1] if first & (first - 1) == 0 else []) + proof
    if not path:
        return False
    fn, sn = first - 1, second - 1
    while fn & 1:
        fn, sn = fn >> 1, sn >> 1
    fr = sr = path[0]
    for c in path[1:]:
        if sn == 0:
            return False
        if fn & 1 or fn == sn:
            fr, sr = node(c, fr), node(c, sr)
            while not fn & 1 and fn:
                fn, sn = fn >> 1, sn >> 1
        else:
            sr = node(sr, c)
        fn, sn = fn >> 1, sn >> 1
    return sn == 0 and fr == root1 and sr == root2


# ---- the checks
class Checks:
    def __init__(self):
        self.failed = 0

    def __call__(self, name, passed):
        print("  %-4s %s" % ("OK" if passed else "FAIL", name))
        self.failed += not passed

    def done(self):
        print("VALID" if not self.failed else "NOT VALID (%d failed)" % self.failed)
        return 1 if self.failed else 0


def key_id(public_b64):
    return "ed25519:" + hashlib.sha256(base64.b64decode(public_b64)).hexdigest()[:32]


def signed(key, text, signature_b64):
    return ed25519_ok(base64.b64decode(key["publicKey"]), text.encode(), base64.b64decode(signature_b64))


def check_head(check, head, key, name):
    note = "forgetops-log/1\n%d\n%s\n%s\n" % (head["treeSize"], head["rootHash"], head["signedAt"])
    check("%s (size %d) is signed" % (name, head["treeSize"]),
          note == head["note"] and key_id(key["publicKey"]) == head["keyId"] and signed(key, note, head["signature"]))


def verify_receipt(r, expected_key):
    check = Checks()
    body = r["certificateBody"]
    digest = hashlib.sha256(body.encode()).hexdigest()
    check("the certificate matches its SHA-256", digest == r["bodySha256"])
    check("the certificate is signed", key_id(r["key"]["publicKey"]) == r["key"]["keyId"]
          and signed(r["key"], body, r["signature"]))
    if expected_key:
        check("...by the key you expected", r["key"]["keyId"] == expected_key and r["headKey"]["keyId"] == expected_key)
    leaf = leaf_hash((digest + "." + r["signature"]).encode())
    head = r["head"]
    check("it is entry %d of the log" % r["leafIndex"], included(r["leafIndex"], head["treeSize"], leaf,
          [bytes.fromhex(p) for p in r["inclusionProof"]], bytes.fromhex(head["rootHash"])))
    check_head(check, head, r["headKey"], "the log's head")
    b = json.loads(body)
    print("  What it says: score %d, %s, outcome %s, issued %s" % (b["score"]["value"], b["score"]["grade"],
                                                                    b["outcome"], b["issuedAt"]))
    if not expected_key:
        print("  Note: no --key given, so WHO signed it is not checked. Key in the receipt: " + r["key"]["keyId"])
    return check.done()


def verify_consistency(c, saved, expected_key):
    check = Checks()
    check_head(check, c["first"], c["firstKey"], "the older head")
    check_head(check, c["second"], c["secondKey"], "the newer head")
    if expected_key:
        check("...the newer one by the key you expected", c["secondKey"]["keyId"] == expected_key)
    if saved:
        check("the older head is the one you saved", (saved["treeSize"], saved["rootHash"], saved["signature"])
              == (c["first"]["treeSize"], c["first"]["rootHash"], c["first"]["signature"]))
    check("the log of %d entries still starts with the log of %d" % (c["second"]["treeSize"], c["first"]["treeSize"]),
          consistent(c["first"]["treeSize"], c["second"]["treeSize"], bytes.fromhex(c["first"]["rootHash"]),
                     bytes.fromhex(c["second"]["rootHash"]), [bytes.fromhex(p) for p in c["proof"]]))
    if not saved:
        print("  Note: no --saved given, so both heads come from the company. Keep one yourself next time.")
    return check.done()


def main():
    parser = argparse.ArgumentParser(description="Check a ForgetOps receipt offline")
    parser.add_argument("what", choices=["receipt", "consistency"])
    parser.add_argument("file")
    parser.add_argument("--key")
    parser.add_argument("--saved")
    a = parser.parse_args()
    try:
        with open(a.file, encoding="utf-8") as f:
            data = json.load(f)
        saved = None
        if a.saved:
            with open(a.saved, encoding="utf-8") as f:
                saved = json.load(f)
        return verify_receipt(data, a.key) if a.what == "receipt" else verify_consistency(data, saved, a.key)
    except (KeyError, TypeError, ValueError, AttributeError, OSError) as e:
        print("NOT VALID: cannot read it (%s: %s)" % (type(e).__name__, e))
        return 1


if __name__ == "__main__":
    sys.exit(main())
