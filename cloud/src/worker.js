// JomBantu Secure ILMU Proxy — Cloudflare Worker (zero dependencies)
// Proxies /v1/chat/completions, /v1/audio/transcriptions, /v1/audio/speech
// to https://api.ilmu.ai/v1/* using ILMU_API_KEY stored in Worker Secrets.
// Also serves the Interactive Web Live Demo & APK Download portal page.

import { PORTAL_HTML } from "./ui.js";

const ILMU_ORIGIN = "https://api.ilmu.ai";

// Strict route-to-model pairing: a model is only accepted on the endpoint it
// is meant for, so e.g. an ASR model can never be abused via chat routes.
const ROUTE_MODELS = {
  "/v1/chat/completions": new Set([
    "ilmu-glm-5.3",
    "ilmu-glm-5.3-flash",
    "ilmu-mini-v3.3",
    "ilmu-v3.1",
    "ilmu-vision-v1.3",
  ]),
  "/v1/audio/transcriptions": new Set(["ilmu-asr-v4.2"]),
  "/v1/audio/speech": new Set(["ilmu-tts-v2.1"]),
};

const PROXY_ROUTES = new Set(Object.keys(ROUTE_MODELS));

// Defense-in-depth against credit abuse (Worker isolates are ephemeral, so all
// of this state is per-isolate — that's fine for a hackathon proxy):
//  1. Per-IP sliding-window rate limit (100/min, below — generous enough
//     for judges behind Malaysian CGNAT / shared conference Wi-Fi).
//  2. Daily in-isolate circuit breaker (4000 requests/UTC day) so a runaway
//     loop across many IPs still cannot drain hackathon credits.
//  3. Strict Origin check for browser CORS — only our own portal, the deployed
//     workers.dev host, and localhost dev servers may call /v1/*; requests
//     with no Origin (Android OkHttp, curl, uptime checks) pass normally,
//     and disallowed browser origins get 403 on /v1/* POSTs.
//  4. Hard payload size caps (JSON 450 KB / audio 5 MB) before reading or
//     forwarding anything upstream.
//  5. Strict chat-completion + TTS field allowlists and a max_tokens clamp
//     (2048) so one request can't burn huge completion tokens or smuggle
//     arbitrary fields.
const RATE_LIMIT_MAX = 100;
const RATE_LIMIT_WINDOW_MS = 60_000;
const rateBuckets = new Map(); // ip -> array of timestamps

const DAILY_MAX_REQUESTS = 4000;
let dailyCount = 0;
let dailyKey = ""; // UTC day, e.g. "2026-12-04"

function dailyLimitReached(now = new Date()) {
  const today = now.toISOString().slice(0, 10);
  if (dailyKey !== today) {
    dailyKey = today;
    dailyCount = 0;
  }
  return dailyCount >= DAILY_MAX_REQUESTS;
}

function rateLimited(ip, now = Date.now()) {
  const bucket = rateBuckets.get(ip) || [];
  const fresh = bucket.filter((t) => now - t < RATE_LIMIT_WINDOW_MS);
  if (fresh.length >= RATE_LIMIT_MAX) {
    rateBuckets.set(ip, fresh);
    return true;
  }
  fresh.push(now);
  rateBuckets.set(ip, fresh);
  // Opportunistic cleanup so the Map never grows unbounded.
  if (rateBuckets.size > 5000) {
    for (const [key, stamps] of rateBuckets) {
      if (stamps.every((t) => now - t >= RATE_LIMIT_WINDOW_MS)) rateBuckets.delete(key);
    }
  }
  return false;
}

function clientIp(request) {
  return (
    request.headers.get("CF-Connecting-IP") ||
    request.headers.get("X-Forwarded-For")?.split(",")[0]?.trim() ||
    "unknown"
  );
}

const PROXY_ORIGIN = "https://jombantu-ilmu.jombantu-cloud.workers.dev";

// Browser CORS: allow only our own origin, the deployed workers.dev host, and
// localhost dev servers. Non-browser clients (no Origin header: Android OkHttp,
// curl, uptime checks) are never blocked by this check.
function originAllowed(request) {
  const origin = request.headers.get("Origin");
  if (!origin) return true;
  if (origin === new URL(request.url).origin) return true;
  if (origin === PROXY_ORIGIN) return true;
  try {
    const u = new URL(origin);
    if (u.protocol === "http:" && (u.hostname === "localhost" || u.hostname === "127.0.0.1")) return true;
  } catch {
    // malformed Origin falls through to disallowed
  }
  return false;
}

