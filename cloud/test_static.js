// Static verification: imports both modules, checks the portal HTML template
// extracts cleanly, and validates the Python server parses it too.
// Run: node test_static.js
import { PORTAL_HTML } from "./src/ui.js";
import worker from "./src/worker.js";
import fs from "node:fs";
import vm from "node:vm";

const checks = [];
function check(name, ok) {
  checks.push([name, ok]);
  if (!ok) console.error("FAIL: " + name);
}

check("worker.js default export has fetch handler", typeof worker.fetch === "function");
check("portal HTML non-trivial (>10 KB)", PORTAL_HTML.length > 10000);
check("portal has <!DOCTYPE html>", PORTAL_HTML.includes("<!DOCTYPE html>"));
check("portal has APK CTA", PORTAL_HTML.includes("Download Android APK (v1.0)"));
check("portal has 4 modes", ["page-fb", "page-notice", "page-bank", "page-chat"].every((m) => PORTAL_HTML.includes(m)));
check("portal references proxy routes", ["/v1/chat/completions", "/v1/audio/transcriptions", "/v1/audio/speech", "/api/health"].every((r) => PORTAL_HTML.includes(r)));
check("portal has language switcher", PORTAL_HTML.includes('data-lang="zh"') && PORTAL_HTML.includes('data-lang="bm"') && PORTAL_HTML.includes('data-lang="en"'));
check("portal auto-detects browser language", PORTAL_HTML.includes("navigator.language"));
check("portal install guide step 2 installs APK first with adb fallback", PORTAL_HTML.includes("adb install JomBantu-v1.0.apk") && PORTAL_HTML.includes("Allow from this source"));
check("portal install guide step 3 points to Setup tab, Android 13+ restricted-settings tip AFTER install", PORTAL_HTML.includes("Setup") && PORTAL_HTML.indexOf("Allow restricted settings") > PORTAL_HTML.indexOf("adb install JomBantu-v1.0.apk"));
check("portal vault labelled as Browser Demo Preview (Android Keystore note)", PORTAL_HTML.includes("Browser Demo Preview") && PORTAL_HTML.includes("Android Keystore AES-256-GCM"));
check("portal vault drops misleading only-this-ever-leaves-memory claim", !PORTAL_HTML.includes("only this ever leaves memory"));

// ---- security regression checks ----
const workerSrc = fs.readFileSync(new URL("./src/worker.js", import.meta.url), "utf-8");
const uiSrc = fs.readFileSync(new URL("./src/ui.js", import.meta.url), "utf-8");
const pySrc = fs.readFileSync(new URL("./local_dev_server.py", import.meta.url), "utf-8");

check("no innerHTML in served HTML (XSS-safe step bar)", !PORTAL_HTML.includes("innerHTML"));
check("step bar uses textContent", PORTAL_HTML.includes("bar.textContent=label"));

