#!/usr/bin/env python3
"""JomBantu local dev server (stdlib only).

Serves the same portal page and proxies the same /v1/* routes as the
Cloudflare Worker in src/worker.js, so you can test the full live demo at
http://localhost:8787 in one second without deploying anything.

API key resolution (never printed to stdout):
  1. ILMU_API_KEY environment variable
  2. ../android/local.properties -> ILMU_API_KEY=...
  3. ~/.claude/settings.json -> env.ILMU_API_KEY, or ANTHROPIC_AUTH_TOKEN /
     ANTHROPIC_API_KEY only when env.ANTHROPIC_BASE_URL points at
     api.ilmu.ai AND the token does not look like a real Anthropic key
     (sk-ant-...), so a real Claude key can never leak to api.ilmu.ai.
The key is only ever forwarded to https://api.ilmu.ai as an Authorization
header -- it is never embedded in served pages or logged.

Usage:
  python local_dev_server.py            # serve on http://localhost:8787
  ILMU_API_KEY=sk-... python local_dev_server.py
"""

import json
import os
import pathlib
import re
import sys
import threading
import time
import urllib.request
import urllib.error
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

HOST = "127.0.0.1"
PORT = int(os.environ.get("PORT", "8787"))
ILMU_ORIGIN = "https://api.ilmu.ai"

ALLOWED_MODELS = {
    "ilmu-glm-5.3",
    "ilmu-glm-5.3-flash",
    "ilmu-mini-v3.3",
    "ilmu-v3.1",
    "ilmu-vision-v1.3",
    "ilmu-asr-v4.2",
    "ilmu-tts-v2.1",
}
PROXY_ROUTES = {
    "/v1/chat/completions",
    "/v1/audio/transcriptions",
    "/v1/audio/speech",
}

RATE_LIMIT_MAX = 30
RATE_LIMIT_WINDOW_S = 60.0

MAX_JSON_BODY_BYTES = 1_500_000  # 1.5 MB
MAX_AUDIO_BODY_BYTES = 5_000_000  # 5 MB
MAX_TOKENS_CAP = 2048

_rate_lock = threading.Lock()
_rate_buckets = {}  # ip -> [timestamps]


def load_api_key():
    key = os.environ.get("ILMU_API_KEY")
    if key:
        return key.strip()
    # Optional: pick up dev key from android/local.properties or Claude settings env block.
    local_props = pathlib.Path(__file__).resolve().parent.parent / "android" / "local.properties"
    if local_props.exists():
        try:
            for line in local_props.read_text(encoding="utf-8").splitlines():
                if line.startswith("ILMU_API_KEY="):
                    val = line.split("=", 1)[1].strip()
                    if val:
                        return val
        except OSError:
            pass
    settings = pathlib.Path.home() / ".claude" / "settings.json"
    try:
        with open(settings, "r", encoding="utf-8") as fh:
            data = json.load(fh)
        env_block = data.get("env") or {}
        val = env_block.get("ILMU_API_KEY")
        if val:
            return val.strip()
        # Only forward ANTHROPIC_* credentials when they are explicitly bound
        # to ILMU AND clearly not a real Anthropic Claude key (sk-ant-...),
        # so a genuine Claude key can never be sent to api.ilmu.ai.
        base_url = str(env_block.get("ANTHROPIC_BASE_URL", ""))
        if "api.ilmu.ai" in base_url:
            for k in ("ANTHROPIC_AUTH_TOKEN", "ANTHROPIC_API_KEY"):
                val = env_block.get(k)
                if val and not val.strip().startswith("sk-ant-"):
                    return val.strip()
    except (OSError, ValueError):
        pass
    return None


API_KEY = load_api_key()


