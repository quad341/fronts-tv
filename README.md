# Fronts TV (unofficial)

An Android TV app for [fronts.co](https://fronts.co): browse the feed with the remote, watch
videos and podcasts, and have **any** article read aloud by an on-device voice with a
read-along view.

Not affiliated with Fronts. Requires your own Fronts account (Insider for members-only items).
Notes for the Fronts team: [docs/for-fronts.md](docs/for-fronts.md).

## Features
- Rows for Latest, WarFronts, Insider, HomeFronts, DefenseFronts, articles and podcasts.
- Video/podcast playback (Mux HLS up to 1080p) with resume, captions, 10s/30s seek.
- Read aloud: local Piper neural voice, sentence-by-sentence synthesis ahead of playback,
  karaoke-style highlight that follows the audio, paragraph skip, speed, stop.
- Featured series hero (from the fronts.co homepage), series pages with ordered parts.
- Overnight autoplay: next part of a series, else the site's "up next", else the newest unplayed
  item — never repeats (local watch history), retries through network blips, and fades the picture
  to black after 4 idle minutes (OLED-safe) while the audio carries on. Continue watching row.
- Articles autoplay into the next unread article.
- Optional LAN voice server (`server/`, Kokoro) — found automatically, falls back to the on-device voice.
- Remote media keys (play/pause/stop/next/previous) control whatever is playing, also when
  the app is in the background. **Back always leaves the current screen.**
- Sign in from a phone: scan the QR code, enter your email, paste the emailed link.

## Build
Needs JDK 17–21 (`JAVA_HOME`) and the Android SDK.
```
scripts/fetch-sherpa.sh     # sherpa-onnx AAR (TTS runtime)
scripts/fetch-voices.sh     # Piper voices + espeak-ng data (~140 MB)
./gradlew assembleDebug
adb install -r app/build/outputs/apk/debug/app-armeabi-v7a-debug.apk   # 32-bit TVs
```

## How sign-in works
1. The TV serves a small page on the LAN (`http://<tv-ip>:8765/?k=<random key>`), shown as a QR code.
2. The phone enters the account email; the TV asks Fronts to email a sign-in link (`POST /api/auth/link`).
3. The phone pastes the link; the TV completes Firebase email-link sign-in and keeps the refresh token.
4. From it the TV gets Firebase ID tokens (for `/api/media/playback`) and a Fronts app token via the
   official mobile PKCE flow (`/api/mobile/v1/auth/code` → `/exchange`) for article bodies.

A first-party "device code" flow (TV shows a code, you approve it at fronts.co) would make this a
one-step sign-in.

## Voice server (optional)
`server/fronts_tts_server.py` serves [Kokoro](https://github.com/thewh1teagle/kokoro-onnx) voices to
TVs on your network (port 8790, advertised as `_fronts-tts._tcp`). Any reasonably modern PC does it
~10× faster than real time on CPU.
```
python -m venv ~/fronts-tts/venv && ~/fronts-tts/venv/bin/pip install kokoro-onnx soundfile
# put kokoro-v1.0.onnx + voices-v1.0.bin in ~/fronts-tts/models, then:
cp server/fronts_tts_server.py ~/fronts-tts/ && cp server/fronts-tts.service ~/.config/systemd/user/
systemctl --user enable --now fronts-tts
```
It has no authentication: run it only on a trusted home network.

## Voices and licenses
- Runtime: [sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx) (Apache-2.0) 1.13.x, which bundles
  espeak-ng (**GPL-3.0**) for phonemes. Distributing builds therefore means GPL obligations.
- Voices: Piper `en_US-lessac-medium` (Blizzard 2013 dataset license) and `en_US-ryan-medium`
  (CC BY-NC-SA 4.0) — fine for a free app, not for commercial use.
- Use **fp32** models: on 32-bit ARM (e.g. Sony A95L) int8 models are ~5× slower.
  Measured real-time factors on the A95L (lower is faster; must be < 1):
  Piper medium fp32 0.46 · Piper low 0.35 · Kitten nano fp32 0.94 · Piper high 2.85 ·
  any int8 ≥ 2.2.
- Benchmark voices on a device: `adb shell am start -n app.frontstv/.tts.BenchActivity`.
