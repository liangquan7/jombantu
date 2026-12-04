// JomBantu Secure ILMU Proxy — Cloudflare Worker (zero dependencies)
// Proxies /v1/chat/completions, /v1/audio/transcriptions, /v1/audio/speech
// to https://api.ilmu.ai/v1/* using ILMU_API_KEY stored in Worker Secrets.
// Also serves the Interactive Web Live Demo & APK Download portal page.

import { PORTAL_HTML } from "./ui.js";

const ILMU_ORIGIN = "https://api.ilmu.ai";

const ALLOWED_MODELS = new Set([
  "ilmu-glm-5.3",
  "ilmu-glm-5.3-flash",
  "ilmu-mini-v3.3",
  "ilmu-v3.1",
  "ilmu-vision-v1.3",
  "ilmu-asr-v4.2",
  "ilmu-tts-v2.1",
]);

const PROXY_ROUTES = new Set([
  "/v1/chat/completions",
  "/v1/audio/transcriptions",
  "/v1/audio/speech",
]);

// Defense-in-depth against credit abuse (Worker isolates are ephemeral, so all
// of this state is per-isolate — that's fine for a hackathon proxy):
//  1. Per-IP sliding-window rate limit (below).
//  2. Strict Origin check for browser CORS — only our own portal, the deployed
//     workers.dev host, and localhost dev servers may call /v1/*; requests
//     with no Origin (Android OkHttp, curl, uptime checks) pass normally,
//     and disallowed browser origins get 403 on /v1/* POSTs.
//  3. Hard payload size caps (JSON 1.5 MB / audio 5 MB) before reading or
//     forwarding anything upstream.
//  4. max_tokens clamp (2048) so one request can't burn huge completion tokens.
const RATE_LIMIT_MAX = 30;
const RATE_LIMIT_WINDOW_MS = 60_000;
const rateBuckets = new Map(); // ip -> array of timestamps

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

function errorJson(status, message) {
  return json(status, { error: { message, type: "proxy_error", code: status } });
}

// Extract the "model" field from a multipart/form-data body without decoding
// the whole thing (binary-safe: we only scan the text headers of each part).
function extractModelFromMultipart(buffer, contentType) {
  const boundaryMatch = /boundary=(?:"([^"]+)"|([^;]+))/i.exec(contentType || "");
  if (!boundaryMatch) return null;
  const boundary = boundaryMatch[1] || boundaryMatch[2];
  const text = new TextDecoder("latin1").decode(buffer);
  const parts = text.split(`--${boundary}`);
  for (const part of parts) {
    if (/name\s*=\s*"model"/i.test(part)) {
      const segments = part.split(/\r\n\r\n/);
      const value = segments.length > 1 ? segments[1].split(/\r\n/)[0] : null;
      if (value) return value.trim();
    }
  }
  return null;
}

const MAX_JSON_BODY_BYTES = 1_500_000; // 1.5 MB
const MAX_AUDIO_BODY_BYTES = 5_000_000; // 5 MB
const MAX_TOKENS_CAP = 2048;