def load_portal_html():
    here = pathlib.Path(__file__).resolve().parent
    try:
        import subprocess
        out = subprocess.check_output(
            ["node", "--input-type=module", "-e", "import { PORTAL_HTML } from './src/ui.js'; process.stdout.write(PORTAL_HTML);"],
            cwd=str(here),
            timeout=10,
        )
        return out.decode("utf-8")
    except Exception:
        pass
    ui = here / "src" / "ui.js"
    text = ui.read_text(encoding="utf-8")
    match = re.search(r"export const PORTAL_HTML = `(.*?)`;\s*$", text, re.DOTALL)
    if not match:
        sys.exit("ERROR: could not extract PORTAL_HTML from src/ui.js")
    raw = match.group(1)
    # Expand the JS template interpolations (${APK_DOWNLOAD_URL} etc.) that
    # Node would resolve at runtime but Python must substitute manually.
    for name in ("APK_DOWNLOAD_URL", "GITHUB_REPO_URL"):
        const = re.search(r'const %s = "([^"]*)";' % name, text)
        if not const:
            sys.exit("ERROR: could not find %s constant in src/ui.js" % name)
        raw = raw.replace("${%s}" % name, const.group(1))
    # Unescape JS template-literal escapes.
    return (
        raw.replace("\\`", "`")
        .replace("\\$", "$")
        .replace("\\\\", "\\")
    )


PORTAL_HTML = load_portal_html()


def rate_limited(ip):
    now = time.monotonic()
    with _rate_lock:
        bucket = [t for t in _rate_buckets.get(ip, []) if now - t < RATE_LIMIT_WINDOW_S]
        if len(bucket) >= RATE_LIMIT_MAX:
            _rate_buckets[ip] = bucket
            return True
        bucket.append(now)
        _rate_buckets[ip] = bucket
        if len(_rate_buckets) > 5000:
            for k in [k for k, v in _rate_buckets.items() if all(now - t >= RATE_LIMIT_WINDOW_S for t in v)]:
                del _rate_buckets[k]
        return False