function corsHeadersFor(request) {
  const origin = request.headers.get("Origin");
  const allow = originAllowed(request) && origin;
  return {
    ...(origin ? { "Access-Control-Allow-Origin": allow ? origin : PROXY_ORIGIN } : {}),
    "Access-Control-Allow-Methods": "GET, POST, OPTIONS",
    "Access-Control-Allow-Headers": "Authorization, Content-Type",
    "Access-Control-Max-Age": "86400",
    ...(origin && allow ? { Vary: "Origin" } : {}),
  };
}

function json(status, body, extraHeaders = {}) {
  return new Response(typeof body === "string" ? body : JSON.stringify(body), {
    status,
    headers: { "Content-Type": "application/json; charset=utf-8", ...extraHeaders },
  });
}

function errorJson(status, message, extraHeaders = {}) {
  return json(status, { error: { message, type: "proxy_error", code: status } }, extraHeaders);
}

const MAX_JSON_BODY_BYTES = 450_000; // 450 KB — plenty for a 720px JPEG + prompt
const MAX_AUDIO_BODY_BYTES = 5_000_000; // 5 MB
const MAX_TOKENS_CAP = 2048;
const MAX_TTS_INPUT_CHARS = 600;
// Upstream inference must never hang an edge request forever: 45s cap
// distinguishes a slow upstream (504 on timeout) from a network failure (502).
const UPSTREAM_TIMEOUT_MS = 45_000;
// Strict response-header allowlist: blind pass-through of upstream headers
// could forward set-cookie / CORS / cache directives we never sanctioned.
const SAFE_RESPONSE_HEADERS = ["content-type", "cache-control", "x-request-id", "retry-after"];
// All 18 official ILMU TTS voices; unknown voices fall back to "nova"
// (gentle female) — never "alloy" (male), which silently mismatched the app's
// voice picker when a stored voice id was retired upstream.
const TTS_VOICES = new Set([
  "ash", "echo", "nova", "onyx", "sage", "alloy",
  "cedar", "coral", "fable", "marin", "verse", "ballad",
  "shimmer", "voice_1", "voice_2", "voice_3", "voice_4", "voice_5",
]);

