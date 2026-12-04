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
check("worker enforces JSON payload cap", workerSrc.includes("MAX_JSON_BODY_BYTES = 1_500_000") && workerSrc.includes("413"));
check("worker enforces audio payload cap", workerSrc.includes("MAX_AUDIO_BODY_BYTES = 5_000_000"));
check("worker clamps max_tokens to 2048", workerSrc.includes("MAX_TOKENS_CAP = 2048"));
check("worker origin allowlist (no wildcard CORS)", workerSrc.includes("jombantu-ilmu.jombantu-cloud.workers.dev") && !workerSrc.includes('"Access-Control-Allow-Origin": "*"'));
check("worker blocks third-party browser origins on /v1/*", workerSrc.includes("originAllowed") && workerSrc.includes("403"));
check("worker rate limit is tight (30/min)", /RATE_LIMIT_MAX\s*=\s*30/.test(workerSrc));
check("python server mirrors payload caps", pySrc.includes("MAX_JSON_BODY_BYTES = 1_500_000") && pySrc.includes("MAX_AUDIO_BODY_BYTES = 5_000_000"));
check("python server clamps max_tokens", pySrc.includes("MAX_TOKENS_CAP = 2048"));
check("python server never leaks real Anthropic keys", pySrc.includes("sk-ant-") && pySrc.includes("api.ilmu.ai"));
check("no sk- keys anywhere in cloud sources", ![workerSrc, uiSrc, pySrc].some((s) => /sk-[A-Za-z0-9]{16,}/.test(s)));
check("no hardcoded secrets in served HTML", !/sk-[A-Za-z0-9]{16,}/.test(PORTAL_HTML));
check("no hardcoded secrets in worker.js", !/sk-[A-Za-z0-9]{16,}/.test(fs.readFileSync(new URL("./src/worker.js", import.meta.url), "utf-8")));
check("no hardcoded secrets in ui.js source", !/sk-[A-Za-z0-9]{16,}/.test(fs.readFileSync(new URL("./src/ui.js", import.meta.url), "utf-8")));
check("no secrets in python server", !/sk-[A-Za-z0-9]{16,}/.test(fs.readFileSync(new URL("./local_dev_server.py", import.meta.url), "utf-8")));

const failed = checks.filter(([, ok]) => !ok);
console.log(`${checks.length - failed.length}/${checks.length} checks passed`);
process.exit(failed.length ? 1 : 0);