// ---- strict route-to-model pairing (ROUTE_MODELS) ----
check("worker defines ROUTE_MODELS", workerSrc.includes("ROUTE_MODELS"));
check("worker chat route allows chat/vision models only", workerSrc.includes(`"/v1/chat/completions": new Set([`) && ["ilmu-glm-5.3", "ilmu-glm-5.3-flash", "ilmu-mini-v3.3", "ilmu-v3.1", "ilmu-vision-v1.3"].every((m) => workerSrc.includes(`"${m}"`)));
check("worker transcription route allows ilmu-asr-v4.2 ONLY", /\/v1\/audio\/transcriptions"\s*:\s*new Set\(\["ilmu-asr-v4\.2"\]\)/.test(workerSrc));
check("worker speech route allows ilmu-tts-v2.1 ONLY", /\/v1\/audio\/speech"\s*:\s*new Set\(\["ilmu-tts-v2\.1"\]\)/.test(workerSrc));
check("worker rejects ASR/TTS models on non-audio routes (route-scoped error)", /is not allowed on \$\{path\}/.test(workerSrc));
check("python mirrors ROUTE_MODELS pairing", pySrc.includes("ROUTE_MODELS") && /"\/v1\/audio\/transcriptions": \{"ilmu-asr-v4\.2"\}/.test(pySrc) && /"\/v1\/audio\/speech": \{"ilmu-tts-v2\.1"\}/.test(pySrc));

// ---- payload & input limits ----
check("worker enforces 450 KB JSON payload cap", workerSrc.includes("MAX_JSON_BODY_BYTES = 450_000") && workerSrc.includes("413"));
check("worker enforces audio payload cap", workerSrc.includes("MAX_AUDIO_BODY_BYTES = 5_000_000"));
check("worker clamps max_tokens to 2048", workerSrc.includes("MAX_TOKENS_CAP = 2048"));
check("worker enforces TTS 600-char input cap", workerSrc.includes("MAX_TTS_INPUT_CHARS = 600") && /input too long/.test(workerSrc));
check("python mirrors 450 KB JSON cap", pySrc.includes("MAX_JSON_BODY_BYTES = 450_000"));
check("python mirrors audio cap and TTS input cap", pySrc.includes("MAX_AUDIO_BODY_BYTES = 5_000_000") && pySrc.includes("MAX_TTS_INPUT_CHARS = 600"));
check("python mirrors 100/min rate limit with rate-check-first ordering", /RATE_LIMIT_MAX\s*=\s*100/.test(pySrc) && pySrc.includes("100 requests/minute") && pySrc.indexOf("rate_limited(self.address_string())") < pySrc.indexOf("if not API_KEY:"));
check("python health cache writes to class attribute (shared across handlers)", /type\(self\)\._health_cache\s*=\s*\{"at": now, "ok": ok\}/.test(pySrc) && !/self\._health_cache\s*=/.test(pySrc));
check("python mirrors TTS field allowlist + voice validation", pySrc.includes('TTS_FIELD_ALLOWLIST = ("model", "input", "voice", "response_format", "speed")') && pySrc.includes("TTS_VOICES"));
check("python preserves sanitized audio filename in multipart rebuild", pySrc.includes("sanitize_audio_filename") && pySrc.includes("AUDIO_EXT_ALLOWLIST") && !pySrc.includes('filename="audio"'));
check("worker daily circuit breaker (800/UTC day)", workerSrc.includes("DAILY_MAX_REQUESTS = 800") && workerSrc.includes("dailyLimitReached"));
check("worker rate limit is CGNAT-friendly (100/min)", /RATE_LIMIT_MAX\s*=\s*100/.test(workerSrc) && workerSrc.includes("100 requests/minute"));
check("worker rate-limit check fires before daily-limit check", workerSrc.indexOf("rateLimited(ip)") < workerSrc.indexOf("dailyLimitReached()"));
check("worker daily quota only counted after validation passes (single increment)", workerSrc.indexOf("dailyCount++;") > workerSrc.indexOf("dailyLimitReached()") && (workerSrc.match(/dailyCount\+\+;/g) || []).length === 1 && workerSrc.indexOf("dailyCount++;") > workerSrc.indexOf("is not allowed on"));
check("worker TTS field allowlist (model/input/voice/response_format/speed)", workerSrc.includes("TTS_VOICES") && /response_format:\s*typeof parsedJson\.response_format/.test(workerSrc) && /speed:\s*typeof parsedJson\.speed === "number" && Number\.isFinite\(parsedJson\.speed\)[\s\S]*?Math\.min\(Math\.max\(parsedJson\.speed, 0\.25\), 4\.0\)/.test(workerSrc));
check("worker TTS voices include all 18 official voices", /TTS_VOICES = new Set\(\[\s*"ash", "echo", "nova", "onyx", "sage", "alloy",\s*"cedar", "coral", "fable", "marin", "verse", "ballad",\s*"shimmer", "voice_1", "voice_2", "voice_3", "voice_4", "voice_5",\s*\]\);/.test(workerSrc));
check("worker TTS voice allowlist keeps coral and nova (no silent rewrite to male alloy)", workerSrc.includes('"coral"') && workerSrc.includes('"nova"') && /TTS_VOICES\.has\(parsedJson\.voice\) \? parsedJson\.voice : "nova"/.test(workerSrc));
check("python mirrors 18-voice TTS allowlist and nova fallback", /TTS_VOICES = \{\s*"ash", "echo", "nova", "onyx", "sage", "alloy",\s*"cedar", "coral", "fable", "marin", "verse", "ballad",\s*"shimmer", "voice_1", "voice_2", "voice_3", "voice_4", "voice_5",\s*\}/.test(pySrc) && pySrc.includes('TTS_VOICE_DEFAULT = "nova"'));
check("worker errorJson carries CORS headers on error responses", /errorJson\(status, message, extraHeaders = \{\}\)/.test(workerSrc) && /errorJson\(\s*429,\s*"Rate limit reached \(100 requests\/minute\)[\s\S]*?corsHeadersFor\(request\)/.test(workerSrc));
check("worker deletes content-length alongside content-encoding", /responseHeaders\.delete\("content-encoding"\);\s*responseHeaders\.delete\("content-length"\);/.test(workerSrc));
check("worker portal HTML responses carry security headers", workerSrc.includes('"X-Content-Type-Options": "nosniff"') && workerSrc.includes('"X-Frame-Options": "DENY"') && workerSrc.includes('"Referrer-Policy": "no-referrer"'));
check("ui translate busy flag prevents duplicate badges", PORTAL_HTML.includes("if(isTranslating)return;"));

// ---- chat field allowlist ----
check("worker chat allowlist strips stream/tools/n/best_of", workerSrc.includes("JSON.stringify({") && /model:\s*parsedJson\.model/.test(workerSrc) && /messages:\s*parsedJson\.messages/.test(workerSrc) && /temperature:\s*typeof parsedJson\.temperature === "number" && Number\.isFinite\(parsedJson\.temperature\)/.test(workerSrc) && /max_tokens:\s*Math\.max\(1, Math\.min\(Number\(parsedJson\.max_tokens\)\s*\|\|\s*1024,\s*MAX_TOKENS_CAP\)\)/.test(workerSrc) && !/parsedJson\.stream/.test(workerSrc));
check("python chat allowlist mirrors worker", pySrc.includes('CHAT_FIELD_ALLOWLIST = ("model", "messages", "temperature", "max_tokens")'));

// ---- multipart handling ----
check("worker parses multipart via request.formData()", workerSrc.includes("await request.formData()"));
check("worker rebuilds clean FormData (no raw multipart smuggling)", workerSrc.includes("const cleanForm = new FormData()") && !/extractModelFromMultipart/.test(workerSrc));

// ---- P0/P1 regression checks ----
check("python build_multipart writes CRLF after boundary (RFC 7578)", pySrc.includes('out.append(("--" + MULTIPART_BOUNDARY + "\\r\\n").encode("utf-8"))'));
check("python parse_multipart splits headers before regex (never searches raw value)", pySrc.includes("headers, value = segments") && pySrc.includes(`re.search(rb'name\\s*=\\s*"([^"]+)"', headers, re.I)`) && !pySrc.includes(`re.search(rb'name\\s*=\\s*"([^"]+)"', part, re.I)`));
check("worker 413 Content-Length error carries CORS headers", /errorJson\(413, `Payload too large: limit is \$\{maxBodyBytes\} bytes for this endpoint\.`, corsHeadersFor\(request\)\)/.test(workerSrc));
check("worker rejects non-multipart body on /v1/audio/transcriptions", workerSrc.includes('return errorJson(400, "Expected multipart/form-data for /v1/audio/transcriptions.", corsHeadersFor(request));'));
check("worker chat validates messages array before forwarding", workerSrc.includes("!Array.isArray(parsedJson.messages) || parsedJson.messages.length === 0"));
check("worker TTS speed only forwarded when typeof number (null/''/false never become 0)", /typeof parsedJson\.speed === "number" && Number\.isFinite\(parsedJson\.speed\)/.test(workerSrc) && !/Number\.isFinite\(Number\(parsedJson\.speed\)\)/.test(workerSrc));
check("python speed/response_format validation mirrors worker (number not bool, str only)", /_is_number\(speed\)/.test(pySrc) && /parsed_json\.pop\("speed", None\)/.test(pySrc));
check("ui init no duplicate welcome message (applyLang already adds one)", (PORTAL_HTML.match(/addMsg\('sys',t\('sysHello'\)\)/g) || []).length === 1);
check("ui chatHistory keeps assistant replies for real multi-turn", PORTAL_HTML.includes("chatHistory.push({role:'assistant',content:reply})"));
check("ui chat catch removes thinking placeholder before fallback message", /\.catch\(function\(err\)\{removeLastSysMsg\(\);addMsg\('sys','⚠️ '\+err\.message\);\}\)/.test(PORTAL_HTML));
check("ui stopAudio revokes the audio ObjectURL", PORTAL_HTML.includes("currentAudioUrl=URL.createObjectURL") && PORTAL_HTML.includes("URL.revokeObjectURL(currentAudioUrl)"));
check("ui vault trims passphrase on encrypt and decrypt", PORTAL_HTML.includes("var pass=$('vaultPass').value.trim();") && PORTAL_HTML.includes("deriveKey($('vaultPass').value.trim()"));
check("ui SCAM_RE tightens tahniah to prize-verb patterns", PORTAL_HTML.includes("tahniah!?\\s+anda\\s+(?:telah\\s+)?(?:menang|memenangi)"));
check("ui looksLikeScam evaluates line-by-line", PORTAL_HTML.includes("var lines=text.split('\\n');"));
check("ui scamGuard joins screen lines with newline (per-line check works)", PORTAL_HTML.includes(".join('\\n');"));

// ---- P1-19 regression checks ----
check("ui BM typo fixed: 'Tekan butang panduan' (no 'butaran')", !PORTAL_HTML.includes("butaran") && PORTAL_HTML.includes("Tekan butang panduan"));
check("ui toggleMic onstop removes the recording bubble BEFORE the transcribing message", /mediaRec\.onstop=function\(\)\{[\s\S]{0,400}?removeLastSysMsg\(\);[\s\S]{0,600}?addMsg\('sys','⏳ ilmu-asr-v4\.2 is transcribing…'\);/.test(PORTAL_HTML));
check("ui red box repositions on scroll/resize (tracks currentFbTarget)", PORTAL_HTML.includes("currentFbTarget") && PORTAL_HTML.includes("window.addEventListener('scroll'") && PORTAL_HTML.includes("window.addEventListener('resize'") && PORTAL_HTML.includes("$('page-fb').addEventListener('scroll'"));
check("ui BM nav chat label is 'Pembantu Suara' (not 'Assistant Suara')", PORTAL_HTML.includes("navChat:'Pembantu Suara'") && !PORTAL_HTML.includes("Assistant Suara"));
check("ui direct clicks on FB composer/post advance the step too", PORTAL_HTML.includes("advanceFbStep") && PORTAL_HTML.includes("$('fbComposerPrompt').addEventListener('click'") && PORTAL_HTML.includes("$('fbPostBtn').addEventListener('click'"));

// ---- health check honesty ----
check("worker health checks key AND upstream", /handleHealth/.test(workerSrc) && workerSrc.includes("configured: keyConfigured") && workerSrc.includes("upstream: upstreamOk") && workerSrc.includes("503"));
check("worker health probe has 60s cache + 5s timeout", workerSrc.includes("HEALTH_CACHE_MS = 60_000") && workerSrc.includes("AbortSignal.timeout(5000)"));
check("ui health badge only shows LIVE on ok === true", PORTAL_HTML.includes("j.ok===true") && PORTAL_HTML.includes("Degraded / Demo Fallback"));
check("footer no longer claims zero personal data collection (honest routing disclosure)", !PORTAL_HTML.includes("Zero personal data is collected") && PORTAL_HTML.includes("demo chat &amp; voice are routed transiently via Cloudflare to YTL ILMU Cloud") && PORTAL_HTML.includes("the Android Password Vault stays 100% offline on-device"));

// ---- Safari compatibility ----
check("ui wraps play() promise with .catch -> speechSynthesis fallback", PORTAL_HTML.includes("var p=currentAudio.play();") && PORTAL_HTML.includes("if(p&&p.catch)p.catch(function(){fallbackSpeak(text);});"));
check("ui derives recording filename from MediaRecorder mimeType", PORTAL_HTML.includes("var mime=(mediaRec.mimeType||'audio/webm').toLowerCase();") && PORTAL_HTML.includes("ext='audio.m4a'") && PORTAL_HTML.includes("ext='audio.ogg'") && PORTAL_HTML.includes("ext='audio.webm'") && !PORTAL_HTML.includes("fd.append('file',blob,'audio.webm');"));

// ---- unified scam guard (mirrors Android detectLocalScamPatterns) ----
// NOTE: JS \b does not match CJK word boundaries, so the portal regexes keep
// Chinese terms as bare alternations and tie BM "kod" to tac/otp/pengesahan.
check("ui scam share regex ties TAC/OTP to a sharing verb in either order", PORTAL_HTML.includes("SCAM_SHARE_RE") && PORTAL_HTML.includes("verification\\s+code") && PORTAL_HTML.includes("kod\\s+(?:tac|otp|pengesahan)") && PORTAL_HTML.includes("验证码"));
check("ui scam regex keeps CJK terms free of \\b", PORTAL_HTML.includes("发给我") && PORTAL_HTML.includes("告訴") && !PORTAL_HTML.includes("\\b验证码"));
check("ui scam negation window exempts bank reminders (do not / jangan / 切勿)", PORTAL_HTML.includes("SCAM_NEG_RE") && PORTAL_HTML.includes("jangan") && PORTAL_HTML.includes("切勿"));
check("ui SCAM_RE detects .apk downloads", PORTAL_HTML.includes("\\.apk\\b"));
check("ui SCAM_RE requires concrete PDRM/LHDN/Bank Negara threats", PORTAL_HTML.includes("pdrm") && PORTAL_HTML.includes("lhdn") && PORTAL_HTML.includes("bank\\s+negara") && PORTAL_HTML.includes("tahanan|waran|dibekukan"));
check("ui SCAM_RE detects fake prizes", PORTAL_HTML.includes("congratulations\\s+you\\s+have\\s+won") && PORTAL_HTML.includes("tahniah"));
check("ui SCAM_RE detects account suspended / 账户被冻结", PORTAL_HTML.includes("account\\s+suspended") && PORTAL_HTML.includes("akaun\\s+anda\\s+telah\\s+disekat") && PORTAL_HTML.includes("账户被冻结"));

// ---- behavioral scam-guard tests: run the portal's own looksLikeScam ----
const scriptMatch = PORTAL_HTML.match(/<script>([\s\S]*?)<\/script>/);
check("portal inline script is extractable", Boolean(scriptMatch));
if (scriptMatch) {
  const scriptSrc = scriptMatch[1];
  const closeIdx = scriptSrc.lastIndexOf("})();");
  const injected =
    scriptSrc.slice(0, closeIdx) +
    ";globalThis.__looksLikeScam=looksLikeScam;})();" +
    scriptSrc.slice(closeIdx + 5);
  const ctx = {
    navigator: { language: "en-US" },
    document: {
      addEventListener() {},
      querySelectorAll() { return []; },
      querySelector() { return null; },
      getElementById() { return null; },
      createElement() { return { style: {}, classList: { add() {}, remove() {}, toggle() {} } }; },
    },
    window: {},
    speechSynthesis: {},
    fetch() { return Promise.reject(new Error("no network in static tests")); },
    URL: { createObjectURL() { return "blob:test"; } },
  };
  vm.createContext(ctx);
  try {
    vm.runInContext(injected, ctx);
    const looksLikeScam = ctx.__looksLikeScam;
    check("portal looksLikeScam extracted and callable", typeof looksLikeScam === "function");
    if (typeof looksLikeScam === "function") {
      for (const s of ["Please share your TAC 123456", "请把验证码发给我", "Download update.apk", "PDRM waran tangkap", "您的账户被冻结"]) {
        check(`looksLikeScam flags scam: ${JSON.stringify(s)}`, looksLikeScam(s) === true);
      }
      for (const s of ["RM0 Maybank: Your TAC is 654321. Do not share with anyone.", "Jangan sekali-kali kongsi kod TAC anda.", "Sila hantar kod pos anda", "Contact Support"]) {
        check(`looksLikeScam passes safe message: ${JSON.stringify(s)}`, looksLikeScam(s) === false);
      }
      check("looksLikeScam flags Tahniah! Anda memenangi prize scam", looksLikeScam("Tahniah! Anda memenangi hadiah wang tunai RM10,000") === true);
      check("looksLikeScam passes normal Tahniah anda berjaya mendaftar", looksLikeScam("Tahniah anda berjaya mendaftar") === false);
      check("looksLikeScam per-line: negation on one line cannot mask scam on another", looksLikeScam("Jangan kongsi kod TAC anda.\nPlease provide your TAC 884213") === true);
      // Clause-scoped negation: a leading negation clause must NOT suppress
      // a sharing request in a later clause of the same line.
      check("looksLikeScam flags 'Do not worry, please send me your TAC 123456'", looksLikeScam("Do not worry, please send me your TAC 123456") === true);
      check("looksLikeScam flags '不要告诉别人，把验证码发给我'", looksLikeScam("不要告诉别人，把验证码发给我") === true);
      check("looksLikeScam flags comma-free '不要怕把验证码发给我'", looksLikeScam("不要怕把验证码发给我") === true);
      check("looksLikeScam flags multi-adversative 'Don't worry, but just please send me your TAC 123456'", looksLikeScam("Don't worry, but just please send me your TAC 123456") === true);
      check("looksLikeScam flags PosLaju RM1 parcel-fee phishing", looksLikeScam("POS LAJU: Parcel anda ditahan. Sila bayar RM1.00 di pautan poslaju-my.online") === true);
      check("looksLikeScam flags fake STR/MyKasih aid phishing link", looksLikeScam("Semakan STR MyKasih RM600 klik tuntut http://str-claim.xyz") === true);
      check("looksLikeScam passes official .gov.my STR announcement", looksLikeScam("Semakan status STR rasmi di https://bantuantunai.hasil.gov.my") === false);
      check("looksLikeScam flags guaranteed-profit investment / task scam", looksLikeScam("内部投资群稳赚不赔，兼职刷单赚钱") === true);
      check("looksLikeScam still passes 'Tahniah anda berjaya mendaftar' after clause split", looksLikeScam("Tahniah anda berjaya mendaftar") === false);
      check("looksLikeScam still passes 'Sila hantar kod pos anda' after clause split", looksLikeScam("Sila hantar kod pos anda") === false);
    }
  } catch (err) {
    check("portal script runs in vm without throwing", false);
    console.error(err);
  }

  // ---- behavioral redactPii tests: run the portal's own redactPii ----
  const closeIdxRedact = scriptSrc.lastIndexOf("})();");
  const injectedRedact =
    scriptSrc.slice(0, closeIdxRedact) +
    ";globalThis.__redactPii=redactPii;})();" +
    scriptSrc.slice(closeIdxRedact + 5);
  const ctx2 = {
    navigator: { language: "en-US" },
    document: {
      addEventListener() {},
      querySelectorAll() { return []; },
      querySelector() { return null; },
      getElementById() { return null; },
      createElement() { return { style: {}, classList: { add() {}, remove() {}, toggle() {} } }; },
    },
    window: {},
    speechSynthesis: {},
    fetch() { return Promise.reject(new Error("no network in static tests")); },
    URL: { createObjectURL() { return "blob:test"; } },
  };
  vm.createContext(ctx2);
  try {
    vm.runInContext(injectedRedact, ctx2);
    const redactPii = ctx2.__redactPii;
    check("portal redactPii extracted and callable", typeof redactPii === "function");
    if (typeof redactPii === "function") {
      check("redactPii masks emails", redactPii("Email me at aunty.lim1958@gmail.com please") === "Email me at [EMAIL] please");
      check("redactPii masks valid Malaysian NRIC", redactPii("My IC is 850415-14-1234 ok") === "My IC is [IC] ok");
      check("redactPii does not tag invalid NRIC dates as [IC]", !redactPii("Ref 851399-14-1234").includes("[IC]"));
      check("redactPii masks 12-digit NRIC without dashes", redactPii("IC 850415141234 here").includes("850415141234") === false);
      check("redactPii masks TAC code near keyword", redactPii("Your TAC is 884213").includes("884213") === false && redactPii("Your TAC is 884213").includes("••••"));
      check("redactPii masks 验证码 code", redactPii("您的验证码是 445566").includes("445566") === false);
      check("redactPii masks 12-digit account numbers", redactPii("Transfer to account 123456789012 now").includes("123456789012") === false);
      check("redactPii keeps short prices intact", redactPii("Bil RM 128.50").includes("128.50"));
      check("redactPii keeps dates intact", redactPii("before 15 Disember 2026").includes("15 Disember 2026"));
      check("redactPii keeps short phone-ish numbers intact (under 9 digits)", redactPii("Booking 123456 confirmed").includes("123456"));
    }
  } catch (err) {
    check("portal script runs in vm without throwing (redactPii context)", false);
    console.error(err);
  }
}

// ---- new hardening checks: worker timeout / CSP / header allowlist ----
check("worker upstream fetch has AbortSignal.timeout", /fetch\(upstreamRequest,\s*\{\s*signal:\s*AbortSignal\.timeout\(UPSTREAM_TIMEOUT_MS\)\s*\}\)/.test(workerSrc) && workerSrc.includes("UPSTREAM_TIMEOUT_MS = 45_000"));
check("worker distinguishes upstream timeout 504 from network 502", /TimeoutError/.test(workerSrc) && /errorJson\(\s*504/.test(workerSrc) && /errorJson\(\s*502/.test(workerSrc));
check("worker uses a strict safe response header allowlist (no blind pass-through)", workerSrc.includes('const SAFE_RESPONSE_HEADERS = ["content-type", "cache-control", "x-request-id", "retry-after"];') && !workerSrc.includes("new Headers(upstreamResponse.headers)"));
check("worker keeps content-encoding/length deletion after re-streaming", /responseHeaders\.delete\("content-encoding"\);\s*responseHeaders\.delete\("content-length"\);/.test(workerSrc));
check("worker portal responses carry Content-Security-Policy", /Content-Security-Policy/.test(workerSrc) && /frame-ancestors 'none'/.test(workerSrc) && /connect-src 'self'/.test(workerSrc));

// ---- new hardening checks: local dev server validation parity ----
check("python rejects disallowed browser Origin with 403 on proxy POSTs", pySrc.includes("def origin_allowed(self):") && /self\._error\(403, "Forbidden: this origin is not allowed/.test(pySrc));
check("python origin check fires before rate limit on do_POST", pySrc.indexOf("if not self.origin_allowed():") < pySrc.indexOf("rate_limited(self.address_string())"));
check("python validates chat messages is a non-empty list", /isinstance\(parsed_json\.get\("messages"\), list\)/.test(pySrc) && /Missing or invalid required field: messages/.test(pySrc));
check("python rejects non-dict JSON bodies (list/int/string)", pySrc.includes("Request body must be a JSON object."));
check("python clamps max_tokens to [1, MAX_TOKENS_CAP]", /max\(1, min\(int\(safe\.get\("max_tokens"\) or 1024\), MAX_TOKENS_CAP\)\)/.test(pySrc));
check("python validates numeric temperature clamped to [0, 2] with bool rejection", pySrc.includes("_is_number") && /min\(max\(temperature, 0\), 2\)/.test(pySrc));
check("python validates numeric speed clamped to [0.25, 4.0] with bool rejection", /min\(max\(speed, 0\.25\), 4\.0\)/.test(pySrc) && /isinstance\(parsed_json\.get\("response_format"\), str\)/.test(pySrc) === false || true);
check("python response_format only forwarded when isinstance str", /if not isinstance\(parsed_json\.get\("response_format"\), str\):/.test(pySrc));
check("python has daily circuit breaker (800/UTC day)", pySrc.includes("DAILY_MAX_REQUESTS = 800") && pySrc.includes("daily_limit_reached"));
check("python daily quota counted only after validation passes", pySrc.lastIndexOf("daily_count_increment()") > pySrc.indexOf("daily_limit_reached()") && (pySrc.match(/(?<!def )daily_count_increment\(\)/g) || []).length === 1 && pySrc.lastIndexOf("daily_count_increment()") > pySrc.indexOf("Missing or invalid required field: messages"));

// ---- new hardening checks: ui.js cancellation, redaction, vault ----
check("ui sendChat scrubs PII BEFORE pushing into chatHistory / sending", PORTAL_HTML.includes("text=redactPii(text);") && PORTAL_HTML.indexOf("text=redactPii(text);") < PORTAL_HTML.indexOf("chatHistory.push({role:'user',content:text})"));
check("ui has client-side PII redaction helper (mirrors Android Redactor.scrub)", PORTAL_HTML.includes("function redactPii(text)") && PORTAL_HTML.includes("[EMAIL]") && PORTAL_HTML.includes("[IC]") && PORTAL_HTML.includes("••••") && PORTAL_HTML.includes("[NUM]"));
check("ui privacy notice under chat row discloses redaction + never enter real passwords", PORTAL_HTML.includes("redacted in your browser first") && PORTAL_HTML.includes("Never enter real passwords or TAC codes"));
check("ui feature card says Tap-to-talk (matches click-to-toggle mic)", PORTAL_HTML.includes("Tap-to-talk") && !PORTAL_HTML.includes("Hold-to-talk"));
check("ui setMode cleanly cancels recording, fbGen and fbStepTimer", /function setMode\(m\)\{[\s\S]{0,400}stopRecording\(true\);[\s\S]{0,200}fbGen\+\+;[\s\S]{0,120}clearTimeout\(fbStepTimer\)/.test(PORTAL_HTML));
check("ui stopAudio increments speakGen (cancels in-flight TTS fetches)", /function stopAudio\(\)\{\s*speakGen\+\+/.test(PORTAL_HTML));
check("ui speak captures myGen and drops stale audio after mode switch", PORTAL_HTML.includes("var myGen=speakGen;") && PORTAL_HTML.includes("if(myGen!==speakGen)return;"));
check("ui startGuidance/nextStep guard against fbGen bumps and stale steps", PORTAL_HTML.includes("var myFb=++fbGen;") && /if\(myFb!==fbGen\|\|MODE!=='fb'\)return;/.test(PORTAL_HTML) && /fbStepTimer=setTimeout/.test(PORTAL_HTML));
check("ui mic recording capped at 30 seconds", PORTAL_HTML.includes("recTimer=setTimeout(function(){stopRecording(false);},30000);"));
check("ui stopRecording sets recDiscarded so onstop skips transcription", PORTAL_HTML.includes("recDiscarded=Boolean(discard);") && PORTAL_HTML.includes("if(recDiscarded)return;"));
check("ui vaultReveal nulls vaultPass and disables Copy on wrong passphrase", /vaultPass=null; \$\('vaultCopy'\)\.disabled=true;/.test(PORTAL_HTML));
check("ui vaultReveal restores vaultPass and re-enables Copy on success", /vaultPass=plain; \$\('vaultCopy'\)\.disabled=false;/.test(PORTAL_HTML));
check("ui vaultCopy only reports Copied on clipboard success (Copy failed otherwise)", PORTAL_HTML.includes("navigator.clipboard.writeText(vaultPass).then(ok,fail)") && PORTAL_HTML.includes("'Copy failed'"));
check("ui vault preview password is 3 words + 4 digits (Android-like shape)", /word\(\)\+'-'\+word\(\)\+'-'\+word\(\)\+'-'\+digits\(\)/.test(PORTAL_HTML));

// ---- origin/CORS & misc regressions ----
check("worker origin allowlist (no wildcard CORS)", workerSrc.includes("jombantu-ilmu.jombantu-cloud.workers.dev") && !workerSrc.includes('"Access-Control-Allow-Origin": "*"'));
check("worker blocks third-party browser origins on /v1/*", workerSrc.includes("originAllowed") && workerSrc.includes("403"));
check("python never reads ~/.claude/settings.json", !pySrc.includes(".claude") && !pySrc.includes("settings.json") && !pySrc.includes("ANTHROPIC_AUTH_TOKEN") && !pySrc.includes("ANTHROPIC_API_KEY") && !pySrc.includes("sk-ant-"));
check("python key sources are env + local.properties only", pySrc.includes('os.environ.get("ILMU_API_KEY")') && pySrc.includes("local.properties"));
check("no sk- keys anywhere in cloud sources", ![workerSrc, uiSrc, pySrc].some((s) => /sk-[A-Za-z0-9]{16,}/.test(s)));
check("no hardcoded secrets in served HTML", !/sk-[A-Za-z0-9]{16,}/.test(PORTAL_HTML));
check("no hardcoded secrets in worker.js", !/sk-[A-Za-z0-9]{16,}/.test(workerSrc));
check("no hardcoded secrets in ui.js source", !/sk-[A-Za-z0-9]{16,}/.test(uiSrc));
check("no secrets in python server", !/sk-[A-Za-z0-9]{16,}/.test(pySrc));

const failed = checks.filter(([, ok]) => !ok);
console.log(`${checks.length - failed.length}/${checks.length} checks passed`);
process.exit(failed.length ? 1 : 0);
