# Bideo

AI text-to-video generator for Hindi, Hinglish and English — a Jetpack Compose Android app
plus a production FastAPI rendering backend.

Type a topic ("doremon story bnao", "5 facts about space") or paste your own script, and Bideo
writes the story, splits it into scenes, generates the voiceover, pulls matching visuals, adds
animated captions, music and SFX, and returns a finished 9:16 or 16:9 MP4 reel.

The app ships **two rendering pipelines** and picks between them automatically:

| Pipeline | When it runs | What it uses |
| --- | --- | --- |
| **On-device** | Default — no backend configured | Firebase AI Logic (Gemini) via App Check, multi-source media fetchers, **bundled Supertonic 3 TTS** through sherpa-onnx, Media3 muxer |
| **Server** | `BACKEND_BASE_URL` is set | The FastAPI backend in [`backend/`](backend) — Gemini script + imagery, Edge-TTS / Chatterbox / Kokoro voices, FFmpeg render |

---

## Features

**Creation**
- Two modes: *Text to Video* (AI writes the 15–45s script) and *Script to Video* (your exact words, verbatim)
- Hindi, Hinglish and English voiceovers with 5 voice personas, 5 moods and 3 paces. Selecting
  *Hinglish* keeps the on-screen text Roman (`Raat me magic hua`) while the narrator speaks natural
  Hindi (`रात में मैजिक हुआ`) — subtitles and audio are deliberately in different scripts
- 5 visual styles — Cinematic, Storybook, Minimal, Vibrant, Noir
- 6 scene animations (zoom, pan, beat pulse, float, slide, still)
- 3 lengths: 15s / 30s / 45s, and Standard / HD export quality

**Editing & branding**
- Storyboard editor: rewrite narration, change a scene's visual, reorder, add or remove scenes before rendering
- 8 animated caption styles (Pop, Pill, Neon, Type, Wave, Classic, Bar, Off) with top / center / bottom placement
- 5 text font styles, hook title card, reel progress bar, channel watermark
- Quick Re-edit: change style, captions or audio and re-render in seconds without re-fetching footage
- Recent videos strip with local history, in-app player, save to gallery and share

**Audio**
- Background music moods (Cinematic, Lo-Fi, Upbeat) with independent music / SFX volume sliders
- Procedural SFX layer (whooshes, hits, pops) on scene beats
- **Built-in studio voice — nothing to download after install.** Supertonic 3 INT8 (~139 MB of weights)
  is packaged inside the APK and runs fully on-device through sherpa-onnx: no API key, no quota, no
  network. Hindi, Hinglish and English, with 5 gender-locked personas. The whole script is recorded as
  one continuous take (so the pitch arc and breaths carry across scenes) and each emotion profile —
  Auto, Cinema, Dramatic, Excited, Intimate — re-punctuates the beats, re-times the read and re-colours
  the take (body / presence / air plus a small loudness-matched room)
  (`app/src/main/java/com/example/ai/OfflineSupertonicTtsEngine.kt`)

**Reliability**
- Generation runs in a foreground service, so it survives minimising the app or locking the screen
- In-app diagnostic log with copy-to-clipboard for debugging failed renders
- Cancel mid-generation, retry with one tap, report offensive AI content

---

## Architecture

```
┌──────────────────────── Android app (Kotlin / Compose) ────────────────────────┐
│  StudioScreen ──► ReelCraftViewModel ──► GeneratingScreen ──► VideoPreviewScreen│
│        │                │                                                     │
│        │                ├─ VideoRepository (Retrofit + Moshi) ──► backend       │
│        │                ├─ VideoGenerationService (foreground, notifications)   │
│        │                └─ SettingsStore (DataStore: prefs + recent videos)     │
│        │                                                                        │
│  ai/  ├─ AiStoryService            (Gemini script + storyboard)                 │
│       ├─ SceneMediaFetcher + MultiSource{Video,Media}Providers                  │
│       │    (Pexels · Pixabay · Unsplash · Coverr · Wikimedia · DDG images)      │
│       ├─ VoiceoverSynthesizer ─ OfflineSupertonicTtsEngine (sherpa-onnx)         │
│       ├─ ProBgmEngine · ProSfxEngine · StudioAudioMixer                         │
│       ├─ AnimatedCaptionEngine · SceneFramePainter                              │
│       └─ OnDeviceMp4Renderer (MediaCodec + media3-muxer)                        │
└───────────────────────────────────┬────────────────────────────────────────────┘
                                    │ POST /generate · GET /status/{job_id}
┌───────────────────────────────────▼────────────────────────────────────────────┐
│                     FastAPI backend (backend/main.py, async)                   │
│  APIKeyRotator (round-robin + 429 failover) · DeviceRateLimiter                │
│  RenderQueueManager (semaphore + queue position) · cleanup loop (TTL)          │
│  Stage 1 Gemini script → Stage 2 TTS + word timings → Stage 3 media fetch      │
│  → Stage 4 FFmpeg render (ASS captions, zoompan, BGM/SFX mix) → /outputs/*.mp4 │
└────────────────────────────────────────────────────────────────────────────────┘
```