async function handleProxy(request, env, path) {
  const ip = clientIp(request);
  if (rateLimited(ip)) {
    return errorJson(
      429,
      "Rate limit reached (100 requests/minute). Please wait a moment and try again.",
      corsHeadersFor(request)
    );
  }
  if (dailyLimitReached()) {
    return errorJson(
      429,
      "Daily request limit reached for this proxy. Please try again tomorrow (UTC).",
      corsHeadersFor(request)
    );
  }

  const allowedModels = ROUTE_MODELS[path];
  const contentType = request.headers.get("Content-Type") || "application/json";
  const isMultipartTranscription =
    path === "/v1/audio/transcriptions" && contentType.includes("multipart/form-data");
  const maxBodyBytes = isMultipartTranscription ? MAX_AUDIO_BODY_BYTES : MAX_JSON_BODY_BYTES;

  // Reject oversized payloads via Content-Length before reading the body...
  const declaredLength = Number(request.headers.get("Content-Length") || "0");
  if (declaredLength > maxBodyBytes) {
    return errorJson(413, `Payload too large: limit is ${maxBodyBytes} bytes for this endpoint.`, corsHeadersFor(request));
  }

  let upstreamBody;
  let upstreamContentType = contentType;
  let model = null;

  if (path === "/v1/audio/transcriptions" && !isMultipartTranscription) {
    return errorJson(400, "Expected multipart/form-data for /v1/audio/transcriptions.", corsHeadersFor(request));
  }

  if (isMultipartTranscription) {
    // Parse the multipart body properly and rebuild a clean FormData, so no
    // smuggled extra parts or raw bytes from the client ever reach upstream.
    let formData;
    try {
      formData = await request.formData();
    } catch {
      return errorJson(400, "Request body is not valid multipart/form-data.", corsHeadersFor(request));
    }
    const modelField = formData.get("model");
    model = typeof modelField === "string" ? modelField : null;
    if (!model) return errorJson(400, "Missing required field: model.", corsHeadersFor(request));
    if (model !== "ilmu-asr-v4.2") {
      return errorJson(
        400,
        'Model "ilmu-asr-v4.2" is the only model allowed on /v1/audio/transcriptions.',
        corsHeadersFor(request)
      );
    }
    const file = formData.get("file");
    if (!file || typeof file === "string") {
      return errorJson(400, "Missing required field: file.", corsHeadersFor(request));
    }
    if (file.size > MAX_AUDIO_BODY_BYTES) {
      return errorJson(413, `Audio file too large: limit is ${MAX_AUDIO_BODY_BYTES} bytes.`, corsHeadersFor(request));
    }
    const cleanForm = new FormData();
    cleanForm.append("model", "ilmu-asr-v4.2");
    cleanForm.append("file", file, file.name || "audio.webm");
    upstreamBody = cleanForm;
  } else {
    const raw = await request.text();
    if (new TextEncoder().encode(raw).length > maxBodyBytes) {
      return errorJson(413, `Payload too large: limit is ${maxBodyBytes} bytes for this endpoint.`, corsHeadersFor(request));
    }
    let parsedJson;
    try {
      parsedJson = JSON.parse(raw);
    } catch {
      return errorJson(400, "Request body is not valid JSON.", corsHeadersFor(request));
    }
    model = typeof parsedJson?.model === "string" ? parsedJson.model : null;
    if (!model) return errorJson(400, "Missing required field: model.", corsHeadersFor(request));
    if (!allowedModels.has(model)) {
      return errorJson(
        400,
        `Model "${model}" is not allowed on ${path}. Allowed models: ${[...allowedModels].join(", ")}.`,
        corsHeadersFor(request)
      );
    }

    if (path === "/v1/chat/completions") {
      if (!Array.isArray(parsedJson.messages) || parsedJson.messages.length === 0) {
        return errorJson(400, "Missing or invalid required field: messages.", corsHeadersFor(request));
      }
      // Strict field allowlist: only what the ILMU chat API needs — strips
      // arbitrary client fields like stream, tools, n, best_of.
      upstreamBody = JSON.stringify({
        model: parsedJson.model,
        messages: parsedJson.messages,
        temperature:
          typeof parsedJson.temperature === "number" && Number.isFinite(parsedJson.temperature)
            ? Math.min(Math.max(parsedJson.temperature, 0), 2)
            : undefined,
        max_tokens: Math.max(1, Math.min(Number(parsedJson.max_tokens) || 1024, MAX_TOKENS_CAP)),
      });
    } else if (path === "/v1/audio/speech") {
      // TTS input cap keeps one request from synthesizing a whole novel.
      const input = String(parsedJson.input ?? "");
      if (input.length > MAX_TTS_INPUT_CHARS) {
        return errorJson(413, `input too long: limit is ${MAX_TTS_INPUT_CHARS} characters.`, corsHeadersFor(request));
      }
      // Strict TTS field allowlist + voice validation, mirroring the chat
      // allowlist: nothing but model/input/voice/response_format/speed may
      // reach upstream, and unknown voices fall back to a safe default.
      const voice = TTS_VOICES.has(parsedJson.voice) ? parsedJson.voice : "nova";
      upstreamBody = JSON.stringify({
        model: parsedJson.model,
        input,
        voice,
        response_format: typeof parsedJson.response_format === "string" ? parsedJson.response_format : undefined,
        speed:
          typeof parsedJson.speed === "number" && Number.isFinite(parsedJson.speed)
            ? Math.min(Math.max(parsedJson.speed, 0.25), 4.0)
            : undefined,
      });
    } else {
      upstreamBody = JSON.stringify(parsedJson);
    }
  }

  // Only now — after every rejection path — does this request count against
  // the daily quota, so rejected 429/400/413/403 requests never consume it.
  dailyCount++;

  // If the client supplies its own sk-... key, respect it (BYOK); otherwise
  // inject the Worker Secret so the browser/APK never sees our key.
  const clientAuth = request.headers.get("Authorization");
  const authHeader =
    clientAuth && clientAuth.startsWith("Bearer sk-")
      ? clientAuth
      : `Bearer ${env.ILMU_API_KEY}`;

  // NOTE: for the FormData (transcription) body we omit Content-Type so the
  // runtime generates a fresh multipart boundary; setting it manually would
  // break the rebuilt form.
  const upstreamHeaders = isMultipartTranscription
    ? { Authorization: authHeader }
    : { Authorization: authHeader, "Content-Type": upstreamContentType };

  const upstreamRequest = new Request(ILMU_ORIGIN + path, {
    method: "POST",
    headers: upstreamHeaders,
    body: upstreamBody,
  });

  let upstreamResponse;
  try {
    upstreamResponse = await fetch(upstreamRequest, { signal: AbortSignal.timeout(UPSTREAM_TIMEOUT_MS) });
  } catch (err) {
    // Timeout (AbortSignal/TimeoutError) means upstream was too slow — 504;
    // anything else (DNS, network reset) is a plain upstream failure — 502.
    if (err && (err.name === "TimeoutError" || err.name === "AbortError")) {
      return errorJson(504, `Upstream ILMU timed out after ${UPSTREAM_TIMEOUT_MS / 1000}s.`, corsHeadersFor(request));
    }
    return errorJson(502, `Upstream ILMU request failed: ${err.message}`, corsHeadersFor(request));
  }

  // Stream the upstream response through (works for JSON, audio/mpeg, etc.),
  // copying ONLY headers from SAFE_RESPONSE_HEADERS so upstream set-cookie,
  // CORS, or encoding directives are never passed through blindly.
  const responseHeaders = new Headers();
  for (const name of SAFE_RESPONSE_HEADERS) {
    const value = upstreamResponse.headers.get(name);
    if (value !== null) responseHeaders.set(name, value);
  }
  for (const [key, value] of Object.entries(corsHeadersFor(request))) {
    responseHeaders.set(key, value);
  }
  // Avoid encoding/length mismatches when re-streaming the decoded body.
  responseHeaders.delete("content-encoding");
  responseHeaders.delete("content-length");
  return new Response(upstreamResponse.body, {
    status: upstreamResponse.status,
    headers: responseHeaders,
  });
}

