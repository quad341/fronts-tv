# tts-piper (optional)

On-device neural text-to-speech for Fronts TV, using [sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx)
with [Piper](https://github.com/rhasspy/piper) voices. Included only in the app's `piper` build flavor.

**Licensing.** The source in this directory is Apache-2.0 like the rest of the repository, but:
- sherpa-onnx 1.13.x bundles **espeak-ng (GPL-3.0)** for phonemization, so an app binary that
  includes this module is a GPL-3.0 combined work;
- the bundled voices (`en_US-lessac-medium`, `en_US-ryan-medium`) were trained on data licensed for
  **non-commercial** use.

The default `system` flavor doesn't include this module at all: it uses the device's own TTS engine
and/or the LAN voice server (`server/`). Commercial users should use that flavor, a commercially
licensed voice, or server-side narration.

**Performance note.** Use fp32 models: on 32-bit ARM TVs (e.g. Sony A95L) int8 models are ~5× slower.
Benchmark on a device: `adb shell am start -n app.frontstv/app.frontstv.piper.BenchActivity`.
