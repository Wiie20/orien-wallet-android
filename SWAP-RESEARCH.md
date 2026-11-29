# Orien Swap Protocol + Desktop-Parity Research

Research date: 29 Nov 2026 (~03:10 WIB). RESEARCH ONLY — nothing was built.
Sources: the official Orien source checkout in this project (`orien-src/`, wallet
v1.9.40), `PROTOCOL.md`, and the live public board API at orien.network
(fetched 28 Nov 2026 20:12 UTC). No secret files were read; swap-secret file
formats are described from source code only.

**Headline findings**

1. A "swap" is a **hash-locked (HTLC) atomic swap** built on Orien's native
   *locked payments* (ledger `Kind::Lock` / `Kind::Claim`, SHA-256 hashlock).
   The same 32-byte secret locks ORN on Orien and SOL (via the `orien-lock`
   Solana program) or BTC (via a P2WSH script). Whoever claims the second
   chain reveals the secret; the counterparty reads it and claims the first.
   Deadlines are staggered so either both sides are paid or both are refunded.
2. There are **three** swap mechanisms in the official product, not one:
   (a) direct P2P swaps coordinated by offer/reply codes, optionally carried
   by the swap board; (b) **funded buy orders** (`orien-order` Solana program)
   where the buyer pre-funds SOL on-chain and the *market server settles both
   chains* in ~1 minute — this is the flow the live history actually shows;
   (c) **book orders** (`orien-book`), funded buy orders that fill in up to 64
   partial parts via a server relayer ("filler").
3. **The orien-net library exposes everything the Orien side needs.** Lock and
   Claim are ordinary order kinds; `Wallet::order_of` builds any kind,
   `Client::pay` submits any signed order, and `Client::locked` /
   `proven_lock` / `reported_secret` read lock state with validator proofs.
   The CLI's `escrow`/`claim` are thin compositions over these. The full swap
   state machines (`SolSwap`, BTC `Swap`) live in the separate **`orien-swap`
   crate**, which our JNI bridge does not currently link — adding it is a
   bridge change, not a protocol invention.
4. **Live board state (28 Nov 2026 20:12 UTC): ZERO open offers.** The $0.064
   ask the parent knew about is gone (taken or closed). History shows **24
   completed swaps, all SOL, none BTC**, from ~23 Nov to ~28 Nov 2026, mostly
   10–50 ORN for $0.7–$2.2, the largest 248.22 ORN for 0.14 SOL ($9.94).
   Implied prices in the recent trades cluster around **$0.036–0.072/ORN**.