// Real health check: the secret must be configured AND upstream api.ilmu.ai
// must answer. The upstream probe result is cached for 60s in isolate memory
// (5s timeout) so judges hitting /api/health cannot DoS the upstream.
const HEALTH_MODELS = [
  "ilmu-glm-5.3",
  "ilmu-glm-5.3-flash",
  "ilmu-mini-v3.3",
  "ilmu-vision-v1.3",
  "ilmu-asr-v4.2",
  "ilmu-tts-v2.1",
];
const HEALTH_CACHE_MS = 60_000;
let healthCache = { at: 0, ok: false };

async function upstreamHealthy(env) {
  const now = Date.now();
  if (now - healthCache.at < HEALTH_CACHE_MS) return healthCache.ok;
  let ok = false;
  try {
    const probe = await fetch(ILMU_ORIGIN + "/v1/models", {
      headers: { Authorization: `Bearer ${env.ILMU_API_KEY}` },
      signal: AbortSignal.timeout(5000),
    });
    ok = probe.ok;
  } catch {
    ok = false;
  }
  healthCache = { at: now, ok };
  return ok;
}

async function handleHealth(env) {
  const keyConfigured = Boolean(env.ILMU_API_KEY);
  let upstreamOk = false;
  if (keyConfigured) upstreamOk = await upstreamHealthy(env);
  const ok = keyConfigured && upstreamOk;
  return json(ok ? 200 : 503, {
    ok,
    configured: keyConfigured,
    upstream: upstreamOk,
    service: "JomBantu ILMU Sovereign Proxy",
    models: HEALTH_MODELS,
  });
}

export default {
  async fetch(request, env) {
    const url = new URL(request.url);
    const path = url.pathname;

    if (request.method === "OPTIONS") {
      return new Response(null, { status: 204, headers: corsHeadersFor(request) });
    }

    if (request.method === "GET" && (path === "/" || path === "/index.html")) {
      return new Response(PORTAL_HTML, {
        headers: {
          "Content-Type": "text/html; charset=utf-8",
          "Cache-Control": "public, max-age=300",
          "Content-Security-Policy":
            "default-src 'self'; script-src 'self' 'unsafe-inline'; style-src 'self' 'unsafe-inline'; img-src 'self' data:; media-src 'self' blob:; connect-src 'self'; frame-ancestors 'none'; base-uri 'self'; form-action 'self'",
          "X-Content-Type-Options": "nosniff",
          "X-Frame-Options": "DENY",
          "Referrer-Policy": "no-referrer",
        },
      });
    }

    if (request.method === "GET" && path === "/api/health") {
      return handleHealth(env);
    }

    if (request.method === "POST" && PROXY_ROUTES.has(path)) {
      // Third-party websites must not burn our ILMU credits from browsers.
      if (!originAllowed(request)) {
        return errorJson(
          403,
          "Forbidden: this origin is not allowed to call the JomBantu proxy.",
          corsHeadersFor(request)
        );
      }
      if (!env.ILMU_API_KEY) {
        return errorJson(500, "Server misconfiguration: ILMU_API_KEY secret is not set.", corsHeadersFor(request));
      }
      return handleProxy(request, env, path);
    }

    return errorJson(404, `Not found: ${request.method} ${path}`, corsHeadersFor(request));
  },
};
