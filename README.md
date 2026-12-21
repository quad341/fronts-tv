# Fronts.co TV (unofficial)

**Watch [fronts.co](https://fronts.co) on your TV with the remote, fall asleep to series that play
straight through, and have _any_ article read to you with a read-along highlight.**

![Home screen: featured series, continue watching and channel rows](docs/screenshots/home.jpg)

<table>
<tr>
<td width="50%"><img src="docs/screenshots/read-along.jpg" alt="Read-along view"><br><b>Listen to any article.</b> A neural voice reads it; the spoken sentence is highlighted and swept word by word, and the page follows along.</td>
<td width="50%"><img src="docs/screenshots/series.jpg" alt="Series screen"><br><b>Series, in order.</b> Parts play back to back, then the site's own "up next", then whatever you haven't seen.</td>
</tr>
<tr>
<td><img src="docs/screenshots/up-next.jpg" alt="Up next countdown"><br><b>Autoplay that never runs dry.</b> OK plays now, Back stops. Stream tokens renew themselves; network blips are retried.</td>
<td><img src="docs/screenshots/night.jpg" alt="Night screen"><br><b>Made for listening.</b> While listening to articles or podcasts, the screen fades to black after a few idle minutes (OLED-safe) while audio carries on.</td>
</tr>
<tr>
<td><img src="docs/screenshots/rows.jpg" alt="Rows with progress"><br><b>Continue watching</b> and progress on every card; channel rows page in as you scroll.</td>
<td><img src="docs/screenshots/sign-in.jpg" alt="Sign in with your phone"><br><b>Sign in with your phone.</b> Scan, enter your email, paste the link Fronts sends. No typing on the TV.</td>
</tr>
</table>

Not affiliated with Fronts; you need your own Fronts account (Insider for members-only content).
Screenshots show Fronts' content for illustration; that content belongs to Fronts.
Notes for the Fronts team: [docs/for-fronts.md](docs/for-fronts.md).

Also in this repo: a universal **iPhone / iPad / Apple TV** app (SwiftUI) on the same Kotlin
Multiplatform core, built by CI.

## Features
- Rows for Latest, WarFronts, Insider, HomeFronts, DefenseFronts, articles and podcasts.
- Video/podcast playback (Mux HLS up to 1080p) with resume, captions, 10s/30s seek.
- Read aloud: local Piper neural voice, sentence-by-sentence synthesis ahead of playback,
  karaoke-style highlight that follows the audio, paragraph skip, speed, stop.
- Featured series hero (from the fronts.co homepage), series pages with ordered parts.
- Overnight autoplay: next part of a series, else the site's "up next", else the newest unplayed
  item — never repeats (local watch history), retries through network blips, and fades audio-only
  playback (articles and podcasts) to black after 4 idle minutes (OLED-safe) while audio carries on. Continue watching row.
- Articles autoplay into the next unread article.
- Optional LAN voice server (`server/`, Kokoro) — found automatically, falls back to the on-device voice.
- Remote media keys (play/pause/stop/next/previous) control whatever is playing, also when
  the app is in the background. **Back always leaves the current screen.**
- Sign in from a phone: scan the QR code, enter your email, paste the emailed link.

## Build
Needs JDK 17–21 (`JAVA_HOME`) and the Android SDK.
```
./gradlew assembleSystemDebug
adb install -r app/build/outputs/apk/system/debug/app-system-armeabi-v7a-debug.apk   # 32-bit TVs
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

## Build variants
| Variant | Reading voice | License of the binary | Size |
|---|---|---|---|
| `system` (default) | the device's TTS engine, plus the optional LAN voice server | Apache-2.0 | ~14 MB |
| `piper` | bundled on-device neural voices ([`tts-piper/`](tts-piper/README.md)) | GPL-3.0 (espeak-ng); voices non-commercial | ~170 MB |

```
./gradlew assembleSystemDebug                                   # no extra downloads needed
scripts/fetch-sherpa.sh && scripts/fetch-voices.sh && ./gradlew assemblePiperDebug
```

## License
Apache-2.0 (see [LICENSE](LICENSE) and [NOTICE](NOTICE)), including the shared core and the Apple apps.
Only binaries of the optional `piper` variant carry GPL/non-commercial terms, from its third-party parts.

## Voices
- `piper` variant: [sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx) 1.13.x with Piper
  `en_US-lessac-medium` and `en_US-ryan-medium` (see [tts-piper/README.md](tts-piper/README.md)).
- Use **fp32** models: on 32-bit ARM (e.g. Sony A95L) int8 models are ~5× slower.
  Measured real-time factors on the A95L (lower is faster; must be < 1):
  Piper medium fp32 0.46 · Piper low 0.35 · Kitten nano fp32 0.94 · Piper high 2.85 ·
  any int8 ≥ 2.2.
- Benchmark voices on a device: `adb shell am start -n app.frontstv/app.frontstv.piper.BenchActivity`.