Everything the backend needs to render is on the same box: FFmpeg for encoding, Pillow for
image work, `edge-tts` for Azure neural voices, and optional self-hosted Kokoro / Hugging Face
Gradio spaces for open-source voices.

---

## Repository layout

```
app/                     Android app (Compose, minSdk 24, targetSdk 36)
  src/main/java/com/example/
    ai/                  on-device story, media, voice, caption and MP4 pipeline
    data/                Retrofit API, DTOs, option enums, DataStore settings
    service/             foreground generation service
    ui/                  ViewModel, screens, components, theme
    diagnostics/         in-app diagnostic log
  src/test/              Robolectric + JVM unit tests
backend/                 FastAPI rendering service (see backend/README.md)
gradle/                  version catalog and wrapper
```

---

## Quick start

### Requirements

- JDK 17+ (21 recommended) and the Android SDK with **platform 36 / 36.1** and **build-tools 36.1.0**
- Python 3.10+ and FFmpeg (backend only)
- Optional: a Firebase project with App Check enabled — the app degrades gracefully without `google-services.json`

### 1. Backend

```bash
cd backend
python3 -m venv venv && source venv/bin/activate
pip install -r requirements.txt
cp .env.example .env          # add GEMINI_API_KEYS, PEXELS_API_KEYS, …
uvicorn main:app --host 0.0.0.0 --port 8000 --workers 1
curl http://127.0.0.1:8000/health
```

Full deployment guide (systemd, Nginx, tuning, curl examples): [backend/README.md](backend/README.md).
Running it for $0 on a permanently-free tier: [docs/FREE-STACK.md](docs/FREE-STACK.md).

The on-device pipeline needs no backend at all: script and storyboard come from Gemini, the voice is
bundled in the APK, and media comes from the free stock providers.

### 2. Android app

```bash
# Optional: talk to the server pipeline. Without it the app uses the on-device pipeline.
echo 'BACKEND_BASE_URL=http://10.0.2.2:8000' >> .env      # 10.0.2.2 = emulator alias for the host
# or: echo 'BACKEND_BASE_URL=https://video-api.yourdomain.com' >> .env

keytool -genkeypair -v -keystore debug.keystore -storepass android -alias androiddebugkey \
  -keypass android -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Android Debug,O=Android,C=US"

./gradlew assembleDebug          # APK → app/build/outputs/apk/debug/app-debug.apk
./gradlew installDebug           # to a connected device or emulator
```

`assembleDebug` first runs `:app:fetchSupertonicVoiceAssets`, which downloads the pinned Supertonic 3
INT8 weights from Hugging Face, verifies every file against its SHA-256 and stages them into
`assets/voices/supertonic3/`. The weights are never committed; they are cached in `.voice-cache/`
(gitignored) so rebuilds stay offline. The debug APK lands at **~190 MB**: the weights and the native
libraries are deflated inside it (the app copies the voice pack out to internal storage before ONNX
Runtime opens it, so nothing has to stay uncompressed), and the 32-bit `x86` emulator ABI is not
packaged — installs run on `arm64-v8a`, `armeabi-v7a` or `x86_64`. To build without the voice
(fast CI passes, UI work) use:

```bash
./gradlew assembleDebug -PskipVoiceAssets=true   # the app reports the voice as missing
```

`debug.keystore` is gitignored and only used for debug builds. Release builds read
`KEYSTORE_PATH`, `STORE_PASSWORD` and `KEY_PASSWORD` from the environment.

### Building from Android Studio

Open the repository root, let Gradle sync, then run the `app` configuration. Set
`BACKEND_BASE_URL` in `.env` (or as an environment variable) before syncing if you want the
server pipeline baked into the build.

---

## Configuration

### Android

| Key | Where | Effect |
| --- | --- | --- |
| `BACKEND_BASE_URL` | env var, `local.properties` (`backend.baseUrl`), `.env` | Enables the server pipeline. Empty = on-device pipeline |
| `FIREBASE_APPCHECK_DEBUG_TOKEN` | Intent extra on launch | Debug App Check token for emulators |
| `recaptcha_site_key` | `app/src/main/res/values/firebase_applet_config.xml` | reCAPTCHA Enterprise site key used by App Check in release builds |