def extract_model_multipart(body, content_type):
    m = re.search(r'boundary=("([^"]+)"|([^;]+))', content_type or "", re.I)
    if not m:
        return None
    boundary = (m.group(2) or m.group(3) or "").encode("utf-8", "latin1")
    for part in body.split(b"--" + boundary):
        if re.search(rb'name\s*=\s*"model"', part, re.I):
            segments = part.split(b"\r\n\r\n", 1)
            if len(segments) > 1:
                return segments[1].split(b"\r\n", 1)[0].decode("latin1").strip()
    return None


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, fmt, *args):  # never log keys/bodies
        sys.stderr.write("[dev] %s - %s\n" % (self.address_string(), fmt % args))

    # ---- helpers -----------------------------------------------------
    def _cors_headers(self):
        # Local dev server: only same-origin (browser portal) and localhost.
        origin = self.headers.get("Origin")
        allow = ""
        if origin:
            try:
                from urllib.parse import urlparse
                host = urlparse(origin).hostname or ""
                if origin.startswith("http://") and host in ("localhost", "127.0.0.1"):
                    allow = origin
            except ValueError:
                pass
        return allow  # "" -> omit ACAO (same-origin pages don't need it)

    def _send(self, status, content, content_type, extra=None):
        self.send_response(status)
        self.send_header("Content-Type", content_type)
        self.send_header("Content-Length", str(len(content)))
        allow = self._cors_headers()
        if allow:
            self.send_header("Access-Control-Allow-Origin", allow)
        self.send_header("Access-Control-Allow-Methods", "GET, POST, OPTIONS")
        self.send_header("Access-Control-Allow-Headers", "Authorization, Content-Type")
        for k, v in (extra or {}).items():
            self.send_header(k, v)
        self.end_headers()
        self.wfile.write(content)

    def _json(self, status, obj):
        self._send(status, json.dumps(obj).encode("utf-8"), "application/json; charset=utf-8")

    def _error(self, status, message):
        self._json(status, {"error": {"message": message, "type": "proxy_error", "code": status}})

    # ---- routes ------------------------------------------------------
    def do_OPTIONS(self):
        self.send_response(204)
        allow = self._cors_headers()
        if allow:
            self.send_header("Access-Control-Allow-Origin", allow)
        self.send_header("Access-Control-Allow-Methods", "GET, POST, OPTIONS")
        self.send_header("Access-Control-Allow-Headers", "Authorization, Content-Type")
        self.send_header("Access-Control-Max-Age", "86400")
        self.send_header("Content-Length", "0")
        self.end_headers()

    def do_GET(self):
        path = self.path.split("?", 1)[0]
        if path in ("/", "/index.html"):
            self._send(200, PORTAL_HTML.encode("utf-8"), "text/html; charset=utf-8")
        elif path == "/api/health":
            self._json(200, {
                "ok": True,
                "service": "JomBantu ILMU Sovereign Proxy (local dev)",
                "models": ["ilmu-glm-5.3", "ilmu-glm-5.3-flash", "ilmu-vision-v1.3", "ilmu-asr-v4.2", "ilmu-tts-v2.1"],
            })
        else:
            self._error(404, "Not found: GET %s" % path)

    def do_POST(self):
        path = self.path.split("?", 1)[0]
        if path not in PROXY_ROUTES:
            self._error(404, "Not found: POST %s" % path)
            return

        if rate_limited(self.address_string()):
            self._error(429, "Rate limit reached (30 requests/minute). Please wait a moment and try again.")
            return

        if not API_KEY:
            self._error(500, "No ILMU_API_KEY found (env var, android/local.properties, or ~/.claude/settings.json).")
            return

        content_type = self.headers.get("Content-Type", "application/json")
        is_multipart = path == "/v1/audio/transcriptions" and "multipart/form-data" in content_type.lower()
        max_body = MAX_AUDIO_BODY_BYTES if is_multipart else MAX_JSON_BODY_BYTES

        # Reject oversized payloads via Content-Length before reading the body...
        try:
            length = int(self.headers.get("Content-Length", "0"))
        except ValueError:
            length = 0
        if length > max_body:
            self._error(413, "Payload too large: limit is %d bytes for this endpoint." % max_body)
            return

        body = self.rfile.read(length) if length > 0 else b""
        # ...and again on the actual body size (Content-Length can be wrong).
        if len(body) > max_body:
            self._error(413, "Payload too large: limit is %d bytes for this endpoint." % max_body)
            return

        if is_multipart:
            model = extract_model_multipart(body, content_type)
            parsed_json = None
        else:
            parsed_json = None
            try:
                parsed_json = json.loads(body.decode("utf-8"))
                model = parsed_json.get("model")
            except (ValueError, UnicodeDecodeError, AttributeError):
                self._error(400, "Request body is not valid JSON.")
                return

        if not model:
            self._error(400, "Missing required field: model.")
            return
        if model not in ALLOWED_MODELS:
            self._error(400, 'Model "%s" is not allowed. Allowed models: %s.' % (model, ", ".join(sorted(ALLOWED_MODELS))))
            return

        if not is_multipart and parsed_json is not None:
            # Cap completion size so a single request can't burn excessive tokens.
            if not isinstance(parsed_json.get("max_tokens"), int) or parsed_json["max_tokens"] > MAX_TOKENS_CAP:
                parsed_json["max_tokens"] = MAX_TOKENS_CAP
            body = json.dumps(parsed_json).encode("utf-8")

        # Respect a client-supplied sk-... key (BYOK); otherwise use dev key.
        auth = self.headers.get("Authorization", "")
        auth_header = auth if auth.startswith("Bearer sk-") else "Bearer " + API_KEY

        request = urllib.request.Request(ILMU_ORIGIN + path, data=body, method="POST")
        request.add_header("Authorization", auth_header)
        request.add_header("Content-Type", content_type)

        try:
            with urllib.request.urlopen(request, timeout=120) as resp:
                content = resp.read()
                self._send(resp.status, content, resp.headers.get("Content-Type", "application/octet-stream"))
        except urllib.error.HTTPError as exc:
            content = exc.read()
            self._send(exc.code, content, exc.headers.get("Content-Type", "application/json"))
        except urllib.error.URLError as exc:
            self._error(502, "Upstream ILMU request failed: %s" % exc.reason)
        except OSError as exc:
            self._error(502, "Upstream ILMU request failed: %s" % exc)


def main():
    if not API_KEY:
        print("WARNING: ILMU_API_KEY not set (env var or ~/.claude/settings.json env block).")
        print("         The portal page will still load, but /v1/* calls will fail.\n")
    server = ThreadingHTTPServer((HOST, PORT), Handler)
    print("JomBantu local dev server running at http://localhost:%d" % PORT)
    print("Press Ctrl+C to stop.")
    try:
        server.serve_forever()
    except KeyboardInterrupt:
        print("\nBye!")


if __name__ == "__main__":
    main()
