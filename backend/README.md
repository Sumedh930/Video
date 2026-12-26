# ReelCraft Python Backend — Ubuntu/Linux Setup & Production Deployment

## 1. Install System Dependencies (FFmpeg + Hindi/English Fonts + Python)
```bash
sudo apt update && sudo apt install -y \
  python3 python3-venv python3-pip ffmpeg \
  fonts-dejavu-core fonts-noto-core fonts-noto-extra
fc-cache -fv
```

## 2. Create Virtual Environment & Install Packages
```bash
cd backend
python3 -m venv venv
source venv/bin/activate
pip install --upgrade pip
pip install -r requirements.txt
```

## 3. Configure Environment Variables
```bash
cp .env.example .env
nano .env
# Add comma-separated GEMINI_API_KEYS and PEXELS_API_KEYS
```

## 4. Run Locally (Development / Testing)
```bash
uvicorn main:app --host 0.0.0.0 --port 8000 --workers 1
```
> Keep `--workers 1` so `asyncio.Semaphore`, `queue_position`, and the in-memory `X-Device-ID` rate limiter remain shared across all concurrent requests.

## 5. Production systemd Service (`/etc/systemd/system/reelcraft.service`)
```ini
[Unit]
Description=ReelCraft AI Text-to-Video FastAPI Backend
After=network.target

[Service]
User=ubuntu
WorkingDirectory=/opt/reelcraft/backend
EnvironmentFile=/opt/reelcraft/backend/.env
ExecStart=/opt/reelcraft/backend/venv/bin/uvicorn main:app --host 127.0.0.1 --port 8000 --workers 1 --proxy-headers
Restart=always
RestartSec=3

[Install]
WantedBy=multi-user.target
```

Enable and start:
```bash
sudo systemctl daemon-reload
sudo systemctl enable --now reelcraft
sudo systemctl status reelcraft
```

## 6. Test API via curl (Both Modes)
```bash
# Option 1: Text to Video (short topic -> AI writes 25-30s script)
curl -X POST http://127.0.0.1:8000/generate \
  -H "Content-Type: application/json" \
  -H "X-Device-ID: test-device-001" \
  -d '{"mode":"text_to_video","text":"doremon story bnao","language":"Hindi","aspect_ratio":"9:16"}'

# Option 2: Script to Video (exact script preserved verbatim -> split into scenes)
curl -X POST http://127.0.0.1:8000/generate \
  -H "Content-Type: application/json" \
  -H "X-Device-ID: test-device-001" \
  -d '{"mode":"script_to_video","text":"Raat ke teen baje jab poora shehar so raha tha, ek chhota sa tara khidki par aakar ruka. Usne kaha sapne kabhi sote nahi.","language":"Hindi","aspect_ratio":"9:16"}'

curl http://127.0.0.1:8000/status/<job_id>
```
