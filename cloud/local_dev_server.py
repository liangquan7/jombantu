#!/usr/bin/env python3
"""JomBantu local dev server (stdlib only).

Serves the same portal page and proxies the same /v1/* routes as the
Cloudflare Worker in src/worker.js, so you can test the full live demo at
http://localhost:8787 in one second without deploying anything.

API key resolution (never printed to stdout):
  1. ILMU_API_KEY environment variable
  2. ../android/local.properties -> ILMU_API_KEY=...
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

# Strict route-to-model pairing, mirroring the Cloudflare Worker's ROUTE_MODELS.
ROUTE_MODELS = {
    "/v1/chat/completions": {
        "ilmu-glm-5.3",
        "ilmu-glm-5.3-flash",
        "ilmu-mini-v3.3",
        "ilmu-v3.1",
        "ilmu-vision-v1.3",
    },
    "/v1/audio/transcriptions": {"ilmu-asr-v4.2"},
    "/v1/audio/speech": {"ilmu-tts-v2.1"},
}
PROXY_ROUTES = set(ROUTE_MODELS)

RATE_LIMIT_MAX = 100
RATE_LIMIT_WINDOW_S = 60.0

MAX_JSON_BODY_BYTES = 450_000  # 450 KB — plenty for a 720px JPEG + prompt
MAX_AUDIO_BODY_BYTES = 5_000_000  # 5 MB
MAX_TOKENS_CAP = 2048
MAX_TTS_INPUT_CHARS = 600

CHAT_FIELD_ALLOWLIST = ("model", "messages", "temperature", "max_tokens")
TTS_FIELD_ALLOWLIST = ("model", "input", "voice", "response_format", "speed")
# All 18 official ILMU TTS voices; unknown voices fall back to "nova" (gentle
# female), mirroring worker.js.
TTS_VOICES = {
    "ash", "echo", "nova", "onyx", "sage", "alloy",
    "cedar", "coral", "fable", "marin", "verse", "ballad",
    "shimmer", "voice_1", "voice_2", "voice_3", "voice_4", "voice_5",
}
TTS_VOICE_DEFAULT = "nova"

_rate_lock = threading.Lock()
_rate_buckets = {}  # ip -> [timestamps]


def load_api_key():
    key = os.environ.get("ILMU_API_KEY")
    if key:
        return key.strip()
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


MULTIPART_BOUNDARY = "----jombantuboundary"


AUDIO_EXT_ALLOWLIST = {".m4a", ".webm", ".ogg", ".wav", ".mp3"}


def sanitize_audio_filename(raw):
    """Keep the file's real (sanitized) extension so the rebuilt multipart
    part matches the audio container, defaulting to .m4a."""
    base = (raw or "").rsplit("/", 1)[-1].rsplit("\\", 1)[-1]
    base = re.sub(r'[^A-Za-z0-9._-]', "", base) or "audio"
    if "." in base and "." + base.rsplit(".", 1)[1].lower() in AUDIO_EXT_ALLOWLIST:
        return base
    return "audio.m4a"


def parse_multipart(body, content_type):
    """Parse multipart/form-data into {name: bytes} (text fields plus the
    'file' field). Returns None when the body is malformed."""
    m = re.search(r'boundary=("([^"]+)"|([^;]+))', content_type or "", re.I)
    if not m:
        return None
    boundary = (m.group(2) or m.group(3) or "").encode("utf-8", "latin1")
    fields = {}
    for part in body.split(b"--" + boundary):
        # Each part looks like "\r\n<headers>\r\n\r\n<value>\r\n"; the final
        # chunk is the closing "--\r\n". Trim exactly the framing CRLFs —
        # never .strip(), which would corrupt binary audio tail bytes.
        if part in (b"", b"\r\n", b"--", b"--\r\n"):
            continue
        if part.startswith(b"\r\n"):
            part = part[2:]
        if part.endswith(b"\r\n"):
            part = part[:-2]
        segments = part.split(b"\r\n\r\n", 1)
        if len(segments) < 2:
            return None
        headers, value = segments
        # Regex only the headers block — the value may be binary audio whose
        # bytes could coincidentally contain name="..."/filename="..." text.
        name_match = re.search(rb'name\s*=\s*"([^"]+)"', headers, re.I)
        if not name_match:
            continue
        name = name_match.group(1).decode("utf-8", "latin1")
        if name == "model":
            fields["model"] = value.decode("utf-8", "latin1").strip()
        elif name == "file":
            file_match = re.search(rb'filename\s*=\s*"([^"]*)"', headers, re.I)
            if file_match:
                fields["filename"] = file_match.group(1).decode("utf-8", "latin1")
            fields[name] = value
        else:
            fields[name] = value
    return fields


def build_multipart(parts):
    out = []
    for name, value in parts:
        out.append(("--" + MULTIPART_BOUNDARY + "\r\n").encode("utf-8"))
        if name == "file":
            filename = value[1] if isinstance(value, tuple) else "audio.m4a"
            out.append(('Content-Disposition: form-data; name="file"; filename="%s"\r\nContent-Type: application/octet-stream\r\n\r\n' % filename).encode("utf-8"))
            value = value[0] if isinstance(value, tuple) else value
        else:
            out.append(('Content-Disposition: form-data; name="%s"\r\n\r\n' % name).encode("utf-8"))
        out.append(value if isinstance(value, bytes) else value.encode("utf-8"))
        out.append(b"\r\n")
    out.append(("--" + MULTIPART_BOUNDARY + "--\r\n").encode("utf-8"))
    return b"".join(out)


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, fmt, *args):  # never log keys/bodies
        sys.stderr.write("[dev] %s - %s\n" % (self.address_string(), fmt % args))

    # ---- helpers -----------------------------------------------------
    _health_cache = {"at": 0.0, "ok": False}
    HEALTH_CACHE_S = 60.0

    def _upstream_healthy(self):
        # Read/write the cache on the class (shared across handler instances)
        # so ephemeral per-request Handlers reuse the cached upstream status.
        now = time.time()
        if now - type(self)._health_cache["at"] < self.HEALTH_CACHE_S:
            return type(self)._health_cache["ok"]
        ok = False
        try:
            req = urllib.request.Request(ILMU_ORIGIN + "/v1/models")
            req.add_header("Authorization", "Bearer " + API_KEY)
            with urllib.request.urlopen(req, timeout=5) as resp:
                ok = 200 <= resp.status < 300
        except Exception:
            ok = False
        type(self)._health_cache = {"at": now, "ok": ok}
        return ok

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
            configured = bool(API_KEY)
            upstream_ok = False
            if configured:
                upstream_ok = self._upstream_healthy()
            self._json(200 if configured and upstream_ok else 503, {
                "ok": configured and upstream_ok,
                "configured": configured,
                "upstream": upstream_ok,
                "service": "JomBantu ILMU Sovereign Proxy (local dev)",
                "models": ["ilmu-glm-5.3", "ilmu-glm-5.3-flash", "ilmu-mini-v3.3", "ilmu-vision-v1.3", "ilmu-asr-v4.2", "ilmu-tts-v2.1"],
            })
        else:
            self._error(404, "Not found: GET %s" % path)

    def do_POST(self):
        path = self.path.split("?", 1)[0]
        if path not in PROXY_ROUTES:
            self._error(404, "Not found: POST %s" % path)
            return

        # Rate limit first; the daily quota is only counted right before a
        # valid request is forwarded upstream (rejected 429/400/413 requests
        # never consume it) — mirroring worker.js.
        if rate_limited(self.address_string()):
            self._error(429, "Rate limit reached (100 requests/minute). Please wait a moment and try again.")
            return

        if not API_KEY:
            self._error(500, "No ILMU_API_KEY found (env var or android/local.properties).")
            return

        allowed_models = ROUTE_MODELS[path]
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
            # Parse the multipart body and rebuild a clean one, so no smuggled
            # extra parts from the client ever reach upstream.
            parsed = parse_multipart(body, content_type)
            if parsed is None:
                self._error(400, "Request body is not valid multipart/form-data.")
                return
            model = parsed.get("model")
            if model != "ilmu-asr-v4.2":
                self._error(400, 'Model "ilmu-asr-v4.2" is the only model allowed on /v1/audio/transcriptions.')
                return
            audio = parsed.get("file")
            if audio is None:
                self._error(400, "Missing required field: file.")
                return
            if len(audio) > MAX_AUDIO_BODY_BYTES:
                self._error(413, "Audio file too large: limit is %d bytes." % MAX_AUDIO_BODY_BYTES)
                return
            filename = sanitize_audio_filename(parsed.get("filename"))
            body = build_multipart([("model", "ilmu-asr-v4.2"), ("file", (audio, filename))])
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
        if model not in allowed_models:
            self._error(400, 'Model "%s" is not allowed on %s. Allowed models: %s.' % (model, path, ", ".join(sorted(allowed_models))))
            return

        if not is_multipart and parsed_json is not None:
            if path == "/v1/chat/completions":
                # Strict field allowlist: only what the ILMU chat API needs.
                safe = {k: parsed_json[k] for k in CHAT_FIELD_ALLOWLIST if k in parsed_json}
                try:
                    safe["max_tokens"] = min(int(safe.get("max_tokens") or 1024), MAX_TOKENS_CAP)
                except (TypeError, ValueError):
                    safe["max_tokens"] = 1024
                parsed_json = safe
            elif path == "/v1/audio/speech":
                text = parsed_json.get("input") if isinstance(parsed_json.get("input"), str) else ""
                if len(text) > MAX_TTS_INPUT_CHARS:
                    self._error(413, "input too long: limit is %d characters." % MAX_TTS_INPUT_CHARS)
                    return
                # Strict TTS field allowlist + voice validation, mirroring worker.js.
                voice = parsed_json.get("voice")
                parsed_json = {
                    k: parsed_json[k] for k in TTS_FIELD_ALLOWLIST if k in parsed_json
                }
                parsed_json["input"] = text
                parsed_json["voice"] = voice if voice in TTS_VOICES else TTS_VOICE_DEFAULT
            body = json.dumps(parsed_json).encode("utf-8")

        # Respect a client-supplied sk-... key (BYOK); otherwise use dev key.
        auth = self.headers.get("Authorization", "")
        auth_header = auth if auth.startswith("Bearer sk-") else "Bearer " + API_KEY

        request = urllib.request.Request(ILMU_ORIGIN + path, data=body, method="POST")
        request.add_header("Authorization", auth_header)
        if not is_multipart:
            request.add_header("Content-Type", "application/json")
        else:
            request.add_header("Content-Type", "multipart/form-data; boundary=%s" % MULTIPART_BOUNDARY)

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
        print("WARNING: ILMU_API_KEY not set (env var or android/local.properties).")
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
