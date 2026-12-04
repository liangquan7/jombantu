// Static verification: imports both modules, checks the portal HTML template
// extracts cleanly, and validates the Python server parses it too.
// Run: node test_static.js
import { PORTAL_HTML } from "./src/ui.js";
import worker from "./src/worker.js";
import fs from "node:fs";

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
check("worker daily circuit breaker (4000/UTC day)", workerSrc.includes("DAILY_MAX_REQUESTS = 4000") && workerSrc.includes("dailyLimitReached"));
check("worker rate limit is tight (30/min)", /RATE_LIMIT_MAX\s*=\s*30/.test(workerSrc));

// ---- chat field allowlist ----
check("worker chat allowlist strips stream/tools/n/best_of", workerSrc.includes("JSON.stringify({") && /model:\s*parsedJson\.model/.test(workerSrc) && /messages:\s*parsedJson\.messages/.test(workerSrc) && /temperature:\s*parsedJson\.temperature/.test(workerSrc) && /max_tokens:\s*Math\.min\(Number\(parsedJson\.max_tokens\)\s*\|\|\s*1024,\s*MAX_TOKENS_CAP\)/.test(workerSrc) && !/parsedJson\.stream/.test(workerSrc));
check("python chat allowlist mirrors worker", pySrc.includes('CHAT_FIELD_ALLOWLIST = ("model", "messages", "temperature", "max_tokens")'));

// ---- multipart handling ----
check("worker parses multipart via request.formData()", workerSrc.includes("await request.formData()"));
check("worker rebuilds clean FormData (no raw multipart smuggling)", workerSrc.includes("const cleanForm = new FormData()") && !/extractModelFromMultipart/.test(workerSrc));

// ---- health check honesty ----
check("worker health checks key AND upstream", /handleHealth/.test(workerSrc) && workerSrc.includes("configured: keyConfigured") && workerSrc.includes("upstream: upstreamOk") && workerSrc.includes("503"));
check("worker health probe has 60s cache + 5s timeout", workerSrc.includes("HEALTH_CACHE_MS = 60_000") && workerSrc.includes("AbortSignal.timeout(5000)"));
check("ui health badge only shows LIVE on ok === true", PORTAL_HTML.includes("j.ok===true") && PORTAL_HTML.includes("Degraded / Demo Fallback"));

// ---- Safari compatibility ----
check("ui wraps play() promise with .catch -> speechSynthesis fallback", PORTAL_HTML.includes("var p=currentAudio.play();") && PORTAL_HTML.includes("if(p&&p.catch)p.catch(function(){fallbackSpeak(text);});"));
check("ui derives recording filename from MediaRecorder mimeType", PORTAL_HTML.includes("var mime=(mediaRec.mimeType||'audio/webm').toLowerCase();") && PORTAL_HTML.includes("ext='audio.m4a'") && PORTAL_HTML.includes("ext='audio.ogg'") && PORTAL_HTML.includes("ext='audio.webm'") && !PORTAL_HTML.includes("fd.append('file',blob,'audio.webm');"));

// ---- unified scam regex (mirrors Android detectLocalScamPatterns) ----
check("ui SCAM_RE requires request/sharing verb around TAC/OTP", PORTAL_HTML.includes("sebutkan\\s+kod") && PORTAL_HTML.includes("verification code") && PORTAL_HTML.includes("验证码") && PORTAL_HTML.includes("输入"));
check("ui SCAM_RE detects .apk downloads", PORTAL_HTML.includes("\\.apk\\b"));
check("ui SCAM_RE detects Macau scam PDRM/LHDN/Bank Negara urgency", PORTAL_HTML.includes("pdrm") && PORTAL_HTML.includes("lhdn") && PORTAL_HTML.includes("bank\\s+negara"));
check("ui SCAM_RE detects fake prizes", PORTAL_HTML.includes("congratulations\\s+you\\s+have\\s+won") && PORTAL_HTML.includes("tahniah"));
check("ui SCAM_RE detects account suspended / 账户被冻结", PORTAL_HTML.includes("account\\s+suspended") && PORTAL_HTML.includes("akaun\\s+anda\\s+telah\\s+disekat") && PORTAL_HTML.includes("账户被冻结"));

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