async function handleProxy(request, env, path) {
  const ip = clientIp(request);
  if (rateLimited(ip)) {
    return errorJson(429, "Rate limit reached (30 requests/minute). Please wait a moment and try again.");
  }

  const contentType = request.headers.get("Content-Type") || "application/json";
  const isMultipartTranscription =
    path === "/v1/audio/transcriptions" && contentType.includes("multipart/form-data");
  const maxBodyBytes = isMultipartTranscription ? MAX_AUDIO_BODY_BYTES : MAX_JSON_BODY_BYTES;

  // Reject oversized payloads via Content-Length before reading the body...
  const declaredLength = Number(request.headers.get("Content-Length") || "0");
  if (declaredLength > maxBodyBytes) {
    return errorJson(413, `Payload too large: limit is ${maxBodyBytes} bytes for this endpoint.`);
  }

  let upstreamBody;
  let model = null;
  let parsedJson = null;

  if (isMultipartTranscription) {
    upstreamBody = await request.arrayBuffer();
    // ...and again on the actual body size (Content-Length can be missing/wrong).
    if (upstreamBody.byteLength > maxBodyBytes) {
      return errorJson(413, `Payload too large: limit is ${maxBodyBytes} bytes for this endpoint.`);
    }
    model = extractModelFromMultipart(upstreamBody, contentType);
  } else {
    const raw = await request.text();
    if (new TextEncoder().encode(raw).length > maxBodyBytes) {
      return errorJson(413, `Payload too large: limit is ${maxBodyBytes} bytes for this endpoint.`);
    }
    try {
      parsedJson = JSON.parse(raw);
      model = parsedJson?.model ?? null;
    } catch {
      return errorJson(400, "Request body is not valid JSON.");
    }
  }

  if (!model) return errorJson(400, "Missing required field: model.");
  if (!ALLOWED_MODELS.has(model)) {
    return errorJson(
      400,
      `Model "${model}" is not allowed. Allowed models: ${[...ALLOWED_MODELS].join(", ")}.`
    );
  }

  if (path === "/v1/chat/completions") {
    // Cap completion size so a single request can't burn excessive tokens.
    if (typeof parsedJson.max_tokens !== "number" || parsedJson.max_tokens > MAX_TOKENS_CAP) {
      parsedJson.max_tokens = MAX_TOKENS_CAP;
    }
    upstreamBody = JSON.stringify(parsedJson);
  } else if (!isMultipartTranscription) {
    upstreamBody = JSON.stringify(parsedJson);
  }

  // If the client supplies its own sk-... key, respect it (BYOK); otherwise
  // inject the Worker Secret so the browser/APK never sees our key.
  const clientAuth = request.headers.get("Authorization");
  const authHeader =
    clientAuth && clientAuth.startsWith("Bearer sk-")
      ? clientAuth
      : `Bearer ${env.ILMU_API_KEY}`;

  const upstreamRequest = new Request(ILMU_ORIGIN + path, {
    method: "POST",
    headers: {
      Authorization: authHeader,
      "Content-Type": contentType,
    },
    body: upstreamBody,
  });

  let upstreamResponse;
  try {
    upstreamResponse = await fetch(upstreamRequest);
  } catch (err) {
    return errorJson(502, `Upstream ILMU request failed: ${err.message}`);
  }

  // Stream the upstream response through (works for JSON, audio/mpeg, etc.).
  const responseHeaders = new Headers(upstreamResponse.headers);
  for (const [key, value] of Object.entries(corsHeadersFor(request))) {
    responseHeaders.set(key, value);
  }
  responseHeaders.delete("content-encoding"); // avoid encoding mismatch when streaming
  return new Response(upstreamResponse.body, {
    status: upstreamResponse.status,
    headers: responseHeaders,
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
        headers: { "Content-Type": "text/html; charset=utf-8", "Cache-Control": "public, max-age=300" },
      });
    }

    if (request.method === "GET" && path === "/api/health") {
      return json(200, {
        ok: true,
        service: "JomBantu ILMU Sovereign Proxy",
        models: [
          "ilmu-glm-5.3",
          "ilmu-glm-5.3-flash",
          "ilmu-vision-v1.3",
          "ilmu-asr-v4.2",
          "ilmu-tts-v2.1",
        ],
      });
    }

    if (request.method === "POST" && PROXY_ROUTES.has(path)) {
      // Third-party websites must not burn our ILMU credits from browsers.
      if (!originAllowed(request)) {
        return errorJson(403, "Forbidden: this origin is not allowed to call the JomBantu proxy.");
      }
      if (!env.ILMU_API_KEY) {
        return errorJson(500, "Server misconfiguration: ILMU_API_KEY secret is not set.");
      }
      return handleProxy(request, env, path);
    }

    return errorJson(404, `Not found: ${request.method} ${path}`);
  },
};
