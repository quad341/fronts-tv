# Fronts on the TV — notes for the Fronts team

Hi! I'm an Insider subscriber who wanted to watch Fronts on the living-room TV with a remote,
and to have articles read aloud. This repository is the result: an unofficial Android TV app
(plus a universal iPhone/iPad/Apple TV app sharing the same core), built against fronts.co's
existing endpoints. It's **Apache-2.0**: you're welcome to take any or all of it, commercially.

## What it does
- Browse the feed with a remote: featured series, Latest, WarFronts, Insider, HomeFronts,
  DefenseFronts, articles and podcasts; Continue watching.
- Plays videos (Mux HLS) and podcasts; endless autoplay — next part of a series, then your
  per-video "up next", then the newest unwatched item — with an OLED-safe dim screen for
  falling asleep to the narration.
- Reads **any** article aloud with an on-device neural voice (or a home server's) and a
  read-along highlight.

## How it talks to fronts.co today
| Need | Endpoint used |
|---|---|
| Sign-in | `POST /api/auth/link`, then Firebase `accounts:signInWithEmailLink` with the pasted link |
| App token | `/api/mobile/v1/auth/code` + `/exchange` (your mobile PKCE flow), minted with the Firebase ID token |
| Catalog | `/api/mobile/v1/feed` (type/channel/topic/cursor/limit) |
| Article text | `/api/mobile/v1/content/<slug>` (`bodyMarkdown`) |
| Playback | `POST /api/media/playback` with the Firebase ID token |
| Featured / series / up next | scraped from the homepage, `/series/...` JSON-LD, and `data-video-up-next` |

All requests identify as `FrontsTV/0.1 (unofficial)`. Nothing is cached server-side; tokens stay on
the device.

## Four changes that would make an official TV app straightforward
1. **A TV sign-in code** (device authorization, RFC 8628): the TV shows a short code, the viewer
   approves it at `fronts.co/tv` on their phone. Today a viewer has to copy the emailed link
   from their phone and paste it into a page served by the TV.
2. **Let mobile app tokens call `/api/media/playback`.** They're accepted for content but not
   playback, so the app also has to keep a Firebase session just for video.
3. **Featured, series order and up-next in the mobile API** (e.g. `/api/mobile/v1/home`,
   `/series/<slug>`, and an `upNext` field on content), instead of parsing HTML.
4. **Audio bitrate.** Video renditions carry AAC-LC stereo (~128 kbps); on a home-theatre system
   it's noticeably thinner than YouTube. A higher-bitrate audio rendition would help.

Also nice: `/api/content-progress` access with the app token, so watch position syncs with the site.

## Notes
- Voices: the default build uses the device's own TTS (or a LAN Kokoro server); an optional
  `piper` build bundles on-device neural voices, whose espeak-ng dependency is GPL — keep that
  variant out of anything commercial. Server-side narration of every article (you already narrate
  some) would sidestep on-device TTS entirely.
- Measured on a Sony A95L (32-bit ARM): fp32 Piper voices run ~2× faster than real time; int8
  models are ~5× slower than fp32 on that CPU.

Thanks for making Fronts — happy to answer questions on the repo's issues.
