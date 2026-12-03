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

// Per-IP sliding-window rate limiting (in-memory, per isolate).
// Sufficient to protect hackathon credits from casual abuse; Workers isolates
// are recycled regularly which also resets state.
const RATE_LIMIT_MAX = 45;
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

const CORS_HEADERS = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Methods": "GET, POST, OPTIONS",
  "Access-Control-Allow-Headers": "Authorization, Content-Type",
  "Access-Control-Max-Age": "86400",
};

function json(status, body, extraHeaders = {}) {
  return new Response(typeof body === "string" ? body : JSON.stringify(body), {
    status,
    headers: { "Content-Type": "application/json; charset=utf-8", ...CORS_HEADERS, ...extraHeaders },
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

async function handleProxy(request, env, path) {
  const ip = clientIp(request);
  if (rateLimited(ip)) {
    return errorJson(429, "Rate limit reached (45 requests/minute). Please wait a moment and try again.");
  }

  let upstreamBody;
  let contentType = request.headers.get("Content-Type") || "application/json";
  let model = null;

  if (path === "/v1/audio/transcriptions" && contentType.includes("multipart/form-data")) {
    upstreamBody = await request.arrayBuffer();
    model = extractModelFromMultipart(upstreamBody, contentType);
  } else {
    const raw = await request.text();
    upstreamBody = raw;
    try {
      const parsed = JSON.parse(raw);
      model = parsed?.model ?? null;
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
  for (const [key, value] of Object.entries(CORS_HEADERS)) {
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
      return new Response(null, { status: 204, headers: CORS_HEADERS });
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
      if (!env.ILMU_API_KEY) {
        return errorJson(500, "Server misconfiguration: ILMU_API_KEY secret is not set.");
      }
      return handleProxy(request, env, path);
    }

    return errorJson(404, `Not found: ${request.method} ${path}`);
  },
};