5. **Mining is in the library** (`orien-net::miner`, behind the `randomx`
   feature our bridge currently disables), but RandomX on a phone is
   unverified and the official project itself keeps mining *and* swaps off
   its iPhone app ("iPhones use the Market; mining and swaps stay on
   computers", `apps/wallet/ui/index.html:464`). Mining verdict: **NO-GO
   until an on-device spike proves it works** (details in §7).

---

## 1. End-to-end flow

### 1.1 The primitive: locked payments on Orien

From `docs/locked-payments.md` and `crates/ledger/src/types.rs:55-96`:

- `Kind::Lock { hash: [u8;32], until: u64 }` moves `amount` from the sender
  into an on-chain **escrow** keyed by the Lock order's digest, named
  `ADDRESS:NUMBER` (sender account + order seq). `hash` is **SHA-256(secret)**
  (`lock_hash`, types.rs:93) — SHA-256, not BLAKE3, precisely so the same
  secret can unlock a Bitcoin/Ethereum-side lock.
- Lock fee = the payment fee: **0.1%, min 0.000001 ORN, max 1 ORN**
  (locked-payments.md). `until` must be 2..=720 epochs after the certifying
  epoch (`LOCK_EPOCHS`, types.rs:90); an epoch is 3600 s on mainnet
  (`genesis-mainnet.json`), so locks last 2 hours to 30 days.
- `Kind::Claim { from, seq, secret }` is signed by the payee; validators vote
  only if the escrow exists, names this payee, the epoch is before `until`,
  and SHA-256(secret) = hash. The claim's (minimum) fee comes **out of the
  escrow**, so a payee holding zero ORN can claim. Since "open claims"
  activated, anyone may submit a claim — it can only ever pay the named
  payee — which is how a seller finishes the buyer's side.
- **Refunds need no order**: at the checkpoint closing epoch `until − 1`,
  every unclaimed escrow returns to its sender automatically. A claim can
  never straddle the deadline, so there is no claim/refund race.
- State keeps `revealed: lock → (secret, epoch)` for **168 epochs (a week)**,
  so the counterparty can read the secret long after the claim.

### 1.2 SOL swap, direct (the flow in Wiie's screenshot text)

From `docs/sol-swaps.md` and `crates/swap/src/sol.rs` (`SolSwap`, `step()`
moves a swap as far as it can go; stages in `SolStage`, sol.rs:159-186).
Roles: **seller** sells ORN, is paid SOL at their own external wallet
(Phantom etc.); **buyer** pays SOL from their own external wallet. The Orien
wallet itself "keeps no SOL balance" for this flow — except a small derived
**fee key** on the seller side (see §3).

Constants (sol.rs:20-48): `MIN_LAMPORTS` = 0.01 SOL minimum swap;
`ORN_EPOCHS` = 4 (ORN locked ~4 hours); `SOL_LOCK_SECONDS` = 3600 (SOL locked
1 hour); `MARGIN_SECONDS` = 3600 (SOL lock must end ≥1 h before the ORN lock
surely does); `SAFETY_SECONDS` = 600; `LAST_CLAIM_SECONDS` = 180;
`DELIVER_AFTER_SECONDS` = 300; network `FEE` = 5,000 lamports.

Sequence:

1. **Take**: buyer takes a board offer inside the wallet, giving their Orien
   address. The wallet checks the seller's payout address is payable
   (`sol::payable`: a plain wallet or a not-yet-existing address — a program
   address would create a lock that can be neither claimed nor refunded).
2. **Seller locks ORN**: seller's wallet generates the secret, saves it
   *before signing*, locks the ORN for the buyer for 4 epochs, and posts the
   **offer code** (`orien-sol-offer:…`) carrying the payout address and the
   fee-key address.
3. **Buyer replies at once**: buyer's wallet verifies the ORN lock from
   validator proofs (certificate or Merkle path to the checkpoint state
   root, as for BTC) with ≥ `SOL_LOCK_SECONDS + MARGIN_SECONDS` (2 h) surely
   left; creates a **one-time Solana address** and a fresh **lock address**;
   posts the **reply code** (`orien-sol-reply:…`: lock address + refund
   address, which must have held SOL before); shows "send exactly `to_pay`
   SOL" with a `solana:` pay link / QR.
4. **Buyer funds and locks**: user sends SOL from their external wallet to
   the one-time address; the app then, in one transaction, creates the lock
   account and calls `orien-lock` `Lock` (amount = price, seller = payout
   address, buyer = refund address, deadline = now + 1 h), plus the seller
   fee-key top-up. `to_pay` = price + lock-account rent deposit (returned)
   + one-time-address rent reserve (returned) + 3 fees + top-up + a
   10-fee cushion (returned). A completed swap costs the buyer the price +
   top-up + ~4 fees; a refunded one, top-up + ~5 fees.
5. **Seller claims SOL**: seller's wallet verifies the SOL lock is finalized
   via a majority of RPC services, taking the least favourable answer: right
   hash, pays the payout address ≥ price, ≥10 min left, ends ≥1 h before the
   ORN lock. It then submits `Claim` with the secret, paid from its fee key.
   Resends if not landed, but **never with <3 min left**: a claim landing
   after the deadline would fail yet still reveal the secret in its
   transaction data, letting the buyer take back the SOL *and* the ORN.
6. **Buyer claims ORN**: buyer's wallet reads the secret out of the seller's
   claim transaction and claims the ORN. The seller's wallet also claims the
   ORN *for* the buyer 5 minutes after the SOL were final; whichever lands
   first pays (claims can only pay the named payee, so this is safe).
7. **Sweep**: leftovers at the one-time address go back to the refund
   address, leaving it at exactly zero.
8. **Abandonment**: SOL arriving too late (OR lock nearly expired) is sent
   straight back; an unclaimed SOL lock is refunded to the buyer's wallet at
   its deadline; unclaimed ORN returns to the seller at the lock's
   checkpoint. Either both sides get paid or both get their coins back.

The SOL hashlock is enforced by **`orien-lock`**, a 4,016-byte Solana program
(`programs/orien-lock`): Lock(0) writes hash/seller/buyer/deadline/amount
into a 113-byte account; Claim(1) takes a 32-byte secret whose SHA-256 must
match, before the deadline, and pays the seller + returns the rent deposit
to the buyer; Refund(2) at/after the deadline returns everything to the
buyer. Anyone may submit claim/refund; coins can only go to the two written
addresses. **Mainnet program `DAeXj31NAoSgno7SiFX7t4tWoMDBtpN9rn8c2X7WNtYE`,
deployed 2026-11-16, upgrade authority set to none (immutable)**, two
reviews, bytes pinned (SHA-256 `6403ce8c…61d1b3`) per `docs/sol-swaps.md`.

### 1.3 BTC swap, direct

Same shape, slower (`docs/locked-payments.md`, `crates/swap/src/swap.rs`,
`htlc.rs`, `chain.rs`): ORN locked **48 hours**; the BTC side is a **P2WSH
HTLC script** (`OP_IF OP_SHA256 <hash> OP_EQUALVERIFY <payee> OP_CHECKSIG
OP_ELSE <deadline> OP_CHECKLOCKTIMEVERIFY OP_DROP <payer> OP_CHECKSIG
OP_ENDIF`, ~72 blocks) with one-time keys the app generates per swap; the
user funds the script address from any Bitcoin wallet. The app watches three
Esplora explorers (mempool.space, blockstream.info, mempool.emzy.de —
chain.rs:78-82), requires 3-blocks-deep agreement before the seller reveals,
uses RBF fee-bumping on claims/refunds, and `Swap::advance()` drives the
state machine (`Swap::sell/buy/accept`, swap.rs:528/582/639).
`MIN_SATS` = 15,000. End-to-end ~20–60 minutes.

### 1.4 Funded buy orders and book orders (the server-settled flows)

The desktop wallet's Buy/Sell screens ("Order book", "Market or Limit",
"Your orders", "Trades") are built on two more Solana programs:

