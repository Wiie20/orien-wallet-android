package id.wiie.orienwallet

/**
 * Mini apps (§43, v0.9.8) — the pure logic of the desktop
 * wallet's 1.10–1.12 mini-app surface, mirrored from
 * apps/wallet/src/miniapps.rs: the manifest (`orien-app.json`),
 * the id rules, the My Apps order + sync-line files, the content
 * policy, the unpack safety rules, and the `window.orien` page
 * script (bridge v3) every app gets. No android.* imports, so
 * the JVM check in app/ui-check/ pins it off-device; MainActivity
 * owns the WebView, the files and the prompts, and the Rust
 * bridge owns the Market calls and the sign-in proofs.
 *
 * The one Android difference from the desktop's script: there
 * the page reaches the wallet by fetching `/__orien/ask` on the
 * app scheme; here a small prelude routes those same fetches to
 * the WebView's Java bridge (a POST body can't be read out of
 * shouldInterceptRequest), so the `window.orien` object itself —
 * its shape, its checks, its answers — is the desktop's,
 * unchanged. The folder permission is the one desktop feature
 * this build does not carry: the bridge answers a folder ask
 * with a refusal, never a fake folder (see MainActivity).
 */
object MiniApps {

    /** The desktop wallet API level this app implements for
     * mini apps (1.12.0: bridge v3 — pay with an order and a
     * receipt, SOL/USDC app payments, minWallet gating). The
     * bridge sends it as the wallet version; [walletTooOld]
     * judges an app's minWallet against it. */
    const val API_LEVEL = "1.12.0"

    /** The market the catalog, packages and receipts live on. */
    const val MARKET_BASE = "https://orien.network"

    /** An app's own origin, the one its sign-in proofs name. */
    fun origin(id: String): String = "https://$id.apps.orien.network"

    /** The one-time value a payment receipt signs. */
    fun receiptNonce(seq: Long, order: String): String = "orien-pay/1 $seq $order"

    // ---------------------------------------------------------- ids

    /** The desktop's `clean_id`: an app id is 1–40 characters of
     * lowercase letters, digits and dashes. */
    fun cleanId(id: String): String? =
        if (id.isNotEmpty() && id.length <= 40 &&
            id.all { it in 'a'..'z' || it in '0'..'9' || it == '-' }
        ) id else null

    /** A leaderboard's name: 1–24 lowercase letters, digits and
     * dashes (the desktop bridge's rule). */
    fun validBoard(board: String): Boolean =
        board.isNotEmpty() && board.length <= 24 &&
            board.all { it in 'a'..'z' || it in '0'..'9' || it == '-' }

    /** An order an app names for a payment: up to 120 characters,
     * on one line (no control characters). */
    fun validOrder(order: String): Boolean =
        order.length <= 120 && order.none { it.isISOControl() }

    /** A memo: up to 120 characters (the desktop bridge's rule;
     * control characters are refused on the ORN side by the
     * receipt's own check and on Solana by the ask's). */
    fun validMemo(memo: String): Boolean = memo.length <= 120

    // ---------------------------------------------------------- versions

    private fun numbers(v: String): List<Long> =
        v.split('.').map { it.trim().toLongOrNull() ?: 0L }

    /** Whether this wallet is older than `needed` (the desktop's
     * `wallet_too_old`). */
    fun walletTooOld(needed: String?): Boolean {
        if (needed.isNullOrEmpty()) return false
        val ours = numbers(API_LEVEL)
        val theirs = numbers(needed)
        for (i in 0 until maxOf(ours.size, theirs.size)) {
            val a = ours.getOrElse(i) { 0L }
            val b = theirs.getOrElse(i) { 0L }
            if (a != b) return a < b
        }
        return false
    }

    // ---------------------------------------------------------- manifest