Resolution order for the backend URL: environment variable → `local.properties` → empty.

### Backend

All backend settings live in `backend/.env` — the annotated defaults are in
[`backend/.env.example`](backend/.env.example). The ones you are most likely to touch:

| Variable | Default | Purpose |
| --- | --- | --- |
| `GEMINI_API_KEYS` | — | Comma-separated keys, round-robined with 429 failover |
| `PEXELS_API_KEYS` | — | Stock footage source |
| `MAX_CONCURRENT_RENDERS` | `2` | FFmpeg renders in flight |
| `MAX_VIDEOS_PER_HOUR` | `6` | Per-device fair-use cap |
| `OUTPUT_TTL_MINUTES` | `30` | How long rendered MP4s are kept |
| `PUBLIC_BASE_URL` | — | Absolute URL prefix when behind Nginx/Caddy |
| `ALLOWED_ORIGINS` | `*` | CORS allow-list |

---

## API contract

`POST /generate` — requires a device header matching `^[A-Za-z0-9._:-]{3,128}$`

```json
{
  "mode": "text_to_video",          // or "script_to_video"
  "text": "doremon story bnao",
  "language": "Hindi",              // Hindi · Hinglish · English
  "aspect_ratio": "9:16",           // or "16:9"
  "style": "cinematic",
  "scene_animation": "zoom",
  "caption_style": "pop",
  "text_style": "bold",
  "voice_persona": "storyteller",
  "bgm_mood": "cinematic",
  "sfx_enabled": true,
  "voice_speed": 1.0,
  "target_scenes": 8
}
```

→ `200` `{ "job_id": "…", "queue_position": 0 }`. Errors: `400` invalid device header, `429`
fair-use limit (with `Retry-After`), `503` missing Gemini keys or full queue.

`GET /status/{job_id}` → `{ "status", "queue_position", "progress_text", "video_url", "error" }`
with `status` in `queued | processing | completed | failed`. `video_url` is served from the
`/outputs` mount; the app prefixes it with the backend base URL.

`GET /health` → active renders, queue depth, configured key counts, cache size.

---

## Testing and CI

```bash
./gradlew test                                   # Robolectric + JVM unit tests
cd backend && pip install -r requirements-dev.txt && pytest
```

[`.github/workflows/ci.yml`](.github/workflows/ci.yml) runs the backend test suite and a debug
APK build on every push and pull request, and uploads the APK as a build artifact.

---

## Third-party voice model

| | |
| --- | --- |
| Model | [Supertonic 3 (INT8 ONNX)](https://huggingface.co/csukuangfj2/sherpa-onnx-supertonic-3-tts-int8-2026-05-11) |
| Pinned revision | `cca5a0e6c96e1d2c720986bf7e75fcc81dee3ae4` |
| Runtime | [k2-fsa/sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx) (Apache 2.0) |
| Licence | MIT (ONNX conversion, © 2025 Supertone Inc.) on top of the original **OpenRAIL-M** weights |
| Attribution | Shipped in the APK at `assets/voices/supertonic3/LICENSE` |

The weights are MIT/OpenRAIL-M, so bundling them in an installed app is permitted; OpenRAIL-M adds
usage restrictions on the model itself (no illegal, harmful or deceptive use). Before monetising the
voice, re-check `https://github.com/supertone-inc/supertonic` for the current terms.

---

## Security notes

- No API keys are stored in the app; Gemini access goes through Firebase App Check.
- The backend validates every outbound media URL and rejects private, loopback, link-local and
  reserved addresses (SSRF defence), caps download sizes, and confines all file writes to the
  configured output and cache directories.
- Device rate limiting and a bounded render queue protect a single VPS from abuse.
- `.env`, keystores and generated media directories are gitignored.

---

## Troubleshooting

| Symptom | Fix |
| --- | --- |
| `SDK location not found` | Create `local.properties` with `sdk.dir=/path/to/android-sdk` |
| `Keystore file not found: debug.keystore` | Run the `keytool` command from step 2 above |
| App generates but ignores the backend | `BACKEND_BASE_URL` was empty at build time — set it and rebuild |
| Emulator can't reach the backend | Use `http://10.0.2.2:8000`, not `localhost` |
| Hindi text renders as boxes on the server | Install the fonts from [backend/README.md](backend/README.md) step 1 and restart |
| Voice pack download fails | Cancel and re-download from the voice picker; the pack is ~132 MB |