- **`orien-order`** (mainnet `2HnMh1nAs5cShirEhk726KjBiQr4sxxMNv2qapjdYKN9`):
  the buyer creates a secret S, hash H, funds a one-time Solana address,
  and the wallet opens an on-chain order account holding the SOL
  (`OpenOrder`: hash, buyer refund address, authority = the wallet's derived
  `solana_secret()` so Cancel is one click, buyer's Orien address, ORN
  amount, lamports, expiry default 7 days, optional seller bond, max fill
  window default 4 h) — `crates/swap/src/order.rs`, `apps/wallet/src/orders.rs`.
  **The buyer then registers `{order_pubkey, secret_hex}` with the market
  server over TLS** (`crates/market/src/orders.rs:4-13`). A seller reserves
  the order (server relays the `Fill` instruction when no bond is required),
  verifies `STATE_FILLED` directly against Solana, locks the ORN on Orien
  under H, and reports the lock; **the server then settles both chains in
  ~1 minute**: it claims the ORN with S (can only pay `buyer_orien`) and
  relays the Solana `Claim` with S (can only pay the recorded seller).
  Per-order cap: 10 SOL (`max_order_lamports`, confirmed live).
  Trust note: the server *holds the secret* (stored in its SQLite) — it
  cannot redirect either side's coins (both claims pay only the recorded
  addresses), but it is a liveness/trust dependency the direct swap does
  not have, and a server compromise leaks in-flight secrets (worst case:
  premature settlement to the rightful parties, or griefing).
- **`orien-book`** (mainnet `91kXkHE87VAvHr52oKrXcMyycSc1jkyYrSgWLMAuMCdD`):
  a funded buy order that fills **in parts** — the buyer commits to a
  Merkle tree of 64 secret hashes; each part (≥0.01 SOL, ≤4 in flight) is
  reserved by the server's filler key (live: `6Yeq7vRB8pMTHFThHVzm7PUJNoWwF9Lm3bYKzBjP3WrE`),
  a seller locks that part's ORN under the part's hash, and `Claim` with the
  part's secret pays the seller (`crates/swap/src/book.rs`).

### 1.5 Board semantics

From `docs/marketplace.md` ("The swap board") and `crates/market/src/swaps.rs`:

- Offers are posted by **market accounts** (sign-in by emailed code; passkeys
  on the web). An offer is "X ORN for Y" in coin `sol` or `btc`, price stored
  in the coin's smallest unit; **both directions exist**: sell offers
  (maker sells ORN) and buy offers (maker buys ORN, `post_buy_offer`), and
  **partial takes** are supported (a take can split an offer into a child
  offer, `take_swap_part`, PART_SWAP_VERSION 5).
- States: `open → held → swapping → done`, or `closed`. Taking holds the
  offer for that taker alone for **30 minutes** (`HOLD_SECONDS`); if the
  seller's wallet doesn't post its offer code, the hold lapses and the offer
  reopens. One held offer at a time per account; ≤20 live offers per seller
  (`MAX_OFFERS`); ≤5 takes/week (`MAX_TAKES`); accounts that let takes lapse
  repeatedly (`LAPSES_ALLOWED` = 2) are stopped from taking for a while.
  Only wallets linked/verified to the account may take (per the doc).
- The board **only carries the codes** (offer code, reply code, run/finish
  marks). It holds no coins and cannot move any; a dishonest board can only
  waste time. The known griefing cost: a taker who never pays can waste a
  seller's ORN for the lock duration (48 h BTC / ~4 h SOL direct).
- **No board fee** appears anywhere in the source. Costs are the Orien lock
  fee (0.1%), the claim's minimum fee (from the escrow), Solana network fees
  (~5,000 lamports/signature) and, for sellers, the one-time fee-key top-up
  (~0.00099 SOL per seller, then ~20 claims covered).

---

## 2. Orien side: CLI and library API

### 2.1 CLI commands (`crates/cli/src/main.rs`)

- `orien escrow --to <addr> --amount <n> --hours <h> [--hash <hex>]`
  (main.rs:1684): computes `until = epoch + clamp(hours, …)` within
  LOCK_EPOCHS; **if no `--hash`, it generates the secret first**
  (`orien_net::keys::random_seed()`), computes `lock_hash`, and writes
  `~/.orien/swaps/<hash-hex>.json` containing `{"secret": hex, "hash": hex}`
  (`KeptSecret`) via `store::write_replacing` **before anything is signed** —
  losing the secret would strand the swap. Then submits
  `Kind::Lock { hash, until }` through the generic `submit()` helper and
  prints the lock's name `ADDRESS:NUMBER`.
- `orien claim <ADDRESS:NUMBER> [--secret <hex>]` (main.rs:1719): reads the
  lock via `Client::locked`, requires validator agreement and that the
  escrow's `to` is this wallet; takes the secret from `--secret` or from the
  kept file `~/.orien/swaps/<hash>.json`; checks `lock_hash(secret) == hash`;
  submits `Kind::Claim { from, seq, secret }` with amount = the escrow amount.
