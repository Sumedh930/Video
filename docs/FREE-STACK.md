# Running Bideo for $0, permanently

Option B means the app talks to one small server that you set up once. Every piece below has a
**free-forever** tier (not a 12-month trial), so the whole stack costs nothing to run — and end
users never pay, never configure, and never download anything except the APK.

| Layer | Provider | Free forever? | Real limit |
| --- | --- | --- | --- |
| Video rendering VM | Oracle Cloud **Always Free** Ampere A1 | Yes — no expiry | 1,500 OCPU-hours + 9,000 GB-hours/month |
| Story + scene AI | Gemini API free tier | Yes | ~5–15 req/min, ~1,500 req/day per key |
| Voiceover | Supertonic 3, bundled in the APK | Yes | on-device, no quota at all |
| Stock footage | Pexels / Pixabay / Unsplash keys | Yes | generous free quotas; Wikimedia + DDG need no key |
| HTTPS | Caddy + Let's Encrypt | Yes | — |
| Bandwidth | Oracle | Yes | 10 TB/month |

---

## 1. Compute: Oracle Cloud Always Free (the important one)

Oracle's Always Free resources have **no end date** — unlike AWS's 12-month free tier. The
free allotment for Ampere A1 (ARM) compute is **1,500 OCPU-hours and 9,000 GB-hours per month**,
which as of the June 2026 change means about **2 OCPU + 12 GB RAM running 24×7** (previously
4 OCPU / 24 GB). [Always Free Resources](https://docs.oracle.com/iaas/Content/FreeTier/freetier_topic-Always_Free_Resources.htm)
[Oracle free tier 2026 change](https://terminalbytes.com/oracle-cloud-free-tier-changes-2026/)

That is comfortably enough for FFmpeg 720p reels: one render peaks around 400–700 MB RAM and
2 cores. Keep `MAX_CONCURRENT_RENDERS=2`.

**Sign-up:** Home region can never be changed afterwards, so pick the region closest to your
users. A card is required for identity verification; the Always Free resources themselves are
not billed.

### The one catch: idle reclamation

Oracle may **reclaim idle Always Free compute instances**. A VM is treated as idle when, over a
7-day window, its CPU, network and memory utilisation all stay under the published thresholds
(commonly quoted as roughly the 95th-percentile under 20%). [Always Free Resources](https://docs.oracle.com/iaas/Content/FreeTier/freetier_topic-Always_Free_Resources.htm)
[Idle reclaim rules](https://fastero.com/blog/oracle-cloud-free-tier)

An API that nobody calls looks idle. Two cheap defences:

```bash
# /usr/local/bin/reelcraft-keepwarm.sh — real work, not a fake busy-loop
#!/usr/bin/env bash
set -euo pipefail
curl -fsS --max-time 10 http://127.0.0.1:8000/health >/dev/null
# decode + re-encode a 2s clip: keeps CPU and disk busy with genuine pipeline work
ffmpeg -y -loglevel error -f lavfi -i testsrc=duration=2:size=1280x720:rate=30 \
  -f lavfi -i sine=frequency=440:duration=2 \
  -c:v libx264 -preset ultrafast -c:a aac /tmp/keepwarm.mp4 && rm -f /tmp/keepwarm.mp4
```

```ini
# /etc/systemd/system/reelcraft-keepwarm.timer
[Unit]
Description=Keep the ReelCraft VM measurably busy

[Timer]
OnCalendar=*-*-* 03:00,09:00,15:00,21:00:00
Persistent=true

[Install]
WantedBy=timers.target
```

`systemctl enable --now reelcraft-keepwarm.timer`

A service that answers `/health` every few minutes plus a render every 6 hours keeps all three
signals above the idle line. Oracle emails before reclaiming — read that mail, and re-deploy with
the script in step 5 if it ever happens.

---

## 2. Story + scene AI: Gemini free tier

The free tier is permanent but rate-limited: roughly **5–15 requests/minute** and, by community
measurement for the Flash models, around **1,500 requests/day**. [Gemini API rate limits 2026](https://www.activepieces.com/blog/gemini-api-rate-limits-for-every-tier-in-2026)
[Free tier tracking](https://klymentiev.com/blog/gemini-api-free-tier)

One reel costs 1–3 Gemini calls (script, storyboard, optional per-scene art), so a single key
supports on the order of **hundreds of videos per day** — far beyond a personal app.

Your backend already handles the limits for you: `GEMINI_API_KEYS` is a comma-separated list that
round-robins and puts a key on a 65-second cooldown when it sees a 429. So:

```bash
# create 2–3 free API keys in AI Studio and list them all
GEMINI_API_KEYS=key_one,key_two,key_three
```

Keep `USE_GEMINI_SCENE_IMAGES=false` — image generation is not on the free tier for most models,
so scene visuals come from the free stock sources instead.

---

## 3. Footage and images: free keys, once each

- **Pexels** — free API key, high quota, best vertical stock footage.
- **Pixabay** — free key, good fallback.
- **Unsplash** — free key (demo tier is small; treat it as optional).
- **Wikimedia Commons / DuckDuckGo images** — no key at all, already wired in.
- **Pollinations** — no key, but it returned 503s under load during testing; keep it last in the
  chain, never as the only source.

Populate `PEXELS_API_KEYS`, `PIXABAY_API_KEYS`, `UNSPLASH_ACCESS_KEYS` in `backend/.env`.

---

## 4. Voice: zero cost, zero quota

The voiceover never touches a bill: Supertonic 3 runs entirely on the phone, so the server does
no TTS at all. This is also why the app needs no user account and no key.

---

## 5. Deploy script (Ubuntu 22.04/24.04 ARM)

```bash
sudo apt update && sudo apt install -y \
  python3 python3-venv python3-pip ffmpeg \
  fonts-dejavu-core fonts-noto-core fonts-noto-extra caddy
fc-cache -fv

sudo mkdir -p /opt/reelcraft && cd /opt/reelcraft
sudo git clone https://github.com/Sumedh930/Video.git .
cd backend
sudo python3 -m venv venv && sudo ./venv/bin/pip install -U pip -r requirements.txt
sudo cp .env.example .env && sudo nano .env      # keys from steps 2–3
sudo systemctl enable --now reelcraft            # unit: backend/README.md §5

sudo tee /etc/caddy/Caddyfile >/dev/null <<'CADDY'
video.yourdomain.com {
    reverse_proxy 127.0.0.1:8000
}
CADDY
sudo systemctl reload caddy
```

Then build the APK with the URL baked in — users configure nothing:

```bash
export BACKEND_BASE_URL=https://video.yourdomain.com
./gradlew :app:assembleRelease
```

---

## 6. Fair-use settings so one server stays free

```ini
MAX_CONCURRENT_RENDERS=2
MAX_QUEUE_SIZE=20
MAX_VIDEOS_PER_HOUR=6          # per device
OUTPUT_TTL_MINUTES=30
MEDIA_CACHE_TTL_HOURS=12
FFMPEG_TIMEOUT_SECONDS=180
```

The in-memory queue, per-device limiter and TTL cleanup in `backend/main.py` already enforce
these — that is what keeps a 2-core free VM from being overwhelmed.

---

## Honest risk list

- **Free tiers change.** Oracle halved the Ampere allotment in June 2026 without notice. Treat the
  stack as "free until it isn't", and keep the deploy script so a move is 10 minutes.
- **Idle reclamation is real.** Follow step 1 or your VM can disappear.
- **Oracle needs a card** at sign-up and occasionally rejects sign-ups on first try.
- **Gemini free tier is per-key and per-region**; the rotator absorbs most of it, but a viral reel
  can still hit 429s.
- **Paid fallback that stays cheap:** a Hetzner CAX11 (2 vCPU / 4 GB ARM) is a few euros a month
  and runs this backend unchanged.
