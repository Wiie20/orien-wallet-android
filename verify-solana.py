#!/usr/bin/env python3
"""Independent reference for the Orien Wallet v0.6.0 Solana work.

Uses python-mnemonic (BIP39) + hand-rolled SLIP-0010 (hmac/hashlib)
+ PyNaCl (Ed25519) + base58. Nothing here shares code with the Rust
bridge; the bridge's unit tests pin these outputs.
"""
import hashlib, hmac as hmac_mod, json
from mnemonic import Mnemonic
import nacl.signing
import base58

P = 2**255 - 19
D = (-121665 * pow(121666, P - 2, P)) % P

def slip10_master(seed: bytes):
    i = hmac_mod.new(b"ed25519 seed", seed, hashlib.sha512).digest()
    return i[:32], i[32:]

def slip10_child(k: bytes, c: bytes, index: int):
    assert index >= 0x80000000
    data = b"\x00" + k + index.to_bytes(4, "big")
    i = hmac_mod.new(c, data, hashlib.sha512).digest()
    return i[:32], i[32:]

def slip10_path(seed: bytes, path: list[int]):
    k, c = slip10_master(seed)
    for idx in path:
        k, c = slip10_child(k, c, idx + 0x80000000)
    return k, c

def address_of(key32: bytes) -> str:
    sk = nacl.signing.SigningKey(key32)
    return base58.b58encode(bytes(sk.verify_key)).decode()

def on_curve(b: bytes) -> bool:
    y = int.from_bytes(b, "little") & (2**255 - 1)
    if y >= P:
        return False
    u = (y * y - 1) % P
    v = (D * y * y + 1) % P
    if v == 0:
        return False
    r = u * pow(v, P - 2, P) % P
    return r == 0 or pow(r, (P - 1) // 2, P) == 1

def find_pda(seeds: list[bytes], program: bytes):
    for bump in range(255, -1, -1):
        h = hashlib.sha256()
        for s in seeds:
            h.update(s)
        h.update(bytes([bump]))
        h.update(program)
        h.update(b"ProgramDerivedAddress")
        digest = h.digest()
        if not on_curve(digest):
            return base58.b58encode(digest).decode(), bump
    raise RuntimeError("no PDA")

out = {}

# --- SLIP-0010 official test vector 1 (seed 000102...0f), via this code
seed1 = bytes.fromhex("000102030405060708090a0b0c0d0e0f")
k, c = slip10_master(seed1)
out["slip10_v1_master"] = {"key": k.hex(), "chain": c.hex()}
k1, c1 = slip10_child(k, c, 0x80000000)
out["slip10_v1_m0h"] = {"key": k1.hex(), "chain": c1.hex(),
                        "pub": address_of(k1)}

# --- The standard test mnemonic, empty passphrase, Phantom path
mnemo = Mnemonic("english")
phrase = " ".join(["abandon"] * 11 + ["about"])
assert mnemo.check(phrase)
seed = mnemo.to_seed(phrase, passphrase="")
out["test_seed_hex"] = seed.hex()
key, chain = slip10_path(seed, [44, 501, 0, 0])
out["test_key_hex"] = key.hex()
addr = address_of(key)
out["test_address"] = addr

# --- ATA of that address for the USDC mint
USDC = "EPjFWdd5AufqSSqeM2qN1xzybapC8G4wEGGkZwyTDt1v"
TOKEN = "TokenkegQfeZyiNwAJbNbGKPFXCWuBvf9Ss623VQ5DA"
ATA_PROG = "ATokenGPvbdGVxr1b2hvZbsiqW5xWH25efTNsLJA8knL"
ata, bump = find_pda(
    [base58.b58decode(addr), base58.b58decode(TOKEN), base58.b58decode(USDC)],
    base58.b58decode(ATA_PROG),
)
out["test_ata"] = ata
out["test_ata_bump"] = bump

# --- A fixed SOL-transfer legacy message, serialized by hand
def shortvec(n: int) -> bytes:
    out_b = bytearray()
    while True:
        b = n & 0x7F
        n >>= 7
        if n:
            out_b.append(b | 0x80)
        else:
            out_b.append(b)
            return bytes(out_b)

def sol_transfer_message(frm: str, to: str, lamports: int, blockhash: str) -> bytes:
    system = base58.b58decode("11111111111111111111111111111111")
    keys = [base58.b58decode(frm), base58.b58decode(to), system]
    # header: 1 required sig, 0 readonly signed, 1 readonly unsigned (system)
    msg = bytes([1, 0, 1])
    msg += shortvec(len(keys))
    for k in keys:
        msg += k
    msg += base58.b58decode(blockhash)
    data = (2).to_bytes(4, "little") + lamports.to_bytes(8, "little")
    msg += shortvec(1)                     # one instruction
    msg += bytes([2])                      # program id index (system)
    msg += shortvec(2) + bytes([0, 1])     # account indices
    msg += shortvec(len(data)) + data
    return msg

blockhash_bytes = bytes.fromhex("469ee584" * 8)  # a real 32-byte value
blockhash = base58.b58encode(blockhash_bytes).decode()
out["sample_blockhash_b58"] = blockhash
msg = sol_transfer_message(addr, "9WzDXwBbmkg8ZTbNMqUxvQRAyrZzDsGYdLVL9zYtAWWM",
                           1_500_000, blockhash)
assert len(base58.b58decode(blockhash)) == 32
out["sample_msg_hex"] = msg.hex()
sk = nacl.signing.SigningKey(key)
sig = sk.sign(msg).signature
out["sample_sig_hex"] = sig.hex()
tx = shortvec(1) + sig + msg
import base64 as b64
out["sample_tx_b64"] = b64.b64encode(tx).decode()

print(json.dumps(out, indent=2))
