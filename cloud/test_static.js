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
check("worker daily circuit breaker (4000/UTC day)", workerSrc.includes("DAILY_MAX_REQUESTS = 4000") && workerSrc.includes("dailyLimitReached"));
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
    }
  } catch (err) {
    check("portal script runs in vm without throwing", false);
    console.error(err);
  }
}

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
