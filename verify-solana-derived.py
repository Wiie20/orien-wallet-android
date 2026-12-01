#!/usr/bin/env python3
"""Independent verification of the DESKTOP Solana derivation that the
Android wallet adopts in v0.9.4 (PROTOCOL.md §39): one Orien phrase
controls a Solana account, derived exactly as the official desktop
wallet derives it —

    seed   = phrase::account_seed(master, 1)
           = BLAKE3(0x49 || master || 1u32-LE)          (Tag::WalletAccount)
    secret = blake3::derive_key(
               "orien wallet solana 2026-11-16 ed25519", seed)
    address = base58(ed25519 public key of secret)

Reimplemented from the Rust source text only (crates/net/src/
phrase.rs, crates/crypto/src/hash.rs, crates/net/src/keys.rs
Wallet::solana_secret, crates/swap/src/solana.rs Keypair) in pure
Python + the blake3 module — sharing no code with the bridge. The
ed25519 point multiplication is the RFC 8032 reference algorithm,
written out here; it is PROVEN below against the published §30
vector (the SLIP-0010 test key 37df…b445 must yield the PyNaCl
address HAgk14JpMQLgt6rVgv7cBQFJWFto5Dqxi472uT3DKpqk) before it is
trusted for the derived vector.

The test master is a throwaway: BLAKE3 of a labelled string. Its
phrase, secret and address are test material and are printed so
the bridge's cargo tests can pin them (§39).
"""
from blake3 import blake3

BASE = "/home/hatch/workspace/orien-wallet-apk"
WORDS = [w.strip() for w in open(f"{BASE}/orien-src/crates/net/src/words.txt") if w.strip()]
assert len(WORDS) == 2048

TAG_PHRASE = 0x48
TAG_ACCOUNT = 0x49
SOLANA_CONTEXT = "orien wallet solana 2026-11-16 ed25519"

# ------------------------------------------------------------ ed25519
# RFC 8032 reference point arithmetic (pure Python, no libraries).

_Q = 2**255 - 19
_L = 2**252 + 27742317777372353535851937790883648493
_D = -121665 * pow(121666, _Q - 2, _Q) % _Q
_I = pow(2, (_Q - 1) // 4, _Q)


def _xrecover(y):
    xx = (y * y - 1) * pow(_D * y * y + 1, _Q - 2, _Q) % _Q
    x = pow(xx, (_Q + 3) // 8, _Q)
    if (x * x - xx) % _Q != 0:
        x = x * _I % _Q
    if x % 2 != 0:
        x = _Q - x
    return x


_BY = 4 * pow(5, _Q - 2, _Q) % _Q
_B = (_xrecover(_BY), _BY)


def _edwards(p, q):
    x1, y1 = p
    x2, y2 = q
    denom = pow(1 + _D * x1 * x2 * y1 * y2, _Q - 2, _Q)
    x3 = (x1 * y2 + x2 * y1) * denom % _Q
    denom2 = pow(1 - _D * x1 * x2 * y1 * y2, _Q - 2, _Q)
    y3 = (y1 * y2 + x1 * x2) * denom2 % _Q
    return x3, y3


def _scalarmult(p, e):
    if e == 0:
        return 0, 1
    q = _scalarmult(p, e // 2)
    q = _edwards(q, q)
    if e & 1:
        q = _edwards(q, p)
    return q


def ed25519_public_key(seed32):
    """The 32-byte public key for a 32-byte ed25519 secret seed,
    exactly as ed25519-dalek's SigningKey::from_bytes derives it:
    SHA-512 of the seed, clamp the first half, multiply the base
    point, encode y with the sign of x in the top bit."""
    import hashlib

    h = hashlib.sha512(seed32).digest()
    a = int.from_bytes(h[:32], "little")
    a &= (1 << 254) - 8
    a |= 1 << 254
    x, y = _scalarmult(_B, a)
    bits = [(y >> i) & 1 for i in range(255)] + [x & 1]
    out = bytearray(32)
    for i, bit in enumerate(bits):
        out[i // 8] |= bit << (i % 8)
    return bytes(out)


_B58 = "123456789ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz"


def base58(data):
    n = int.from_bytes(data, "big")
    text = ""
    while n > 0:
        n, r = divmod(n, 58)
        text = _B58[r] + text
    pad = len(data) - len(data.lstrip(b"\x00"))
    return "1" * pad + (text or "")


def solana_address(secret32):
    return base58(ed25519_public_key(secret32))


# ------------------------------------------------------------ prove the
# ed25519 + base58 half against the published §30 vector first.

_S30_KEY = bytes.fromhex(
    "37df573b3ac4ad5b522e064e25b63ea16bcbe79d449e81a0268d1047948bb445"
)
_S30_ADDRESS = "HAgk14JpMQLgt6rVgv7cBQFJWFto5Dqxi472uT3DKpqk"
got = solana_address(_S30_KEY)
assert got == _S30_ADDRESS, f"ed25519/base58 self-check FAILED: {got} != {_S30_ADDRESS}"
print("self-check: pure-Python ed25519 + base58 reproduce the §30 PyNaCl vector — OK")

# ------------------------------------------------------------ the chain

def H(tag, *parts):
    h = blake3()
    h.update(bytes([tag]))
    for p in parts:
        h.update(p)
    return h.digest()


def phrase_of(master):
    check = H(TAG_PHRASE, master)[0]
    bits = []
    for byte in master:
        bits.extend((byte >> i) & 1 for i in range(7, -1, -1))
    bits.extend((check >> i) & 1 for i in range(7, -1, -1))
    words = []
    for i in range(0, 264, 11):
        idx = 0
        for bit in bits[i:i + 11]:
            idx = (idx << 1) | bit
        words.append(WORDS[idx])
    return " ".join(words)


def derived_address(master):
    seed = H(TAG_ACCOUNT, master, (1).to_bytes(4, "little"))
    secret = blake3(seed, derive_key_context=SOLANA_CONTEXT).digest()
    return secret, solana_address(secret)


MASTER = blake3(b"orien wallet android v0.9.4 solana derivation test vector").digest()
PHRASE = phrase_of(MASTER)
SECRET, ADDRESS = derived_address(MASTER)

print(f"test master (hex): {MASTER.hex()}")
print(f"test phrase: {PHRASE}")
print(f"derived secret (hex): {SECRET.hex()}")
print(f"derived Solana address: {ADDRESS}")
print(f"its USDC ATA is computed by the bridge's pinned ATA code (see cargo tests)")
