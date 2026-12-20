"""Fronts TV voice server: Kokoro TTS over HTTP for TVs on the local network.

The TV app finds it via mDNS (_fronts-tts._tcp) and falls back to its on-device voice when it
isn't reachable. Run inside a Python env that has kokoro-onnx + onnxruntime:

    python fronts_tts_server.py --model kokoro-v1.0.onnx --voices voices-v1.0.bin [--port 8790]

API
    GET  /health  -> {"ready": true, "name": "...", "sampleRate": 24000}
    GET  /voices  -> {"voices": [{"id": "af_heart", "label": "Heart (US)"}, ...], "default": "af_heart"}
    POST /synth   {"text": "...", "voice": "af_heart", "speed": 1.0}
                  -> 200 audio/wav (16-bit mono PCM)
"""
from __future__ import annotations

import argparse
import io
import json
import shutil
import socket
import subprocess
import sys
import threading
import time
import wave
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

import numpy as np
import onnxruntime as ort
from kokoro_onnx import Kokoro

# Voices worth offering for English news reading (the model has many more).
VOICES = [
    ("af_heart", "Heart (US)"), ("af_bella", "Bella (US)"), ("af_nicole", "Nicole (US)"),
    ("af_sarah", "Sarah (US)"), ("am_michael", "Michael (US)"), ("am_adam", "Adam (US)"),
    ("am_eric", "Eric (US)"), ("am_onyx", "Onyx (US)"), ("bf_emma", "Emma (UK)"),
    ("bf_isabella", "Isabella (UK)"), ("bm_george", "George (UK)"), ("bm_lewis", "Lewis (UK)"),
    ("bm_daniel", "Daniel (UK)"),
]
DEFAULT_VOICE = "af_heart"
MAX_TEXT = 2000


def log(*a):
    print(time.strftime("%H:%M:%S"), *a, file=sys.stderr, flush=True)


class Engine:
    def __init__(self, model: str, voices: str, threads: int):
        so = ort.SessionOptions()
        so.intra_op_num_threads = threads
        so.inter_op_num_threads = 1
        so.graph_optimization_level = ort.GraphOptimizationLevel.ORT_ENABLE_ALL
        sess = ort.InferenceSession(model, so, providers=["CPUExecutionProvider"])
        self.k = Kokoro.from_session(sess, voices)
        self.available = set(self.k.get_voices())
        self.lock = threading.Lock()
        self.k.create("Ready.", voice=DEFAULT_VOICE)  # warm up

    def synth(self, text: str, voice: str, speed: float) -> tuple[np.ndarray, int]:
        if voice not in self.available:
            voice = DEFAULT_VOICE
        lang = "en-gb" if voice.startswith("b") else "en-us"
        with self.lock:
            return self.k.create(text, voice=voice, speed=speed, lang=lang)


def wav_bytes(samples: np.ndarray, rate: int) -> bytes:
    pcm = (np.clip(samples, -1.0, 1.0) * 32767).astype("<i2").tobytes()
    buf = io.BytesIO()
    with wave.open(buf, "wb") as w:
        w.setnchannels(1)
        w.setsampwidth(2)
        w.setframerate(rate)
        w.writeframes(pcm)
    return buf.getvalue()


def make_handler(engine: Engine, name: str):
    class H(BaseHTTPRequestHandler):
        server_version = "FrontsTTS/1"

        def log_message(self, fmt, *args):  # quiet default logging
            pass

        def _json(self, code: int, obj) -> None:
            body = json.dumps(obj).encode()
            self.send_response(code)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)

        def do_GET(self):
            if self.path == "/health":
                return self._json(200, {"ready": True, "name": name, "sampleRate": 24000})
            if self.path == "/voices":
                vs = [{"id": i, "label": l} for i, l in VOICES if i in engine.available]
                return self._json(200, {"voices": vs, "default": DEFAULT_VOICE})
            self._json(404, {"error": "not found"})

        def do_POST(self):
            if self.path != "/synth":
                return self._json(404, {"error": "not found"})
            try:
                n = min(int(self.headers.get("Content-Length", "0")), 64 * 1024)
                req = json.loads(self.rfile.read(n) or b"{}")
                text = str(req.get("text", "")).strip()[:MAX_TEXT]
                if not text:
                    return self._json(400, {"error": "missing text"})
                voice = str(req.get("voice") or DEFAULT_VOICE)
                speed = float(req.get("speed") or 1.0)
                speed = min(max(speed, 0.5), 2.0)
                t = time.time()
                samples, rate = engine.synth(text, voice, speed)
                body = wav_bytes(samples, rate)
                log(f"synth {len(text)}ch {voice} -> {len(samples) / rate:.1f}s audio in {time.time() - t:.2f}s")
                self.send_response(200)
                self.send_header("Content-Type", "audio/wav")
                self.send_header("Content-Length", str(len(body)))
                self.end_headers()
                self.wfile.write(body)
            except Exception as e:  # noqa: BLE001 - report to the client
                log("error", repr(e))
                self._json(500, {"error": str(e)})

    return H


def advertise(name: str, port: int):
    """Publish _fronts-tts._tcp via Avahi so TVs can discover the server."""
    exe = shutil.which("avahi-publish-service")
    if not exe:
        log("avahi-publish-service not found; TVs will need the URL entered manually")
        return None
    return subprocess.Popen([exe, name, "_fronts-tts._tcp", str(port), "path=/"],
                            stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--model", required=True)
    ap.add_argument("--voices", required=True)
    ap.add_argument("--host", default="0.0.0.0")
    ap.add_argument("--port", type=int, default=8790)
    ap.add_argument("--threads", type=int, default=8)
    ap.add_argument("--name", default=f"Kokoro on {socket.gethostname()}")
    a = ap.parse_args()

    log("loading model…")
    engine = Engine(a.model, a.voices, a.threads)
    srv = ThreadingHTTPServer((a.host, a.port), make_handler(engine, a.name))
    pub = advertise(a.name, a.port)
    log(f"serving {a.name} on {a.host}:{a.port}")
    try:
        srv.serve_forever()
    finally:
        if pub:
            pub.terminate()


if __name__ == "__main__":
    main()