- `orien escrow-status <ADDRESS:NUMBER>` (main.rs:1749): prints waiting
  (amount, payee, until epoch, hash), or "claimed with the secret …" using
  `Client::reported_secret`, or "came back / claimed more than a week ago".
- State files: only `~/.orien/swaps/*.json` (one per self-made lock). Swap
  *session* state for full swaps lives in the wallet app, not the CLI
  (the CLI exposes the primitives; `orien swap` from the early plan became
  the wallet's job).

### 2.2 Library verdict: **fully exposed — no CLI-only magic**

Our bridge links `orien-net` + `orien-ledger` (jni-bridge/Cargo.toml). In
that library:

- `Wallet::order_of(kind, seq, to, amount)` (crates/net/src/keys.rs:505)
  builds an order of **any** `Kind`; `Wallet::sign` / `sign_order`
  (keys.rs:539/552) sign it; `Client::pay(signed, patience)` (client.rs:1142)
  and `Client::transfer`/`finish` submit **any** signed order, not just
  payments. The existing bridge send path is exactly this composition with
  `Kind::Payment`.
- `Client::locked(from, seq, hash) -> Locked { agreed, waiting: Option<Escrow>, secret }`
  (client.rs:520): asks all validators (`Request::Locked`), groups answers
  by stake, checks any reported secret against the lock's hash.
- `Client::proven_lock(from, seq) -> Option<ProvenLock>` (client.rs:552):
  the buyer-side proof — opens the `Locks` Merkle proof against the last
  checkpoint's state root, falling back to the Lock order's certificate.
  (Known upstream limit: the `Locks` answer carries the whole escrow list;
  past ~130k waiting locks it outgrows a 16 MiB message and only the
  certificate path works, within the lock's own epoch.)
- `Client::reported_secret(from, seq)` (client.rs:652): the unchecked
  majority-reported secret, for display/status.
- `Wallet::solana_secret()` (keys.rs:263): the account's derived Solana
  ed25519 secret — `blake3::derive_key("orien wallet solana 2026-11-16
  ed25519", seed)`; comes back from the same 24 words. (Not the key Phantom
  would derive: Orien's phrase is not BIP39.)
- Types: `orien_ledger::Escrow { from, to, amount, hash, until }`,
  `Kind::Lock/Claim`, `lock_hash`, `LOCK_EPOCHS` — all public.

What is **not** in orien-net: the swap *drivers*. Those are in the
**`orien-swap` crate** (`crates/swap`): `sol::SolSwap` (state machine +
offer/reply codes + `step()`), `swap::Swap` (BTC), `solana::*` (hand-rolled
Solana RPC client + legacy-transaction builder + `orien-lock` instructions),
`order::*` and `book::*` (instruction builders/decoders for the funded
programs), `chain::Explorers` (BTC Esplora). The desktop wallet depends on
`orien-swap` directly (apps/wallet/Cargo.toml). Our bridge would add the
same dependency and expose its step functions over JNI. Note `orien-swap`
re-exports the `bitcoin` crate for the BTC side; the SOL side deliberately
avoids Solana's own SDK ("neither the wallet nor the iPhone app needs
Solana's own libraries", docs/sol-swaps.md), which is good news for Android
build size and NDK cross-compilation.

---

## 3. Other-chain side

### 3.1 SOL

- **Keys**: for direct swaps the app holds **no SOL wallet for the parties**
  — seller is paid at their external wallet; buyer pays from an external
  wallet into a **one-time address the app generates per swap** (its key is
  kept in the swap state file, hex, `SolSwap` struct — "Holds secrets: keep
  the file private"). Two derived keys do live in the app: the **seller's
  fee key** (`Wallet::solana_secret()`, §2.2), topped up by the buyer's lock
  transaction, used to pay for the seller's claim; and, for funded orders,
  the same derived key is the order's `authority` (one-click Cancel).
  Separately, the current desktop wallet (v1.9.40) also has a **built-in
  Solana account** — SOL/USDC transfers (`apps/wallet/src/solana_send.rs`)
  and SOL↔USDC swaps routed by **Jupiter** (`crates/swap/src/solana/jupiter.rs`:
  quote/build via `lite-api.jup.ag`, wallet simulates and checks only the
  expected SOL/USDC move, 0.5% slippage bound) — signed with the same
  derived Solana key.
- **Locking program**: `orien-lock` (§1.2) for direct swaps; `orien-order` /
  `orien-book` (§1.4) for funded orders. All instruction builders are in
  `orien-swap` (`solana.rs`, `order.rs`, `book.rs`); transactions are legacy
  format, built and signed byte-by-byte in `solana.rs` — no solana-sdk.
- **Hashlock enforcement on Solana**: the program itself compares
  SHA-256(secret in claim instruction data) to the stored hash; the secret
  becomes public in the claim transaction, which is exactly how the buyer
  then claims the ORN.
- **RPC endpoints** (`crates/swap/src/solana.rs:208,235`): the market
  server's own relay `https://orien.network/api/market/solana` (an upstream
  proxy, `crates/market/src/solana_relay.rs`), `https://api.mainnet-beta.solana.com`,
  and `https://solana-rpc.publicnode.com`. Reads are cached 10 s; a 429/5xx
  service is benched for a while; **anything that decides money needs a
  majority of services and uses the least favourable answer**. Devnet uses
  `https://api.devnet.solana.com` and the devnet program IDs.
- **Guards the wallet must apply** (the program can't): payout/refund
  addresses must be `sol::payable` (§1.2 step 1); refund address must have
  held SOL before (Solana refuses tiny amounts to brand-new addresses);
  every account must end a transaction at zero or ≥ the rent minimum.

### 3.2 BTC

Covered by the source: `orien-swap` builds the P2WSH HTLC (§1.3) with
one-time per-swap keys, watches Esplora explorers
(mempool.space / blockstream.info / mempool.emzy.de), claims/refunds with
RBF at the highest reported fee rate (+25% every 3 blocks unmined; buyer
refund fee doubles every block in the last 6 h before the ORN deadline, up
to 90% of the coins). No service or custodian is involved. Minimum
15,000 sats so fees leave enough. Swap duration ~20–60 min; ORN side locked
48 h, BTC side ~72 blocks.

---

## 4. Board / coordination protocol

Server: `orien-market` (`crates/market`), SQLite-backed, served at
`https://orien.network/api/market/…` behind nginx on the founder's VPS.
The desktop wallet's client is `apps/wallet/src/board.rs`: base
`https://orien.network`, paths under `/api/market`, session cookie named
**`orien_market`** kept in a private file in the app's data dir; sign-in is
**email code** (`email_start`/`email_finish`, board.rs:234/241) — the same
account as the website (which also offers passkeys). While the app is open
it polls and moves each of its board swaps along (board.rs header comment).

Swap endpoints (`crates/market/src/api.rs:498-516`, router):

| Endpoint | Purpose |
|---|---|
| `GET /api/market/swaps` | Open offers + live program IDs, price feeds (public; §5) |
| `POST /api/market/swaps` | Post an offer (sell or buy; coin sol/btc) |
| `GET /api/market/swaps/mine` | My offers and takes |
| `GET /api/market/swaps/history` | Finished swaps (public; §5) |
| `POST /api/market/swaps/{id}/take` | Take (hold 30 min; partial takes supported) |
| `POST /api/market/swaps/{id}/offer` | Seller posts its offer code |
| `POST /api/market/swaps/{id}/reply` | Buyer posts its reply code |
| `POST /api/market/swaps/{id}/run` | Mark/keep the swap running (seller wallet alive) |
| `POST /api/market/swaps/{id}/finish` | Either side marks the outcome |
| `POST /api/market/swaps/{id}/close` | Close/withdraw an offer |
| `POST /api/market/orders` | Register a funded order `{order_pubkey, secret}` |
| `GET /api/market/orders/mine` | My funded orders |
| `POST /api/market/orders/{id}/reserve` | Seller reserves a funded order |
| `POST /api/market/orders/{id}/fill` | Seller reports the ORN lock → server settles |
| `POST /api/market/orders/{id}/sync` | Refresh order state from chain |
| `POST /api/market/books` | Register a book (partial-fill) order |
| `GET /api/market/books/mine` | My book orders |
| `POST /api/market/books/{id}/reserve` | Reserve a part |
| `POST /api/market/books/parts/{id}/fill` | Fill a part → server settles |
| `POST /api/market/solana` | Solana RPC relay (upstream proxy) |

Authentication: the session cookie (account from email-code sign-in);
wallet-linking ties an Orien address (and optionally a Solana address) to
the account (`/api/market/me/wallet`, `/verify`). **Server-side escrow:
none for direct swaps** — the board is a bulletin board + code postbox.
**Server-side settlement: yes for funded/book orders** — the server stores
the buyer's secret and executes both claims (§1.4), and its filler key
reserves book parts. Codes can also be exchanged entirely off-board
(manual copy/paste / QR) — the board is optional transport.

The same server also runs the **marketplace** (§6, Market row), community
feed/messages, device-pairing mailboxes, push notifications, and the admin
dashboard — one backend for everything beyond the validators.

---

## 5. Live board state (fetched 28 Nov 2026, 20:12 UTC)

`GET https://orien.network/api/market/swaps` (public, no auth):

- **`offers: []` — zero open offers**, in either direction, either coin.
  The ~$0.064/ORN ask previously seen is no longer listed.
- Response also publishes: `order_program` = `2HnMh1nAs5cShirEhk726KjBiQr4sxxMNv2qapjdYKN9`,
  `book_program` = `91kXkHE87VAvHr52oKrXcMyycSc1jkyYrSgWLMAuMCdD`,
  `book_filler` = `6Yeq7vRB8pMTHFThHVzm7PUJNoWwF9Lm3bYKzBjP3WrE`,
  `max_order_lamports` = 10,000,000,000 (10 SOL cap), price feeds
  SOL ≈ $70.41, BTC ≈ $59,320.

`GET https://orien.network/api/market/swaps/history` (public):

- **24 completed swaps, all `coin: "sol"`, zero BTC.** Span: at=1795464728
  (≈23 Nov 2026) to at=1795860243 (≈28 Nov 2026 10:04 UTC, ~10 h before the
  fetch). `more: false` — that is the whole public history.
- Typical size 10–50 ORN ↔ 0.01–0.03 SOL ($0.70–$2.20). Largest (and most
  recent): 248.22 ORN ↔ 0.14 SOL = $9.94 (≈$0.040/ORN). A run of
  30 ORN ↔ 0.015 SOL trades ≈ $0.036/ORN; several early 1 ORN ↔ 0.01 SOL
  trades at $0.72 look like $1-scale live tests.
- So completed-swap evidence exists and is recent, but volume is tiny —
  a handful of swaps per day at most, and the board is *empty right now*:
  an Android swap feature would often have no counterparty waiting.

---

## 6. Desktop wallet feature set and parity table

The official app (v1.9.40, Tauri desktop + an iPhone build from the same
library) is much larger than the six tabs in Wiie's screenshot. Enumerated
from `apps/wallet/src/*.rs` and `apps/wallet/ui/index.html`:

- **Home**: ORN balance + built-in Solana (SOL/USDC) balances, multiple
  wallets/accounts, Activity feed (payments, mining rewards, fee shares,
  refunds, unstakes — `activity.rs`).
- **Send / Receive**: ORN send with contacts & recent people; SOL/USDC send
  from the built-in Solana account (`solana_send.rs`); QR receive; `solana:`
  pay links.
- **Swap**: board Buy/Sell (order book, Market/Limit funded orders, your
  orders, trades), direct P2P swaps via board codes or manual codes, swap
  history with last price.
- **Market**: marketplace listings (post/browse, pictures), buyer↔seller
  messages, profiles, reviews (`crates/market`, `docs/marketplace.md`).
- **Community**: network feed, "Orien Group Chat", messages & payment
  requests, notifications, Top miners (community.rs, messages.rs, push.rs).
- **Explorer ("Network")**: validators, checkpoints, rewards, top wallets,
  key "fingerprints" (explorer.rs on the server + UI tabs).
- **Contacts**: address book enriched with market profiles/nicknames.
- **Mining**: start/stop, live-adjustable thread count, benchmark that finds
  the "sweet spot", epoch/target/shares stats (`mining.rs` over
  `orien_net::miner`).
- **Accounts & security**: create/restore wallets, password + Touch ID lock,
  **device pairing** — move a wallet to another device with a short code
  (SPAKE2 + sealed mailbox on the market server, matching-emoji check;
  `pair.rs`), Sign-in-with-Orien for websites via browser extensions
  (`sitesignin.rs`, extensions for Chrome/Firefox/Safari/Edge/Brave).
- **Settings**: appearance/themes (incl. community Theme Store), language,
  notification preferences + push, privacy, referrals, support/report,
  in-app guide, about; desktop behaviours: open at login, keep running when
  closed (tray), keep computer awake (so swap offers stay live), auto-update.
- **Not in the desktop wallet**: staking (CLI-only — no `Kind::Stake` use in
  `apps/wallet/src`), a standalone escrow screen (escrow exists only inside
  swaps), and — per the UI's own comments — **the iPhone build omits Mining
  and Swap entirely** (index.html:464,502).

### Parity table (desktop → our Android app → cost to add)

| Desktop feature | Android today | What adding it takes |
|---|---|---|
| Home ORN balance | **Have** | — |
| Multiple wallets / accounts | Missing (single wallet) | Bridge already supports per-file wallets; UI + storage work. Small–medium |
| Activity / History | **Have** (payments, rewards, locks shown as kinds) | Swap/order events appear once swaps exist |
| Send ORN | **Have** | — |
| Receive + QR | **Have** | — |
| Contacts | **Partial** (plain address book) | Profile/nickname enrichment needs market account. Small |
| Show phrase / delete wallet | **Have** | — |
| Password / biometric lock | **Absent by owner's choice** (no-lock) | Not a gap to "fix" — Wiie explicitly chose no-lock; flag only because swaps raise the value at risk (§7) |
| Direct SOL swap (board codes) | Missing | Phases A+B (§8) |
| Direct BTC swap | Missing | Phase E |
| Funded orders / book (Buy/Sell) | Missing | Phase C |
| Built-in Solana account (SOL/USDC send, Jupiter SOL↔USDC) | Missing | Phase D — key derivation already in orien-net |
| Market (listings/messages/reviews) | Missing | Phase G — HTTPS client only, no key risk |
| Community feed / group chat / notifications | Missing | Large; server client + push. Defer |
| Explorer / Network screens | Missing | Phase H — read-only, reuses `Client`. Small |
| Mining tab | Missing | Phase F — **spike-gated NO-GO** (§7) |
| Market account sign-in (email code) | Missing | Part of Phase B (needed by the board) |
| Sign-in-with-Orien for websites | Missing | Browser-extension driven on desktop; on Android would need deep-link/app-link handling. Low value; defer |
| Device pairing (SPAKE2 code) | Missing | Phase I — crypto exists upstream (spake2 crate in wallet deps); mailbox is the market server |
| Themes / language / settings pages | Missing (settings = delete wallet only) | Cosmetic; defer |
| Auto-update | Missing (manual APK files) | Different distribution model; update *prompt* is easy, self-update is a policy choice |
| Background running for swaps | Missing | Android foreground service / WorkManager; part of Phase B design |

---

## 7. Mining on Android — honest assessment

**Engine location**: mining is **in orien-net**, `crates/net/src/miner.rs`:
`miner::run(client, account, threads, stop, report)` and `run_adjustable`
with an `Event` stream (Epoch / Preparing / Prepared{light, large_pages} /
Round{tries_per_second, sent, taken}) — the exact API the desktop app uses
(`apps/wallet/src/mining.rs`). It is feature-gated: `orien-net` default
feature `randomx = ["orien-ledger/randomx"]`; **our bridge builds with
`default-features = false`** ("no RandomX, no mining — same as the iPhone
wallet", jni-bridge/Cargo.toml). Turning it on means building the RandomX
C++ library for Android targets in the NDK toolchain — plausible (RandomX
supports ARMv8) but unproven in this project.

**Viability problems**:

- **Memory**: RandomX full mode needs the ~2 GB dataset
  (`miner.rs`: "Getting RandomX ready… with 2 GB of memory"). The library
  falls back to **light mode** (small cache, "mines several times slower")
  when memory is short — on a phone, light mode is the realistic outcome.
- **Speed class**: the desktop/VM benchmark in this project is ~356
  tries/s on 2 VM threads (full mode). Network difficulty at epoch 334 was
  ~1 share per 116,833 tries (miner log), so even at VM speed a share takes
  ~5–6 minutes of hashing; a light-mode phone would be several times slower
  again. Earnings are proportional to share of network work — a phone would
  earn a small fraction of what Wiie's VM earns, while running hot.
- **Battery/heat/OS**: sustained all-core hashing on a phone means thermal
  throttling within minutes and heavy battery drain; Android will kill a
  background miner unless it runs as a foreground service with a persistent
  notification. The desktop app instead offers "keep this computer awake".
- **Platform unknowns that source cannot settle**: RandomX needs JIT
  executable memory; Android's W^X/SELinux policy for apps at modern
  targetSdk has historically blocked or complicated exactly this. Whether
  `Prepared::for_mining` even initialises on Wiie's phone can only be
  answered by an on-device spike.
- **Precedent**: the official iPhone app — built from this same library —
  ships **without** mining (and without swaps). The project's own judgement
  is that mining is a computer feature.

**Verdict: NO-GO for the parity plan; spike-only.** If Wiie wants it, the
honest first step is a throwaway build with the `randomx` feature on,
installed on his phone, measuring: does the dataset prepare, full or light,
what tries/s, temperature after 10 minutes. Expect the answer to be "works
but earns dust and cooks the phone".

---

## 8. Android feasibility and phased plan (swap-first, parity-ordered)

### What the app would need (swap scope)

- **Bridge**: add `orien-swap` to jni-bridge; JNI wrappers for
  escrow lock/claim/status (orien-net primitives), `SolSwap::step` and its
  persisted state, the Solana reader (majority-of-RPCs), and the board
  client calls (or do board HTTPS from Kotlin — the endpoints are plain
  JSON + a session cookie; the desktop's `board.rs` is a ureq client that
  maps 1:1 to either side).
- **State machine & storage**: one persisted record per in-flight swap,
  saved after *every* step (the upstream structs are serde state machines
  designed for exactly this; `SolSwap` "holds secrets: keep the file
  private"). Under the owner's no-lock posture these files sit unsealed in
  app-private storage, same as the wallet file — acceptable for the ORN
  test wallet, but a swap state file also carries a one-time Solana key and
  the swap secret, and SOL has real market value. This is the single
  biggest posture change in the whole plan and should be re-confirmed with
  Wiie before Phase B ships, even though the wallet itself stays no-lock.
- **Background execution**: swaps have deadlines measured in minutes–hours
  and steps that must fire while the counterparty acts (seller claim
  window, deliver-after, refunds). Android needs a foreground service (or
  WorkManager + notifications) while any swap is in flight; the desktop
  uses autostart + keep-awake + tray for the same reason. Missing a
  deadline never loses funds (all paths refund), it only fails the swap —
  *except* attention-critical windows are already defended inside the
  library (LAST_CLAIM rule, majority-RPC checks).
- **Market account**: email-code sign-in + session cookie storage +
  wallet linking (prerequisite for taking/posting on the board).
- **Notifications**: Android notifications on take/step/finish (desktop
  uses tauri-plugin-notification + server push).

### Fund-safety risks and mitigations

| Risk | Official mitigation | Residual |
|---|---|---|
| Counterparty takes and never pays | ORN auto-refunds at deadline; board limits (verified wallets, 1 hold, lapse bans) | Seller's ORN is *wasted* for the lock duration (≤4 h SOL / 48 h BTC); no loss |
| Secret revealed but second claim missed | Deadlines staggered (SOL ends ≥1 h before ORN); seller claims ORN *for* the buyer after 5 min; revealed secrets readable for a week; open claims (anyone can submit, pays only the payee) | Needs one of the two apps (or any helper) alive within the ORN window |
| Late claim reveals secret after SOL deadline | Library never sends a claim with <3 min left (LAST_CLAIM_SECONDS) | Covered in `orien-swap`; do not reimplement |
| Bad payout address bricks a SOL lock | `sol::payable` check before locking | Must keep the check in the Android flow (it is in the library path) |
| Dishonest board / server | Direct swaps: board carries codes only, wallets verify everything against validators + majority RPC | Funded/book orders: **server holds the secret** — cannot steal (claims pay fixed addresses) but can withhold/grief; 10 SOL/order cap bounds exposure |
| RPC lying about Solana state | Majority of 3 services, least-favourable answer, finalized state | One of the 3 is the project's own relay — majority still needs an independent service to agree |
| Phone lost / app killed mid-swap | State saved after every step; deadlines refund everything | Swap *fails*, funds return; the no-lock storage means a lost phone exposes wallet + in-flight swap secrets (owner-accepted posture, higher stakes with SOL involved) |
| Dust/unpayable addresses, rent edge cases | Rent-reserve + sweep design; refund address must pre-exist | Handled inside `orien-swap`; UI must surface its errors verbatim |

### Phases (ordered by parity value ÷ effort/risk)

- **Phase A — Bridge: escrow primitives + `orien-swap` link.**
  Expose Lock/Claim/locked/proven_lock over JNI; link `orien-swap`;
  devnet end-to-end lock→claim test (the crate has devnet support and the
  bridge already has a devnet test harness pattern). *Size: small–medium.*
  **Verdict: GO.** No UI, no real funds; de-risks everything after it.
- **Phase B — Direct SOL swaps + board (the "Swap tab").**
  Market account sign-in; offers list (both directions); post/take/close;
  seller and buyer flows driven by `SolSwap::step()`; code passing through
  the board *and* manual code paste/QR; foreground service while a swap is
  in flight; notifications. *Size: large — the biggest single phase.*
  **Verdict: GO-WITH-CAVEATS** — caveats: (1) re-confirm the no-lock
  posture for swap secrets/SOL keys before shipping; (2) the board is
  often empty (0 offers at research time), so manual-code swaps must work
  standalone; (3) background-service behaviour varies by phone vendor and
  needs on-device testing on Wiie's phone.
- **Phase C — Funded orders + book orders (desktop Buy/Sell).**
  `orien-order`/`orien-book` flows: fund an order from the built-in Solana
  account or an external wallet QR, register with the server, reserve/fill,
  watch server settlement. *Size: large.* **Verdict: GO-WITH-CAVEATS** —
  this is the flow with live volume, but it *requires* trusting the market
  server with the swap secret (by design; claims can only pay the recorded
  addresses) and depends on the server's relayer being online. Ship only
  after Phase B proves the app's swap plumbing.
- **Phase D — Built-in Solana account.**
  SOL/USDC balances + send (`solana_send` equivalent) and Jupiter
  SOL↔USDC (`jupiter.rs` is self-contained in `orien-swap`). The key is
  already derived from the existing phrase (`solana_secret()`), so no new
  seed story is needed. *Size: medium.* **Verdict: GO-WITH-CAVEATS** —
  real-value keys under the no-lock posture; also the natural funding
  source for Phase C, so C is smoother after D.
- **Phase E — BTC swaps.** `swap::Swap` + Esplora watchers; 48 h locks and
  hour-scale timelines make the background problem strictly worse; zero BTC
  swaps in the entire live history. *Size: medium–large.*
  **Verdict: GO-WITH-CAVEATS, deferred** — build only if Wiie actually
  wants BTC; nothing in the live market uses it.
- **Phase F — Mining tab.** **Verdict: NO-GO (spike-only)** — see §7.
- **Phase G — Market (marketplace).** Listings browse/post, pictures,
  messages, reviews — plain HTTPS against `/api/market`, no keys at risk;
  payments stay in the existing Send screen. *Size: medium.*
  **Verdict: GO** (after swap phases; it's the iPhone app's centre of
  gravity and the lowest-risk parity win).
- **Phase H — Explorer / Network screens.** Validators, checkpoints, top
  wallets from `Client` + the server's explorer API. *Size: small.*
  **Verdict: GO** — cheap parity filler, read-only.
- **Phase I — Device pairing.** SPAKE2 code flow via the market server's
  mailboxes (`pair.rs` upstream; needs the `spake2` + `chacha20poly1305`
  crates, both already used by the desktop app). *Size: medium.*
  **Verdict: GO-WITH-CAVEATS, later** — touches the recovery phrase in
  transit (sealed, but the matching-emoji human check is part of the
  protocol and must not be skipped in UI).

### What cannot be verified from source alone

- Whether the `randomx` feature builds and *runs* on Android/Wiie's phone
  (§7) — needs a device spike.
- The market server's runtime behaviour (relayer uptime, settlement
  latency in practice, lapse-ban enforcement) — the server is closed
  infrastructure on the founder's VPS; only its client-visible API and the
  shared crates are in this repo. Live history suggests settlement works.
- Whether Android background execution on Wiie's specific phone keeps a
  swap's timers alive (vendor battery managers) — needs on-device testing.
- The desktop wallet's exact current tab layout vs. this source snapshot
  (v1.9.40) — the source *is* the app, but a shipped build could differ.
- Solana mainnet behaviour of `orien-book` at scale: the program ID is live
  (confirmed in the board API response) but the source comment still says
  "none until it's deployed" in one place (`book.rs` has the mainnet ID;
  the doc trail lags the deployment).