    /** An app's manifest, `orien-app.json`, as My Apps and the
     * runtime read it. */
    data class Manifest(
        val id: String,
        val name: String,
        val version: String,
        val description: String,
        val icon: String?,
        val servers: List<String>,
        val permissions: List<String>,
        val bestWithController: Boolean,
        val minWallet: String?
    ) {
        fun may(what: String): Boolean = permissions.contains(what)
    }

    private fun jsonString(text: String, key: String): String? {
        val m = Regex(
            "\"" + Regex.escape(key) + "\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\""
        ).find(text) ?: return null
        return unescape(m.groupValues[1])
    }

    private fun jsonStringList(text: String, key: String): List<String> {
        val head = Regex("\"" + Regex.escape(key) + "\"\\s*:\\s*\\[").find(text)
            ?: return emptyList()
        val rest = text.substring(head.range.last + 1)
        val end = rest.indexOf(']')
        if (end < 0) return emptyList()
        return Regex("\"((?:[^\"\\\\]|\\\\.)*)\"").findAll(rest.substring(0, end))
            .map { unescape(it.groupValues[1]) }.toList()
    }

    private fun unescape(text: String): String = buildString {
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (c == '\\' && i + 1 < text.length) {
                when (text[i + 1]) {
                    'n' -> { append('\n'); i += 2 }
                    'r' -> { append('\r'); i += 2 }
                    't' -> { append('\t'); i += 2 }
                    '"' -> { append('"'); i += 2 }
                    '\\' -> { append('\\'); i += 2 }
                    '/' -> { append('/'); i += 2 }
                    'u' -> {
                        val hex = text.substring(i + 2, minOf(i + 6, text.length))
                        val code = if (hex.length == 4) hex.toIntOrNull(16) else null
                        if (code != null) { append(code.toChar()); i += 6 } else { append(c); i++ }
                    }
                    else -> { append(text[i + 1]); i += 2 }
                }
            } else { append(c); i++ }
        }
    }

    /** Escape one string for JSON output. Mirrors Contacts'. */
    fun escape(text: String): String = buildString {
        for (c in text) when (c) {
            '"' -> append("\\\"")
            '\\' -> append("\\\\")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            '\t' -> append("\\t")
            else -> if (c.code < 0x20) append("\\u%04x".format(c.code)) else append(c)
        }
    }

    /** Parse a manifest; null when it has no usable id (the
     * desktop's `manifest` also drops servers that aren't https
     * or wss origins). */
    fun parseManifest(text: String): Manifest? {
        val id = jsonString(text, "id")?.let { cleanId(it) } ?: return null
        val servers = jsonStringList(text, "servers").mapNotNull { serverOrigin(it) }
        return Manifest(
            id = id,
            name = jsonString(text, "name") ?: id,
            version = jsonString(text, "version") ?: "",
            description = jsonString(text, "description") ?: "",
            icon = jsonString(text, "icon"),
            servers = servers,
            permissions = jsonStringList(text, "permissions"),
            bestWithController = Regex("\"bestWithController\"\\s*:\\s*true").containsMatchIn(text),
            minWallet = jsonString(text, "minWallet")
        )
    }

    /** A server as a content-policy source: an https or wss
     * origin, nothing else (the desktop's `server_origin`). */
    fun serverOrigin(server: String): String? {
        val trimmed = server.trim()
        val scheme = when {
            trimmed.startsWith("https://") -> "https"
            trimmed.startsWith("wss://") -> "wss"
            else -> return null
        }
        val rest = trimmed.substring(scheme.length + 3)
        val host = rest.substringBefore('/').substringBefore('?').substringBefore('#')
        if (host.isEmpty() || host.any { it.isWhitespace() }) return null
        return "$scheme://$host"
    }

    // ---------------------------------------------------------- content policy

    /** What an app's pages may do, as a content policy — the
     * desktop's `policy`, verbatim: the app's own files, plus
     * the servers its manifest names (and Orien Network for a
     * leaderboard's pictures). */
    fun policy(m: Manifest): String {
        var servers = m.servers.joinToString(" ")
        if (m.may("leaderboard")) {
            servers = if (servers.isEmpty()) MARKET_BASE else "$servers $MARKET_BASE"
        }
        return "default-src 'self'; script-src 'self' 'unsafe-inline' 'unsafe-eval' 'wasm-unsafe-eval' blob:; " +
            "style-src 'self' 'unsafe-inline'; img-src 'self' data: blob: $servers; media-src 'self' data: blob: $servers; " +
            "font-src 'self' data:; connect-src 'self' $servers; worker-src 'self' blob:; frame-src 'none'; " +
            "object-src 'none'; form-action 'none'; base-uri 'self'"
    }

    // ---------------------------------------------------------- unpack safety

    /** A package entry's name the desktop's `unpack` allows:
     * relative, forward slashes only, no empty / dot / hidden
     * parts. */
    fun safeEntryName(name: String): Boolean {
        if (name.startsWith("/") || name.contains('\\')) return false
        return name.split('/').all { it.isNotEmpty() && it != "." && it != ".." && !it.startsWith('.') }
    }

    /** The unpack limits, the desktop's numbers. */
    const val MOST_UNPACKED: Long = 150L shl 20
    const val MOST_FILES: Int = 4000
    /** The package zip's own limit. */
    const val MOST_ZIPPED: Long = 50L shl 20
    /** The most an app keeps with the account, as JSON. */
    const val MOST_SAVED: Int = 1 shl 20

    // ---------------------------------------------------------- order + sync lines

    /** The My Apps order file: {apps: [ids], changed: ms}. */
    data class Order(val apps: List<String>, val changed: Long)

    fun parseOrder(text: String?): Order {
        if (text.isNullOrBlank()) return Order(emptyList(), 0)
        val apps = jsonStringList(text, "apps").mapNotNull { cleanId(it) }
        val changed = Regex("\"changed\"\\s*:\\s*(\\d+)").find(text)
            ?.groupValues?.get(1)?.toLongOrNull() ?: 0L
        return Order(apps, changed)
    }

    fun serializeOrder(order: Order): String =
        order.apps.joinToString(
            prefix = "{\"apps\":[",
            postfix = "],\"changed\":${order.changed}}",
            separator = ","
        ) { "\"${escape(it)}\"" }

    /** One sync line: an app added or removed here, and when. */
    data class Line(val added: Boolean, val changed: Long)

    private val LINE_OBJ =
        Regex("""\{\s*"added"\s*:\s*(true|false)\s*,\s*"changed"\s*:\s*(\d+)\s*\}""")

    /** The sync-lines file: {id: {added, changed}} — read
     * tolerantly, entry by entry (the desktop's shape). */
    fun parseLines(text: String?): Map<String, Line> {
        if (text.isNullOrBlank()) return emptyMap()
        val out = LinkedHashMap<String, Line>()
        val entry = Regex("\"([a-z0-9-]{1,40})\"\\s*:\\s*(\\{[^}]*\\})")
        for (m in entry.findAll(text)) {
            val body = LINE_OBJ.find(m.groupValues[2]) ?: continue
            out[m.groupValues[1]] = Line(
                body.groupValues[1] == "true",
                body.groupValues[2].toLongOrNull() ?: 0L
            )
        }
        return out
    }

    fun serializeLines(lines: Map<String, Line>): String =
        lines.entries.sortedBy { it.key }.joinToString(
            prefix = "{", postfix = "}", separator = ","
        ) { "\"${escape(it.key)}\":{\"added\":${it.value.added},\"changed\":${it.value.changed}}" }

    /** The lines as the sync call sends them: a JSON array of
     * {id, added, changed}. */
    fun linesJson(lines: Map<String, Line>): String =
        lines.entries.sortedBy { it.key }.joinToString(
            prefix = "[", postfix = "]", separator = ","
        ) {
            "{\"id\":\"${escape(it.key)}\",\"added\":${it.value.added},\"changed\":${it.value.changed}}"
        }

    // ---------------------------------------------------------- exchanges

    /** A trading page an exchange list may send the person to:
     * https only, like everything the wallet opens. */
    fun isHttpsUrl(url: String): Boolean {
        val trimmed = url.trim()
        if (!trimmed.startsWith("https://")) return false
        val host = trimmed.substring(8).substringBefore('/').substringBefore('?')
        return host.isNotEmpty() && !host.any { it.isWhitespace() }
    }

    // ---------------------------------------------------------- the page script

    private fun jsString(text: String): String = "\"${escape(text)}\""

    /**
     * The page script every app gets: `window.orien`, the
     * desktop's bridge (v3) — with the Android prelude in front
     * that routes its `/__orien/…` fetches to the Java bridge,
     * and the desktop's account-synced storage script behind it
     * when the account keeps a copy ([syncedKeptJson] is that
     * copy's {data, changed} JSON, or "null"). [controllerCard]
     * adds the desktop's best-with-a-controller card for apps
     * that ask for it.
     */
    fun bridgeScript(m: Manifest, syncedKeptJson: String, controllerCard: Boolean): String {
        val out = StringBuilder()
        out.append(PRELUDE)
        out.append("\n")
        out.append(
            BRIDGE
                .replace("%%ID%%", jsString(m.id))
                .replace("%%NAME%%", jsString(m.name))
        )
        if (syncedKeptJson != "null") {
            out.append("\n")
            out.append(SYNCED_STORAGE.replace("%%SYNCED%%", syncedKeptJson))
        }
        if (controllerCard) {
            out.append("\n")
            out.append(CONTROLLER_CARD)
        }
        return out.toString()
    }

    /** The Android prelude: `/__orien/ask` goes to the Java
     * bridge synchronously (its answer is the desktop's reply
     * envelope); `/__orien/data` and `/__orien/ready` are fire
     * and forget; every other fetch is the page's own. */
    private const val PRELUDE = """(() => {
  const native = window.__OrienBridge;
  if (!native) return;
  const realFetch = window.fetch.bind(window);
  window.fetch = (url, opts) => {
    const u = String(url);
    if (!u.startsWith("/__orien/")) return realFetch(url, opts);
    const body = opts && typeof opts.body === "string" ? opts.body : "";
    if (u === "/__orien/ask") {
      let out;
      try { out = JSON.parse(native.ask(body)); }
      catch (e) { return Promise.reject(new Error("Orien Wallet said no.")); }
      return Promise.resolve({
        ok: out.status >= 200 && out.status < 300,
        status: out.status,
        json: () => Promise.resolve(out.body),
      });
    }
    try { native.post(u, body); } catch (e) {}
    return Promise.resolve({ ok: true, status: 200, json: () => Promise.resolve({ ok: true }) });
  };
})();"""

    /** The desktop's bridge script (miniapps.rs `bridge`), with
     * its two format placeholders as tokens. */
    private const val BRIDGE = """(() => {
  if (window.orien) return;
  const ask = async (question) => {
    const answer = await fetch("/__orien/ask", { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify(question) });
    const body = await answer.json();
    if (!answer.ok) throw new Error(body.error || "Orien Wallet said no.");
    return body;
  };
  const orien = Object.freeze({
    isOrien: true,
    inWallet: true,
    version: 3,
    app: Object.freeze({ id: %%ID%%, name: %%NAME%% }),
    /** Asks the person to sign in to this app: { address, proof }. */
    signIn({ nonce } = {}) {
      if (typeof nonce !== "string" || !nonce || nonce.length > 200) return Promise.reject(new Error("signIn needs a nonce from your server (up to 200 characters)."));
      return ask({ signIn: nonce });
    },
    /** The currencies pay can ask for here. (Wallets before 1.11 have no
     *  such list, and pay only in ORN.) */
    currencies: Object.freeze(["ORN", "SOL", "USDC"]),
    /** Asks the person to pay: { to, amount, memo, nonce, currency, order }.
     *  ORN (the default): to an Orien address → { currency, from, to, amount, fee, seq, order, receipt }:
     *  final, and recorded on Orien Network as this app's, for `order`
     *  (receipt true), so the app's server can look up exactly this payment.
     *  SOL or USDC: to a Solana wallet address, from the wallet's own Solana
     *  account, the memo going on Solana with it →
     *  { currency, from, to, amount, fee, memo, signature, state }.
     *  Plus { address, proof } when a nonce asks the same Pay to sign them in. */
    pay({ to, amount, memo, nonce, currency = "ORN", order } = {}) {
      if (typeof currency !== "string" || !["ORN", "SOL", "USDC"].includes(currency.toUpperCase())) return Promise.reject(new Error("currency is \"ORN\", \"SOL\" or \"USDC\"."));
      currency = currency.toUpperCase();
      const places = { ORN: 9, SOL: 9, USDC: 6 }[currency];
      if (currency === "ORN" && (typeof to !== "string" || !/^[0-9a-fA-F]{64}$/.test(to))) return Promise.reject(new Error("pay needs an Orien address (64 letters and digits)."));
      if (currency !== "ORN" && (typeof to !== "string" || !/^[1-9A-HJ-NP-Za-km-z]{32,44}$/.test(to))) return Promise.reject(new Error("pay needs a Solana wallet address for " + currency + "."));
      if (typeof amount !== "string" || !new RegExp("^\\d+(\\.\\d{1," + places + "})?$").test(amount) || Number(amount) <= 0) return Promise.reject(new Error("pay needs an amount, as a string such as \"12.5\" (up to " + places + " decimals for " + currency + ")."));
      if (memo !== undefined && (typeof memo !== "string" || memo.length > 120)) return Promise.reject(new Error("A memo is up to 120 characters."));
      if (nonce !== undefined && (typeof nonce !== "string" || !nonce || nonce.length > 200)) return Promise.reject(new Error("A nonce is a value from your server, up to 200 characters."));
      if (order !== undefined && (typeof order !== "string" || order.length > 120 || /[\u0000-\u001f\u007f]/.test(order))) return Promise.reject(new Error("An order is up to 120 characters, on one line."));
      return ask({ pay: { to, amount, memo: memo || "", nonce, currency, order } });
    },
    /** The app's leaderboards, for apps with the "leaderboard" permission.
     *  Players signed in to Orien Network are on them; anyone can look. */
    leaderboard: Object.freeze({
      /** Puts a score on a board (each player keeps their best):
       *  { posted, signedIn, best, rank, improved }. Signed out, posted is false. */
      post(score, { board = "main" } = {}) {
        if (!Number.isSafeInteger(score) || score < 0) return Promise.reject(new Error("A score is a whole number, 0 or more."));
        if (typeof board !== "string" || !/^[a-z0-9-]{1,24}$/.test(board)) return Promise.reject(new Error("A board's name is 1 to 24 lowercase letters, digits and dashes."));
        return ask({ score: { board, score } });
      },
      /** The top of a board, best first: { top: [{ rank, name, picture, score, you }], you, signedIn }. */
      top({ board = "main", limit = 10 } = {}) {
        if (typeof board !== "string" || !/^[a-z0-9-]{1,24}$/.test(board)) return Promise.reject(new Error("A board's name is 1 to 24 lowercase letters, digits and dashes."));
        return ask({ board: { board, limit: Math.max(1, Math.min(100, Number(limit) || 10)) } });
      },
      /** Opens Orien Wallet's sign-in to Orien Network: { signedIn }. */
      signIn() {
        return ask({ account: true });
      },
    }),
    /** A folder the person chooses, kept for this app, read-only: for apps
     *  with the "folder" permission. This wallet answers that it can't
     *  (see the module note), so these reject honestly. */
    folder: Object.freeze({
      choose() { return ask({ folder: { do: "choose" } }).then((a) => a.folder); },
      get() { return ask({ folder: { do: "get" } }).then((a) => a.folder); },
      list({ extensions } = {}) {
        if (extensions !== undefined && (!Array.isArray(extensions) || extensions.some((e) => typeof e !== "string"))) return Promise.reject(new Error("extensions is a list of file endings, such as [\"mp3\"]."));
        return ask({ folder: { do: "list", extensions } }).then((a) => a.folder);
      },
      url(path) {
        if (typeof path !== "string" || !path) throw new Error("url needs a file's path, as list gives it.");
        return "/__orien/folder/" + path.split("/").map(encodeURIComponent).join("/");
      },
      forget() { return ask({ folder: { do: "forget" } }).then(() => null); },
    }),
  });
  Object.defineProperty(window, "orien", { value: orien, writable: false, configurable: false });
  window.dispatchEvent(new Event("orien#initialized"));
  // Shown only once it has fully drawn: its page, pictures and fonts loaded,
  // and a moment for the layout to settle, so nothing shifts after.
  let shown = false;
  const ready = () => { if (shown) return; shown = true; fetch("/__orien/ready", { method: "POST" }).catch(() => {}); };
  window.addEventListener("load", () => {
    const fonts = document.fonts && document.fonts.ready ? document.fonts.ready : Promise.resolve();
    Promise.race([fonts, new Promise((done) => setTimeout(done, 2500))]).then(() => setTimeout(ready, 150));
  }, { once: true });
  // No scroll bars in apps: they scroll as before, without the bars.
  const bars = document.createElement("style");
  bars.textContent = "*{scrollbar-width:none!important}*::-webkit-scrollbar{display:none!important;width:0!important;height:0!important}";
  const putBars = () => (document.head || document.documentElement).append(bars);
  if (document.documentElement) putBars(); else document.addEventListener("DOMContentLoaded", putBars, { once: true });
})();"""

    /** The desktop's account-synced storage script, with the
     * account's kept copy as its token. */
    private const val SYNCED_STORAGE = """(() => {
    let ls; try { ls = window.localStorage; } catch { return; }
    if (!ls) return;
    const SYNC = %%SYNCED%%;
    const MARK = "__orien_synced";
    const S = Storage.prototype, set = S.setItem, rem = S.removeItem, clr = S.clear;
    let timer = 0;
    const send = (keep) => {
      timer = 0;
      const data = {};
      for (let i = 0; i < ls.length; i++) { const k = ls.key(i); if (k !== MARK) data[k] = ls.getItem(k); }
      const changed = Date.now();
      set.call(ls, MARK, String(changed));
      fetch("/__orien/data", { method: "POST", body: JSON.stringify({ data, changed }), keepalive: !!keep }).catch(() => {});
    };
    const dirty = () => { clearTimeout(timer); timer = setTimeout(send, 1500); };
    const here = Number(ls.getItem(MARK) || 0);
    const before = ls.length;
    const theirs = SYNC && SYNC.data && typeof SYNC.data === "object" ? SYNC.data : null;
    const at = SYNC && Number(SYNC.changed) || 0;
    if (theirs && at > here) {
      if (here) clr.call(ls);
      for (const [k, v] of Object.entries(theirs)) if (k !== MARK) set.call(ls, k, String(v));
      set.call(ls, MARK, String(at));
      if (!here && before) dirty();
    } else if (here > at || (!here && before)) dirty();
    S.setItem = function (k, v) { set.call(this, k, v); if (this === ls && k !== MARK) dirty(); };
    S.removeItem = function (k) { rem.call(this, k); if (this === ls && k !== MARK) dirty(); };
    S.clear = function () { clr.call(this); if (this === ls) dirty(); };
    const flush = () => { if (timer) { clearTimeout(timer); send(true); } };
    Object.defineProperty(window, "__orienFlush", { value: flush });
    window.addEventListener("pagehide", flush);
  })();"""

    /** The desktop's controller card (English, as the desktop's
     * own fallback language). */
    private const val CONTROLLER_CARD = """(() => {
    const pads = () => { try { return [...navigator.getGamepads()].some(Boolean); } catch { return false; } };
    if (pads()) return;
    const show = () => {
      if (pads() || document.getElementById("__orien_pad")) return;
      const host = document.createElement("div");
      host.id = "__orien_pad";
      host.style.cssText = "position:fixed;inset:0;z-index:2147483647;display:grid;place-items:center;background:rgba(6,7,12,0.62);backdrop-filter:blur(6px);-webkit-backdrop-filter:blur(6px);font:15px/1.5 -apple-system,BlinkMacSystemFont,'Segoe UI',system-ui,sans-serif;color:#eef0f6;opacity:0;transition:opacity .25s ease";
      const root = host.attachShadow({ mode: "closed" });
      root.innerHTML = `<style>
        .card{width:min(360px,calc(100vw - 48px));padding:28px 26px 22px;border-radius:22px;background:rgba(24,26,34,0.96);border:1px solid rgba(255,255,255,0.12);box-shadow:0 30px 70px -20px rgba(0,0,0,0.8);text-align:center}
        svg{width:44px;height:44px;color:#c9c2ff}
        h1{margin:14px 0 0;font-size:19px;font-weight:650;letter-spacing:-0.01em}
        p{margin:8px 0 0;color:#a9aec0;font-size:14px}
        button{margin-top:20px;height:40px;padding:0 20px;border-radius:999px;border:1px solid rgba(255,255,255,0.16);background:rgba(255,255,255,0.08);color:inherit;font:inherit;font-weight:600;font-size:14px;cursor:pointer}
        button:hover{background:rgba(255,255,255,0.14)}
        .pulse{animation:p 1.6s ease-in-out infinite}@keyframes p{0%,100%{transform:scale(1)}50%{transform:scale(1.08)}}
      </style><div class="card" role="dialog" aria-label="Best with a controller">
        <svg class="pulse" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><line x1="6" x2="10" y1="11" y2="11"/><line x1="8" x2="8" y1="9" y2="13"/><line x1="15" x2="15.01" y1="12" y2="12"/><line x1="18" x2="18.01" y1="10" y2="10"/><path d="M17.32 5H6.68a4 4 0 0 0-3.978 3.59c-.006.052-.01.101-.017.152C2.604 9.416 2 14.456 2 16a3 3 0 0 0 3 3c1 0 1.5-.5 2-1l1.414-1.414A2 2 0 0 1 9.828 16h4.344a2 2 0 0 1 1.414.586L17 18c.5.5 1 1 2 1a3 3 0 0 0 3-3c0-1.545-.604-6.584-.685-7.258-.007-.05-.011-.1-.017-.151A4 4 0 0 0 17.32 5z"/></svg>
        <h1>Best with a controller</h1>
        <p>Press any button on your controller to connect it.</p>
        <button type="button">Play without one</button>
      </div>`;
      const gone = () => { host.style.opacity = "0"; setTimeout(() => host.remove(), 260); window.removeEventListener("gamepadconnected", gone); clearInterval(watch); };
      root.querySelector("button").addEventListener("click", gone);
      window.addEventListener("gamepadconnected", gone);
      const watch = setInterval(() => { if (pads()) gone(); }, 400);
      (document.body || document.documentElement).append(host);
      requestAnimationFrame(() => { host.style.opacity = "1"; });
    };
    if (document.readyState === "loading") document.addEventListener("DOMContentLoaded", show, { once: true }); else show();
  })();"""
}
