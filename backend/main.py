"""
Production-Ready AI Text-to-Video Backend (FastAPI + Gemini 2.5 Flash + Edge TTS + Pexels + DDG Fallback + FFmpeg).

Designed for low-cost Ubuntu/Linux VPS deployments serving concurrent free public users:
- Multi-API-Key round-robin rotation with automatic 429/quota failover (GEMINI_API_KEYS, PEXELS_API_KEYS)
- Concurrency semaphore (MAX_CONCURRENT_RENDERS=2) with live queue_position reporting
- Fair-use per-device rate limiting via X-Device-ID header (in-memory sliding-window TTL)
- 12-hour smart media cache (./media_cache) deduplicating Pexels clips & DuckDuckGo fallback images
- Fast FFmpeg stitching (-preset ultrafast -crf 26) with burned-in ASS word-chunked captions & Ken Burns zoom
- Background auto-cleanup every 10 minutes (30-min output TTL, 12-hour media cache TTL)
"""

from __future__ import annotations

import asyncio
import base64
import hashlib
import html
import io
import ipaddress
import json
import logging
import math
import os
import re
import shutil
import socket
import tempfile
import threading
import time
import uuid
import wave
from collections import deque
from contextlib import asynccontextmanager
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any, Deque, Dict, List, Literal, Optional, Tuple
from urllib.parse import quote, urlparse

import edge_tts
import httpx
from dotenv import load_dotenv
from duckduckgo_search import DDGS
from fastapi import FastAPI, Header, HTTPException, Request
from fastapi.middleware.cors import CORSMiddleware
from fastapi.staticfiles import StaticFiles
from google import genai
from google.genai import types
from PIL import Image
from pydantic import BaseModel, Field, field_validator

# ---------------------------------------------------------------------------
# Configuration & Environment
# ---------------------------------------------------------------------------

load_dotenv()

logging.basicConfig(
    level=os.getenv("LOG_LEVEL", "INFO").upper(),
    format="%(asctime)s | %(levelname)s | %(name)s | %(message)s",
)
logger = logging.getLogger("reelcraft.backend")

BASE_DIR = Path(__file__).resolve().parent
OUTPUTS_DIR = (BASE_DIR / os.getenv("OUTPUTS_DIR", "outputs")).resolve()
MEDIA_CACHE_DIR = (BASE_DIR / os.getenv("MEDIA_CACHE_DIR", "media_cache")).resolve()
WORKDIR_BASE = (BASE_DIR / os.getenv("WORKDIR_BASE", "tmp_jobs")).resolve()

MAX_CONCURRENT_RENDERS = max(1, int(os.getenv("MAX_CONCURRENT_RENDERS", "2")))
MAX_QUEUE_SIZE = max(5, int(os.getenv("MAX_QUEUE_SIZE", "50")))
MAX_VIDEOS_PER_HOUR = max(1, int(os.getenv("MAX_VIDEOS_PER_HOUR", "6")))
RATE_LIMIT_WINDOW_SECONDS = int(os.getenv("RATE_LIMIT_WINDOW_SECONDS", "3600"))

OUTPUT_TTL_SECONDS = int(os.getenv("OUTPUT_TTL_MINUTES", "30")) * 60
MEDIA_CACHE_TTL_SECONDS = int(os.getenv("MEDIA_CACHE_TTL_HOURS", "12")) * 3600
CLEANUP_INTERVAL_SECONDS = int(os.getenv("CLEANUP_INTERVAL_MINUTES", "10")) * 60
JOB_METADATA_TTL_SECONDS = int(os.getenv("JOB_METADATA_TTL_HOURS", "2")) * 3600
KEY_COOLDOWN_SECONDS = int(os.getenv("KEY_COOLDOWN_SECONDS", "65"))

PUBLIC_BASE_URL = os.getenv("PUBLIC_BASE_URL", "").rstrip("/")
ALLOWED_ORIGINS = [
    o.strip() for o in os.getenv("ALLOWED_ORIGINS", "*").split(",") if o.strip()
]

MAX_VIDEO_DOWNLOAD_BYTES = 30 * 1024 * 1024  # 30 MB cap per stock clip
MAX_IMAGE_DOWNLOAD_BYTES = 10 * 1024 * 1024  # 10 MB cap per fallback image
FFMPEG_TIMEOUT_SECONDS = int(os.getenv("FFMPEG_TIMEOUT_SECONDS", "120"))

VOICE_MAP: Dict[str, str] = {
    "Hindi": "hi-IN-MadhurNeural",
    "Hinglish": "hi-IN-MadhurNeural",
    "English": "en-US-AndrewMultilingualNeural",
}

# Persona-to-voice mappings for open-source GitHub studio TTS engines (`resemble-ai/chatterbox` & `hexgrad/kokoro`)
ALLOWED_STUDIO_TTS_HOSTS = frozenset({
    "resembleai-chatterbox-multilingual-tts.hf.space",
    "resembleai-chatterbox-multilingual-tts-hi.hf.space",
    "resembleai-chatterbox.hf.space",
    "hexgrad-kokoro-tts.hf.space",
})
GITHUB_CHATTERBOX_SPACES: Dict[str, List[str]] = {
    "Hindi": [
        "https://resembleai-chatterbox-multilingual-tts.hf.space",
        "https://resembleai-chatterbox-multilingual-tts-hi.hf.space",
    ],
    "Hinglish": [
        "https://resembleai-chatterbox-multilingual-tts.hf.space",
        "https://resembleai-chatterbox-multilingual-tts-hi.hf.space",
    ],
    "English": [
        "https://resembleai-chatterbox.hf.space",
        "https://resembleai-chatterbox-multilingual-tts.hf.space",
    ],
}
GITHUB_KOKORO_SPACE_URL = "https://hexgrad-kokoro-tts.hf.space"
_GRADIO_TTS_ENDPOINT_CACHE: Dict[str, Dict[str, Any]] = {}
_MAX_STUDIO_TTS_AUDIO_BYTES = 12_000_000

KOKORO_VOICE_MAP: Dict[str, Dict[str, str]] = {
    "Hindi": {
        "storyteller": "hm_omega",
        "warm_female": "hf_alpha",
        "energetic": "hm_psi",
        "cinematic_deep": "hm_omega",
        "calm_clear": "hf_beta",
    },
    "Hinglish": {
        "storyteller": "hm_omega",
        "warm_female": "hf_alpha",
        "energetic": "hm_psi",
        "cinematic_deep": "hm_omega",
        "calm_clear": "hf_beta",
    },
    "English": {
        "storyteller": "am_adam",
        "warm_female": "af_bella",
        "energetic": "am_michael",
        "cinematic_deep": "bm_george",
        "calm_clear": "af_heart",
    },
}

EDGE_PERSONA_VOICE_MAP: Dict[str, Dict[str, str]] = {
    "Hindi": {
        "storyteller": "hi-IN-MadhurNeural",
        "warm_female": "hi-IN-SwaraNeural",
        "energetic": "hi-IN-MadhurNeural",
        "cinematic_deep": "hi-IN-MadhurNeural",
        "calm_clear": "hi-IN-SwaraNeural",
    },
    "Hinglish": {
        "storyteller": "hi-IN-MadhurNeural",
        "warm_female": "hi-IN-SwaraNeural",
        "energetic": "hi-IN-MadhurNeural",
        "cinematic_deep": "hi-IN-MadhurNeural",
        "calm_clear": "hi-IN-SwaraNeural",
    },
    "English": {
        "storyteller": "en-US-AndrewMultilingualNeural",
        "warm_female": "en-US-AvaMultilingualNeural",
        "energetic": "en-US-BrianMultilingualNeural",
        "cinematic_deep": "en-US-ChristopherNeural",
        "calm_clear": "en-US-EmmaMultilingualNeural",
    },
}

KOKORO_API_URL = os.getenv("KOKORO_API_URL", "").rstrip("/")
USE_GEMINI_SCENE_IMAGES = os.getenv("USE_GEMINI_SCENE_IMAGES", "false").lower() in ("1", "true", "yes")
GEMINI_IMAGE_MODEL = os.getenv("GEMINI_IMAGE_MODEL", "gemini-2.5-flash-image")

RESOLUTION_MAP: Dict[str, Tuple[int, int]] = {
    "9:16": (720, 1280),
    "16:9": (1280, 720),
}

ORIENTATION_MAP: Dict[str, str] = {
    "9:16": "portrait",
    "16:9": "landscape",
}

DEVICE_ID_RE = re.compile(r"^[A-Za-z0-9._:-]{3,128}$")
JOB_ID_RE = re.compile(r"^[a-f0-9]{32}$")

for _d in (OUTPUTS_DIR, MEDIA_CACHE_DIR, WORKDIR_BASE):
    _d.mkdir(parents=True, exist_ok=True)


# ---------------------------------------------------------------------------
# Multi-API-Key Round-Robin + Failover Rotator
# ---------------------------------------------------------------------------


def _parse_key_list(*env_names: str) -> List[str]:
    keys: List[str] = []
    for name in env_names:
        raw = os.getenv(name, "")
        for part in raw.split(","):
            cleaned = part.strip()
            if cleaned and cleaned not in keys:
                keys.append(cleaned)
    return keys


class APIKeyRotator:
    """Thread-safe round-robin API key rotator with automatic 429/quota cooldown failover."""

    def __init__(self, provider: str, keys: List[str], default_cooldown: int = 65):
        self.provider = provider
        self._keys = list(keys)
        self._default_cooldown = default_cooldown
        self._lock = threading.Lock()
        self._cursor = 0
        self._cooldowns: Dict[str, float] = {}

    @property
    def count(self) -> int:
        return len(self._keys)

    def _masked(self, key: str) -> str:
        return f"...{key[-4:]}" if len(key) >= 4 else "****"

    def ordered_candidates(self) -> List[str]:
        """Return keys in round-robin order, prioritizing non-cooled-down keys first."""
        with self._lock:
            if not self._keys:
                return []
            now = time.monotonic()
            n = len(self._keys)
            start = self._cursor % n
            self._cursor = (self._cursor + 1) % n

            rotated = [self._keys[(start + i) % n] for i in range(n)]
            healthy = [k for k in rotated if self._cooldowns.get(k, 0.0) <= now]
            cooling = sorted(
                [k for k in rotated if self._cooldowns.get(k, 0.0) > now],
                key=lambda k: self._cooldowns[k],
            )
            return healthy + cooling

    def mark_rate_limited(self, key: str, cooldown_seconds: Optional[int] = None) -> None:
        ttl = cooldown_seconds if cooldown_seconds is not None else self._default_cooldown
        with self._lock:
            self._cooldowns[key] = time.monotonic() + ttl
        logger.warning(
            "[%s] Key %s hit rate limit/quota; cooled down for %ds.",
            self.provider,
            self._masked(key),
            ttl,
        )

    def mark_healthy(self, key: str) -> None:
        with self._lock:
            self._cooldowns.pop(key, None)


gemini_rotator = APIKeyRotator(
    provider="Gemini",
    keys=_parse_key_list("GEMINI_API_KEYS", "GEMINI_API_KEY"),
    default_cooldown=KEY_COOLDOWN_SECONDS,
)
pexels_rotator = APIKeyRotator(
    provider="Pexels",
    keys=_parse_key_list("PEXELS_API_KEYS", "PEXELS_API_KEY"),
    default_cooldown=KEY_COOLDOWN_SECONDS,
)
pixabay_rotator = APIKeyRotator(
    provider="Pixabay",
    keys=_parse_key_list("PIXABAY_API_KEYS", "PIXABAY_API_KEY"),
    default_cooldown=KEY_COOLDOWN_SECONDS,
)
unsplash_rotator = APIKeyRotator(
    provider="Unsplash",
    keys=_parse_key_list("UNSPLASH_ACCESS_KEYS", "UNSPLASH_ACCESS_KEY"),
    default_cooldown=KEY_COOLDOWN_SECONDS,
)

TENOR_API_KEY = os.getenv("TENOR_API_KEY", "").strip()
GIPHY_API_KEY = os.getenv("GIPHY_API_KEY", "").strip()
COVERR_API_KEY = os.getenv("COVERR_API_KEY", "").strip()
FREESOUND_API_KEY = os.getenv("FREESOUND_API_KEY", "").strip()
CLOUDFLARE_ACCOUNT_ID = os.getenv("CLOUDFLARE_ACCOUNT_ID", "").strip()
CLOUDFLARE_API_TOKEN = os.getenv("CLOUDFLARE_API_TOKEN", "").strip()
HUGGINGFACE_API_TOKEN = os.getenv("HUGGINGFACE_API_TOKEN", "").strip()
ENABLE_YTDLP_SLICES = os.getenv("ENABLE_YTDLP_SLICES", "true").lower() in ("1", "true", "yes")
YTDLP_BIN = shutil.which("yt-dlp") or ""


# ---------------------------------------------------------------------------
# Fair-Use Sliding-Window Per-Device Rate Limiter
# ---------------------------------------------------------------------------


class DeviceRateLimiter:
    """In-memory TTL sliding-window rate limiter keyed by X-Device-ID."""

    def __init__(self, max_requests: int, window_seconds: int):
        self.max_requests = max_requests
        self.window_seconds = window_seconds
        self._buckets: Dict[str, Deque[float]] = {}
        self._lock = asyncio.Lock()

    async def check_and_consume(self, device_id: str) -> Tuple[bool, int]:
        """Returns (allowed, retry_after_seconds)."""
        now = time.monotonic()
        cutoff = now - self.window_seconds
        async with self._lock:
            bucket = self._buckets.setdefault(device_id, deque())
            while bucket and bucket[0] <= cutoff:
                bucket.popleft()
            if len(bucket) >= self.max_requests:
                retry_after = max(1, int(math.ceil(bucket[0] + self.window_seconds - now)))
                return False, retry_after
            bucket.append(now)
            return True, 0

    async def prune_expired(self) -> int:
        now = time.monotonic()
        cutoff = now - self.window_seconds
        removed = 0
        async with self._lock:
            stale_devices: List[str] = []
            for device_id, bucket in self._buckets.items():
                while bucket and bucket[0] <= cutoff:
                    bucket.popleft()
                if not bucket:
                    stale_devices.append(device_id)
            for device_id in stale_devices:
                del self._buckets[device_id]
                removed += 1
        return removed


rate_limiter = DeviceRateLimiter(
    max_requests=MAX_VIDEOS_PER_HOUR,
    window_seconds=RATE_LIMIT_WINDOW_SECONDS,
)


# ---------------------------------------------------------------------------
# Pydantic Models (API + Structured Gemini Schema)
# ---------------------------------------------------------------------------


class GenerateRequest(BaseModel):
    mode: Literal["text_to_video", "script_to_video"] = "text_to_video"
    text: str = Field(..., min_length=2, max_length=2500)
    language: Literal["Hindi", "Hinglish", "English"] = "English"
    aspect_ratio: Literal["9:16", "16:9"] = "9:16"
    style: str = Field(default="cinematic", max_length=32)
    scene_animation: str = Field(default="zoom", max_length=32)
    caption_style: str = Field(default="pop", max_length=32)
    text_style: str = Field(default="bold", max_length=32)
    voice_persona: str = Field(default="storyteller", max_length=32)
    bgm_mood: str = Field(default="cinematic", max_length=32)
    voice_speed: float = Field(default=1.0, ge=0.75, le=1.35)
    target_scenes: int = Field(default=8, ge=3, le=12)

    @field_validator("text")
    @classmethod
    def clean_text(cls, value: str) -> str:
        cleaned = " ".join(value.strip().split())
        if len(cleaned) < 2:
            raise ValueError("Text must contain at least 2 non-whitespace characters.")
        return cleaned


class GenerateResponse(BaseModel):
    job_id: str
    queue_position: int


class StatusResponse(BaseModel):
    status: Literal["queued", "processing", "completed", "failed"]
    queue_position: int
    progress_text: str
    video_url: Optional[str] = None
    error: Optional[str] = None


GenreType = Literal["action", "cartoon", "horror", "facts", "motivational", "comedy"]
ColorGradeType = Literal["cinematic_contrast", "vibrant", "dark_cold", "warm_golden", "natural"]
TransitionType = Literal["fade", "wipeleft", "slideup", "radial", "fadeblack", "none"]
CameraMotionType = Literal["punch_zoom", "slow_zoom_in", "slow_zoom_out", "pan_right", "shake"]
VisualCategoryType = Literal["pop_culture", "stock", "ai_scene"]
CaptionAnimType = Literal["pop", "fade", "bounce"]


class CaptionTheme(BaseModel):
    primary_color: str = "&H00FFFFFF"
    highlight_color: str = "&H0000FFFF"
    outline_color: str = "&H00000000"
    font_size: int = 64
    animation: CaptionAnimType = "pop"


class EditingStyle(BaseModel):
    target_clip_duration: float = 3.0
    color_grade: ColorGradeType = "cinematic_contrast"
    transition_type: TransitionType = "fade"
    caption_theme: CaptionTheme = Field(default_factory=CaptionTheme)
    bgm_keyword: str = "cinematic background music no copyright"


class SceneScript(BaseModel):
    narration: str
    # For Hinglish reels the on-screen text stays Roman while the voice speaks Devanagari Hindi.
    # Empty for Hindi/English, where 'narration' is spoken exactly as written.
    voiceover_narration: str = ""
    visual_keyword: str
    fallback_keyword: str = ""
    visual_prompt: str = ""
    visual_type: VisualCategoryType = "stock"
    camera_motion: CameraMotionType = "slow_zoom_in"
    sfx_keyword: Optional[str] = None
    sfx_timing: Literal["start", "middle"] = "start"


class StoryScript(BaseModel):
    genre: GenreType = "facts"
    editing_style: Optional[EditingStyle] = None
    scenes: List[SceneScript]


def _default_editing_style_for_genre(genre: str) -> EditingStyle:
    presets: Dict[str, EditingStyle] = {
        "action": EditingStyle(
            target_clip_duration=2.5,
            color_grade="cinematic_contrast",
            transition_type="wipeleft",
            caption_theme=CaptionTheme(
                primary_color="&H00FFFFFF",
                highlight_color="&H0000FFFF",
                outline_color="&H00000000",
                font_size=68,
                animation="pop",
            ),
            bgm_keyword="epic superhero action rock orchestral background music no copyright",
        ),
        "cartoon": EditingStyle(
            target_clip_duration=3.8,
            color_grade="vibrant",
            transition_type="slideup",
            caption_theme=CaptionTheme(
                primary_color="&H00FFFFFF",
                highlight_color="&H0040E0FF",
                outline_color="&H00201030",
                font_size=64,
                animation="bounce",
            ),
            bgm_keyword="playful upbeat cartoon comedy background music no copyright",
        ),
        "horror": EditingStyle(
            target_clip_duration=5.0,
            color_grade="dark_cold",
            transition_type="fadeblack",
            caption_theme=CaptionTheme(
                primary_color="&H00EAEAEA",
                highlight_color="&H002020D8",
                outline_color="&H00000000",
                font_size=56,
                animation="fade",
            ),
            bgm_keyword="dark suspense horror ambient drone background music no copyright",
        ),
        "facts": EditingStyle(
            target_clip_duration=3.4,
            color_grade="natural",
            transition_type="wipeleft",
            caption_theme=CaptionTheme(
                primary_color="&H00FFFFFF",
                highlight_color="&H0088FF39",
                outline_color="&H00000000",
                font_size=60,
                animation="pop",
            ),
            bgm_keyword="modern tech lofi educational background music no copyright",
        ),
        "motivational": EditingStyle(
            target_clip_duration=4.5,
            color_grade="warm_golden",
            transition_type="fade",
            caption_theme=CaptionTheme(
                primary_color="&H00FFFFFF",
                highlight_color="&H0000D7FF",
                outline_color="&H00000000",
                font_size=62,
                animation="pop",
            ),
            bgm_keyword="emotional inspirational piano strings background music no copyright",
        ),
        "comedy": EditingStyle(
            target_clip_duration=2.1,
            color_grade="vibrant",
            transition_type="none",
            caption_theme=CaptionTheme(
                primary_color="&H00FFFFFF",
                highlight_color="&H0000E5FF",
                outline_color="&H00000000",
                font_size=70,
                animation="bounce",
            ),
            bgm_keyword="quirky funny upbeat viral beat background music no copyright",
        ),
    }
    return presets.get(genre, presets["facts"])


# ---------------------------------------------------------------------------
# Job State & Concurrency Queue Manager
# ---------------------------------------------------------------------------


@dataclass
class JobRecord:
    job_id: str
    device_id: str
    mode: Literal["text_to_video", "script_to_video"]
    text: str
    language: Literal["Hindi", "Hinglish", "English"]
    aspect_ratio: Literal["9:16", "16:9"]
    scene_animation: str = "zoom"
    caption_style: str = "pop"
    text_style: str = "bold"
    voice_persona: str = "storyteller"
    bgm_mood: str = "cinematic"
    voice_speed: float = 1.0
    target_scenes: int = 8
    status: Literal["queued", "processing", "completed", "failed"] = "queued"
    progress_text: str = "Waiting in render queue..."
    video_url: Optional[str] = None
    error: Optional[str] = None
    created_at: float = field(default_factory=time.time)
    updated_at: float = field(default_factory=time.time)


class RenderQueueManager:
    def __init__(self, max_concurrent: int, max_queue_size: int):
        self.semaphore = asyncio.Semaphore(max_concurrent)
        self.max_concurrent = max_concurrent
        self.max_queue_size = max_queue_size
        self.jobs: Dict[str, JobRecord] = {}
        self.waiting_ids: List[str] = []
        self.active_count: int = 0
        self._lock = asyncio.Lock()
        self._tasks: set[asyncio.Task] = set()

    async def enqueue(self, job: JobRecord) -> int:
        async with self._lock:
            if len(self.waiting_ids) >= self.max_queue_size:
                raise HTTPException(
                    status_code=503,
                    detail="Render queue is currently full. Please try again in a minute.",
                )
            self.jobs[job.job_id] = job
            self.waiting_ids.append(job.job_id)
            position = len(self.waiting_ids)
            job.progress_text = f"Queued at position #{position}..."
            return position

    async def mark_started(self, job_id: str) -> None:
        async with self._lock:
            if job_id in self.waiting_ids:
                self.waiting_ids.remove(job_id)
            self.active_count += 1
            job = self.jobs.get(job_id)
            if job:
                job.status = "processing"
                job.progress_text = "Starting AI story generation..."
                job.updated_at = time.time()

    async def mark_progress(self, job_id: str, text: str) -> None:
        async with self._lock:
            job = self.jobs.get(job_id)
            if job and job.status == "processing":
                job.progress_text = text
                job.updated_at = time.time()

    async def mark_completed(self, job_id: str, video_url: str) -> None:
        async with self._lock:
            self.active_count = max(0, self.active_count - 1)
            job = self.jobs.get(job_id)
            if job:
                job.status = "completed"
                job.progress_text = "Video ready!"
                job.video_url = video_url
                job.error = None
                job.updated_at = time.time()

    async def mark_failed(self, job_id: str, error_msg: str) -> None:
        async with self._lock:
            was_processing = False
            job = self.jobs.get(job_id)
            if job and job.status == "processing":
                was_processing = True
            if job_id in self.waiting_ids:
                self.waiting_ids.remove(job_id)
            if was_processing:
                self.active_count = max(0, self.active_count - 1)
            if job:
                job.status = "failed"
                job.progress_text = "Video generation failed."
                job.error = error_msg
                job.updated_at = time.time()

    async def has_queue_capacity(self) -> bool:
        async with self._lock:
            return len(self.waiting_ids) < self.max_queue_size

    async def get_status(self, job_id: str) -> Optional[StatusResponse]:
        async with self._lock:
            job = self.jobs.get(job_id)
            if not job:
                return None
            if job.status == "queued":
                try:
                    pos = self.waiting_ids.index(job_id) + 1
                except ValueError:
                    pos = 1
                progress_text = f"Queued at position #{pos} (waiting for render slot)..."
            else:
                pos = 0
                progress_text = job.progress_text
            return StatusResponse(
                status=job.status,
                queue_position=pos,
                progress_text=progress_text,
                video_url=job.video_url,
                error=job.error,
            )

    def spawn_job(self, job: JobRecord, base_url: str) -> None:
        task = asyncio.create_task(run_video_pipeline(job, base_url))
        self._tasks.add(task)
        task.add_done_callback(self._tasks.discard)

    async def prune_old_jobs(self, ttl_seconds: int) -> int:
        cutoff = time.time() - ttl_seconds
        removed = 0
        async with self._lock:
            stale = [
                jid
                for jid, job in self.jobs.items()
                if job.status in ("completed", "failed") and job.updated_at < cutoff
            ]
            for jid in stale:
                del self.jobs[jid]
                removed += 1
        return removed


queue_manager = RenderQueueManager(
    max_concurrent=MAX_CONCURRENT_RENDERS,
    max_queue_size=MAX_QUEUE_SIZE,
)

# Per-cache-key locks to prevent thundering herd duplicate downloads
_cache_locks: Dict[str, asyncio.Lock] = {}
_cache_locks_guard = asyncio.Lock()


async def _get_cache_lock(cache_stem: str) -> asyncio.Lock:
    async with _cache_locks_guard:
        lock = _cache_locks.get(cache_stem)
        if lock is None:
            lock = asyncio.Lock()
            _cache_locks[cache_stem] = lock
        return lock


# ---------------------------------------------------------------------------
# Security Helpers (Path Confinement & SSRF Protection)
# ---------------------------------------------------------------------------


def _ensure_within(base: Path, target: Path) -> Path:
    resolved_base = base.resolve()
    resolved_target = target.resolve()
    if not resolved_target.is_relative_to(resolved_base):
        raise ValueError("Resolved path escapes base directory.")
    return resolved_target


def _sanitize_cache_stem(visual_keyword: str, aspect_ratio: str) -> str:
    ar_tag = aspect_ratio.replace(":", "x")
    slug = re.sub(r"[^a-z0-9]+", "_", visual_keyword.lower()).strip("_")[:42] or "scene"
    digest = hashlib.sha256(f"{visual_keyword.lower().strip()}|{ar_tag}".encode("utf-8")).hexdigest()[:10]
    return f"{slug}_{ar_tag}_{digest}"


def _is_safe_public_url(url: str) -> bool:
    """Validate external media URL scheme and block private/loopback/link-local IPs (SSRF defense)."""
    try:
        parsed = urlparse(url)
        if parsed.scheme not in ("http", "https") or not parsed.hostname:
            return False
        hostname = parsed.hostname.lower()
        if hostname in ("localhost", "localhost.localdomain"):
            return False
        infos = socket.getaddrinfo(hostname, parsed.port or (443 if parsed.scheme == "https" else 80))
        if not infos:
            return False
        for _, _, _, _, sockaddr in infos:
            ip = ipaddress.ip_address(sockaddr[0])
            if (
                ip.is_private
                or ip.is_loopback
                or ip.is_link_local
                or ip.is_multicast
                or ip.is_reserved
                or ip.is_unspecified
            ):
                return False
        return True
    except Exception:
        return False


def _is_rate_limit_error(exc: Exception) -> bool:
    text = str(exc).lower()
    return any(
        token in text
        for token in (
            "429",
            "quota",
            "resource_exhausted",
            "resource exhausted",
            "rate limit",
            "too many requests",
            "api key expired",
            "api_key_invalid",
        )
    )


# ---------------------------------------------------------------------------
# Pipeline Stage 1: Gemini 2.5 Flash Script Expansion
# ---------------------------------------------------------------------------


def _call_gemini_sync(
    api_key: str,
    mode: Literal["text_to_video", "script_to_video"],
    text: str,
    language: str,
    aspect_ratio: str,
    target_scenes: int = 8,
) -> StoryScript:
    client = genai.Client(api_key=api_key)
    clamped_scenes = max(3, min(12, target_scenes))
    is_hinglish = language.strip().title() == "Hinglish"
    # Hinglish reels: subtitles stay Roman (that is how the audience reads them) but the voice must
    # speak real Hindi, so every scene carries a parallel Devanagari line used only for TTS.
    hinglish_voiceover_rule = (
        "HINGLISH AUDIO RULE: 'narration' is the SUBTITLE text and must stay clean Roman Hinglish "
        "(never Devanagari). For the SAME scene also fill 'voiceover_narration' with the exact "
        "word-for-word Devanagari Hindi line the narrator should speak — Roman Hindi words converted "
        "to natural Devanagari ('Raat me achanak' -> 'रात में अचानक') and everyday English loanwords "
        "written phonetically in Devanagari ('magic' -> 'मैजिक', 'video' -> 'वीडियो'). Keep proper "
        "names recognisable ('Doctor Doom' -> 'डॉक्टर डूम'). Never reorder, add or drop words. "
        "For Hindi or English leave 'voiceover_narration' as an empty string ''."
        if is_hinglish
        else "Leave 'voiceover_narration' as an empty string '' for every scene."
    )

    director_blueprint_rules = (
        "PROFESSIONAL VIDEO DIRECTOR BLUEPRINT (MANDATORY): "
        "First analyze the topic/script mood and choose the exact 'genre' from: "
        "'action', 'cartoon', 'horror', 'facts', 'motivational', 'comedy'. "
        "Set 'editing_style' to match the genre professionally: "
        "- action (superheroes/fights like Iron Man vs Doom): target_clip_duration=2.5, color_grade='cinematic_contrast', transition_type='wipeleft' or 'radial', caption animation='pop' with yellow/red highlight (&H0000FFFF), bgm_keyword='epic superhero action background music no copyright', camera_motion='punch_zoom'/'shake', sfx like 'explosion boom', 'laser blast', 'whoosh transition'. "
        "- cartoon (kids stories like Doraemon/Shinchan): target_clip_duration=4.0, color_grade='vibrant', transition_type='slideup' or 'fade', caption animation='bounce', bgm_keyword='playful upbeat cartoon background music no copyright', camera_motion='pan_right'/'punch_zoom', sfx like 'cartoon pop', 'magic sparkle', 'boing'. "
        "- horror (mystery/scary): target_clip_duration=5.0, color_grade='dark_cold', transition_type='fadeblack', caption animation='fade' with white/blood-red highlight (&H002222DC), bgm_keyword='dark eerie horror ambient drone no copyright', camera_motion='slow_zoom_in', sfx like 'heartbeat', 'eerie whoosh', 'horror sting'. "
        "- facts (tech/educational/science): target_clip_duration=3.5, color_grade='natural', transition_type='wipeleft' or 'none', caption animation='pop' with cyan/neon-green highlight (&H0088FF39), bgm_keyword='modern tech lofi background music no copyright', camera_motion='pan_right'/'slow_zoom_in', sfx like 'ui click', 'digital pop', 'whoosh transition'. "
        "- motivational (emotional/inspirational): target_clip_duration=4.5, color_grade='warm_golden', transition_type='fade', caption animation='pop' with golden highlight (&H0000D7FF), bgm_keyword='emotional cinematic piano strings background music no copyright', camera_motion='slow_zoom_out', sfx like 'cinematic riser', 'deep bass hit'. "
        "- comedy (viral/memes): target_clip_duration=2.0, color_grade='vibrant', transition_type='none', caption animation='bounce', bgm_keyword='quirky upbeat funny viral beat no copyright', camera_motion='punch_zoom'/'shake', sfx like 'vine boom', 'record scratch', 'cartoon pop'. "
        "For EACH scene also output: "
        "'visual_type' ('pop_culture' for superheroes/movies/cartoons/anime, 'stock' for real-world scenes, 'ai_scene' for imaginary crossover battles), "
        "'camera_motion' ('punch_zoom'|'slow_zoom_in'|'slow_zoom_out'|'pan_right'|'shake'), "
        "'sfx_keyword' (short sound effect cue or null — put SFX on impactful beats, not every silent word), and 'sfx_timing' ('start'|'middle'). "
    )

    if mode == "script_to_video":
        system_instruction = (
            "You are a professional AI video director and master editor. The user provides their FINAL, COMPLETE narration script. "
            "CRITICAL RULE 1: Do NOT rewrite, paraphrase, summarize, translate, add, or remove ANY words from the user's text. "
            "Preserve every single word of the user's original script verbatim in exact order across the scenes. "
            "CRITICAL RULE 2 (WORD-MATCHED VISUAL BEATS): Split the exact original text into 5 to 12 tight natural visual beats "
            "(roughly 6-14 words per beat) — ALWAYS start a new scene whenever the spoken words introduce a new object, character, place, or action! "
            "CRITICAL RULE 3 (EXACT NAMED ENTITIES): Whenever the script mentions specific characters, superheroes, movies, anime, games, celebrities, "
            "brands, or landmarks (e.g., 'Iron Man', 'Doctor Doom', 'Doraemon', 'Naruto', 'Taj Mahal'), ALWAYS keep those exact names verbatim "
            "in 'visual_keyword', 'fallback_keyword', and 'visual_prompt' — NEVER replace them with generic stock words like 'man in armor'. "
            f"{director_blueprint_rules} "
            "For each scene: "
            "1) Put the exact verbatim chunk into 'narration'. "
            "2) Provide a concrete, distinct English 'visual_keyword' (2-4 specific words literally naming what is spoken; translate Hindi/Hinglish into exact English nouns). "
            "3) Provide a 1-3 word pure-noun English 'fallback_keyword' (no adjectives). "
            "4) Provide a detailed 18-28 word English 'visual_prompt' literally depicting the spoken words (zero text/watermark). "
            f"{hinglish_voiceover_rule} "
            f"Target video aspect ratio is {aspect_ratio}. Return strict JSON matching the schema."
        )
        user_contents = (
            "Analyze the mood/genre of this script, design the full professional editing blueprint, "
            "and split this exact script into 5-12 word-matched visual beats without changing a single word:\n\n"
            f"{text}"
        )
        temperature = 0.2
        max_scenes = 12
    else:
        if language == "Hindi":
            language_rules = "Write all 'narration' lines in natural, expressive, conversational Hindi using Devanagari script."
        elif language == "Hinglish":
            language_rules = (
                "Write all 'narration' lines in natural, conversational Indian Hinglish using clean Roman English letters "
                "(e.g. 'Raat ke teen baje achanak darwaza khula', mixing everyday Hindi and English naturally — NO Devanagari script)."
            )
        else:
            language_rules = "Write all 'narration' lines in engaging, natural, cinematic English."
        system_instruction = (
            "You are an expert short-form viral video director, scriptwriter, and professional editor. "
            f"Expand the user's topic into a gripping 25-30s story matching the detected genre's pacing "
            f"(8-10 fast 2-3s scenes for action/comedy, 5-6 longer tense scenes for horror/motivational, targeting around {clamped_scenes} beats). "
            f"{language_rules} "
            f"{director_blueprint_rules} "
            "NAMED-ENTITY RULE: Whenever the topic features specific characters, superheroes, movies, cartoons, anime, games, celebrities, "
            "or landmarks (e.g., 'Iron Man', 'Doctor Doom', 'Doraemon', 'Goku'), ALWAYS keep those exact names verbatim "
            "in 'visual_keyword', 'fallback_keyword', and 'visual_prompt' — NEVER dilute them into generic stock phrases. "
            "In 'narration', output ONLY pure spoken voiceover words (no stage directions, labels, or prompt text). "
            f"{hinglish_voiceover_rule} "
            "For EVERY scene provide distinct English 'visual_keyword', 'fallback_keyword', 'visual_prompt' (zero text/watermark), "
            "'visual_type', 'camera_motion', 'sfx_keyword', and 'sfx_timing'. "
            f"Target video aspect ratio is {aspect_ratio}. Return strict JSON matching the schema."
        )
        user_contents = f"Direct and write a topic-matched professional short video blueprint about: {text}"
        temperature = 0.8
        max_scenes = min(12, max(clamped_scenes, 10))

    response = client.models.generate_content(
        model="gemini-2.5-flash",
        contents=user_contents,
        config=types.GenerateContentConfig(
            system_instruction=system_instruction,
            response_mime_type="application/json",
            response_schema=StoryScript,
            temperature=temperature,
        ),
    )

    raw_text = (response.text or "").strip()
    if not raw_text:
        raise RuntimeError("Gemini returned an empty response.")

    parsed = StoryScript.model_validate_json(raw_text)
    cleaned_scenes: List[SceneScript] = []
    for scene in parsed.scenes[:max_scenes]:
        narration = " ".join(scene.narration.strip().split())
        keyword = " ".join(scene.visual_keyword.strip().split())
        fallback_kw = " ".join((scene.fallback_keyword or "").strip().split())
        visual_prompt = " ".join((scene.visual_prompt or "").strip().split())
        sfx_kw = " ".join(scene.sfx_keyword.strip().split()) if scene.sfx_keyword else None
        if sfx_kw and sfx_kw.lower() in ("null", "none", "n/a", ""):
            sfx_kw = None
        if narration:
            voiceover = " ".join((scene.voiceover_narration or "").strip().split())
            if not (is_hinglish and _contains_devanagari(voiceover)):
                voiceover = ""
            cleaned_scenes.append(
                SceneScript(
                    narration=narration,
                    voiceover_narration=voiceover,
                    visual_keyword=keyword or fallback_kw or "cinematic night city",
                    fallback_keyword=fallback_kw,
                    visual_prompt=visual_prompt,
                    visual_type=scene.visual_type,
                    camera_motion=scene.camera_motion,
                    sfx_keyword=sfx_kw,
                    sfx_timing=scene.sfx_timing,
                )
            )
    if not cleaned_scenes:
        raise RuntimeError("Gemini produced no valid scenes.")
    style = parsed.editing_style or _default_editing_style_for_genre(parsed.genre)
    return StoryScript(genre=parsed.genre, editing_style=style, scenes=cleaned_scenes)


def _contains_devanagari(text: str) -> bool:
    return any("\u0900" <= ch <= "\u097F" for ch in text)


def _call_gemini_transliteration_sync(api_key: str, lines: List[str]) -> List[str]:
    """Second, cheap Gemini pass that only rewrites Roman Hinglish lines into Devanagari Hindi."""
    client = genai.Client(api_key=api_key)
    response = client.models.generate_content(
        model="gemini-2.5-flash",
        contents=(
            "Convert each Romanized Hinglish narration line into natural spoken Devanagari Hindi, "
            "word-for-word in the same order. Transliterate everyday English loanwords phonetically "
            "('magic' -> 'मैजिक', 'video' -> 'वीडियो'). Return ONLY pure spoken words.\n\n"
            + json.dumps({"lines": lines}, ensure_ascii=False)
        ),
        config=types.GenerateContentConfig(
            response_mime_type="application/json",
            response_schema={"type": "object", "properties": {"hindi": {"type": "array", "items": {"type": "string"}}}, "required": ["hindi"]},
            temperature=0.1,
        ),
    )
    payload = json.loads((response.text or "").strip() or "{}")
    raw_lines = payload.get("hindi") or []
    return [
        " ".join(str(item).strip().split()) if isinstance(item, str) else ""
        for item in raw_lines
    ]


async def _ensure_hinglish_voiceovers(script: StoryScript, api_key: str) -> StoryScript:
    """Every Hinglish scene needs a Devanagari line to speak; fill the gaps with one extra pass."""
    missing = [
        i for i, scene in enumerate(script.scenes)
        if not _contains_devanagari(scene.voiceover_narration)
    ]
    if not missing:
        return script
    converted = await asyncio.to_thread(_call_gemini_transliteration_sync, api_key, [script.scenes[i].narration for i in missing])
    if len(converted) != len(missing):
        logger.warning("Hinglish transliteration returned %d/%d lines; those scenes keep Roman speech", len(converted), len(missing))
        return script
    scenes = list(script.scenes)
    for pos, scene_idx in enumerate(missing):
        hindi_line = converted[pos].strip()
        if _contains_devanagari(hindi_line):
            scenes[scene_idx] = scenes[scene_idx].model_copy(update={"voiceover_narration": hindi_line})
    return script.model_copy(update={"scenes": scenes})


async def generate_story_script(
    mode: Literal["text_to_video", "script_to_video"],
    text: str,
    language: str,
    aspect_ratio: str,
    target_scenes: int = 8,
) -> StoryScript:
    candidates = gemini_rotator.ordered_candidates()
    if not candidates:
        raise RuntimeError(
            "No Gemini API keys configured. Set GEMINI_API_KEYS in your .env file."
        )

    last_error: Optional[Exception] = None
    for idx, key in enumerate(candidates):
        try:
            script = await asyncio.to_thread(
                _call_gemini_sync, key, mode, text, language, aspect_ratio, target_scenes
            )
            gemini_rotator.mark_healthy(key)
            if language.strip().title() == "Hinglish":
                script = await _ensure_hinglish_voiceovers(script, key)
            return script
        except Exception as exc:
            last_error = exc
            if _is_rate_limit_error(exc):
                gemini_rotator.mark_rate_limited(key)
                logger.warning(
                    "Gemini key #%d/%d failed with quota/rate-limit; failing over...",
                    idx + 1,
                    len(candidates),
                )
                continue
            logger.exception("Gemini key #%d/%d unexpected failure", idx + 1, len(candidates))
            gemini_rotator.mark_rate_limited(key, cooldown_seconds=20)
            continue

    raise RuntimeError(f"All Gemini API keys failed or hit quota limits: {last_error}")


# ---------------------------------------------------------------------------
# Pipeline Stage 2: Edge TTS Voiceover + WordBoundary ASS Subtitle Generation
# ---------------------------------------------------------------------------


@dataclass
class WordTiming:
    text: str
    start_sec: float
    end_sec: float


async def _probe_audio_duration(audio_path: Path) -> float:
    proc = await asyncio.create_subprocess_exec(
        "ffprobe",
        "-v",
        "error",
        "-show_entries",
        "format=duration",
        "-of",
        "default=noprint_wrappers=1:nokey=1",
        str(audio_path),
        stdout=asyncio.subprocess.PIPE,
        stderr=asyncio.subprocess.PIPE,
    )
    stdout, _ = await asyncio.wait_for(proc.communicate(), timeout=20)
    try:
        val = float(stdout.decode("utf-8", errors="ignore").strip())
        if val > 0.1:
            return val
    except ValueError:
        pass
    return 0.0


_FAST_HINDI_CLITICS = frozenset({
    "का", "की", "के", "को", "में", "ने", "से", "पर", "है", "हैं", "था", "थी", "थे",
    "भी", "तो", "ही", "या", "और", "एक", "यह", "वह", "ये", "वे", "कि", "जो", "न", "ना",
})
_FAST_ENGLISH_CLITICS = frozenset({
    "a", "an", "the", "to", "of", "in", "on", "at", "by", "is", "it", "as", "or",
    "and", "for", "but", "his", "her", "its", "our", "was", "are", "be", "he", "we", "me",
})
_DEVANAGARI_LONG_MATRAS = frozenset({"\u093E", "\u0940", "\u0942", "\u0947", "\u0948", "\u094B", "\u094C"})


def _phonetic_word_weight(token: str) -> float:
    stripped = token.strip(".,!?।;:\"'—-()")
    if not stripped:
        return 0.9
    dev_cons = sum(1 for ch in stripped if ("\u0915" <= ch <= "\u0939") or ("\u0958" <= ch <= "\u095F"))
    dev_vow = sum(1 for ch in stripped if ("\u0904" <= ch <= "\u0914") or ch in ("\u0960", "\u0961"))
    dev_long = sum(1 for ch in stripped if ch in _DEVANAGARI_LONG_MATRAS)
    dev_halant = stripped.count("\u094D")

    if dev_cons + dev_vow > 0:
        if stripped in _FAST_HINDI_CLITICS:
            base = 1.05
        else:
            effective_aksharas = max(1.0, dev_cons + dev_vow - dev_halant * 0.65)
            base = min(11.0, max(1.1, effective_aksharas * 1.15 + dev_long * 0.28))
    else:
        lower = stripped.lower()
        if lower in _FAST_ENGLISH_CLITICS:
            base = 0.95
        else:
            groups = len(re.findall(r"[aeiouy]+", lower))
            if lower.endswith("e") and not lower.endswith("le") and groups > 1:
                groups -= 1
            syllables = max(1, groups)
            latin_len = min(12, sum(1 for ch in lower if ch.isalnum()))
            base = min(11.0, max(1.15, syllables * 1.35 + latin_len * 0.18))

    pause = 0.0
    if token.endswith((".", "!", "?", "।")):
        pause = 1.6
    elif token.endswith((",", ";", ":", "—")):
        pause = 0.85
    return base + pause


def _estimate_word_timings(narration: str, duration: float) -> List[WordTiming]:
    """Phonetic Hindi Devanagari + English syllable-weighted word timing alignment."""
    raw_tokens = [tok for tok in narration.split() if tok.strip()]
    if not raw_tokens:
        return []
    weights = [_phonetic_word_weight(t) for t in raw_tokens]
    total_w = sum(weights) or 1.0
    cursor = 0.0
    timings: List[WordTiming] = []
    for tok, w in zip(raw_tokens, weights):
        seg = max(0.08, duration * (w / total_w))
        end = min(duration, cursor + seg)
        timings.append(WordTiming(text=tok, start_sec=cursor, end_sec=max(cursor + 0.06, end)))
        cursor = end
    return timings


def _is_allowed_studio_tts_url(url: str) -> bool:
    try:
        parsed = urllib.parse.urlparse(url)
        host = (parsed.hostname or "").lower()
        return parsed.scheme == "https" and host in ALLOWED_STUDIO_TTS_HOSTS and ".." not in url
    except Exception:
        return False


def _parse_gradio_tts_endpoint(info_data: Dict[str, Any]) -> Optional[Dict[str, Any]]:
    named = info_data.get("named_endpoints")
    if not isinstance(named, dict):
        return None
    best: Optional[Dict[str, Any]] = None
    best_score = -10_000
    for api_name, ep in named.items():
        if not isinstance(ep, dict):
            continue
        params_raw = ep.get("parameters") or []
        returns_raw = ep.get("returns") or []
        returns_audio = any(
            "audio" in str(r.get("component") or "").lower()
            or "filepath" in str((r.get("type") or {}).get("type") or "").lower()
            for r in returns_raw
            if isinstance(r, dict)
        )
        if not returns_audio:
            continue
        parsed_params: List[Dict[str, Any]] = []
        has_text = False
        for p in params_raw:
            if not isinstance(p, dict):
                continue
            p_name = str(p.get("parameter_name") or "").strip()
            label = str(p.get("label") or "").strip()
            comp = str(p.get("component") or "").strip()
            has_def = bool(p.get("parameter_has_default", False))
            def_val = p.get("parameter_default") if has_def else None
            enum_choices = [
                str(c).strip()
                for c in ((p.get("type") or {}).get("enum") or [])
                if str(c).strip()
            ]
            if comp.lower() == "textbox" or "text" in p_name.lower() or "text" in label.lower():
                has_text = True
            parsed_params.append({
                "name": p_name,
                "label": label,
                "component": comp,
                "has_default": has_def,
                "default": def_val,
                "choices": enum_choices,
            })
        if not has_text or not parsed_params:
            continue
        low = str(api_name).lower()
        score = 10
        if any(tok in low for tok in ("generate", "tts", "synth", "predict")):
            score += 30
        if "generate_first" in low or "generate_tts" in low:
            score += 20
        if any(tok in low for tok in ("token", "random", "sample", "load")):
            score -= 40
        if score > best_score:
            best_score = score
            best = {"api_name": str(api_name), "params": parsed_params}
    return best


def _pick_gradio_choice(choices: List[str], preferred: List[str], fallback: str) -> str:
    if not choices:
        return fallback
    for pref in preferred:
        for c in choices:
            if c.lower() == pref.lower():
                return c
    for pref in preferred:
        for c in choices:
            if pref.lower() in c.lower():
                return c
    return fallback


def _build_gradio_tts_payload(
    endpoint: Dict[str, Any],
    family: str,
    narration: str,
    language: str,
    voice_persona: str,
    voice_speed: float,
    genre: str,
) -> Dict[str, Any]:
    is_hindi = (language or "").strip().lower() in ("hindi", "hinglish")
    g = (genre or "").strip().lower()
    exaggeration = 0.72 if g in ("action", "comedy") else (0.68 if g == "cartoon" else 0.56)
    cfg_weight = 0.40 if g in ("action", "comedy") else (0.52 if g == "horror" else 0.45)
    lang_map = KOKORO_VOICE_MAP.get("Hindi" if is_hindi else "English", KOKORO_VOICE_MAP["English"])
    kokoro_voice = lang_map.get(voice_persona, next(iter(lang_map.values())))
    seed_offset = {"storyteller": 42, "warm_female": 43, "energetic": 44, "cinematic_deep": 45, "calm_clear": 46}.get(voice_persona, 42)
    assigned_text = False
    data_list: List[Any] = []
    for p in endpoint.get("params", []):
        hay = f"{p['name']} {p['label']}".lower()
        comp_low = str(p["component"]).lower()
        choices = p.get("choices") or []
        if (
            not assigned_text
            and (comp_low == "textbox" or any(k in hay for k in ("text", "prompt", "input")))
            and not any(k in hay for k in ("audio", "voice", "lang"))
        ):
            assigned_text = True
            val: Any = narration
        elif "lang" in hay:
            val = _pick_gradio_choice(
                choices,
                ["hi", "hindi", "h"] if is_hindi else ["en", "english", "a"],
                "hi" if is_hindi else "en",
            )
        elif "voice" in hay or "speaker" in hay:
            val = (
                _pick_gradio_choice(choices, [kokoro_voice], kokoro_voice)
                if family == "kokoro"
                else p.get("default")
            )
        elif "speed" in hay or "rate" in hay:
            val = round(max(0.75, min(1.35, voice_speed)), 2)
        elif "exaggerat" in hay or "emotion" in hay:
            val = exaggeration
        elif "cfg" in hay or "pace" in hay:
            val = cfg_weight
        elif "temp" in hay:
            val = 0.8
        elif "seed" in hay:
            val = seed_offset
        elif "gpu" in hay:
            val = family != "kokoro"
        elif "audio" in comp_low or "file" in comp_low or "audio" in hay:
            val = p.get("default") if p.get("has_default") else None
        elif p.get("has_default"):
            val = p.get("default")
        else:
            val = None
        data_list.append(val)
    return {"data": data_list}


def _extract_gradio_audio_url(data_json: str, base_url: str) -> Optional[str]:
    try:
        items = json.loads(data_json)
        if not isinstance(items, list):
            return None
        for item in items:
            cand = ""
            if isinstance(item, dict):
                cand = str(item.get("url") or "").strip()
                if not cand:
                    p = str(item.get("path") or "").strip()
                    if p:
                        cand = f"{base_url.rstrip('/')}/gradio_api/file={p}"
            elif isinstance(item, str):
                s = item.strip()
                if s.startswith("https://"):
                    cand = s
                elif s.startswith("/"):
                    cand = f"{base_url.rstrip('/')}/gradio_api/file={s}"
            if cand and _is_allowed_studio_tts_url(cand):
                return cand
    except Exception:
        return None
    return None


async def _try_github_gradio_studio_tts(
    client: httpx.AsyncClient,
    base_urls: List[str],
    family: str,
    narration: str,
    language: str,
    voice_persona: str,
    voice_speed: float,
    output_mp3: Path,
    genre: str = "",
) -> bool:
    """
    Zero-key studio TTS via official public Gradio 5 Spaces for open-source GitHub ElevenLabs competitors:
    - `resemble-ai/chatterbox` (Chatterbox Multilingual / Hindi / English)
    - `hexgrad/kokoro` (Kokoro-82M)
    """
    for base_url in base_urls:
        info_url = f"{base_url.rstrip('/')}/gradio_api/info"
        if not _is_allowed_studio_tts_url(info_url):
            continue
        try:
            endpoint = _GRADIO_TTS_ENDPOINT_CACHE.get(base_url)
            if endpoint is None:
                info_resp = await client.get(info_url, headers={"Accept": "application/json"}, timeout=10.0)
                if info_resp.status_code != 200:
                    continue
                endpoint = _parse_gradio_tts_endpoint(info_resp.json())
                if endpoint is None:
                    continue
                _GRADIO_TTS_ENDPOINT_CACHE[base_url] = endpoint

            api_slug = str(endpoint["api_name"]).lstrip("/")
            call_url = f"{base_url.rstrip('/')}/gradio_api/call/{api_slug}"
            if not _is_allowed_studio_tts_url(call_url):
                continue

            payload = _build_gradio_tts_payload(
                endpoint=endpoint,
                family=family,
                narration=narration,
                language=language,
                voice_persona=voice_persona,
                voice_speed=voice_speed,
                genre=genre,
            )
            post_resp = await client.post(call_url, json=payload, timeout=12.0)
            if post_resp.status_code != 200:
                continue
            event_id = str((post_resp.json() or {}).get("event_id") or "").strip()
            if not event_id:
                continue

            stream_url = f"{call_url}/{event_id}"
            if not _is_allowed_studio_tts_url(stream_url):
                continue
            audio_url: Optional[str] = None
            async with client.stream("GET", stream_url, headers={"Accept": "text/event-stream"}, timeout=26.0) as sse_resp:
                if sse_resp.status_code != 200:
                    continue
                curr_event = ""
                data_buf: List[str] = []
                async for line in sse_resp.aiter_lines():
                    if line.startswith("event:"):
                        curr_event = line[6:].strip().lower()
                        data_buf.clear()
                    elif line.startswith("data:"):
                        data_buf.append(line[5:].strip())
                    elif line == "":
                        if curr_event == "complete" and data_buf:
                            audio_url = _extract_gradio_audio_url("".join(data_buf), base_url)
                            break
                        if curr_event == "error":
                            break
                if audio_url is None and curr_event == "complete" and data_buf:
                    audio_url = _extract_gradio_audio_url("".join(data_buf), base_url)

            if not audio_url or not _is_allowed_studio_tts_url(audio_url):
                continue

            audio_resp = await client.get(audio_url, timeout=20.0)
            if audio_resp.status_code != 200 or not (1024 < len(audio_resp.content) <= _MAX_STUDIO_TTS_AUDIO_BYTES):
                continue

            tmp_in = output_mp3.with_suffix(".studio_src")
            try:
                tmp_in.write_bytes(audio_resp.content)
                await _run_ffmpeg(
                    [
                        "-i", str(tmp_in),
                        "-ar", "44100",
                        "-ac", "1",
                        "-c:a", "libmp3lame",
                        "-b:a", "192k",
                        str(output_mp3),
                    ],
                    f"encode GitHub {family} studio TTS ({output_mp3.name})",
                )
                if output_mp3.exists() and output_mp3.stat().st_size > 1024:
                    return True
            finally:
                tmp_in.unlink(missing_ok=True)
        except Exception as exc:
            logger.warning("GitHub %s studio TTS (%s) attempt failed: %s", family, base_url, exc)
    return False


async def _try_chatterbox_tts(
    client: httpx.AsyncClient,
    narration: str,
    language: str,
    voice_persona: str,
    voice_speed: float,
    output_mp3: Path,
    genre: str = "",
) -> bool:
    """Synthesize via zero-key GitHub `resemble-ai/chatterbox` (Chatterbox Multilingual / English)."""
    lang_key = "Hindi" if (language or "").strip().lower() in ("hindi", "hinglish") else "English"
    spaces = GITHUB_CHATTERBOX_SPACES.get(lang_key, GITHUB_CHATTERBOX_SPACES["English"])
    return await _try_github_gradio_studio_tts(
        client=client,
        base_urls=spaces,
        family="chatterbox",
        narration=narration,
        language=language,
        voice_persona=voice_persona,
        voice_speed=voice_speed,
        output_mp3=output_mp3,
        genre=genre,
    )


async def _try_kokoro_tts(
    client: httpx.AsyncClient,
    narration: str,
    language: str,
    voice_persona: str,
    voice_speed: float,
    output_mp3: Path,
    genre: str = "",
) -> bool:
    """Synthesize via open-source GitHub `hexgrad/kokoro` (local Kokoro-FastAPI if set, else official Kokoro Space)."""
    if KOKORO_API_URL:
        lang_key = "Hindi" if (language or "").strip().lower() in ("hindi", "hinglish") else "English"
        lang_map = KOKORO_VOICE_MAP.get(lang_key, KOKORO_VOICE_MAP["English"])
        kokoro_voice = lang_map.get(voice_persona, next(iter(lang_map.values())))
        try:
            resp = await client.post(
                f"{KOKORO_API_URL}/v1/audio/speech",
                json={
                    "model": "kokoro",
                    "input": narration,
                    "voice": kokoro_voice,
                    "response_format": "mp3",
                    "speed": round(max(0.75, min(1.35, voice_speed)), 2),
                },
                timeout=25.0,
            )
            if resp.status_code == 200 and len(resp.content) > 1024:
                output_mp3.write_bytes(resp.content)
                return True
        except Exception as exc:
            logger.warning("Local Kokoro-82M TTS attempt failed: %s", exc)

    return await _try_github_gradio_studio_tts(
        client=client,
        base_urls=[GITHUB_KOKORO_SPACE_URL],
        family="kokoro",
        narration=narration,
        language=language,
        voice_persona=voice_persona,
        voice_speed=voice_speed,
        output_mp3=output_mp3,
        genre=genre,
    )


GEMINI_TTS_MODEL = "gemini-3.1-flash-tts-preview"
GEMINI_TTS_VOICE_MAP: Dict[str, str] = {
    "storyteller": "Charon",
    "warm_female": "Aoede",
    "energetic": "Puck",
    "cinematic_deep": "Fenrir",
    "calm_clear": "Kore",
}


def _build_gemini_director_tts_prompt(
    narration: str,
    language: str,
    voice_persona: str,
    voice_speed: float,
    genre: str = "",
) -> str:
    is_hindi = (language or "").strip().lower() in ("hindi", "hinglish")
    profiles = {
        "storyteller": (
            "A seasoned Indian male cinema narrator in his 30s with warm chest resonance and authentic Mumbai storytelling cadence."
            if is_hindi
            else "A seasoned male cinema storyteller in his 30s with warm baritone resonance and captivating human inflection."
        ),
        "warm_female": (
            "An expressive, charismatic young Indian female narrator with a warm velvety voice and effortless conversational Hindi flow."
            if is_hindi
            else "An expressive, warm female narrator with a silky studio voice and natural human emotional warmth."
        ),
        "energetic": (
            "A high-energy, charismatic Indian viral-reel creator with punchy human excitement and crisp articulation."
            if is_hindi
            else "A charismatic, dynamic short-film creator with punchy human excitement and infectious momentum."
        ),
        "cinematic_deep": (
            "A deep, commanding Indian movie-trailer baritone voice actor with rich gravitas and dramatic timing."
            if is_hindi
            else "A deep, commanding Hollywood movie-trailer baritone voice actor with rich gravitas and cinematic power."
        ),
        "calm_clear": (
            "A calm, soothing Indian female documentary voice artist with crystal-clear studio diction and reassuring warmth."
            if is_hindi
            else "A calm, composed female documentary narrator with crystal-clear studio diction and human warmth."
        ),
    }
    scene_map = {
        "action": "An intense blockbuster superhero trailer booth — high stakes, gripping punch, thrilling energy.",
        "horror": "A hushed midnight suspense studio — eerie intimacy, controlled breath, tense reveals.",
        "cartoon": "A lively animated story studio — bright, expressive, playful storytelling with lively pitch bounce.",
        "motivational": "An intimate, inspiring cinema monologue recorded close to a warm condenser mic — heartfelt and resonant.",
        "comedy": "A snappy, witty creator booth — sharp comedic timing and lively conversational sparkle.",
    }
    profile = profiles.get(voice_persona, profiles["storyteller"])
    scene_desc = scene_map.get(
        (genre or "").strip().lower(),
        "A modern high-end documentary and podcast studio — close-mic intimacy, natural conversational cadence.",
    )
    if voice_speed >= 1.12:
        pace_note = "Brisk, punchy, and tightly paced with zero sluggishness."
    elif voice_speed <= 0.90:
        pace_note = "Unhurried and deliberate, letting dramatic words breathe naturally."
    else:
        pace_note = "Natural conversational cinema rhythm with organic micro-pauses on punctuation."
    accent_note = (
        "Natural, authentic Indian Hindi/Hinglish flow, never stiff robotic pronunciation."
        if is_hindi
        else "Natural, authentic contemporary English with lifelike human cadence."
    )
    return (
        "Synthesize speech for the performance defined below. Speak ONLY the exact words under TRANSCRIPT.\n\n"
        f"# AUDIO PROFILE:\n{profile}\n\n"
        f"## THE SCENE:\n{scene_desc}\n\n"
        "### DIRECTOR'S NOTES:\n"
        "Style: Authentic human voice actor, rich pitch dynamics, natural emphasis on key words, never monotone or robotic.\n"
        f"Accent: {accent_note}\n"
        f"Pacing: {pace_note}\n\n"
        f"#### TRANSCRIPT:\n{narration}"
    )


def edge_voice_for(language: str, voice_persona: str) -> str:
    """Azure neural voice name for the free Edge TTS tier (gender-locked per persona)."""
    lang_key = (language or "English").strip().title()
    if lang_key not in EDGE_PERSONA_VOICE_MAP:
        lang_key = "Hindi" if lang_key.lower().startswith("hin") else "English"
    voices = EDGE_PERSONA_VOICE_MAP[lang_key]
    persona_key = (voice_persona or "storyteller").strip().lower()
    return voices.get(persona_key, voices["storyteller"])


async def _try_edge_tts(
    narration: str,
    language: str,
    voice_persona: str,
    voice_speed: float,
    output_mp3: Path,
) -> bool:
    """
    Free Azure neural voiceover through the public Edge TTS endpoint - no API key, no quota.

    Last-resort studio tier: the self-hosted GitHub spaces (Chatterbox / Kokoro) come and go,
    and Kokoro has no Hindi lexicon at all, so without this tier a Hindi reel could fail
    outright even though a perfectly usable neural voice is available for free.
    """
    text = (narration or "").strip()
    if not text:
        return False

    voice = edge_voice_for(language, voice_persona)
    rate_pct = int(round((voice_speed - 1.0) * 100))
    rate = f"{rate_pct:+d}%" if rate_pct else "+0%"
    tmp_path = output_mp3.with_suffix(".edge.mp3")

    try:
        await edge_tts.Communicate(text, voice, rate=rate).save(str(tmp_path))
    except Exception as exc:
        logger.warning("Edge TTS failed (voice=%s): %s", voice, exc)
        tmp_path.unlink(missing_ok=True)
        return False

    if not tmp_path.exists() or tmp_path.stat().st_size < 512:
        tmp_path.unlink(missing_ok=True)
        return False

    duration = await _probe_audio_duration(tmp_path)
    if duration <= 0.1:
        logger.warning("Edge TTS produced no playable audio for '%s'", text[:48])
        tmp_path.unlink(missing_ok=True)
        return False

    tmp_path.replace(output_mp3)
    return True


async def _try_gemini_tts(
    client: httpx.AsyncClient,
    narration: str,
    language: str,
    voice_persona: str,
    voice_speed: float,
    output_mp3: Path,
    genre: str = "",
) -> bool:
    """Actor-directed Gemini 3.1 Flash TTS (`gemini-3.1-flash-tts-preview`) via REST with multi-key rotation."""
    candidates = gemini_rotator.ordered_candidates()
    if not candidates:
        return False
    voice_name = GEMINI_TTS_VOICE_MAP.get(voice_persona, "Charon")
    word_count = max(1, len(narration.split()))
    max_reasonable_sec = min(18.0, max(5.0, word_count * 0.88 + 3.2))

    for use_plain in (False, True):
        prompt_text = (
            narration
            if use_plain
            else _build_gemini_director_tts_prompt(narration, language, voice_persona, voice_speed, genre)
        )
        payload = {
            "contents": [{"parts": [{"text": prompt_text}]}],
            "generationConfig": {
                "responseModalities": ["AUDIO"],
                "temperature": 1.05,
                "speechConfig": {
                    "voiceConfig": {
                        "prebuiltVoiceConfig": {"voiceName": voice_name}
                    }
                },
            },
        }
        for key in candidates:
            url = f"https://generativelanguage.googleapis.com/v1beta/models/{GEMINI_TTS_MODEL}:generateContent"
            try:
                resp = await client.post(
                    url,
                    params={"key": key},
                    json=payload,
                    timeout=28.0,
                )
                if resp.status_code in (429, 403):
                    gemini_rotator.mark_rate_limited(key)
                    continue
                if resp.status_code != 200:
                    continue
                data = resp.json()
                pcm_chunks = bytearray()
                sample_rate = 24000
                for cand in data.get("candidates") or []:
                    for part in (cand.get("content") or {}).get("parts") or []:
                        inline = part.get("inlineData") or {}
                        b64 = inline.get("data")
                        if b64:
                            mime = str(inline.get("mimeType") or "")
                            m = re.search(r"rate=(\d+)", mime, flags=re.IGNORECASE)
                            if m:
                                sample_rate = max(8000, min(48000, int(m.group(1))))
                            pcm_chunks.extend(base64.b64decode(b64))
                if len(pcm_chunks) < 512:
                    continue
                raw_bytes = bytes(pcm_chunks)
                # Verify duration sanity so director notes never leak into spoken audio
                if raw_bytes[:4] != b"RIFF":
                    est_sec = len(raw_bytes) / float(sample_rate * 2)
                    if not use_plain and est_sec > max_reasonable_sec:
                        logger.warning("Gemini TTS clip too long (%.1fs); retrying clean transcript", est_sec)
                        break
                tmp_wav = output_mp3.with_suffix(".gemini.wav")
                try:
                    if raw_bytes[:4] == b"RIFF":
                        tmp_wav.write_bytes(raw_bytes)
                    else:
                        with wave.open(str(tmp_wav), "wb") as wf:
                            wf.setnchannels(1)
                            wf.setsampwidth(2)
                            wf.setframerate(sample_rate)
                            wf.writeframes(raw_bytes)
                    await _run_ffmpeg(
                        [
                            "-i", str(tmp_wav),
                            "-ar", "44100",
                            "-ac", "1",
                            "-c:a", "libmp3lame",
                            "-b:a", "192k",
                            str(output_mp3),
                        ],
                        f"encode Gemini TTS ({output_mp3.name})",
                    )
                    gemini_rotator.mark_healthy(key)
                    return output_mp3.exists() and output_mp3.stat().st_size > 1024
                finally:
                    tmp_wav.unlink(missing_ok=True)
            except Exception as exc:
                logger.warning("Gemini 3.1 Flash TTS attempt failed: %s", exc)
    return False


async def synthesize_scene_audio(
    narration: str,
    voice: str,
    output_mp3: Path,
    spoken_text: str = "",
    language: str = "English",
    voice_persona: str = "storyteller",
    voice_speed: float = 1.0,
    http_client: Optional[httpx.AsyncClient] = None,
    locked_engine: Optional[str] = None,
    genre: str = "",
    previous_text: str = "",
    next_text: str = "",
) -> Tuple[float, List[WordTiming]]:
    """
    Zero-key ElevenLabs-class open-source GitHub studio voice synthesis (strictly no normal/robotic TTS):
    1. GitHub `resemble-ai/chatterbox` (Chatterbox Multilingual / English)
    2. GitHub `hexgrad/kokoro` (Kokoro-82M — local KOKORO_API_URL or public Kokoro Space)
    3. Actor-directed Gemini 3.1 Flash TTS (`gemini-3.1-flash-tts-preview`) backup
    4. Free Azure neural Edge TTS, so a Hindi scene is never left without a voice
    """
    persona_key = (voice_persona or "storyteller").strip().lower()
    # 'narration' is what the viewer READS (Roman Hinglish subtitles), 'spoken_text' is what the
    # voice actually SAYS (Devanagari Hindi). Word timings always come from the on-screen text.
    spoken = (spoken_text or narration).strip()

    if http_client is not None:
        if locked_engine in (None, "chatterbox"):
            if await _try_chatterbox_tts(
                http_client, spoken, language, persona_key, voice_speed, output_mp3, genre=genre
            ):
                dur = await _probe_audio_duration(output_mp3)
                dur = dur if dur > 0.1 else max(2.2, len(narration.split()) * 0.42)
                return dur, _estimate_word_timings(narration, dur)
            if locked_engine == "chatterbox":
                raise RuntimeError("Locked Chatterbox studio TTS engine failed mid-video.")

        if locked_engine in (None, "kokoro"):
            if await _try_kokoro_tts(
                http_client, spoken, language, persona_key, voice_speed, output_mp3, genre=genre
            ):
                dur = await _probe_audio_duration(output_mp3)
                dur = dur if dur > 0.1 else max(2.2, len(narration.split()) * 0.42)
                return dur, _estimate_word_timings(narration, dur)
            if locked_engine == "kokoro":
                raise RuntimeError("Locked Kokoro studio TTS engine failed mid-video.")

        if locked_engine in (None, "gemini_tts"):
            if await _try_gemini_tts(
                http_client, spoken, language, persona_key, voice_speed, output_mp3, genre=genre
            ):
                dur = await _probe_audio_duration(output_mp3)
                dur = dur if dur > 0.1 else max(2.2, len(narration.split()) * 0.42)
                return dur, _estimate_word_timings(narration, dur)
            if locked_engine == "gemini_tts":
                raise RuntimeError("Locked Gemini 3.1 Flash TTS engine failed mid-video.")

        if locked_engine in (None, "edge"):
            if await _try_edge_tts(spoken, language, persona_key, voice_speed, output_mp3):
                dur = await _probe_audio_duration(output_mp3)
                dur = dur if dur > 0.1 else max(2.2, len(narration.split()) * 0.42)
                return dur, _estimate_word_timings(narration, dur)
            if locked_engine == "edge":
                raise RuntimeError("Locked Edge studio TTS engine failed mid-video.")

    raise RuntimeError("No studio voice engine produced audio for this scene.")


def _spoken_line(scene: SceneScript) -> str:
    """The Devanagari line to speak for a Hinglish scene, otherwise the narration itself."""
    return (scene.voiceover_narration or scene.narration).strip()


async def synthesize_scenes_with_locked_voice(
    scenes: List[SceneScript],
    voice: str,
    workdir: Path,
    language: str,
    voice_persona: str,
    voice_speed: float,
    http_client: httpx.AsyncClient,
    genre: str = "",
) -> Tuple[List[Path], List[float], List[float], List[WordTiming]]:
    """
    Synthesizes all scenes using ONE locked zero-key open-source studio voice engine (NO ElevenLabs, NO normal TTS).
    - Female personas (`warm_female`, `calm_clear`): Kokoro-82M (`hexgrad/kokoro`) -> Chatterbox -> Gemini 3.1 Flash TTS
    - Male personas (`storyteller`, `energetic`, `cinematic_deep`): Chatterbox (`resemble-ai/chatterbox`) -> Kokoro -> Gemini 3.1 Flash TTS

    Free Edge TTS is always appended last so one dead Hugging Face space cannot fail a whole reel.
    """
    persona_key = (voice_persona or "storyteller").strip().lower()
    is_female = persona_key in ("warm_female", "calm_clear")
    candidate_engines: List[str] = ["kokoro", "chatterbox"] if is_female else ["chatterbox", "kokoro"]
    if gemini_rotator.ordered_candidates():
        candidate_engines.append("gemini_tts")
    # Key-free safety net, and the only tier that reliably speaks Devanagari.
    candidate_engines.append("edge")

    last_error: Optional[Exception] = None
    for engine in candidate_engines:
        scene_audios: List[Path] = []
        scene_durations: List[float] = []
        scene_start_offsets: List[float] = []
        combined_words: List[WordTiming] = []
        cumulative_offset = 0.0
        try:
            for idx, scene in enumerate(scenes):
                mp3_path = workdir / f"scene_{idx:02d}.mp3"
                if mp3_path.exists():
                    mp3_path.unlink(missing_ok=True)
                prev_txt = _spoken_line(scenes[idx - 1]) if idx > 0 else ""
                next_txt = _spoken_line(scenes[idx + 1]) if idx + 1 < len(scenes) else ""
                dur, words = await synthesize_scene_audio(
                    scene.narration,
                    voice,
                    mp3_path,
                    spoken_text=_spoken_line(scene),
                    language=language,
                    voice_persona=voice_persona,
                    voice_speed=voice_speed,
                    http_client=http_client,
                    locked_engine=engine,
                    genre=genre,
                    previous_text=prev_txt,
                    next_text=next_txt,
                )
                scene_audios.append(mp3_path)
                scene_durations.append(dur)
                scene_start_offsets.append(cumulative_offset)
                for w in words:
                    combined_words.append(
                        WordTiming(
                            text=w.text,
                            start_sec=w.start_sec + cumulative_offset,
                            end_sec=w.end_sec + cumulative_offset,
                        )
                    )
                cumulative_offset += dur
            logger.info(
                "Locked uniform TTS engine='%s' (persona='%s', lang='%s', genre='%s') across %d scenes",
                engine,
                voice_persona,
                language,
                genre,
                len(scenes),
            )
            return scene_audios, scene_durations, scene_start_offsets, combined_words
        except Exception as exc:
            last_error = exc
            logger.warning(
                "TTS engine '%s' could not complete all scenes (%s); switching all scenes cleanly to next engine.",
                engine,
                exc,
            )

    raise RuntimeError(f"All voice synthesis engines failed: {last_error}")


def _format_ass_time(seconds: float) -> str:
    seconds = max(0.0, seconds)
    centiseconds = int(round(seconds * 100))
    hours = centiseconds // 360_000
    centiseconds %= 360_000
    minutes = centiseconds // 6_000
    centiseconds %= 6_000
    secs = centiseconds // 100
    cs = centiseconds % 100
    return f"{hours}:{minutes:02d}:{secs:02d}.{cs:02d}"


def _escape_ass_text(text: str) -> str:
    return (
        text.replace("\\", r"\\")
        .replace("{", r"\{")
        .replace("}", r"\}")
        .replace("\n", " ")
        .strip()
    )


def _is_latin_word(text: str) -> bool:
    letters = [ch for ch in text if ch.isalpha()]
    return bool(letters) and all("a" <= ch.lower() <= "z" for ch in letters)


ASS_HEX_COLOR_RE = re.compile(r"^&H[0-9A-Fa-f]{8}$")


def _sanitize_ass_color(raw: Optional[str], fallback: str) -> str:
    candidate = (raw or "").strip().rstrip("&")
    return candidate if ASS_HEX_COLOR_RE.match(candidate) else fallback


def build_ass_subtitles(
    all_words: List[WordTiming],
    width: int,
    height: int,
    output_ass: Path,
    language: str,
    caption_style: str = "pop",
    text_style: str = "bold",
    caption_theme: Optional[CaptionTheme] = None,
    genre: str = "facts",
) -> Path:
    """Create pro word-by-word animated .ass captions driven by topic-aware CaptionTheme & style."""
    style_key = (caption_style or "pop").strip().lower()
    font_key = (text_style or "bold").strip().lower()
    is_portrait = height > width
    if language == "Hindi":
        font_name = "Noto Serif Devanagari" if font_key == "serif" else "Noto Sans Devanagari"
    else:
        font_name = {
            "serif": "DejaVu Serif",
            "mono": "DejaVu Sans Mono",
        }.get(font_key, "DejaVu Sans")
    italic_flag = -1 if font_key == "dynamic" else 0

    theme_primary = _sanitize_ass_color(caption_theme.primary_color if caption_theme else None, "&H00FFFFFF")
    theme_highlight = _sanitize_ass_color(caption_theme.highlight_color if caption_theme else None, "&H0000FFFF")
    theme_outline = _sanitize_ass_color(caption_theme.outline_color if caption_theme else None, "&H00000000")
    theme_anim = (caption_theme.animation if caption_theme else "pop").strip().lower()
    theme_font_size = max(38, min(78, int(caption_theme.font_size))) if caption_theme else (60 if is_portrait else 50)
    if not is_portrait and caption_theme:
        theme_font_size = max(36, int(theme_font_size * 0.84))

    if style_key == "minimal":
        font_size = 42 if is_portrait else 36
        margin_lr = 56 if is_portrait else 96
        margin_v = 130 if is_portrait else 68
        alignment = 2
        border_style = 3
        outline = 12
        shadow = 0
        outline_color = "&H40111216"
        back_color = "&H40111216"
        bold_flag = 0
    else:
        font_size = theme_font_size if caption_theme else (
            (60 if is_portrait else 50) if style_key in ("pop", "neon", "wave") else (54 if is_portrait else 46)
        )
        if font_key == "mono":
            font_size = int(font_size * 0.9)
        margin_lr = 44 if is_portrait else 80
        margin_v = 360 if is_portrait else 120
        alignment = 2
        border_style = 3 if style_key == "typewriter" else 1
        outline = 10 if style_key == "typewriter" else (7 if genre in ("action", "comedy") else (6 if style_key in ("pop", "wave") else 4.5))
        shadow = 0 if style_key == "typewriter" else (4 if genre in ("cartoon", "comedy") else (3 if style_key in ("pop", "wave") else 1.5))
        outline_color = "&H400C1018" if style_key == "typewriter" else ("&H001F1107" if style_key == "neon" else theme_outline)
        back_color = "&H400C1018" if style_key == "typewriter" else "&H80000000"
        bold_flag = 0 if (font_key == "clean" or genre == "horror") else -1

    header = (
        "[Script Info]\n"
        "ScriptType: v4.00+\n"
        f"PlayResX: {width}\n"
        f"PlayResY: {height}\n"
        "WrapStyle: 0\n"
        "ScaledBorderAndShadow: yes\n\n"
        "[V4+ Styles]\n"
        "Format: Name, Fontname, Fontsize, PrimaryColour, SecondaryColour, OutlineColour, "
        "BackColour, Bold, Italic, Underline, StrikeOut, ScaleX, ScaleY, Spacing, Angle, "
        "BorderStyle, Outline, Shadow, Alignment, MarginL, MarginR, MarginV, Encoding\n"
        f"Style: Default,{font_name},{font_size},{theme_primary},{theme_highlight},{outline_color},"
        f"{back_color},{bold_flag},{italic_flag},0,0,100,100,0,0,{border_style},{outline},{shadow},{alignment},{margin_lr},{margin_lr},{margin_v},1\n\n"
        "[Events]\n"
        "Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text\n"
    )

    if style_key == "off" or not all_words:
        output_ass.write_text(header, encoding="utf-8")
        return output_ass

    max_words = 3 if (style_key in ("pop", "highlight", "neon", "wave") or genre in ("action", "comedy")) else 4
    uppercase_latin = style_key in ("pop", "neon") or genre in ("action", "comedy")
    events: List[str] = []
    idx = 0
    total = len(all_words)
    global_word_counter = 0

    while idx < total:
        chunk: List[WordTiming] = []
        char_budget = 0
        while idx < total and len(chunk) < max_words:
            word = all_words[idx]
            if chunk and char_budget + len(word.text) > 22 and max_words <= 3:
                break
            chunk.append(word)
            char_budget += len(word.text) + 1
            idx += 1
            if len(chunk) >= 2 and word.text.endswith((".", "!", "?", "।", ",")):
                break

        if not chunk:
            continue

        chunk_end_limit = all_words[idx].start_sec - 0.01 if idx < total else chunk[-1].end_sec

        for active_i, active_w in enumerate(chunk):
            w_start = active_w.start_sec
            if active_i + 1 < len(chunk):
                w_end = max(w_start + 0.08, chunk[active_i + 1].start_sec - 0.005)
            else:
                w_end = max(w_start + 0.14, min(active_w.end_sec, max(w_start + 0.14, chunk_end_limit)))

            entrance_tag = ""
            if active_i == 0:
                if theme_anim == "bounce":
                    entrance_tag = r"{\fad(40,0)\fscx76\fscy76\t(0,110,\fscx114\fscy114)\t(110,210,\fscx100\fscy100)}"
                elif theme_anim == "fade":
                    entrance_tag = r"{\fad(160,60)}"
                elif style_key in ("pop", "highlight", "neon"):
                    entrance_tag = r"{\fad(50,0)\fscx82\fscy82\t(0,110,\fscx108\fscy108)\t(110,200,\fscx100\fscy100)}"
                elif style_key == "classic":
                    entrance_tag = r"{\fad(60,0)\fscx90\fscy90\t(0,130,\fscx103\fscy103)\t(130,220,\fscx100\fscy100)}"
                else:
                    entrance_tag = r"{\fad(80,0)}"

            rendered_tokens: List[str] = []
            for j, token in enumerate(chunk):
                raw_txt = token.text.upper() if (uppercase_latin and _is_latin_word(token.text)) else token.text
                safe_txt = _escape_ass_text(raw_txt)
                if not safe_txt:
                    continue
                is_active = j == active_i
                is_spoken = j < active_i
                word_global_idx = global_word_counter + j

                if style_key == "pop":
                    if is_active:
                        if caption_theme:
                            accent = f"{theme_highlight}&"
                        else:
                            accent = "&H0000E6FF&" if (word_global_idx % 2 == 0) else "&H0088FF39&"
                        if theme_anim == "bounce":
                            rendered_tokens.append(
                                rf"{{\c{accent}\fscx124\fscy124\t(0,120,\fscx108\fscy108)}}{safe_txt}{{\r}}"
                            )
                        elif theme_anim == "fade":
                            rendered_tokens.append(
                                rf"{{\c{accent}\fad(90,0)\fscx105\fscy105}}{safe_txt}{{\r}}"
                            )
                        else:
                            rendered_tokens.append(
                                rf"{{\c{accent}\fscx116\fscy116\t(0,120,\fscx106\fscy106)}}{safe_txt}{{\r}}"
                            )
                    else:
                        rendered_tokens.append(safe_txt)
                elif style_key == "highlight":
                    if is_active:
                        rendered_tokens.append(
                            rf"{{\c{theme_primary}&\3c{theme_highlight}&\bord10\fscx110\fscy110}}{safe_txt}{{\r}}"
                        )
                    else:
                        rendered_tokens.append(rf"{{\alpha&H22&}}{safe_txt}{{\r}}")
                elif style_key == "neon":
                    if is_active:
                        rendered_tokens.append(
                            rf"{{\c{theme_highlight}&\3c&H00C09000&\blur5\fscx114\fscy114}}{safe_txt}{{\r}}"
                        )
                    elif is_spoken:
                        rendered_tokens.append(rf"{{\c{theme_primary}&\blur1}}{safe_txt}{{\r}}")
                    else:
                        rendered_tokens.append(rf"{{\alpha&H75&}}{safe_txt}{{\r}}")
                elif style_key == "typewriter":
                    if j > active_i:
                        continue
                    if is_active:
                        rendered_tokens.append(rf"{{\c{theme_highlight}&}}{safe_txt}|{{\r}}")
                    else:
                        rendered_tokens.append(safe_txt)
                elif style_key == "wave":
                    if is_active:
                        rendered_tokens.append(
                            rf"{{\c{theme_highlight}&\fscx114\fscy114\t(0,110,\fscx105\fscy105)}}{safe_txt}{{\r}}"
                        )
                    else:
                        rendered_tokens.append(safe_txt)
                elif style_key == "classic":
                    if is_active:
                        rendered_tokens.append(rf"{{\c{theme_highlight}&\fscx106\fscy106}}{safe_txt}{{\r}}")
                    else:
                        rendered_tokens.append(safe_txt)
                else:
                    if j <= active_i:
                        rendered_tokens.append(rf"{{\c{theme_primary}&}}{safe_txt}{{\r}}")
                    else:
                        rendered_tokens.append(rf"{{\alpha&H70&}}{safe_txt}{{\r}}")

            line_text = entrance_tag + " ".join(rendered_tokens)
            if rendered_tokens:
                events.append(
                    f"Dialogue: 0,{_format_ass_time(w_start)},{_format_ass_time(w_end)},Default,,0,0,0,,{line_text}\n"
                )

        global_word_counter += len(chunk)

    output_ass.write_text(header + "".join(events), encoding="utf-8")
    return output_ass


# ---------------------------------------------------------------------------
# Pipeline Stage 3: Smart Media Cache + Pexels Video + DuckDuckGo Image Fallback
# ---------------------------------------------------------------------------


@dataclass
class MediaAsset:
    path: Path
    kind: Literal["video", "image"]
    from_cache: bool


def _check_fresh_cache(cache_stem: str) -> Optional[MediaAsset]:
    now = time.time()
    for ext, kind in ((".mp4", "video"), (".jpg", "image")):
        candidate = _ensure_within(MEDIA_CACHE_DIR, MEDIA_CACHE_DIR / f"{cache_stem}{ext}")
        if candidate.exists():
            try:
                stat = candidate.stat()
                if stat.st_size > 4096 and (now - stat.st_mtime) < MEDIA_CACHE_TTL_SECONDS:
                    return MediaAsset(path=candidate, kind=kind, from_cache=True)
            except OSError:
                continue
    return None


def _pick_best_pexels_file(video_files: List[dict], aspect_ratio: str) -> Optional[str]:
    """Select an HD MP4 close to 720p so low-cost servers don't waste bandwidth/CPU on 4K."""
    want_portrait = aspect_ratio == "9:16"
    mp4s = [
        vf
        for vf in video_files
        if str(vf.get("file_type", "")).lower() == "video/mp4" and vf.get("link")
    ]
    if not mp4s:
        return None

    def score(vf: dict) -> Tuple[int, int]:
        w = int(vf.get("width") or 0)
        h = int(vf.get("height") or 0)
        is_portrait = h >= w
        orientation_penalty = 0 if (is_portrait == want_portrait) else 1
        target_short = 720
        short_edge = min(w, h) if w and h else 9999
        # Prefer 720p..1080p, penalize 4K or tiny clips
        size_diff = abs(short_edge - target_short)
        if short_edge > 1200:
            size_diff += 1500
        return (orientation_penalty, size_diff)

    mp4s.sort(key=score)
    return str(mp4s[0]["link"])


async def _download_stream_to_file(
    client: httpx.AsyncClient,
    url: str,
    dest_path: Path,
    max_bytes: int,
    expected_prefix: str,
    min_bytes: int = 4096,
) -> bool:
    if not _is_safe_public_url(url):
        logger.warning("Blocked unsafe media download URL: %s", url[:80])
        return False

    tmp_path = dest_path.with_suffix(dest_path.suffix + f".{uuid.uuid4().hex[:8]}.tmp")
    try:
        async with client.stream(
            "GET",
            url,
            follow_redirects=True,
            timeout=httpx.Timeout(connect=10.0, read=25.0, write=10.0, pool=10.0),
        ) as resp:
            if resp.status_code != 200:
                return False
            # Re-verify final redirected URL against SSRF rules
            if not _is_safe_public_url(str(resp.url)):
                return False
            ctype = resp.headers.get("content-type", "").lower()
            if expected_prefix and not (
                ctype.startswith(expected_prefix) or "octet-stream" in ctype
            ):
                return False

            total_bytes = 0
            with tmp_path.open("wb") as fh:
                async for chunk in resp.aiter_bytes(chunk_size=65536):
                    total_bytes += len(chunk)
                    if total_bytes > max_bytes:
                        return False
                    fh.write(chunk)

        if total_bytes < min_bytes:
            return False

        os.replace(tmp_path, dest_path)
        return True
    except Exception as exc:
        logger.debug("Download failed for %s: %s", url[:80], exc)
        return False
    finally:
        if tmp_path.exists():
            tmp_path.unlink(missing_ok=True)


BLOCKED_IMAGE_HOSTS = (
    "shutterstock.com",
    "gettyimages.com",
    "istockphoto.com",
    "alamy.com",
    "dreamstime.com",
    "123rf.com",
    "depositphotos.com",
    "vecteezy.com",
    "bigstockphoto.com",
    "canstockphoto.com",
    "pond5.com",
    "agefotostock.com",
    "plus.unsplash.com",
    "ytimg.com",
)

REJECTED_MEDIA_REGEX = re.compile(
    r"\b(diagram|chart|graph|map|logo|icon|clipart|vector|screenshot|watermarked|watermark|"
    r"meme|banner|infographic|template|mockup|wireframe|favicon|badge|avatar|thumbnail|poster)\b",
    re.IGNORECASE,
)

VISUAL_STOP_WORDS = {
    "the", "and", "for", "with", "from", "into", "over", "under", "near", "that", "this",
    "scene", "video", "photo", "image", "shot", "cinematic", "dramatic", "realistic",
    "beautiful", "moody", "ultra", "sharp", "detailed", "lighting", "camera", "close",
    "wide", "view", "background", "vertical", "portrait", "landscape", "high", "quality",
}

NASA_TRIGGER_WORDS = {
    "space", "planet", "galaxy", "nebula", "cosmos", "universe", "earth", "moon", "mars",
    "astronaut", "rocket", "launch", "orbit", "star", "stars", "solar", "eclipse", "nasa",
    "satellite", "blackhole", "asteroid", "comet", "milky", "telescope",
}

BROWSER_HEADERS = {
    "User-Agent": (
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
        "(KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
    ),
    "Accept-Language": "en-US,en;q=0.9",
}


@dataclass
class ImageCandidate:
    url: str
    title: str
    tags: List[str]
    width: int
    height: int
    source: str


def _extract_visual_tokens(text: str) -> List[str]:
    raw = re.findall(r"[a-z0-9]{3,}", (text or "").lower())
    seen: set[str] = set()
    out: List[str] = []
    for tok in raw:
        if tok not in VISUAL_STOP_WORDS and tok not in seen:
            seen.add(tok)
            out.append(tok)
    return out


def _title_fingerprint(text: str) -> str:
    tokens = _extract_visual_tokens(text)[:6]
    return " ".join(sorted(tokens))


def _is_blocked_image_url(url: str) -> bool:
    lower = (url or "").lower()
    if not lower.startswith(("http://", "https://")):
        return True
    if ".svg" in lower or ".gif" in lower:
        return True
    try:
        host = (urlparse(lower).hostname or "").lower()
    except Exception:
        return True
    return any(host == bad or host.endswith(f".{bad}") for bad in BLOCKED_IMAGE_HOSTS)


GENERIC_BROAD_WORDS = {
    "man", "men", "woman", "women", "boy", "girl", "person", "people", "guy", "face",
    "human", "body", "hand", "hands", "eye", "eyes", "head", "day", "night", "dark",
    "light", "city", "street", "road", "sky", "fire", "water", "red", "blue", "green",
    "black", "white", "gold", "golden", "glow", "glowing", "fight", "battle", "action",
    "scene", "video", "clip", "epic", "movie", "film", "cinematic", "dramatic", "suit",
    "armor", "mask", "power", "energy", "blast", "magic", "war", "hero", "villain",
    "versus", "vs", "world", "earth", "time", "life", "love", "power", "strong",
}


def _build_exact_phrases(queries: List[str]) -> List[str]:
    phrases: List[str] = []
    seen: set[str] = set()
    for q in queries:
        toks = _extract_visual_tokens(q)
        if len(toks) >= 2:
            full = " ".join(toks[:4])
            if full not in seen:
                seen.add(full)
                phrases.append(full)
            for i in range(len(toks) - 1):
                bg = f"{toks[i]} {toks[i + 1]}"
                if bg not in seen:
                    seen.add(bg)
                    phrases.append(bg)
    return phrases[:8]


def _normalize_match_blob(text_blob: str) -> str:
    return re.sub(r"[^a-z0-9]+", " ", (text_blob or "").lower()).strip()


def _passes_video_relevance_gate(
    text_blob: str,
    query_tokens: List[str],
    exact_phrases: List[str],
) -> bool:
    if not query_tokens:
        return True
    norm = f" {_normalize_match_blob(text_blob)} "
    for phrase in exact_phrases:
        if f" {phrase} " in norm or phrase.replace(" ", "") in norm.replace(" ", ""):
            return True

    matched = [tok for tok in query_tokens if f" {tok} " in norm]
    if not matched:
        return False

    specific_query_tokens = [tok for tok in query_tokens if tok not in GENERIC_BROAD_WORDS]
    specific_matched = [tok for tok in matched if tok not in GENERIC_BROAD_WORDS]
    if specific_query_tokens and not specific_matched:
        return False

    if len(query_tokens) >= 2:
        return len(matched) >= 2 and (not specific_query_tokens or len(specific_matched) >= 1)
    return True


def _score_video_relevance(
    text_blob: str,
    query_tokens: List[str],
    duration: int,
    orientation_match: bool,
    exact_phrases: Optional[List[str]] = None,
) -> int:
    norm = f" {_normalize_match_blob(text_blob)} "
    score = 0
    matched = 0
    for tok in query_tokens:
        if f" {tok} " in norm:
            matched += 1
            score += 24 if tok not in GENERIC_BROAD_WORDS else 12
    if exact_phrases:
        if any(f" {p} " in norm for p in exact_phrases):
            score += 55
    if query_tokens:
        coverage = matched / len(query_tokens)
        if coverage >= 0.75:
            score += 26
        elif coverage >= 0.50:
            score += 14
        elif matched == 0:
            score -= 60
    if duration >= 2:
        score += 8
    if orientation_match:
        score += 12
    return score


async def _fetch_pexels_video(
    client: httpx.AsyncClient,
    visual_keyword: str,
    aspect_ratio: str,
    dest_mp4: Path,
    used_urls: Optional[set] = None,
) -> bool:
    candidates = pexels_rotator.ordered_candidates()
    if not candidates:
        return False

    orientation = ORIENTATION_MAP[aspect_ratio]
    want_portrait = aspect_ratio == "9:16"
    query_tokens = _extract_visual_tokens(visual_keyword)
    exact_phrases = _build_exact_phrases([visual_keyword])
    params = {
        "query": visual_keyword,
        "orientation": orientation,
        "per_page": 15,
        "size": "medium",
    }

    for idx, key in enumerate(candidates):
        try:
            resp = await client.get(
                "https://api.pexels.com/videos/search",
                params=params,
                headers={"Authorization": key},
                timeout=12.0,
            )
            if resp.status_code in (429, 401, 403):
                pexels_rotator.mark_rate_limited(key)
                logger.warning(
                    "Pexels key #%d/%d returned HTTP %d; rotating...",
                    idx + 1,
                    len(candidates),
                    resp.status_code,
                )
                continue
            if resp.status_code != 200:
                continue

            pexels_rotator.mark_healthy(key)
            payload = resp.json()
            videos = payload.get("videos") or []

            def _pexels_blob(v: dict) -> str:
                return f"{v.get('url', '')} {(v.get('user') or {}).get('name', '')}"

            def _pexels_rank(v: dict) -> int:
                w = int(v.get("width") or 0)
                h = int(v.get("height") or 0)
                orient_ok = (h >= w) == want_portrait if (w and h) else True
                return _score_video_relevance(
                    _pexels_blob(v), query_tokens, int(v.get("duration") or 0), orient_ok, exact_phrases
                )

            videos = [
                v for v in videos
                if _passes_video_relevance_gate(_pexels_blob(v), query_tokens, exact_phrases)
            ]
            videos.sort(key=_pexels_rank, reverse=True)
            for video in videos:
                link = _pick_best_pexels_file(video.get("video_files") or [], aspect_ratio)
                if not link:
                    continue
                if used_urls is not None and link in used_urls:
                    continue
                if await _download_stream_to_file(
                    client,
                    link,
                    dest_mp4,
                    max_bytes=MAX_VIDEO_DOWNLOAD_BYTES,
                    expected_prefix="video/",
                ):
                    if used_urls is not None:
                        used_urls.add(link)
                    return True
            return False
        except Exception as exc:
            logger.warning("Pexels API error on key #%d: %s", idx + 1, exc)
            continue

    return False


def _search_ddg_images_sync(query: str, max_results: int = 16) -> List[ImageCandidate]:
    out: List[ImageCandidate] = []
    with DDGS() as ddgs:
        results = ddgs.images(
            keywords=query,
            safesearch="moderate",
            max_results=max_results,
        )
        for item in results or []:
            img_url = item.get("image") or item.get("thumbnail")
            if not isinstance(img_url, str) or _is_blocked_image_url(img_url):
                continue
            out.append(
                ImageCandidate(
                    url=img_url,
                    title=str(item.get("title") or ""),
                    tags=[],
                    width=int(item.get("width") or 0),
                    height=int(item.get("height") or 0),
                    source="ddg",
                )
            )
    return out


async def _search_bing_images_async(
    client: httpx.AsyncClient,
    query: str,
    aspect_ratio: str,
) -> List[ImageCandidate]:
    aspect_filter = "aspect-tall" if aspect_ratio == "9:16" else "aspect-wide"
    qft = f"+filterui:imagesize-large+filterui:{aspect_filter}+filterui:photo-photo"
    try:
        resp = await client.get(
            "https://www.bing.com/images/async",
            params={"q": query, "qft": qft, "first": 1, "count": 20, "mmasync": 1},
            headers=BROWSER_HEADERS,
            timeout=8.0,
        )
        if resp.status_code != 200:
            return []
        body = resp.text
        out: List[ImageCandidate] = []
        for raw_m in re.findall(r'\bm="(\{[^"]+\})"', body):
            try:
                meta = json.loads(html.unescape(raw_m))
            except Exception:
                continue
            murl = str(meta.get("murl") or "")
            if _is_blocked_image_url(murl):
                continue
            out.append(
                ImageCandidate(
                    url=murl,
                    title=str(meta.get("t") or meta.get("desc") or ""),
                    tags=[],
                    width=int(meta.get("w") or 0),
                    height=int(meta.get("h") or 0),
                    source="bing",
                )
            )
            if len(out) >= 18:
                break
        return out
    except Exception as exc:
        logger.debug("Bing image search failed for '%s': %s", query, exc)
        return []


async def _search_unsplash_images_async(
    client: httpx.AsyncClient,
    query: str,
    aspect_ratio: str,
) -> List[ImageCandidate]:
    orientation = "portrait" if aspect_ratio == "9:16" else "landscape"
    keys = unsplash_rotator.ordered_candidates()
    results = []
    try:
        if keys:
            for key in keys:
                resp = await client.get(
                    "https://api.unsplash.com/search/photos",
                    params={
                        "query": query,
                        "orientation": orientation,
                        "per_page": 15,
                        "content_filter": "high",
                    },
                    headers={"Authorization": f"Client-ID {key}", "Accept-Version": "v1"},
                    timeout=8.0,
                )
                if resp.status_code in (401, 403, 429):
                    unsplash_rotator.mark_rate_limited(key)
                    continue
                if resp.status_code == 200:
                    unsplash_rotator.mark_healthy(key)
                    results = resp.json().get("results") or []
                    break
        if not results:
            resp = await client.get(
                "https://unsplash.com/napi/search/photos",
                params={"query": query, "orientation": orientation, "per_page": 15},
                headers={**BROWSER_HEADERS, "Accept": "application/json"},
                timeout=8.0,
            )
            if resp.status_code == 200:
                results = resp.json().get("results") or []
    except Exception as exc:
        logger.debug("Unsplash image search failed for '%s': %s", query, exc)
        return []

    out: List[ImageCandidate] = []
    for item in results:
        if item.get("plus") or item.get("premium"):
            continue
        urls = item.get("urls") or {}
        img_url = str(urls.get("regular") or urls.get("full") or "")
        if _is_blocked_image_url(img_url):
            continue
        title = str(item.get("alt_description") or item.get("description") or "")
        tags = [
            str(t.get("title") or "")
            for t in (item.get("tags") or [])
            if isinstance(t, dict) and t.get("title")
        ]
        out.append(
            ImageCandidate(
                url=img_url,
                title=title,
                tags=tags,
                width=int(item.get("width") or 1080),
                height=int(item.get("height") or (1620 if orientation == "portrait" else 720)),
                source="unsplash",
            )
        )
    return out


async def _search_openverse_images_async(
    client: httpx.AsyncClient,
    query: str,
    aspect_ratio: str,
) -> List[ImageCandidate]:
    aspect = "tall" if aspect_ratio == "9:16" else "wide"
    try:
        resp = await client.get(
            "https://api.openverse.org/v1/images/",
            params={
                "q": query,
                "aspect_ratio": aspect,
                "category": "photograph",
                "mature": "false",
                "page_size": 15,
            },
            headers={"User-Agent": "BideoStudio/1.0"},
            timeout=8.0,
        )
        if resp.status_code != 200:
            return []
        out: List[ImageCandidate] = []
        for item in resp.json().get("results") or []:
            img_url = str(item.get("url") or "")
            if _is_blocked_image_url(img_url):
                continue
            tags = [
                str(t.get("name") or "")
                for t in (item.get("tags") or [])
                if isinstance(t, dict) and t.get("name")
            ]
            out.append(
                ImageCandidate(
                    url=img_url,
                    title=str(item.get("title") or ""),
                    tags=tags,
                    width=int(item.get("width") or 0),
                    height=int(item.get("height") or 0),
                    source="openverse",
                )
            )
        return out
    except Exception as exc:
        logger.debug("Openverse image search failed for '%s': %s", query, exc)
        return []


async def _search_flickr_images_async(
    client: httpx.AsyncClient,
    query: str,
) -> List[ImageCandidate]:
    tokens = _extract_visual_tokens(query)[:4]
    if not tokens:
        return []
    try:
        resp = await client.get(
            "https://www.flickr.com/services/feeds/photos_public.gne",
            params={
                "format": "json",
                "nojsoncallback": 1,
                "tagmode": "all",
                "tags": ",".join(tokens),
            },
            headers=BROWSER_HEADERS,
            timeout=7.0,
        )
        if resp.status_code != 200:
            return []
        out: List[ImageCandidate] = []
        for item in resp.json().get("items") or []:
            media = item.get("media") or {}
            m_url = str(media.get("m") or "")
            if not m_url:
                continue
            hd_url = re.sub(r"_m(\.[a-z]+)$", r"_b\1", m_url, flags=re.IGNORECASE)
            if _is_blocked_image_url(hd_url):
                continue
            raw_tags = str(item.get("tags") or "").split()
            out.append(
                ImageCandidate(
                    url=hd_url,
                    title=str(item.get("title") or ""),
                    tags=raw_tags[:12],
                    width=1024,
                    height=768,
                    source="flickr",
                )
            )
        return out
    except Exception as exc:
        logger.debug("Flickr image search failed for '%s': %s", query, exc)
        return []


async def _search_nasa_images_async(
    client: httpx.AsyncClient,
    query: str,
) -> List[ImageCandidate]:
    tokens = set(_extract_visual_tokens(query))
    if not (tokens & NASA_TRIGGER_WORDS):
        return []
    try:
        resp = await client.get(
            "https://images-api.nasa.gov/search",
            params={"q": query, "media_type": "image", "page_size": 10},
            timeout=7.0,
        )
        if resp.status_code != 200:
            return []
        items = (resp.json().get("collection") or {}).get("items") or []
        out: List[ImageCandidate] = []
        for item in items:
            data_list = item.get("data") or []
            links = item.get("links") or []
            if not data_list or not links:
                continue
            meta = data_list[0]
            href = ""
            for ln in links:
                if ln.get("rel") == "preview" and ln.get("href"):
                    href = str(ln["href"])
                    break
            if not href or _is_blocked_image_url(href):
                continue
            out.append(
                ImageCandidate(
                    url=href,
                    title=str(meta.get("title") or ""),
                    tags=[str(k) for k in (meta.get("keywords") or []) if k],
                    width=1280,
                    height=960,
                    source="nasa",
                )
            )
        return out
    except Exception as exc:
        logger.debug("NASA image search failed for '%s': %s", query, exc)
        return []


def _score_image_candidate(
    cand: ImageCandidate,
    primary_tokens: List[str],
    secondary_tokens: List[str],
    want_portrait: bool,
    exact_phrases: Optional[List[str]] = None,
) -> Optional[int]:
    if _is_blocked_image_url(cand.url):
        return None
    if (cand.width and cand.width < 450) or (cand.height and cand.height < 450):
        return None
    title_l = cand.title.lower()
    tags_l = " ".join(cand.tags).lower()
    url_l = cand.url.lower()
    combined = f"{title_l} {tags_l} {url_l}"
    if REJECTED_MEDIA_REGEX.search(combined):
        return None
    # Orientation, resolution and source quality only mean something once the picture is actually
    # about the spoken subject; without this the bonuses alone pushed unrelated stock photos past the
    # acceptance threshold, which is what "the visuals don't match" reports come from.
    if not _passes_video_relevance_gate(combined, primary_tokens, exact_phrases or []):
        return None

    score = 0
    primary_hits = 0
    for tok in primary_tokens:
        if tok in title_l:
            score += 36
            primary_hits += 1
        elif tok in tags_l:
            score += 24
            primary_hits += 1
        elif tok in url_l:
            score += 14
            primary_hits += 1

    if primary_tokens:
        coverage = primary_hits / len(primary_tokens)
        if coverage >= 0.7:
            score += 35
        elif primary_hits == 0:
            score -= 40

    secondary_bonus = 0
    for tok in secondary_tokens:
        if tok in title_l or tok in tags_l:
            secondary_bonus += 10
            if secondary_bonus >= 30:
                break
    score += secondary_bonus

    if cand.width > 0 and cand.height > 0:
        is_portrait = cand.height >= cand.width
        score += 32 if (is_portrait == want_portrait) else -26
        min_dim = min(cand.width, cand.height)
        if min_dim >= 1000:
            score += 22
        elif min_dim >= 640:
            score += 12

    source_bonus = {
        "unsplash": 18,
        "nasa": 16,
        "bing": 14,
        "ddg": 12,
        "openverse": 12,
        "flickr": 8,
    }.get(cand.source, 6)
    score += source_bonus
    return score


def _convert_image_bytes_to_jpeg(raw_bytes: bytes, dest_jpg: Path) -> bool:
    tmp_path = dest_jpg.with_suffix(f".{uuid.uuid4().hex[:8]}.tmp")
    try:
        with Image.open(io.BytesIO(raw_bytes)) as img:
            img = img.convert("RGB")
            if img.width < 400 or img.height < 400:
                return False
            # Cap oversized images so FFmpeg zoompan stays fast on low-RAM servers
            img.thumbnail((1920, 1920), Image.Resampling.LANCZOS)
            img.save(tmp_path, format="JPEG", quality=92, optimize=True)
        os.replace(tmp_path, dest_jpg)
        return True
    except Exception:
        return False
    finally:
        if tmp_path.exists():
            tmp_path.unlink(missing_ok=True)


async def _gather_multisource_candidates(
    client: httpx.AsyncClient,
    query: str,
    aspect_ratio: str,
) -> List[ImageCandidate]:
    results = await asyncio.gather(
        _search_bing_images_async(client, query, aspect_ratio),
        _search_unsplash_images_async(client, query, aspect_ratio),
        _search_openverse_images_async(client, query, aspect_ratio),
        _search_flickr_images_async(client, query),
        _search_nasa_images_async(client, query),
        asyncio.to_thread(_search_ddg_images_sync, query, 16),
        return_exceptions=True,
    )
    pooled: List[ImageCandidate] = []
    for res in results:
        if isinstance(res, list):
            pooled.extend(res)
    return pooled


async def _fetch_best_multisource_image(
    client: httpx.AsyncClient,
    queries: List[str],
    visual_prompt: str,
    aspect_ratio: str,
    dest_jpg: Path,
    used_urls: Optional[set] = None,
    used_fingerprints: Optional[set] = None,
) -> bool:
    """Pool HD candidates concurrently across Bing, Unsplash, Openverse, Flickr, NASA & DDG, then download the highest-scoring safe match."""
    clean_queries = [q.strip() for q in queries if q and q.strip()]
    if not clean_queries:
        return False

    want_portrait = aspect_ratio == "9:16"
    primary_tokens = _extract_visual_tokens(clean_queries[0])
    secondary_tokens = [
        t for t in _extract_visual_tokens(f"{' '.join(clean_queries[1:])} {visual_prompt}")
        if t not in primary_tokens
    ][:8]

    pooled = await _gather_multisource_candidates(client, clean_queries[0], aspect_ratio)
    image_exact_phrases = _build_exact_phrases(clean_queries[:2])

    def _rank_pool(items: List[ImageCandidate]) -> List[Tuple[int, ImageCandidate]]:
        seen_urls: set[str] = set()
        scored: List[Tuple[int, ImageCandidate]] = []
        for cand in items:
            if cand.url in seen_urls:
                continue
            seen_urls.add(cand.url)
            if used_urls is not None and cand.url in used_urls:
                continue
            fp = _title_fingerprint(cand.title)
            if fp and used_fingerprints is not None and fp in used_fingerprints:
                continue
            sc = _score_image_candidate(
                cand, primary_tokens, secondary_tokens, want_portrait, image_exact_phrases
            )
            if sc is not None:
                scored.append((sc, cand))
        scored.sort(key=lambda pair: pair[0], reverse=True)
        return scored

    ranked = _rank_pool(pooled)
    if (not ranked or ranked[0][0] < 48) and len(clean_queries) > 1:
        extra = await _gather_multisource_candidates(client, clean_queries[1], aspect_ratio)
        pooled.extend(extra)
        ranked = _rank_pool(pooled)

    for score, cand in ranked[:20]:
        url = cand.url
        if not _is_safe_public_url(url):
            continue
        try:
            async with client.stream(
                "GET",
                url,
                headers=BROWSER_HEADERS,
                follow_redirects=True,
                timeout=httpx.Timeout(connect=8.0, read=12.0, write=8.0, pool=8.0),
            ) as resp:
                if resp.status_code != 200:
                    continue
                if not _is_safe_public_url(str(resp.url)):
                    continue
                ctype = resp.headers.get("content-type", "").lower()
                if "image/" not in ctype and "octet-stream" not in ctype:
                    continue
                buf = bytearray()
                too_big = False
                async for chunk in resp.aiter_bytes(chunk_size=32768):
                    buf.extend(chunk)
                    if len(buf) > MAX_IMAGE_DOWNLOAD_BYTES:
                        too_big = True
                        break
                if too_big or len(buf) < 6144:
                    continue
                ok = await asyncio.to_thread(_convert_image_bytes_to_jpeg, bytes(buf), dest_jpg)
                if ok:
                    if used_urls is not None:
                        used_urls.add(url)
                    fp = _title_fingerprint(cand.title)
                    if fp and used_fingerprints is not None:
                        used_fingerprints.add(fp)
                    logger.info(
                        "Picked %s HD visual (score=%d) for '%s'",
                        cand.source,
                        score,
                        clean_queries[0],
                    )
                    return True
        except Exception:
            continue
    return False


async def _fetch_pixabay_video(
    client: httpx.AsyncClient,
    visual_keyword: str,
    aspect_ratio: str,
    dest_mp4: Path,
    used_urls: Optional[set] = None,
) -> bool:
    """MoneyPrinterTurbo-style secondary HD stock video source via Pixabay API."""
    candidates = pixabay_rotator.ordered_candidates()
    if not candidates:
        return False
    want_portrait = aspect_ratio == "9:16"
    query_tokens = _extract_visual_tokens(visual_keyword)
    for key in candidates:
        try:
            resp = await client.get(
                "https://pixabay.com/api/videos/",
                params={"key": key, "q": visual_keyword, "per_page": 15, "safesearch": "true"},
                timeout=12.0,
            )
            if resp.status_code in (429, 401, 403):
                pixabay_rotator.mark_rate_limited(key)
                continue
            if resp.status_code != 200:
                continue
            pixabay_rotator.mark_healthy(key)
            hits = resp.json().get("hits") or []

            exact_phrases = _build_exact_phrases([visual_keyword])

            def _pixabay_blob(hit: dict) -> str:
                return f"{hit.get('tags', '')} {hit.get('pageURL', '')}"

            def _pixabay_rank(hit: dict) -> int:
                vids = hit.get("videos") or {}
                chosen = vids.get("medium") or vids.get("large") or vids.get("small") or {}
                w = int(chosen.get("width") or 0)
                h = int(chosen.get("height") or 0)
                orient_ok = (h >= w) == want_portrait if (w and h) else True
                return _score_video_relevance(
                    _pixabay_blob(hit), query_tokens, int(hit.get("duration") or 0), orient_ok, exact_phrases
                )

            hits = [
                h for h in hits
                if _passes_video_relevance_gate(_pixabay_blob(h), query_tokens, exact_phrases)
            ]
            hits.sort(key=_pixabay_rank, reverse=True)
            for hit in hits:
                vids = hit.get("videos") or {}
                chosen = vids.get("medium") or vids.get("large") or vids.get("small") or {}
                link = chosen.get("url")
                if not link:
                    continue
                if used_urls is not None and link in used_urls:
                    continue
                w = int(chosen.get("width") or 0)
                h = int(chosen.get("height") or 0)
                if w and h and ((h >= w) != want_portrait) and len(hits) > 3:
                    continue
                if await _download_stream_to_file(
                    client,
                    link,
                    dest_mp4,
                    max_bytes=MAX_VIDEO_DOWNLOAD_BYTES,
                    expected_prefix="video/",
                ):
                    if used_urls is not None:
                        used_urls.add(link)
                    return True
            return False
        except Exception as exc:
            logger.warning("Pixabay API error: %s", exc)
    return False


@dataclass
class VideoCandidate:
    url: str
    title: str
    tags: List[str]
    width: int
    height: int
    duration_sec: float
    source: str
    fallback_url: str = ""


async def _search_reddit_videos_async(client: httpx.AsyncClient, query: str) -> List[VideoCandidate]:
    """Universal HD video search via Reddit v.redd.it silent DASH MP4 clips (movies, superheroes, anime, sports, science, everything)."""
    try:
        resp = await client.get(
            "https://www.reddit.com/search.json",
            params={
                "q": f"{query} site:v.redd.it",
                "sort": "relevance",
                "limit": "15",
                "include_over_18": "off",
                "raw_json": "1",
            },
            headers={"User-Agent": "BideoStudio/1.0 (universal visual matcher)"},
            timeout=8.0,
        )
        if resp.status_code != 200:
            return []
        children = ((resp.json().get("data") or {}).get("children") or [])
        out: List[VideoCandidate] = []
        seen: set[str] = set()
        for child in children:
            post = child.get("data") or {}
            if post.get("over_18"):
                continue
            media = post.get("secure_media") or post.get("media") or {}
            rv = media.get("reddit_video") or {}
            fallback_url = str(rv.get("fallback_url") or "")
            if not fallback_url.startswith("https://v.redd.it/") or fallback_url in seen:
                continue
            seen.add(fallback_url)
            dur = float(rv.get("duration") or 8.0)
            if dur < 1.5 or dur > 180.0:
                continue
            title = str(post.get("title") or "").strip()
            subreddit = str(post.get("subreddit") or "").strip()
            tags = _extract_visual_tokens(f"{title} {subreddit}")
            w = int(rv.get("width") or 720)
            h = int(rv.get("height") or 720)
            out.append(
                VideoCandidate(
                    url=fallback_url,
                    title=title,
                    tags=tags,
                    width=w,
                    height=h,
                    duration_sec=dur,
                    source="reddit_video",
                )
            )
            if len(out) >= 10:
                break
        return out
    except Exception:
        return []


POP_CULTURE_KEYWORDS = {
    "iron", "doom", "marvel", "avengers", "spiderman", "spider", "batman", "superman",
    "thor", "hulk", "thanos", "deadpool", "joker", "wolverine", "loki", "venom", "superhero",
    "superheroes", "dc", "mcu", "stark", "tony", "doraemon", "shinchan", "nobita", "ben10",
    "pokemon", "pikachu", "naruto", "sasuke", "goku", "vegeta", "gojo", "sukuna", "luffy",
    "anime", "manga", "cartoon", "cartoons", "pixar", "disney", "chhota", "bheem", "motu",
    "patlu", "oggy", "tom", "jerry", "spongebob", "mickey", "starwars", "vader", "jedi",
    "lightsaber", "harry", "potter", "hogwarts", "minecraft", "gta", "fortnite", "valorant",
    "pubg", "bgmi", "godzilla", "kong", "transformers", "optimus", "bumblebee", "demon",
    "slayer", "tanjiro", "jujutsu", "kaisen", "dbz", "dragonball", "onepiece", "bleach",
    "attack", "titan", "levi", "eren", "movie", "trailer", "villain", "repulsor", "kamehameha",
    "amv", "gameplay", "esports", "cyberpunk", "shinobi", "ninja", "samurai", "mecha",
}
ANIME_KEYWORDS = {
    "anime", "manga", "naruto", "sasuke", "goku", "vegeta", "gojo", "sukuna", "luffy",
    "onepiece", "dragonball", "dbz", "demon", "slayer", "tanjiro", "jujutsu", "kaisen",
    "bleach", "titan", "levi", "eren", "sakuga", "amv", "shonen", "shinobi", "mecha",
    "kamehameha", "pikachu", "pokemon", "doraemon", "shinchan",
}
CARTOON_KEYWORDS = {
    "doraemon", "shinchan", "nobita", "cartoon", "cartoons", "ben10", "ben", "oggy",
    "motu", "patlu", "bheem", "spongebob", "tom", "jerry", "pokemon", "pikachu", "pixar", "disney",
}
IMAGINARY_CROSSOVER_RE = re.compile(r"\b(?:vs\.?|versus|fighting|battles?|clash(?:es|ing)?|crossover)\b", re.IGNORECASE)
SAFE_DAILYMOTION_ID_RE = re.compile(r"^[A-Za-z0-9]{4,20}$")


def _classify_scene_tier(visual_keyword: str, fallback_keyword: str = "", visual_prompt: str = "") -> str:
    """3-Tier Routing Classifier: 'pop_culture', 'imaginary', or 'real_world'."""
    combined = f"{visual_keyword} {fallback_keyword} {visual_prompt}".strip()
    tokens = set(_extract_visual_tokens(combined))
    is_pop = bool(tokens & POP_CULTURE_KEYWORDS)
    is_crossover = bool(IMAGINARY_CROSSOVER_RE.search(combined))
    if is_pop:
        return "pop_culture"
    if is_crossover:
        return "imaginary"
    return "real_world"


async def _search_yarn_videos_async(client: httpx.AsyncClient, query: str) -> List[VideoCandidate]:
    """Provider #2: Yarn (getyarn.io) — Hollywood movies, Marvel/DC & cartoon direct 3-5 sec MP4 clips."""
    try:
        resp = await client.get(
            "https://getyarn.io/yarn-find",
            params={"text": query},
            headers=BROWSER_HEADERS,
            timeout=7.0,
            follow_redirects=True,
        )
        if resp.status_code != 200:
            return []
        raw_html = resp.text
        out: List[VideoCandidate] = []
        seen: set[str] = set()
        for match in re.finditer(r'/yarn-clip/([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})', raw_html, flags=re.IGNORECASE):
            cid = match.group(1)
            if cid in seen:
                continue
            seen.add(cid)
            ctx_start = max(0, match.start() - 180)
            ctx_end = min(len(raw_html), match.end() + 420)
            ctx = raw_html[ctx_start:ctx_end]
            t_match = re.search(r'(?:title|alt)=["\']([^"\']{4,140})["\']', ctx, flags=re.IGNORECASE)
            txt_match = re.search(r'class=["\'][^"\']*transcript[^"\']*["\'][^>]*>([^<]{4,140})<', ctx, flags=re.IGNORECASE)
            title = html.unescape((t_match.group(1) if t_match else (txt_match.group(1) if txt_match else ""))).strip()
            if not title:
                continue
            out.append(
                VideoCandidate(
                    url=f"https://y.yarn.co/{cid}.mp4",
                    title=title,
                    tags=_extract_visual_tokens(title),
                    width=640,
                    height=360,
                    duration_sec=4.0,
                    source="yarn",
                )
            )
            if len(out) >= 10:
                break
        return out
    except Exception:
        return []


async def _search_playphrase_videos_async(client: httpx.AsyncClient, query: str) -> List[VideoCandidate]:
    """Provider #7: PlayPhrase.me — Movie dialogue & scene 4-second direct MP4 clips."""
    try:
        resp = await client.get(
            "https://www.playphrase.me/api/v1/phrases/search",
            params={"q": query, "limit": "8", "language": "en", "platform": "desktop safari", "skip": "0"},
            headers={**BROWSER_HEADERS, "Accept": "application/json", "X-Csrf-Token": "cm9v"},
            timeout=6.0,
        )
        if resp.status_code != 200:
            return []
        phrases = resp.json().get("phrases") or []
        out: List[VideoCandidate] = []
        seen: set[str] = set()
        for item in phrases:
            mp4 = str(item.get("video-url") or "").strip()
            if not mp4.startswith("https://") or mp4 in seen:
                continue
            seen.add(mp4)
            text = str(item.get("text") or "").strip()
            vinfo = item.get("video-info") or {}
            source_name = str(vinfo.get("info") or "").strip()
            title = f"{source_name} {text}".strip()
            if not title:
                continue
            out.append(
                VideoCandidate(
                    url=mp4,
                    title=title,
                    tags=_extract_visual_tokens(title),
                    width=640,
                    height=360,
                    duration_sec=4.0,
                    source="playphrase",
                )
            )
            if len(out) >= 8:
                break
        return out
    except Exception:
        return []


async def _search_sakugabooru_videos_async(client: httpx.AsyncClient, query: str) -> List[VideoCandidate]:
    """Provider #6: Sakugabooru Public JSON API — High-FPS anime action, magic effects, explosions & character sakuga."""
    tokens = _extract_visual_tokens(query)
    if not tokens:
        return []
    # Keep to safe SFW anime posts (rating:s) and query top specific anime tag
    specific = [t for t in tokens if t not in GENERIC_BROAD_WORDS]
    tag_query = "_".join(specific[:2]) if specific else tokens[0]
    try:
        resp = await client.get(
            "https://www.sakugabooru.com/post.json",
            params={"tags": f"{tag_query} rating:s", "limit": "12"},
            headers={"User-Agent": "BideoStudio/1.0"},
            timeout=7.0,
        )
        if resp.status_code != 200:
            return []
        posts = resp.json()
        if not isinstance(posts, list):
            return []
        out: List[VideoCandidate] = []
        seen: set[str] = set()
        for post in posts:
            file_url = str(post.get("file_url") or "").strip()
            if not file_url.startswith("https://") or file_url in seen:
                continue
            lower_u = file_url.lower()
            if not (lower_u.endswith(".mp4") or lower_u.endswith(".webm")):
                continue
            if int(post.get("file_size") or 0) > MAX_VIDEO_DOWNLOAD_BYTES:
                continue
            seen.add(file_url)
            tags_str = str(post.get("tags") or "").replace("_", " ").strip()
            out.append(
                VideoCandidate(
                    url=file_url,
                    title=tags_str or tag_query.replace("_", " "),
                    tags=_extract_visual_tokens(tags_str),
                    width=int(post.get("width") or 1280),
                    height=int(post.get("height") or 720),
                    duration_sec=6.0,
                    source="sakugabooru",
                )
            )
            if len(out) >= 8:
                break
        return out
    except Exception:
        return []


def _sanitize_ytdlp_query(query: str) -> str:
    cleaned = re.sub(r"[^A-Za-z0-9\s]", " ", (query or "")).strip()
    cleaned = re.sub(r"\s+", " ", cleaned).lstrip("-")
    return cleaned[:80]


async def _run_ytdlp_slice(
    target_spec: str,
    dest_mp4: Path,
    aspect_ratio: str,
    timeout_sec: float = 22.0,
) -> bool:
    """Safely download a compact 6-second HD video slice via yt-dlp without shell invocation."""
    if not ENABLE_YTDLP_SLICES or not YTDLP_BIN or not target_spec:
        return False
    safe_dest = _ensure_within(MEDIA_CACHE_DIR, dest_mp4)
    tmp_path = _ensure_within(MEDIA_CACHE_DIR, safe_dest.with_suffix(".ytdlp.mp4"))
    if tmp_path.exists():
        tmp_path.unlink(missing_ok=True)
    # Prefer <=720p H.264 MP4 for fast slicing & Android/FFmpeg compatibility
    fmt = (
        "bestvideo[ext=mp4][height<=720][vcodec^=avc1]/best[ext=mp4][height<=720]/best[ext=mp4]/best"
    )
    args = [
        YTDLP_BIN,
        "--no-playlist",
        "--no-warnings",
        "--quiet",
        "--socket-timeout", "10",
        "--max-filesize", "12M",
        "--match-filter", "duration >= 4 & duration <= 900 & !is_live",
        "--download-sections", "*0:06-0:13",
        "--force-keyframes-at-cuts",
        "-f", fmt,
        "--merge-output-format", "mp4",
        "-o", str(tmp_path),
        "--",
        target_spec,
    ]
    proc = None
    try:
        proc = await asyncio.create_subprocess_exec(
            *args,
            stdout=asyncio.subprocess.PIPE,
            stderr=asyncio.subprocess.PIPE,
        )
        await asyncio.wait_for(proc.communicate(), timeout=timeout_sec)
        if proc.returncode == 0 and tmp_path.exists() and tmp_path.stat().st_size > 24_000:
            tmp_path.replace(safe_dest)
            return True
    except asyncio.TimeoutError:
        if proc is not None:
            try:
                proc.kill()
                await proc.wait()
            except Exception:
                pass
    except Exception as exc:
        logger.debug("yt-dlp slice failed for '%s': %s", target_spec, exc)
    finally:
        tmp_path.unlink(missing_ok=True)
    return False


async def _fetch_ytdlp_popculture_clip(
    client: httpx.AsyncClient,
    query: str,
    aspect_ratio: str,
    dest_mp4: Path,
) -> Optional[str]:
    """Providers #1 (YouTube), #3 (Dailymotion), #9 (Bilibili), #10 (Shorts 9:16) via safe 6-sec yt-dlp slicing."""
    if not ENABLE_YTDLP_SLICES or not YTDLP_BIN:
        return None
    safe_q = _sanitize_ytdlp_query(query)
    if not safe_q:
        return None
    tokens = set(_extract_visual_tokens(safe_q))
    is_cartoon = bool(tokens & CARTOON_KEYWORDS)
    is_anime = bool(tokens & ANIME_KEYWORDS)
    want_portrait = aspect_ratio == "9:16"

    # Provider #3: Dailymotion API -> yt-dlp 6-sec slice (ideal for Doraemon, Shinchan, cartoons & anime)
    if is_cartoon or is_anime:
        try:
            dm_resp = await client.get(
                "https://api.dailymotion.com/videos",
                params={"search": safe_q, "fields": "id,title,duration", "limit": "5"},
                headers={"User-Agent": "BideoStudio/1.0"},
                timeout=6.0,
            )
            if dm_resp.status_code == 200:
                for item in dm_resp.json().get("list") or []:
                    vid = str(item.get("id") or "").strip()
                    title = str(item.get("title") or "")
                    if not SAFE_DAILYMOTION_ID_RE.match(vid):
                        continue
                    if not _passes_video_relevance_gate(title, _extract_visual_tokens(safe_q), _build_exact_phrases([safe_q])):
                        continue
                    if await _run_ytdlp_slice(f"https://www.dailymotion.com/video/{vid}", dest_mp4, aspect_ratio):
                        return "dailymotion_ytdlp"
        except Exception:
            pass

    # Provider #10 (Vertical 9:16 Shorts edits) + Provider #1 (YouTube HD 6-sec slices)
    search_targets: List[Tuple[str, str]] = []
    if want_portrait:
        search_targets.append(("youtube_shorts_ytdlp", f"ytsearch2:{safe_q} edit shorts"))
    search_targets.append(("youtube_ytdlp", f"ytsearch2:{safe_q} scene clip"))
    # Provider #9: Bilibili for anime & gaming montages
    if is_anime:
        search_targets.append(("bilibili_ytdlp", f"bilisearch1:{safe_q}"))

    for source_label, spec in search_targets:
        if await _run_ytdlp_slice(spec, dest_mp4, aspect_ratio):
            return source_label
    return None


async def _search_tenor_mp4_async(client: httpx.AsyncClient, query: str) -> List[VideoCandidate]:
    """Provider #4: Tenor API (Google v2 when TENOR_API_KEY set, plus zero-key HTML MP4 fallback)."""
    if TENOR_API_KEY:
        try:
            resp = await client.get(
                "https://tenor.googleapis.com/v2/search",
                params={
                    "q": query,
                    "key": TENOR_API_KEY,
                    "client_key": "bideo_studio",
                    "limit": "12",
                    "media_filter": "mp4",
                    "contentfilter": "medium",
                },
                timeout=7.0,
            )
            if resp.status_code == 200:
                out_api: List[VideoCandidate] = []
                for item in resp.json().get("results") or []:
                    mf = (item.get("media_formats") or {}).get("mp4") or {}
                    mp4 = str(mf.get("url") or "")
                    if not mp4.startswith("https://"):
                        continue
                    dims = mf.get("dims") or [640, 480]
                    title = str(item.get("content_description") or item.get("title") or "").strip()
                    tags = [str(t) for t in (item.get("tags") or []) if t]
                    out_api.append(
                        VideoCandidate(
                            url=mp4,
                            title=title,
                            tags=tags + _extract_visual_tokens(title),
                            width=int(dims[0]) if len(dims) >= 2 else 640,
                            height=int(dims[1]) if len(dims) >= 2 else 480,
                            duration_sec=float(mf.get("duration") or 4.0),
                            source="tenor_mp4",
                        )
                    )
                if out_api:
                    return out_api
        except Exception:
            pass

    slug = "-".join(_extract_visual_tokens(query)[:5])
    if not slug:
        return []
    try:
        resp = await client.get(
            f"https://tenor.com/search/{slug}-gifs",
            headers=BROWSER_HEADERS,
            timeout=7.0,
            follow_redirects=True,
        )
        if resp.status_code != 200:
            return []
        raw_html = resp.text
        out: List[VideoCandidate] = []
        seen: set[str] = set()
        for match in re.finditer(r"https://media\.tenor\.com/[^\"'\s<>\\]+\.mp4", raw_html, flags=re.IGNORECASE):
            mp4 = match.group(0).replace("\\u002F", "/")
            if mp4 in seen or "tiny" in mp4.lower():
                continue
            seen.add(mp4)
            ctx_start = max(0, match.start() - 350)
            ctx_end = min(len(raw_html), match.end() + 250)
            ctx = raw_html[ctx_start:ctx_end]
            label_match = re.search(r'(?:alt|title|content_description)["\']?\s*[:=]\s*["\']([^"\']{4,120})["\']', ctx, flags=re.IGNORECASE)
            slug_name = mp4.rstrip("/").split("/")[-1].replace(".mp4", "").replace("-", " ").replace("_", " ")
            title = html.unescape(label_match.group(1)).strip() if label_match else slug_name
            out.append(
                VideoCandidate(
                    url=mp4,
                    title=title,
                    tags=_extract_visual_tokens(f"{title} {slug_name}"),
                    width=640,
                    height=480,
                    duration_sec=4.0,
                    source="tenor_mp4",
                )
            )
            if len(out) >= 10:
                break
        return out
    except Exception:
        return []


async def _search_giphy_mp4_async(client: httpx.AsyncClient, query: str) -> List[VideoCandidate]:
    """Provider #5: GIPHY API (v1 when GIPHY_API_KEY set, plus zero-key HTML MP4 fallback)."""
    if GIPHY_API_KEY:
        try:
            resp = await client.get(
                "https://api.giphy.com/v1/gifs/search",
                params={"api_key": GIPHY_API_KEY, "q": query, "limit": "12", "rating": "pg-13", "lang": "en"},
                timeout=7.0,
            )
            if resp.status_code == 200:
                out_api: List[VideoCandidate] = []
                for item in resp.json().get("data") or []:
                    orig = (item.get("images") or {}).get("original_mp4") or (item.get("images") or {}).get("original") or {}
                    mp4 = str(orig.get("mp4") or "")
                    if not mp4.startswith("https://"):
                        continue
                    title = str(item.get("title") or "").strip()
                    out_api.append(
                        VideoCandidate(
                            url=mp4,
                            title=title,
                            tags=_extract_visual_tokens(title),
                            width=int(orig.get("width") or 640),
                            height=int(orig.get("height") or 480),
                            duration_sec=4.0,
                            source="giphy_mp4",
                        )
                    )
                if out_api:
                    return out_api
        except Exception:
            pass

    slug = "-".join(_extract_visual_tokens(query)[:5])
    if not slug:
        return []
    try:
        resp = await client.get(
            f"https://giphy.com/search/{slug}",
            headers=BROWSER_HEADERS,
            timeout=7.0,
            follow_redirects=True,
        )
        if resp.status_code != 200:
            return []
        raw_html = resp.text
        out: List[VideoCandidate] = []
        seen: set[str] = set()
        for match in re.finditer(
            r"https://media\d?\.giphy\.com/media/([A-Za-z0-9]+)/giphy(?:_s)?\.(?:mp4|gif|webp)",
            raw_html,
            flags=re.IGNORECASE,
        ):
            gid = match.group(1)
            mp4 = f"https://media.giphy.com/media/{gid}/giphy.mp4"
            if mp4 in seen:
                continue
            seen.add(mp4)
            ctx_start = max(0, match.start() - 300)
            ctx_end = min(len(raw_html), match.end() + 260)
            ctx = raw_html[ctx_start:ctx_end]
            title_match = re.search(r'"title"\s*:\s*"([^"]{3,120})"', ctx)
            title = html.unescape(title_match.group(1)).strip() if title_match else ""
            if not title:
                continue
            out.append(
                VideoCandidate(
                    url=mp4,
                    title=title,
                    tags=_extract_visual_tokens(title),
                    width=640,
                    height=480,
                    duration_sec=4.0,
                    source="giphy_mp4",
                )
            )
            if len(out) >= 10:
                break
        return out
    except Exception:
        return []


async def _search_bing_motion_videos_async(client: httpx.AsyncClient, query: str) -> List[VideoCandidate]:
    """Universal web video smart motion previews via Bing Videos (covers literally any movie/character/topic)."""
    try:
        resp = await client.get(
            "https://www.bing.com/videos/asyncv2",
            params={"q": query, "async": "content", "first": "1", "count": "16"},
            headers=BROWSER_HEADERS,
            timeout=7.0,
            follow_redirects=True,
        )
        if resp.status_code != 200:
            return []
        raw_html = resp.text
        out: List[VideoCandidate] = []
        seen: set[str] = set()
        for match in re.finditer(r"https://[^\"'\s<>\\]+\.mp4(?:\?[^\"'\s<>\\]*)?", raw_html, flags=re.IGNORECASE):
            mp4 = html.unescape(match.group(0)).replace("\\/", "/")
            if mp4 in seen:
                continue
            seen.add(mp4)
            ctx_start = max(0, match.start() - 400)
            ctx_end = min(len(raw_html), match.end() + 300)
            ctx = raw_html[ctx_start:ctx_end]
            t_match = re.search(r'(?:aria-label|title|alt)=["\']([^"\']{4,140})["\']', ctx, flags=re.IGNORECASE)
            title = html.unescape(t_match.group(1)).strip() if t_match else ""
            if not title:
                continue
            out.append(
                VideoCandidate(
                    url=mp4,
                    title=title,
                    tags=_extract_visual_tokens(title),
                    width=640,
                    height=360,
                    duration_sec=5.0,
                    source="bing_motion",
                )
            )
            if len(out) >= 10:
                break
        return out
    except Exception:
        return []


async def _search_archive_videos_async(client: httpx.AsyncClient, query: str) -> List[VideoCandidate]:
    """Internet Archive compact public-domain & pop-culture H.264 MP4 clips (<= 12 MB)."""
    try:
        resp = await client.get(
            "https://archive.org/advancedsearch.php",
            params={
                "q": f"{query} AND mediatype:movies",
                "fl[]": ["identifier", "title", "subject"],
                "rows": "6",
                "output": "json",
            },
            headers={"User-Agent": "BideoStudio/1.0"},
            timeout=7.0,
        )
        if resp.status_code != 200:
            return []
        docs = ((resp.json().get("response") or {}).get("docs") or [])
        out: List[VideoCandidate] = []
        for doc in docs[:3]:
            ident = str(doc.get("identifier") or "").strip()
            title = str(doc.get("title") or ident).strip()
            if not ident:
                continue
            try:
                m_resp = await client.get(f"https://archive.org/metadata/{ident}/files", timeout=6.0)
                if m_resp.status_code != 200:
                    continue
                files = m_resp.json().get("result") or []
                best_file = None
                for f in files:
                    name = str(f.get("name") or "")
                    size = int(f.get("size") or 0)
                    if name.lower().endswith(".mp4") and 120_000 <= size <= 12_000_000:
                        best_file = name
                        break
                if best_file:
                    subj = doc.get("subject")
                    tags = [str(s) for s in subj] if isinstance(subj, list) else ([str(subj)] if subj else [])
                    out.append(
                        VideoCandidate(
                            url=f"https://archive.org/download/{ident}/{best_file}",
                            title=title,
                            tags=tags + _extract_visual_tokens(title),
                            width=854,
                            height=480,
                            duration_sec=10.0,
                            source="archive_video",
                        )
                    )
            except Exception:
                continue
        return out
    except Exception:
        return []


async def _search_mixkit_videos_async(client: httpx.AsyncClient, query: str) -> List[VideoCandidate]:
    tokens = _extract_visual_tokens(query)
    if not tokens:
        return []
    # Strictly use the full multi-word slug; NEVER split into single-word slugs like "iron" or "man".
    slug = "-".join(tokens[:4])
    out: List[VideoCandidate] = []
    seen: set[str] = set()
    for page_url in (
        f"https://mixkit.co/free-stock-video/{slug}/",
        f"https://mixkit.co/free-stock-video/tag/{slug}/",
    ):
        try:
            resp = await client.get(page_url, headers=BROWSER_HEADERS, timeout=7.0, follow_redirects=True)
            if resp.status_code != 200:
                continue
            raw_html = resp.text
            for match in re.finditer(
                r"https://assets\.mixkit\.co/(?:videos|active_storage)[^\"'\s<>\\]+\.mp4",
                raw_html,
                flags=re.IGNORECASE,
            ):
                mp4 = match.group(0)
                if mp4 in seen:
                    continue
                seen.add(mp4)
                ctx_start = max(0, match.start() - 320)
                ctx_end = min(len(raw_html), match.end() + 220)
                ctx = raw_html[ctx_start:ctx_end]
                label_match = re.search(r'(?:aria-label|alt|title)=["\']([^"\']{4,120})["\']', ctx, flags=re.IGNORECASE)
                title = html.unescape(label_match.group(1)).strip() if label_match else ""
                if not title:
                    continue
                upgraded = re.sub(r"-360\.mp4$", "-720.mp4", mp4, flags=re.IGNORECASE)
                out.append(
                    VideoCandidate(
                        url=upgraded,
                        fallback_url=mp4 if upgraded != mp4 else "",
                        title=title,
                        tags=_extract_visual_tokens(title),
                        width=1280 if "-720.mp4" in upgraded.lower() else 640,
                        height=720 if "-720.mp4" in upgraded.lower() else 360,
                        duration_sec=8.0,
                        source="mixkit",
                    )
                )
                if len(out) >= 10:
                    return out
        except Exception:
            continue
    return out


async def _search_wikimedia_videos_async(client: httpx.AsyncClient, query: str) -> List[VideoCandidate]:
    try:
        resp = await client.get(
            "https://commons.wikimedia.org/w/api.php",
            params={
                "action": "query",
                "generator": "search",
                "gsrsearch": f"{query} filetype:video",
                "gsrnamespace": "6",
                "gsrlimit": "10",
                "prop": "videoinfo",
                "viprop": "derivatives|url|size|mime",
                "format": "json",
            },
            headers={"User-Agent": "BideoStudio/1.0"},
            timeout=8.0,
        )
        if resp.status_code != 200:
            return []
        pages = (resp.json().get("query") or {}).get("pages") or {}
        out: List[VideoCandidate] = []
        for page in pages.values():
            title = re.sub(r"^File:|\.[a-z0-9]{2,5}$", "", str(page.get("title") or ""), flags=re.IGNORECASE).replace("_", " ").strip()
            infos = page.get("videoinfo") or []
            if not infos:
                continue
            info = infos[0]
            dur = float(info.get("duration") or 8.0)
            if 0 < dur < 1.5:
                continue
            chosen_url, cw, ch, best_rank = "", 0, 0, -1
            for d in info.get("derivatives") or []:
                src = str(d.get("src") or "")
                dtype = str(d.get("type") or "").lower()
                if not src.startswith("https://") or ("webm" not in dtype and "mp4" not in dtype):
                    continue
                w, h = int(d.get("width") or 0), int(d.get("height") or 0)
                if max(w, h) < 320:
                    continue
                rank = 100 if ("mp4" in dtype and 480 <= max(w, h) <= 1280) else (85 if 480 <= max(w, h) <= 1080 else 50)
                if rank > best_rank:
                    best_rank, chosen_url, cw, ch = rank, src, w, h
            if chosen_url:
                out.append(
                    VideoCandidate(
                        url=chosen_url,
                        title=title,
                        tags=_extract_visual_tokens(title),
                        width=cw,
                        height=ch,
                        duration_sec=dur,
                        source="wikimedia_video",
                    )
                )
        return out
    except Exception:
        return []


async def _search_nasa_videos_async(client: httpx.AsyncClient, query: str) -> List[VideoCandidate]:
    tokens = set(_extract_visual_tokens(query))
    if not (tokens & (NASA_TRIGGER_WORDS | {"sky", "night", "ocean", "earth", "storm", "fire", "cloud", "water"})):
        return []
    try:
        resp = await client.get(
            "https://images-api.nasa.gov/search",
            params={"q": query, "media_type": "video", "page_size": 5},
            timeout=7.0,
        )
        if resp.status_code != 200:
            return []
        items = (resp.json().get("collection") or {}).get("items") or []
        out: List[VideoCandidate] = []
        for item in items[:3]:
            href = str(item.get("href") or "")
            meta = (item.get("data") or [{}])[0]
            if not href.startswith("https://"):
                continue
            try:
                c_resp = await client.get(href, timeout=6.0)
                if c_resp.status_code != 200:
                    continue
                mp4s = [
                    str(u).replace("http://", "https://")
                    for u in c_resp.json()
                    if isinstance(u, str) and u.lower().endswith(".mp4")
                ]
                chosen = next((u for u in mp4s if "~medium.mp4" in u.lower()), None) or next(
                    (u for u in mp4s if "~mobile.mp4" in u.lower() or "~small.mp4" in u.lower()), None
                )
                if chosen:
                    out.append(
                        VideoCandidate(
                            url=chosen,
                            title=str(meta.get("title") or query),
                            tags=[str(k) for k in (meta.get("keywords") or []) if k],
                            width=960,
                            height=540,
                            duration_sec=10.0,
                            source="nasa_video",
                        )
                    )
            except Exception:
                continue
        return out
    except Exception:
        return []


async def _search_coverr_videos_async(client: httpx.AsyncClient, query: str) -> List[VideoCandidate]:
    """Provider #13: Coverr API (when COVERR_API_KEY set) with automatic zero-key fallback."""
    if COVERR_API_KEY:
        try:
            resp = await client.get(
                "https://api.coverr.co/videos",
                params={"query": query, "page_size": "10", "urls": "true"},
                headers={"Authorization": f"Bearer {COVERR_API_KEY}", "Accept": "application/json"},
                timeout=7.0,
            )
            if resp.status_code == 200:
                out_api: List[VideoCandidate] = []
                for hit in resp.json().get("hits") or []:
                    urls = hit.get("urls") or {}
                    mp4 = str(urls.get("mp4_download") or urls.get("mp4") or "")
                    if not mp4.startswith("https://"):
                        continue
                    title = str(hit.get("title") or "").strip()
                    tags = [str(t) for t in (hit.get("tags") or []) if t]
                    out_api.append(
                        VideoCandidate(
                            url=mp4,
                            title=title,
                            tags=tags + _extract_visual_tokens(title),
                            width=int(hit.get("width") or 1280),
                            height=int(hit.get("height") or 720),
                            duration_sec=float(hit.get("duration") or 8.0),
                            source="coverr",
                        )
                    )
                if out_api:
                    return out_api
        except Exception:
            pass

    try:
        resp = await client.get(
            "https://coverr.co/s",
            params={"q": query},
            headers=BROWSER_HEADERS,
            timeout=7.0,
            follow_redirects=True,
        )
        if resp.status_code != 200:
            return []
        out: List[VideoCandidate] = []
        seen: set[str] = set()
        for mp4 in re.findall(r"https://(?:cdn|storage)\.coverr\.co/videos/[^\"'\s<>\\]+\.mp4", resp.text, flags=re.IGNORECASE):
            if mp4 in seen:
                continue
            seen.add(mp4)
            # Extract real clip title from Coverr URL slug instead of stamping the search query.
            slug_parts = [p for p in urlparse(mp4).path.split("/") if p and p != "videos"]
            raw_slug = re.sub(r"\.mp4$", "", slug_parts[-1] if slug_parts else "", flags=re.IGNORECASE)
            title = re.sub(r"[-_]+", " ", raw_slug).strip()
            if not title or len(title) < 4:
                continue
            out.append(
                VideoCandidate(
                    url=mp4,
                    title=title,
                    tags=_extract_visual_tokens(title),
                    width=1280,
                    height=720,
                    duration_sec=8.0,
                    source="coverr",
                )
            )
            if len(out) >= 8:
                break
        return out
    except Exception:
        return []


async def _fetch_zero_key_multisource_video(
    client: httpx.AsyncClient,
    queries: List[str],
    aspect_ratio: str,
    dest_mp4: Path,
    used_urls: Optional[set] = None,
    used_fingerprints: Optional[set] = None,
    routing_tier: str = "real_world",
) -> bool:
    """Pool direct HD video clips tailored to routing_tier ('pop_culture' vs 'real_world') with strict relevance gating."""
    clean_queries = [q.strip() for q in queries if q and q.strip()]
    if not clean_queries:
        return False
    want_portrait = aspect_ratio == "9:16"
    primary_query = clean_queries[0]
    primary_tokens = _extract_visual_tokens(primary_query)
    exact_phrases = _build_exact_phrases(clean_queries)

    if routing_tier in ("pop_culture", "imaginary"):
        tasks = [
            _search_yarn_videos_async(client, primary_query),
            _search_tenor_mp4_async(client, primary_query),
            _search_giphy_mp4_async(client, primary_query),
            _search_playphrase_videos_async(client, primary_query),
            _search_reddit_videos_async(client, primary_query),
            _search_bing_motion_videos_async(client, primary_query),
            _search_archive_videos_async(client, primary_query),
        ]
        if set(primary_tokens) & ANIME_KEYWORDS:
            tasks.append(_search_sakugabooru_videos_async(client, primary_query))
    else:
        tasks = [
            _search_mixkit_videos_async(client, primary_query),
            _search_coverr_videos_async(client, primary_query),
            _search_wikimedia_videos_async(client, primary_query),
            _search_nasa_videos_async(client, primary_query),
            _search_archive_videos_async(client, primary_query),
            _search_reddit_videos_async(client, primary_query),
            _search_bing_motion_videos_async(client, primary_query),
        ]

    results = await asyncio.gather(*tasks, return_exceptions=True)
    pooled: List[VideoCandidate] = []
    for res in results:
        if isinstance(res, list):
            pooled.extend(res)

    scored: List[Tuple[int, VideoCandidate]] = []
    seen_urls: set[str] = set()
    for cand in pooled:
        if cand.url in seen_urls:
            continue
        seen_urls.add(cand.url)
        if used_urls is not None and cand.url in used_urls:
            continue
        fp = _title_fingerprint(cand.title)
        if fp and used_fingerprints is not None and fp in used_fingerprints:
            continue
        blob = f"{cand.title} {' '.join(cand.tags)} {cand.url}"
        if not _passes_video_relevance_gate(blob, primary_tokens, exact_phrases):
            continue
        orient_ok = (cand.height >= cand.width) == want_portrait if (cand.width and cand.height) else False
        sc = _score_video_relevance(blob, primary_tokens, int(cand.duration_sec), orient_ok, exact_phrases)
        sc += {
            "yarn": 16,
            "sakugabooru": 16,
            "playphrase": 15,
            "reddit_video": 14,
            "tenor_mp4": 13,
            "giphy_mp4": 12,
            "bing_motion": 10,
            "mixkit": 10,
            "coverr": 10,
            "archive_video": 10,
            "nasa_video": 10,
            "wikimedia_video": 8,
        }.get(cand.source, 4)
        if sc >= 45:
            scored.append((sc, cand))

    scored.sort(key=lambda pair: pair[0], reverse=True)
    for score, cand in scored[:6]:
        urls_to_try = [cand.url] + ([cand.fallback_url] if cand.fallback_url else [])
        for link in urls_to_try:
            if await _download_stream_to_file(
                client,
                link,
                dest_mp4,
                max_bytes=MAX_VIDEO_DOWNLOAD_BYTES,
                expected_prefix="video/",
            ):
                if used_urls is not None:
                    used_urls.add(cand.url)
                    used_urls.add(link)
                fp = _title_fingerprint(cand.title)
                if fp and used_fingerprints is not None:
                    used_fingerprints.add(fp)
                logger.info(
                    "Fetched %s [%s] video (score=%d) for '%s'",
                    cand.source,
                    routing_tier,
                    score,
                    primary_query,
                )
                return True
    return False


async def _fetch_pollinations_scene_image(
    client: httpx.AsyncClient,
    visual_prompt: str,
    aspect_ratio: str,
    dest_jpg: Path,
) -> bool:
    """Provider #16: Pollinations.ai — Zero-key instant AI scene image for imaginary battles & custom stories."""
    if not visual_prompt:
        return False
    w, h = (720, 1280) if aspect_ratio == "9:16" else (1280, 720)
    full_prompt = f"{visual_prompt.strip()}, ultra detailed cinematic lighting, sharp focus, no text, no watermark"
    encoded = quote(full_prompt[:380], safe="")
    url = f"https://image.pollinations.ai/prompt/{encoded}?width={w}&height={h}&model=flux&nologo=true&enhance=true"
    try:
        resp = await client.get(url, headers=BROWSER_HEADERS, timeout=22.0, follow_redirects=True)
        if resp.status_code == 200 and len(resp.content) > 6144:
            if _is_safe_public_url(str(resp.url)):
                return await asyncio.to_thread(_convert_image_bytes_to_jpeg, resp.content, dest_jpg)
    except Exception as exc:
        logger.debug("Pollinations.ai image unavailable: %s", exc)
    return False


async def _fetch_cloudflare_ai_image(
    client: httpx.AsyncClient,
    visual_prompt: str,
    aspect_ratio: str,
    dest_jpg: Path,
) -> bool:
    """Provider #17: Cloudflare Workers AI (@cf/black-forest-labs/flux-1-schnell) fast edge image generator."""
    if not visual_prompt or not CLOUDFLARE_ACCOUNT_ID or not CLOUDFLARE_API_TOKEN:
        return False
    url = f"https://api.cloudflare.com/client/v4/accounts/{CLOUDFLARE_ACCOUNT_ID}/ai/run/@cf/black-forest-labs/flux-1-schnell"
    try:
        resp = await client.post(
            url,
            headers={"Authorization": f"Bearer {CLOUDFLARE_API_TOKEN}", "Content-Type": "application/json"},
            json={"prompt": f"{visual_prompt}, cinematic lighting, no text, no watermark", "num_steps": 4},
            timeout=20.0,
        )
        if resp.status_code != 200:
            return False
        ctype = resp.headers.get("content-type", "").lower()
        if "image/" in ctype and len(resp.content) > 4096:
            return await asyncio.to_thread(_convert_image_bytes_to_jpeg, resp.content, dest_jpg)
        data = resp.json()
        b64_img = (data.get("result") or {}).get("image")
        if isinstance(b64_img, str) and len(b64_img) > 1000:
            import base64
            raw = base64.b64decode(b64_img)
            return await asyncio.to_thread(_convert_image_bytes_to_jpeg, raw, dest_jpg)
    except Exception as exc:
        logger.debug("Cloudflare Workers AI image unavailable: %s", exc)
    return False


async def _fetch_huggingface_ai_image(
    client: httpx.AsyncClient,
    visual_prompt: str,
    aspect_ratio: str,
    dest_jpg: Path,
) -> bool:
    """Provider #18: Hugging Face Inference API (FLUX.1-schnell) high-detail custom story scene artwork."""
    if not visual_prompt or not HUGGINGFACE_API_TOKEN:
        return False
    w, h = (720, 1280) if aspect_ratio == "9:16" else (1280, 720)
    try:
        resp = await client.post(
            "https://router.huggingface.co/hf-inference/models/black-forest-labs/FLUX.1-schnell",
            headers={"Authorization": f"Bearer {HUGGINGFACE_API_TOKEN}", "Accept": "image/jpeg"},
            json={
                "inputs": f"{visual_prompt}, cinematic sharp focus, no text, no watermark",
                "parameters": {"width": w, "height": h},
            },
            timeout=24.0,
        )
        if resp.status_code == 200 and len(resp.content) > 6144:
            return await asyncio.to_thread(_convert_image_bytes_to_jpeg, resp.content, dest_jpg)
    except Exception as exc:
        logger.debug("Hugging Face image unavailable: %s", exc)
    return False


async def _fetch_best_ai_scene_image(
    client: httpx.AsyncClient,
    visual_prompt: str,
    aspect_ratio: str,
    dest_jpg: Path,
) -> Optional[str]:
    """Tier-3 AI Scene Generator waterfall: Gemini -> Pollinations.ai (zero-key) -> Cloudflare AI -> Hugging Face."""
    if not visual_prompt:
        return None
    if USE_GEMINI_SCENE_IMAGES and await _fetch_gemini_scene_image(visual_prompt, aspect_ratio, dest_jpg):
        return "gemini_ai"
    if await _fetch_pollinations_scene_image(client, visual_prompt, aspect_ratio, dest_jpg):
        return "pollinations_ai"
    if await _fetch_cloudflare_ai_image(client, visual_prompt, aspect_ratio, dest_jpg):
        return "cloudflare_ai"
    if await _fetch_huggingface_ai_image(client, visual_prompt, aspect_ratio, dest_jpg):
        return "huggingface_ai"
    if not USE_GEMINI_SCENE_IMAGES and await _fetch_gemini_scene_image(visual_prompt, aspect_ratio, dest_jpg):
        return "gemini_ai"
    return None


def _generate_gemini_scene_image_sync(
    api_key: str,
    visual_prompt: str,
    aspect_ratio: str,
    dest_jpg: Path,
) -> bool:
    client = genai.Client(api_key=api_key)
    framing = "vertical 9:16 portrait" if aspect_ratio == "9:16" else "widescreen 16:9 landscape"
    full_prompt = (
        f"Ultra-sharp cinematic scene visual ({framing}): {visual_prompt}. "
        "Rich lighting, high detail, strictly no text, no captions, no watermarks."
    )
    response = client.models.generate_content(
        model=GEMINI_IMAGE_MODEL,
        contents=full_prompt,
        config=types.GenerateContentConfig(
            response_modalities=["IMAGE"],
        ),
    )
    for cand in getattr(response, "candidates", None) or []:
        content = getattr(cand, "content", None)
        for part in getattr(content, "parts", None) or []:
            inline = getattr(part, "inline_data", None)
            data = getattr(inline, "data", None) if inline else None
            if data and len(data) > 4096:
                return _convert_image_bytes_to_jpeg(data, dest_jpg)
    return False


async def _fetch_gemini_scene_image(
    visual_prompt: str,
    aspect_ratio: str,
    dest_jpg: Path,
) -> bool:
    if not visual_prompt:
        return False
    candidates = gemini_rotator.ordered_candidates()
    for key in candidates:
        try:
            ok = await asyncio.to_thread(
                _generate_gemini_scene_image_sync, key, visual_prompt, aspect_ratio, dest_jpg
            )
            if ok:
                gemini_rotator.mark_healthy(key)
                return True
        except Exception as exc:
            if _is_rate_limit_error(exc):
                gemini_rotator.mark_rate_limited(key)
                continue
            logger.debug("Gemini image generation unavailable: %s", exc)
            return False
    return False


async def fetch_scene_visual(
    client: httpx.AsyncClient,
    visual_keyword: str,
    aspect_ratio: str,
    fallback_keyword: str = "",
    visual_prompt: str = "",
    used_urls: Optional[set] = None,
    used_paths: Optional[set] = None,
    used_fingerprints: Optional[set] = None,
    visual_type: Optional[str] = None,
) -> Optional[MediaAsset]:
    """
    20-Provider 3-Tier Fast Visual Router (guided by AI Director's visual_type + keyword classifier):
    - Tier 1 (pop_culture): Yarn + Tenor + GIPHY + PlayPhrase + Sakugabooru + Reddit + Bing + Archive -> yt-dlp 6s slice -> AI Art -> Web HD Photos
    - Tier 2 (stock / real_world): Pexels -> Pixabay -> Coverr + Mixkit + Wikimedia + NASA + Archive -> AI Art -> Web HD Photos
    - Tier 3 (ai_scene / imaginary): Strict pop-culture check -> Instant Pollinations.ai / Cloudflare / HF / Gemini -> Web HD Photos (smooth zoompan)
    """
    if visual_type == "pop_culture":
        routing_tier = "pop_culture"
    elif visual_type == "ai_scene":
        routing_tier = "imaginary"
    elif visual_type == "stock":
        auto_tier = _classify_scene_tier(visual_keyword, fallback_keyword, visual_prompt)
        routing_tier = "pop_culture" if auto_tier == "pop_culture" else "real_world"
    else:
        routing_tier = _classify_scene_tier(visual_keyword, fallback_keyword, visual_prompt)
    cache_key = visual_prompt if (USE_GEMINI_SCENE_IMAGES and visual_prompt) else visual_keyword
    cache_stem = _sanitize_cache_stem(cache_key, aspect_ratio)
    cached = _check_fresh_cache(cache_stem)
    if cached and (used_paths is None or str(cached.path) not in used_paths):
        if used_paths is not None:
            used_paths.add(str(cached.path))
        logger.info("Media cache HIT [%s] for '%s' (%s)", routing_tier, visual_keyword, cached.path.name)
        return cached

    lock = await _get_cache_lock(cache_stem)
    async with lock:
        dest_jpg = _ensure_within(MEDIA_CACHE_DIR, MEDIA_CACHE_DIR / f"{cache_stem}.jpg")
        dest_mp4 = _ensure_within(MEDIA_CACHE_DIR, MEDIA_CACHE_DIR / f"{cache_stem}.mp4")
        queries = [q for q in (visual_keyword, fallback_keyword) if q]

        if USE_GEMINI_SCENE_IMAGES and visual_prompt:
            if await _fetch_gemini_scene_image(visual_prompt, aspect_ratio, dest_jpg):
                if used_paths is not None:
                    used_paths.add(str(dest_jpg))
                logger.info("Generated Gemini AI artwork for '%s' -> %s", visual_keyword, dest_jpg.name)
                return MediaAsset(path=dest_jpg, kind="image", from_cache=False)

        if routing_tier == "pop_culture":
            # Tier 1A: Fast direct MP4 pop-culture pool (Yarn, Tenor, GIPHY, PlayPhrase, Sakugabooru, Reddit, Bing, Archive)
            if await _fetch_zero_key_multisource_video(
                client=client,
                queries=queries,
                aspect_ratio=aspect_ratio,
                dest_mp4=dest_mp4,
                used_urls=used_urls,
                used_fingerprints=used_fingerprints,
                routing_tier="pop_culture",
            ):
                if used_paths is not None:
                    used_paths.add(str(dest_mp4))
                return MediaAsset(path=dest_mp4, kind="video", from_cache=False)

            # Tier 1B: 6-second yt-dlp HD slice (YouTube / Shorts / Dailymotion / Bilibili)
            yt_source = await _fetch_ytdlp_popculture_clip(client, visual_keyword, aspect_ratio, dest_mp4)
            if yt_source:
                if used_paths is not None:
                    used_paths.add(str(dest_mp4))
                logger.info("Fetched %s 6s clip for '%s' -> %s", yt_source, visual_keyword, dest_mp4.name)
                return MediaAsset(path=dest_mp4, kind="video", from_cache=False)

        elif routing_tier == "real_world":
            # Tier 2A: Real-World Stock Video (Pexels API -> Pixabay API -> Coverr/Mixkit/Wikimedia/NASA/Archive)
            for query in queries:
                if await _fetch_pexels_video(client, query, aspect_ratio, dest_mp4, used_urls=used_urls):
                    if used_paths is not None:
                        used_paths.add(str(dest_mp4))
                    logger.info("Fetched Pexels video for '%s' -> %s", query, dest_mp4.name)
                    return MediaAsset(path=dest_mp4, kind="video", from_cache=False)

                if await _fetch_pixabay_video(client, query, aspect_ratio, dest_mp4, used_urls=used_urls):
                    if used_paths is not None:
                        used_paths.add(str(dest_mp4))
                    logger.info("Fetched Pixabay video for '%s' -> %s", query, dest_mp4.name)
                    return MediaAsset(path=dest_mp4, kind="video", from_cache=False)

            if await _fetch_zero_key_multisource_video(
                client=client,
                queries=queries,
                aspect_ratio=aspect_ratio,
                dest_mp4=dest_mp4,
                used_urls=used_urls,
                used_fingerprints=used_fingerprints,
                routing_tier="real_world",
            ):
                if used_paths is not None:
                    used_paths.add(str(dest_mp4))
                return MediaAsset(path=dest_mp4, kind="video", from_cache=False)

        else:
            # Tier 3 (Imaginary / Crossover): Try strict-gated pop-culture video first, then instant AI art!
            if await _fetch_zero_key_multisource_video(
                client=client,
                queries=queries,
                aspect_ratio=aspect_ratio,
                dest_mp4=dest_mp4,
                used_urls=used_urls,
                used_fingerprints=used_fingerprints,
                routing_tier="imaginary",
            ):
                if used_paths is not None:
                    used_paths.add(str(dest_mp4))
                return MediaAsset(path=dest_mp4, kind="video", from_cache=False)

        # Tier 3 Fallback (All tiers): Bespoke AI Scene Art (Pollinations.ai / Cloudflare / HF / Gemini) + FFmpeg zoompan
        art_prompt = visual_prompt or visual_keyword
        ai_provider = await _fetch_best_ai_scene_image(client, art_prompt, aspect_ratio, dest_jpg)
        if ai_provider:
            if used_paths is not None:
                used_paths.add(str(dest_jpg))
            logger.info("Generated %s artwork [%s] for '%s' -> %s", ai_provider, routing_tier, visual_keyword, dest_jpg.name)
            return MediaAsset(path=dest_jpg, kind="image", from_cache=False)

        # Universal Web HD Photos (DuckDuckGo / Bing / Unsplash / Openverse / Flickr / NASA / Wikimedia) + FFmpeg zoompan
        if await _fetch_best_multisource_image(
            client=client,
            queries=queries,
            visual_prompt=visual_prompt,
            aspect_ratio=aspect_ratio,
            dest_jpg=dest_jpg,
            used_urls=used_urls,
            used_fingerprints=used_fingerprints,
        ):
            if used_paths is not None:
                used_paths.add(str(dest_jpg))
            return MediaAsset(path=dest_jpg, kind="image", from_cache=False)

        return None


# ---------------------------------------------------------------------------
# Pipeline Stage 4: Fast FFmpeg Normalization, Ken Burns & Stitching
# ---------------------------------------------------------------------------


async def _run_ffmpeg(args: List[str], label: str) -> None:
    proc = await asyncio.create_subprocess_exec(
        "ffmpeg",
        "-y",
        "-hide_banner",
        "-loglevel",
        "error",
        *args,
        stdout=asyncio.subprocess.PIPE,
        stderr=asyncio.subprocess.PIPE,
    )
    try:
        _, stderr = await asyncio.wait_for(proc.communicate(), timeout=FFMPEG_TIMEOUT_SECONDS)
    except asyncio.TimeoutError:
        proc.kill()
        await proc.wait()
        raise RuntimeError(f"FFmpeg timed out during {label}.")

    if proc.returncode != 0:
        err_msg = stderr.decode("utf-8", errors="ignore").strip()[-500:]
        raise RuntimeError(f"FFmpeg failed during {label}: {err_msg}")


def _escape_ffmpeg_filter_path(path: Path) -> str:
    """Escape path safely for FFmpeg ass='...' filter argument."""
    s = str(path.resolve())
    return s.replace("\\", "\\\\").replace(":", "\\:").replace("'", "\\'")


COLOR_GRADE_FILTERS: Dict[str, str] = {
    "cinematic_contrast": "eq=contrast=1.18:saturation=1.16:brightness=-0.02,vignette=PI/5",
    "vibrant": "eq=contrast=1.08:saturation=1.34:brightness=0.03",
    "dark_cold": "eq=contrast=1.22:saturation=0.58:brightness=-0.09,colorbalance=bs=0.14:bm=0.08:rs=-0.06,vignette=PI/3.2",
    "warm_golden": "eq=contrast=1.10:saturation=1.18:brightness=0.02,colorbalance=rs=0.10:gs=0.04:bs=-0.09,vignette=PI/5.5",
    "natural": "eq=contrast=1.05:saturation=1.06",
}

ALLOWED_XFADE_TRANSITIONS = {"fade", "wipeleft", "slideup", "radial", "fadeblack", "none"}


def _get_color_grade_filter(color_grade: str) -> str:
    return COLOR_GRADE_FILTERS.get((color_grade or "natural").strip().lower(), COLOR_GRADE_FILTERS["natural"])


async def _fetch_freesound_audio(
    client: httpx.AsyncClient,
    query: str,
    dest_audio: Path,
    max_duration: float = 120.0,
) -> bool:
    """Optional Freesound API v2 audio fetcher for BGM & SFX (runs when FREESOUND_API_KEY is configured)."""
    if not FREESOUND_API_KEY or not query:
        return False
    try:
        resp = await client.get(
            "https://freesound.org/apiv2/search/text/",
            params={
                "query": query,
                "filter": f"duration:[0.3 TO {max_duration:.1f}]",
                "fields": "id,name,previews,duration",
                "page_size": "5",
                "token": FREESOUND_API_KEY,
            },
            timeout=7.0,
        )
        if resp.status_code != 200:
            return False
        for item in resp.json().get("results") or []:
            previews = item.get("previews") or {}
            mp3_url = str(previews.get("preview-hq-mp3") or previews.get("preview-lq-mp3") or "")
            if not mp3_url.startswith("https://"):
                continue
            if await _download_stream_to_file(client, mp3_url, dest_audio, max_bytes=8 * 1024 * 1024, expected_prefix="audio/"):
                return True
    except Exception as exc:
        logger.debug("Freesound fetch unavailable for '%s': %s", query, exc)
    return False


async def _fetch_ytdlp_audio_slice(query: str, dest_mp3: Path, max_sec: int = 40) -> bool:
    """Safely download a compact audio-only BGM slice via yt-dlp without shell execution."""
    if not ENABLE_YTDLP_SLICES or not YTDLP_BIN:
        return False
    safe_q = _sanitize_ytdlp_query(query)
    if not safe_q:
        return False
    safe_dest = _ensure_within(MEDIA_CACHE_DIR, dest_mp3)
    tmp_path = _ensure_within(MEDIA_CACHE_DIR, safe_dest.with_suffix(".ytbg.m4a"))
    tmp_path.unlink(missing_ok=True)
    args = [
        YTDLP_BIN,
        "--no-playlist",
        "--no-warnings",
        "--quiet",
        "--socket-timeout", "10",
        "--max-filesize", "6M",
        "--match-filter", "duration >= 15 & duration <= 420 & !is_live",
        "--download-sections", f"*0:05-0:{min(55, max_sec + 5):02d}",
        "-f", "bestaudio[ext=m4a]/bestaudio",
        "-o", str(tmp_path),
        "--",
        f"ytsearch1:{safe_q}",
    ]
    proc = None
    try:
        proc = await asyncio.create_subprocess_exec(
            *args,
            stdout=asyncio.subprocess.PIPE,
            stderr=asyncio.subprocess.PIPE,
        )
        await asyncio.wait_for(proc.communicate(), timeout=20.0)
        if proc.returncode == 0 and tmp_path.exists() and tmp_path.stat().st_size > 12_000:
            tmp_path.replace(safe_dest)
            return True
    except asyncio.TimeoutError:
        if proc is not None:
            try:
                proc.kill()
                await proc.wait()
            except Exception:
                pass
    except Exception:
        pass
    finally:
        tmp_path.unlink(missing_ok=True)
    return False


async def _synthesize_procedural_bgm(genre: str, dest_wav: Path, duration_sec: float = 20.0) -> bool:
    """Zero-failure FFmpeg genre-tuned ambient BGM generator fallback when remote audio APIs are unreachable."""
    expr_map = {
        "action": "0.35*sin(2*PI*55*t)+0.22*sin(2*PI*110*t)*(0.5+0.5*sin(2*PI*2.2*t))+0.18*sin(2*PI*164.8*t)",
        "cartoon": "0.28*sin(2*PI*261.6*t)*(0.6+0.4*sin(2*PI*3.0*t))+0.22*sin(2*PI*329.6*t)+0.18*sin(2*PI*392*t)",
        "horror": "0.38*sin(2*PI*46*t)+0.24*sin(2*PI*49.5*t)+0.16*sin(2*PI*116.5*t)*(0.5+0.5*sin(2*PI*0.35*t))",
        "facts": "0.26*sin(2*PI*146.8*t)+0.20*sin(2*PI*220*t)*(0.7+0.3*sin(2*PI*1.5*t))+0.16*sin(2*PI*293.7*t)",
        "motivational": "0.30*sin(2*PI*130.8*t)+0.24*sin(2*PI*196*t)+0.20*sin(2*PI*246.9*t)*(0.75+0.25*sin(2*PI*0.4*t))",
        "comedy": "0.26*sin(2*PI*220*t)*(0.55+0.45*sin(2*PI*3.5*t))+0.20*sin(2*PI*330*t)+0.16*sin(2*PI*440*t)",
    }
    expr = expr_map.get(genre, expr_map["facts"])
    try:
        await _run_ffmpeg(
            [
                "-f", "lavfi",
                "-i", f"aevalsrc='{expr}':s=24000:d={max(8.0, duration_sec):.1f}",
                "-af", "lowpass=f=1800,afade=t=in:st=0:d=0.6,afade=t=out:st=18.5:d=1.5",
                str(dest_wav),
            ],
            f"procedural BGM ({genre})",
        )
        return dest_wav.exists() and dest_wav.stat().st_size > 4096
    except Exception:
        return False


async def _synthesize_procedural_sfx(sfx_keyword: str, dest_wav: Path) -> bool:
    """Zero-failure FFmpeg procedural SFX cue synthesizer (whoosh, boom, cartoon pop, heartbeat, click, riser)."""
    low = (sfx_keyword or "").lower()
    if any(k in low for k in ("boom", "explosion", "hit", "drop", "impact", "vine")):
        src = "aevalsrc='(0.9*sin(2*PI*(110*exp(-4*t)+34)*t)+0.25*sin(2*PI*55*t))*exp(-3.2*t)':s=24000:d=0.9"
        af = "lowpass=f=320"
    elif any(k in low for k in ("pop", "boing", "sparkle", "cartoon", "horn", "comedy")):
        src = "aevalsrc='0.7*sin(2*PI*(260+520*t)*t)*exp(-5.5*t)':s=24000:d=0.45"
        af = "highpass=f=180"
    elif any(k in low for k in ("heart", "horror", "sting", "eerie", "creepy")):
        src = "aevalsrc='0.85*sin(2*PI*52*t)*(exp(-12*t)+0.7*exp(-12*max(0,t-0.28))*gt(t,0.28))':s=24000:d=0.9"
        af = "lowpass=f=220"
    elif any(k in low for k in ("click", "ui", "digital", "glitch", "scratch")):
        src = "aevalsrc='0.65*sin(2*PI*1400*t)*exp(-24*t)+0.35*sin(2*PI*2200*t)*exp(-30*t)':s=24000:d=0.22"
        af = "highpass=f=400"
    elif any(k in low for k in ("riser", "build", "laser", "energy")):
        src = "aevalsrc='0.55*sin(2*PI*(180+680*t)*t)*min(1,t/0.7)*exp(-1.5*max(0,t-0.75))':s=24000:d=1.1"
        af = "bandpass=f=650:width_type=h:w=900"
    else:  # whoosh / transition default
        src = "anoisesrc=color=pink:amplitude=0.45:d=0.55"
        af = "bandpass=f=520:width_type=h:w=650,afade=t=in:st=0:d=0.18,afade=t=out:st=0.22:d=0.33"

    try:
        await _run_ffmpeg(["-f", "lavfi", "-i", src, "-af", af, str(dest_wav)], f"procedural SFX ({low[:20]})")
        return dest_wav.exists() and dest_wav.stat().st_size > 1024
    except Exception:
        return False


GITHUB_MPT_SONGS_API = "https://api.github.com/repos/harry0703/MoneyPrinterTurbo/contents/resource/songs"
JSDELIVR_MPT_SONGS_BASE = "https://cdn.jsdelivr.net/gh/harry0703/MoneyPrinterTurbo@main/resource/songs/"
RAW_MPT_SONGS_BASE = "https://raw.githubusercontent.com/harry0703/MoneyPrinterTurbo/main/resource/songs/"
_GITHUB_MPT_SONGS_CACHE: Optional[List[Dict[str, Any]]] = None
_GITHUB_MPT_SONGS_LOCK = asyncio.Lock()


async def _load_github_mpt_songs(client: httpx.AsyncClient) -> List[Dict[str, Any]]:
    """Load and cache bundled studio MP3 list from GitHub harry0703/MoneyPrinterTurbo."""
    global _GITHUB_MPT_SONGS_CACHE
    if _GITHUB_MPT_SONGS_CACHE is not None:
        return _GITHUB_MPT_SONGS_CACHE

    async with _GITHUB_MPT_SONGS_LOCK:
        if _GITHUB_MPT_SONGS_CACHE is not None:
            return _GITHUB_MPT_SONGS_CACHE

        cache_json = _ensure_within(MEDIA_CACHE_DIR, MEDIA_CACHE_DIR / "github_mpt_songs_v1.json")
        raw_items: Any = None
        if cache_json.exists() and cache_json.stat().st_size > 80:
            try:
                raw_items = json.loads(cache_json.read_text(encoding="utf-8"))
            except Exception:
                raw_items = None

        if raw_items is None:
            try:
                resp = await client.get(
                    GITHUB_MPT_SONGS_API,
                    headers={"Accept": "application/vnd.github+json", "User-Agent": "BideoStudio/2.0"},
                    timeout=8.0,
                )
                if resp.status_code == 200 and 80 <= len(resp.content) <= 500_000:
                    raw_items = resp.json()
                    cache_json.write_bytes(resp.content)
            except Exception as exc:
                logger.debug("GitHub MoneyPrinterTurbo songs fetch failed: %s", exc)

        songs: List[Dict[str, Any]] = []
        if isinstance(raw_items, list):
            for item in raw_items:
                if not isinstance(item, dict) or item.get("type") != "file":
                    continue
                name = str(item.get("name") or "").strip()
                if (
                    not name
                    or len(name) > 180
                    or ".." in name
                    or "/" in name
                    or "\\" in name
                    or not name.lower().endswith(".mp3")
                ):
                    continue
                dl_url = str(item.get("download_url") or "").strip()
                if dl_url and not dl_url.startswith("https://raw.githubusercontent.com/"):
                    dl_url = ""
                encoded = quote(name)
                songs.append(
                    {
                        "name": name,
                        "tokens": set(re.findall(r"[a-z0-9]+", name.lower().removesuffix(".mp3"))),
                        "cdn_url": f"{JSDELIVR_MPT_SONGS_BASE}{encoded}",
                        "raw_url": dl_url or f"{RAW_MPT_SONGS_BASE}{encoded}",
                    }
                )
        if songs:
            _GITHUB_MPT_SONGS_CACHE = songs
        return songs


async def _fetch_github_mpt_bgm_audio(
    client: httpx.AsyncClient,
    bgm_keyword: str,
    genre: str,
    dest_mp3: Path,
) -> bool:
    """Download a real studio MP3 BGM track from GitHub harry0703/MoneyPrinterTurbo."""
    songs = await _load_github_mpt_songs(client)
    if not songs:
        return False

    q_tokens = set(re.findall(r"[a-z0-9]+", f"{genre} {bgm_keyword}".lower()))
    seed = int(hashlib.sha1(f"{genre}|{bgm_keyword}".encode("utf-8")).hexdigest()[:8], 16)

    def _score(entry: Dict[str, Any]) -> int:
        overlap = len(q_tokens & entry["tokens"]) * 25
        tie = (int(hashlib.sha1(entry["name"].encode("utf-8")).hexdigest()[:8], 16) ^ seed) & 0x3F
        return overlap * 100 + tie

    ranked = sorted(songs, key=_score, reverse=True)
    for song in ranked[:3]:
        for url in (song["cdn_url"], song["raw_url"]):
            if await _download_stream_to_file(
                client,
                url,
                dest_mp3,
                max_bytes=12_000_000,
                expected_prefix="audio/",
                min_bytes=8192,
            ):
                logger.info("Loaded GitHub MoneyPrinterTurbo BGM: %s", song["name"])
                return True
    return False


async def _fetch_mixkit_bgm_audio(
    client: httpx.AsyncClient,
    bgm_keyword: str,
    genre: str,
    dest_mp3: Path,
) -> bool:
    """Download a mood-matched free studio MP3 from Mixkit Free Stock Music CDN."""
    combined = f"{genre} {bgm_keyword}".lower()
    if any(k in combined for k in ("horror", "dark", "eerie", "mystery", "suspense")):
        mood_slug = "suspense"
    elif any(k in combined for k in ("action", "superhero", "epic", "battle")):
        mood_slug = "dramatic"
    elif any(k in combined for k in ("cartoon", "kids", "playful")):
        mood_slug = "playful"
    elif any(k in combined for k in ("comedy", "funny", "meme")):
        mood_slug = "happy"
    elif any(k in combined for k in ("motivational", "emotional", "inspir")):
        mood_slug = "inspirational"
    elif any(k in combined for k in ("lofi", "chill", "tech", "facts")):
        mood_slug = "chill"
    else:
        mood_slug = "cinematic"

    try:
        resp = await client.get(
            f"https://mixkit.co/free-stock-music/mood/{mood_slug}/",
            headers={"User-Agent": "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 Chrome/126.0 Safari/537.36"},
            timeout=7.0,
        )
        if resp.status_code != 200:
            return False
        urls = list(
            dict.fromkeys(
                re.findall(
                    r"https://assets\.mixkit\.co/music/(?:preview|download)/[A-Za-z0-9_.\-/]+\.mp3",
                    resp.text,
                    flags=re.IGNORECASE,
                )
            )
        )
        if not urls:
            return False
        start_idx = int(hashlib.sha1(f"{genre}|{bgm_keyword}".encode("utf-8")).hexdigest()[:8], 16) % len(urls)
        for offset in range(min(3, len(urls))):
            candidate = urls[(start_idx + offset) % len(urls)]
            if await _download_stream_to_file(
                client,
                candidate,
                dest_mp3,
                max_bytes=12_000_000,
                expected_prefix="audio/",
                min_bytes=8192,
            ):
                logger.info("Loaded Mixkit Free Stock Music BGM (%s)", mood_slug)
                return True
    except Exception as exc:
        logger.debug("Mixkit BGM fetch failed (%s): %s", mood_slug, exc)
    return False


async def _fetch_topic_bgm_audio(
    client: httpx.AsyncClient,
    bgm_keyword: str,
    genre: str,
    workdir: Path,
) -> Optional[Path]:
    """Fetch & locally cache real studio MP3 BGM via GitHub MoneyPrinterTurbo / Mixkit -> Freesound -> yt-dlp -> procedural fallback."""
    stem = _sanitize_cache_stem(f"bgm_v2_{genre}_{bgm_keyword}", "audio")
    for ext in (".mp3", ".m4a", ".wav"):
        cached = _ensure_within(MEDIA_CACHE_DIR, MEDIA_CACHE_DIR / f"{stem}{ext}")
        if cached.exists() and cached.stat().st_size > 8192:
            return cached

    dest_mp3 = _ensure_within(MEDIA_CACHE_DIR, MEDIA_CACHE_DIR / f"{stem}.mp3")
    norm_genre = (genre or "").strip().lower()
    if norm_genre in ("horror", "action", "cartoon", "comedy"):
        if await _fetch_mixkit_bgm_audio(client, bgm_keyword, norm_genre, dest_mp3):
            return dest_mp3
        if await _fetch_github_mpt_bgm_audio(client, bgm_keyword, norm_genre, dest_mp3):
            return dest_mp3
    else:
        if await _fetch_github_mpt_bgm_audio(client, bgm_keyword, norm_genre, dest_mp3):
            return dest_mp3
        if await _fetch_mixkit_bgm_audio(client, bgm_keyword, norm_genre, dest_mp3):
            return dest_mp3

    if await _fetch_freesound_audio(client, bgm_keyword, dest_mp3, max_duration=180.0):
        return dest_mp3

    dest_m4a = _ensure_within(MEDIA_CACHE_DIR, MEDIA_CACHE_DIR / f"{stem}.m4a")
    if await _fetch_ytdlp_audio_slice(bgm_keyword, dest_m4a, max_sec=40):
        return dest_m4a

    dest_wav = _ensure_within(MEDIA_CACHE_DIR, MEDIA_CACHE_DIR / f"{stem}.wav")
    if await _synthesize_procedural_bgm(genre, dest_wav):
        return dest_wav
    return None


WYZOWL_SFX_CDN_BASE = "https://cdn.jsdelivr.net/gh/wyzowl/sfx-kit@main/"
WYZOWL_SFX_RAW_BASE = "https://raw.githubusercontent.com/wyzowl/sfx-kit/main/"
WYZOWL_SFX_CDN_CATALOG_URL = f"{WYZOWL_SFX_CDN_BASE}sounds.json"
WYZOWL_SFX_CATALOG_URL = f"{WYZOWL_SFX_RAW_BASE}sounds.json"
_WYZOWL_SFX_CATALOG_CACHE: Optional[List[Dict[str, Any]]] = None
_WYZOWL_SFX_LOCK = asyncio.Lock()

SFX_SEMANTIC_SYNONYMS: Dict[str, List[str]] = {
    "boom": ["booms-and-bass", "cinematic-hits", "impacts", "boom", "bass", "drop", "slam", "hit", "thud"],
    "explosion": ["booms-and-bass", "cinematic-hits", "impacts", "explosion", "boom", "blast", "slam", "heavy"],
    "vine": ["booms-and-bass", "cinematic-hits", "boom", "bass", "drop", "impact", "sub"],
    "impact": ["impacts", "cinematic-hits", "booms-and-bass", "hit", "slam", "punch", "thud"],
    "hit": ["cinematic-hits", "impacts", "booms-and-bass", "punch", "slam", "hit"],
    "whoosh": ["whooshes", "swishes-and-zips", "swipes", "reverse-whooshes", "whoosh", "swoosh", "transition", "air"],
    "transition": ["whooshes", "swishes-and-zips", "swipes", "reverse-whooshes", "whoosh", "swipe", "transition"],
    "swipe": ["swipes", "swishes-and-zips", "whooshes", "swipe", "slide", "transition"],
    "pop": ["pops", "appear-and-vanish", "bounce-spin-and-zoom", "pop", "bubble", "appear", "cartoon"],
    "cartoon": ["pops", "bounce-spin-and-zoom", "appear-and-vanish", "celebration", "pop", "bounce", "boing", "playful"],
    "boing": ["bounce-spin-and-zoom", "pops", "bounce", "spring", "pop", "cartoon", "zoom"],
    "zoom": ["bounce-spin-and-zoom", "whooshes", "swishes-and-zips", "zoom", "spin", "bounce"],
    "sparkle": ["shimmers", "tones-and-chimes", "celebration", "magic", "shimmer", "chime", "glitter", "sparkle"],
    "magic": ["shimmers", "tones-and-chimes", "appear-and-vanish", "magic", "shimmer", "sparkle", "chime"],
    "heartbeat": ["booms-and-bass", "time", "impacts", "pulse", "thump", "tension", "dark", "suspense"],
    "horror": ["risers-and-fallers", "cinematic-hits", "booms-and-bass", "reverse-whooshes", "dark", "tension", "eerie", "suspense"],
    "sting": ["logo-stings", "cinematic-hits", "risers-and-fallers", "sting", "dramatic", "reveal", "tension"],
    "click": ["interface", "keyboard", "mechanical", "click", "tap", "button", "switch", "ui"],
    "ui": ["interface", "pops", "digital", "notification-and-alerts", "click", "tap", "ui"],
    "digital": ["digital", "data-and-counts", "interface", "notification-and-alerts", "tech", "glitch", "blip", "beep"],
    "riser": ["risers-and-fallers", "reverse-whooshes", "cinematic-hits", "riser", "swell", "build", "tension", "cinematic"],
    "laser": ["digital", "swishes-and-zips", "impacts", "laser", "zap", "energy", "sci-fi", "zip"],
    "scratch": ["mechanical", "foley", "reverse-whooshes", "scratch", "glitch", "stop", "zip"],
    "horn": ["celebration", "notification-and-alerts", "logo-stings", "fanfare", "alert", "horn"],
    "money": ["money", "tones-and-chimes", "celebration", "cash", "coin", "register"],
    "clock": ["time", "mechanical", "tick", "countdown", "timer"],
    "typing": ["keyboard", "writing-and-drawing", "interface", "type", "key"],
    "notification": ["notification-and-alerts", "phone", "tones-and-chimes", "alert", "ding", "chime"],
}


def _db_to_sfx_volume(under_voiceover_db: Any) -> float:
    try:
        db = max(-12.0, min(0.0, float(under_voiceover_db)))
    except (TypeError, ValueError):
        db = -3.0
    ratio = 10.0 ** (db / 20.0)
    return round(max(0.16, min(0.42, ratio * 0.38)), 3)


def _parse_wyzowl_sfx_catalog(raw_data: Any) -> List[Dict[str, Any]]:
    """
    Parse wyzowl/sfx-kit sounds.json safely with strict relative-path traversal checks,
    extracting official `name`, `use_for`, `avoid_for`, `sync.at`, and `under_voiceover_db`.
    """
    raw_items: List[Tuple[str, Any]] = []
    if isinstance(raw_data, list):
        raw_items = [("", item) for item in raw_data]
    elif isinstance(raw_data, dict):
        seq = raw_data.get("sounds") or raw_data.get("items") or raw_data.get("catalog")
        if isinstance(seq, list):
            raw_items = [("", item) for item in seq]
        elif isinstance(seq, dict):
            raw_items = [(str(k), v) for k, v in seq.items()]
        else:
            raw_items = [(str(k), v) for k, v in raw_data.items()]
    else:
        return []

    entries: List[Dict[str, Any]] = []
    for fallback_key, item in raw_items:
        if not isinstance(item, dict):
            continue
        sid = str(item.get("id") or fallback_key or "").strip()
        name = str(item.get("name") or "").strip()
        category = str(item.get("category") or "").strip()
        rel_file = str(item.get("file") or "").strip()
        if rel_file.startswith("./"):
            rel_file = rel_file[2:]
        if not rel_file and category and sid:
            rel_file = f"sounds/{category}/{sid}.wav"
        if (
            not rel_file
            or ".." in rel_file
            or rel_file.startswith("/")
            or rel_file.lower().startswith("http")
            or not rel_file.lower().endswith((".wav", ".mp3"))
        ):
            continue

        tags = [str(t).strip() for t in (item.get("tags") or []) if str(t).strip()]
        use_for = [
            str(u).strip()
            for u in (item.get("use_for") or item.get("use_cases") or item.get("useCases") or [])
            if str(u).strip()
        ]
        avoid_for = [
            str(a).strip()
            for a in (item.get("avoid_for") or item.get("avoidFor") or [])
            if str(a).strip()
        ]

        sync_obj = item.get("sync") if isinstance(item.get("sync"), dict) else {}
        timing_obj = item.get("timing") if isinstance(item.get("timing"), dict) else {}
        raw_sync_at = sync_obj.get("at")
        if raw_sync_at is None:
            raw_sync_at = timing_obj.get("peak", 0.0)
        try:
            sync_at_sec = float(raw_sync_at or 0.0)
        except (TypeError, ValueError):
            sync_at_sec = 0.0
        sync_at_ms = max(0, min(1500, int(round(sync_at_sec * 1000.0)))) if sync_at_sec > 0.0 else 0

        try:
            duration_sec = max(0.0, float(item.get("duration") or 0.0))
        except (TypeError, ValueError):
            duration_sec = 0.0

        clean_rel = rel_file.lstrip("/")
        entries.append(
            {
                "id": sid or Path(clean_rel).stem,
                "name": name,
                "category": category,
                "file": clean_rel,
                "cdn_url": f"{WYZOWL_SFX_CDN_BASE}{clean_rel}",
                "url": f"{WYZOWL_SFX_RAW_BASE}{clean_rel}",
                "description": str(item.get("description") or name or "").strip(),
                "tags": tags,
                "use_for": use_for,
                "avoid_for": avoid_for,
                "sync_at_ms": sync_at_ms,
                "volume": _db_to_sfx_volume(item.get("under_voiceover_db")),
                "duration": duration_sec,
            }
        )
    return entries


async def _load_github_wyzowl_sfx_catalog(client: httpx.AsyncClient) -> List[Dict[str, Any]]:
    """Load and cache GitHub wyzowl/sfx-kit's 320-sound AI metadata catalog via jsDelivr CDN + raw fallback."""
    global _WYZOWL_SFX_CATALOG_CACHE
    if _WYZOWL_SFX_CATALOG_CACHE is not None:
        return _WYZOWL_SFX_CATALOG_CACHE

    async with _WYZOWL_SFX_LOCK:
        if _WYZOWL_SFX_CATALOG_CACHE is not None:
            return _WYZOWL_SFX_CATALOG_CACHE

        cache_json = _ensure_within(MEDIA_CACHE_DIR, MEDIA_CACHE_DIR / "wyzowl_sfx_kit_sounds_v2.json")
        if cache_json.exists() and cache_json.stat().st_size > 500:
            try:
                parsed = _parse_wyzowl_sfx_catalog(json.loads(cache_json.read_text(encoding="utf-8")))
                if parsed:
                    _WYZOWL_SFX_CATALOG_CACHE = parsed
                    return parsed
            except Exception:
                pass

        for catalog_url in (WYZOWL_SFX_CDN_CATALOG_URL, WYZOWL_SFX_CATALOG_URL):
            try:
                resp = await client.get(catalog_url, timeout=8.0)
                if resp.status_code == 200 and 500 <= len(resp.content) <= 3_000_000:
                    parsed = _parse_wyzowl_sfx_catalog(resp.json())
                    if parsed:
                        cache_json.write_bytes(resp.content)
                        _WYZOWL_SFX_CATALOG_CACHE = parsed
                        return parsed
            except Exception as exc:
                logger.debug("GitHub wyzowl/sfx-kit catalog fetch failed (%s): %s", catalog_url, exc)

        return []


def _rank_github_wyzowl_sfx(
    catalog: List[Dict[str, Any]],
    sfx_keyword: str,
    genre: str = "",
    used_urls: Optional[set[str]] = None,
) -> List[Dict[str, Any]]:
    base_tokens = [t for t in re.findall(r"[a-z0-9]+", (sfx_keyword or "").lower()) if len(t) >= 2]
    if not base_tokens:
        return []
    expanded: List[str] = list(base_tokens)
    for tok in base_tokens:
        for syn in SFX_SEMANTIC_SYNONYMS.get(tok, []):
            if syn not in expanded:
                expanded.append(syn)
    genre_low = (genre or "").strip().lower()
    used = used_urls or set()

    scored: List[Tuple[int, Dict[str, Any]]] = []
    for entry in catalog:
        if entry["url"] in used or entry["id"] in used:
            continue
        id_low = entry["id"].lower()
        name_low = entry.get("name", "").lower()
        cat_low = entry["category"].lower()
        desc_low = entry["description"].lower()
        tags_low = " ".join(entry["tags"]).lower()
        use_low = " ".join(entry.get("use_for") or []).lower()
        avoid_low = " ".join(entry.get("avoid_for") or []).lower()
        hay = f"{id_low} {name_low} {cat_low} {desc_low} {tags_low} {use_low}"

        score = 0
        for tok in base_tokens:
            if tok in id_low or tok in name_low or tok in cat_low:
                score += 28
            if tok in tags_low:
                score += 22
            if tok in use_low:
                score += 18
            if tok in desc_low:
                score += 12
            if avoid_low and tok in avoid_low:
                score -= 28
        for syn in expanded:
            if syn in base_tokens:
                continue
            if syn == cat_low:
                score += 22
            elif syn in id_low or syn in name_low or syn in cat_low:
                score += 12
            if syn in tags_low:
                score += 10
            if syn in use_low:
                score += 8
            if syn in hay:
                score += 4
            if avoid_low and syn in avoid_low:
                score -= 10
        if genre_low:
            if genre_low in hay:
                score += 8
            if avoid_low and genre_low in avoid_low:
                score -= 14
        dur = float(entry.get("duration") or 0.0)
        if 0.03 <= dur <= 1.8:
            score += 4
        if score >= 14:
            scored.append((score, entry))

    scored.sort(key=lambda pair: pair[0], reverse=True)
    return [entry for _, entry in scored]


def _pick_github_wyzowl_genre_fallback(
    catalog: List[Dict[str, Any]],
    genre: str,
    sfx_keyword: str,
    used_urls: Optional[set[str]] = None,
) -> List[Dict[str, Any]]:
    """Guaranteed real studio WAV fallback inside GitHub wyzowl/sfx-kit when keyword scoring misses."""
    if not catalog:
        return []
    pref_map = {
        "action": ["cinematic-hits", "booms-and-bass", "impacts", "whooshes"],
        "horror": ["risers-and-fallers", "booms-and-bass", "reverse-whooshes", "cinematic-hits"],
        "cartoon": ["pops", "bounce-spin-and-zoom", "shimmers", "appear-and-vanish"],
        "comedy": ["pops", "bounce-spin-and-zoom", "celebration", "whooshes"],
        "motivational": ["risers-and-fallers", "shimmers", "whooshes", "tones-and-chimes"],
        "facts": ["interface", "whooshes", "swipes", "digital", "pops"],
    }
    preferred_cats = pref_map.get((genre or "").strip().lower(), ["whooshes", "swishes-and-zips", "pops", "cinematic-hits"])
    used = used_urls or set()
    unused = [e for e in catalog if e["url"] not in used and e["id"] not in used] or catalog
    preferred = [e for e in unused if e["category"].lower() in preferred_cats] or unused
    seed = int(hashlib.sha1(f"{genre}|{sfx_keyword}".encode("utf-8")).hexdigest()[:8], 16)

    def _score(entry: Dict[str, Any]) -> int:
        cat = entry["category"].lower()
        cat_bonus = (len(preferred_cats) - preferred_cats.index(cat)) * 20 if cat in preferred_cats else 0
        dur = float(entry.get("duration") or 0.0)
        dur_bonus = 10 if 0.05 <= dur <= 1.6 else 0
        tie = (int(hashlib.sha1(entry["id"].encode("utf-8")).hexdigest()[:8], 16) ^ seed) & 0x1F
        return cat_bonus + dur_bonus + tie

    return sorted(preferred, key=_score, reverse=True)


async def _fetch_github_wyzowl_sfx(
    client: httpx.AsyncClient,
    sfx_keyword: str,
    genre: str,
    dest_wav: Path,
    used_urls: Optional[set[str]] = None,
) -> Optional[Dict[str, Any]]:
    """Tier 1 Pro SFX: Download studio 48kHz WAV from GitHub wyzowl/sfx-kit (jsDelivr CDN + raw fallback)."""
    catalog = await _load_github_wyzowl_sfx_catalog(client)
    if not catalog:
        return None
    ranked = _rank_github_wyzowl_sfx(catalog, sfx_keyword, genre=genre, used_urls=used_urls)
    if not ranked:
        ranked = _pick_github_wyzowl_genre_fallback(catalog, genre, sfx_keyword, used_urls=used_urls)
    for entry in ranked[:3]:
        for dl_url in (entry.get("cdn_url"), entry.get("url")):
            if not dl_url:
                continue
            if await _download_stream_to_file(
                client,
                dl_url,
                dest_wav,
                max_bytes=3_500_000,
                expected_prefix="audio/",
                min_bytes=512,
            ):
                if used_urls is not None:
                    used_urls.add(entry["url"])
                    used_urls.add(entry["id"])
                logger.info(
                    "GitHub wyzowl/sfx-kit matched '%s' -> %s/%s (sync=%dms, vol=%.2f)",
                    sfx_keyword,
                    entry["category"],
                    entry["id"],
                    entry["sync_at_ms"],
                    entry["volume"],
                )
                return {
                    "sync_at_ms": int(entry["sync_at_ms"]),
                    "volume": float(entry["volume"]),
                    "is_wyzowl": True,
                }
    return None


async def _fetch_mixkit_sfx_audio(
    client: httpx.AsyncClient,
    sfx_keyword: str,
    dest_mp3: Path,
    used_urls: Optional[set[str]] = None,
) -> bool:
    """Tier 2 Pro SFX: Zero-key studio MP3s from Mixkit Free Sound Effects CDN."""
    slug_tokens = [t for t in re.findall(r"[a-z0-9]+", (sfx_keyword or "").lower()) if len(t) >= 2][:3]
    if not slug_tokens:
        return False
    slug = "-".join(slug_tokens)
    used = used_urls if used_urls is not None else set()
    try:
        resp = await client.get(
            f"https://mixkit.co/free-sound-effects/{slug}/",
            headers={"User-Agent": "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 Chrome/126.0 Safari/537.36"},
            timeout=7.0,
        )
        if resp.status_code != 200:
            return False
        urls = list(dict.fromkeys(re.findall(
            r"https://assets\.mixkit\.co/active_storage/sfx/\d+/\d+-preview\.mp3",
            resp.text,
            flags=re.IGNORECASE,
        )))
        for url in urls[:4]:
            if url in used:
                continue
            if await _download_stream_to_file(
                client, url, dest_mp3, max_bytes=3_500_000, expected_prefix="audio/", min_bytes=512
            ):
                used.add(url)
                logger.info("Mixkit SFX matched '%s' -> %s", sfx_keyword, url)
                return True
    except Exception as exc:
        logger.debug("Mixkit SFX fetch unavailable for '%s': %s", sfx_keyword, exc)
    return False


async def _fetch_wikimedia_sfx_audio(
    client: httpx.AsyncClient,
    sfx_keyword: str,
    dest_audio: Path,
    used_urls: Optional[set[str]] = None,
) -> bool:
    """Tier 3 Pro SFX: Zero-key real recorded audio effects from Wikimedia Commons API."""
    if not sfx_keyword:
        return False
    used = used_urls if used_urls is not None else set()
    try:
        resp = await client.get(
            "https://commons.wikimedia.org/w/api.php",
            params={
                "action": "query",
                "generator": "search",
                "gsrsearch": f"{sfx_keyword} sound effect",
                "gsrnamespace": "6",
                "gsrlimit": "6",
                "prop": "imageinfo",
                "iiprop": "url|mime|size",
                "format": "json",
            },
            timeout=7.0,
        )
        if resp.status_code != 200:
            return False
        pages = (resp.json().get("query") or {}).get("pages") or {}
        for page in pages.values():
            info_list = page.get("imageinfo") or []
            if not info_list:
                continue
            info = info_list[0]
            url = str(info.get("url") or "")
            mime = str(info.get("mime") or "").lower()
            size = int(info.get("size") or 0)
            if not url.startswith("https://") or url in used:
                continue
            if not mime.startswith("audio/") or not (512 <= size <= 3_500_000):
                continue
            if await _download_stream_to_file(
                client, url, dest_audio, max_bytes=3_500_000, expected_prefix="audio/", min_bytes=512
            ):
                used.add(url)
                logger.info("Wikimedia SFX matched '%s' -> %s", sfx_keyword, url)
                return True
    except Exception as exc:
        logger.debug("Wikimedia SFX fetch unavailable for '%s': %s", sfx_keyword, exc)
    return False


async def _fetch_scene_sfx_audio(
    client: httpx.AsyncClient,
    sfx_keyword: str,
    workdir: Path,
    genre: str = "",
    used_sfx_urls: Optional[set[str]] = None,
) -> Optional[Tuple[Path, int, float, bool]]:
    """
    Studio-grade multi-provider SFX fetcher with local disk cache & sync metadata:
    Returns `(audio_path, sync_at_ms, volume_linear, is_wyzowl)`:
    1. GitHub open-source `wyzowl/sfx-kit` (320 studio 48kHz WAVs with sync.at + under_voiceover_db)
    2. Mixkit Free Studio SFX CDN (direct studio MP3 previews)
    3. Wikimedia Commons Public Audio SFX API
    4. Optional Freesound API v2 (when FREESOUND_API_KEY is configured)
    5. Zero-failure FFmpeg procedural studio SFX synth fallback
    """
    if not sfx_keyword:
        return None
    stem = _sanitize_cache_stem(f"sfxv2_{genre}_{sfx_keyword}", "audio")
    meta_file = _ensure_within(MEDIA_CACHE_DIR, MEDIA_CACHE_DIR / f"{stem}.meta.json")
    for ext in (".wav", ".mp3", ".ogg"):
        cached = _ensure_within(MEDIA_CACHE_DIR, MEDIA_CACHE_DIR / f"{stem}{ext}")
        if cached.exists() and cached.stat().st_size > 512:
            sync_at_ms, vol, is_wyzowl = 0, 0.28, False
            if meta_file.exists():
                try:
                    meta = json.loads(meta_file.read_text(encoding="utf-8"))
                    sync_at_ms = max(0, min(1500, int(meta.get("sync_at_ms", 0))))
                    vol = max(0.16, min(0.42, float(meta.get("volume", 0.28))))
                    is_wyzowl = bool(meta.get("is_wyzowl", False))
                except Exception:
                    pass
            return cached, sync_at_ms, vol, is_wyzowl

    dest_wav = _ensure_within(MEDIA_CACHE_DIR, MEDIA_CACHE_DIR / f"{stem}.wav")
    wyzowl_meta = await _fetch_github_wyzowl_sfx(client, sfx_keyword, genre, dest_wav, used_urls=used_sfx_urls)
    if wyzowl_meta is not None:
        try:
            meta_file.write_text(json.dumps(wyzowl_meta), encoding="utf-8")
        except Exception:
            pass
        return dest_wav, wyzowl_meta["sync_at_ms"], wyzowl_meta["volume"], True

    dest_mp3 = _ensure_within(MEDIA_CACHE_DIR, MEDIA_CACHE_DIR / f"{stem}.mp3")
    if await _fetch_mixkit_sfx_audio(client, sfx_keyword, dest_mp3, used_urls=used_sfx_urls):
        return dest_mp3, 0, 0.28, False

    dest_ogg = _ensure_within(MEDIA_CACHE_DIR, MEDIA_CACHE_DIR / f"{stem}.ogg")
    if await _fetch_wikimedia_sfx_audio(client, sfx_keyword, dest_ogg, used_urls=used_sfx_urls):
        return dest_ogg, 0, 0.26, False

    if await _fetch_freesound_audio(client, sfx_keyword, dest_mp3, max_duration=4.5):
        return dest_mp3, 0, 0.28, False

    if await _synthesize_procedural_sfx(sfx_keyword, dest_wav):
        return dest_wav, 0, 0.26, False
    return None


async def render_scene_clip(
    asset: Optional[MediaAsset],
    duration: float,
    width: int,
    height: int,
    output_clip: Path,
    scene_animation: str = "zoom",
    camera_motion: Optional[str] = None,
    color_grade: str = "natural",
) -> None:
    """Apply scene-specific dynamic camera motion (zoompan/crop) + topic-matched color grading."""
    fps = 30
    safe_dur = max(0.6, duration)
    dur_str = f"{safe_dur:.3f}"
    grade_vf = _get_color_grade_filter(color_grade)
    motion_key = (camera_motion or "").strip().lower()
    if not motion_key:
        motion_key = {
            "pan": "pan_right",
            "beat": "punch_zoom",
            "float": "slow_zoom_out",
            "still": "slow_zoom_in",
        }.get((scene_animation or "zoom").strip().lower(), "slow_zoom_in")

    if asset and asset.kind == "video":
        # Add subtle dynamic crop motion for punch_zoom/shake/pan even on stock video clips + color grade
        if motion_key == "shake":
            over_w, over_h = int(width * 1.08), int(height * 1.08)
            motion_vf = (
                f"scale={over_w}:{over_h}:force_original_aspect_ratio=increase,"
                f"crop={width}:{height}:'(iw-ow)/2+6*sin(n*1.3)':'(ih-oh)/2+5*cos(n*1.1)'"
            )
        elif motion_key == "punch_zoom":
            over_w, over_h = int(width * 1.10), int(height * 1.10)
            motion_vf = (
                f"scale={over_w}:{over_h}:force_original_aspect_ratio=increase,"
                f"crop={width}:{height}"
            )
        elif motion_key == "pan_right":
            over_w, over_h = int(width * 1.12), int(height * 1.12)
            motion_vf = (
                f"scale={over_w}:{over_h}:force_original_aspect_ratio=increase,"
                f"crop={width}:{height}:'(iw-ow)*min(1,t/{safe_dur:.2f})':'(ih-oh)/2'"
            )
        else:
            motion_vf = (
                f"scale={width}:{height}:force_original_aspect_ratio=increase,"
                f"crop={width}:{height}"
            )
        vf = f"{motion_vf},{grade_vf},fps={fps},format=yuv420p"
        args = [
            "-stream_loop", "-1",
            "-i", str(asset.path),
            "-t", dur_str,
            "-vf", vf,
            "-an",
            "-c:v", "libx264",
            "-preset", "ultrafast",
            "-crf", "24",
            "-pix_fmt", "yuv420p",
            str(output_clip),
        ]
        await _run_ffmpeg(args, f"scene video ({output_clip.name})")
        return

    if asset and asset.kind == "image":
        total_frames = max(1, int(math.ceil(safe_dur * fps)))
        up_w, up_h = width * 2, height * 2
        zoom_step = min(0.0022, 0.18 / total_frames)

        if motion_key == "punch_zoom":
            zp_expr = (
                f"zoompan=z='1.06+0.16*exp(-on/6.0)':"
                f"x='iw/2-(iw/zoom/2)':y='ih/2-(ih/zoom/2)':"
                f"d={total_frames}:s={width}x{height}:fps={fps}"
            )
        elif motion_key == "slow_zoom_out":
            zp_expr = (
                f"zoompan=z='max(1.02,1.18-{zoom_step:.6f}*on)':"
                f"x='iw/2-(iw/zoom/2)':y='ih/2-(ih/zoom/2)':"
                f"d={total_frames}:s={width}x{height}:fps={fps}"
            )
        elif motion_key == "pan_right":
            zp_expr = (
                f"zoompan=z='1.15':"
                f"x='(iw-iw/zoom)*on/{total_frames}':y='ih/2-(ih/zoom/2)':"
                f"d={total_frames}:s={width}x{height}:fps={fps}"
            )
        elif motion_key == "shake":
            zp_expr = (
                f"zoompan=z='1.12+0.04*abs(sin(on*0.24))':"
                f"x='iw/2-(iw/zoom/2)+iw*0.012*sin(on*1.4)':"
                f"y='ih/2-(ih/zoom/2)+ih*0.010*cos(on*1.2)':"
                f"d={total_frames}:s={width}x{height}:fps={fps}"
            )
        else:  # slow_zoom_in
            zp_expr = (
                f"zoompan=z='min(zoom+{zoom_step:.6f},1.18)':"
                f"x='iw/2-(iw/zoom/2)':y='ih/2-(ih/zoom/2)':"
                f"d={total_frames}:s={width}x{height}:fps={fps}"
            )

        vf = (
            f"scale={up_w}:{up_h}:force_original_aspect_ratio=increase,"
            f"crop={up_w}:{up_h},{zp_expr},{grade_vf},format=yuv420p"
        )
        args = [
            "-i", str(asset.path),
            "-t", dur_str,
            "-vf", vf,
            "-an",
            "-c:v", "libx264",
            "-preset", "ultrafast",
            "-crf", "24",
            "-pix_fmt", "yuv420p",
            str(output_clip),
        ]
        await _run_ffmpeg(args, f"animated image ({output_clip.name})")
        return

    args = [
        "-f", "lavfi",
        "-i", f"color=c=#111520:s={width}x{height}:r={fps}",
        "-t", dur_str,
        "-an",
        "-c:v", "libx264",
        "-preset", "ultrafast",
        "-crf", "26",
        "-pix_fmt", "yuv420p",
        str(output_clip),
    ]
    await _run_ffmpeg(args, f"fallback canvas ({output_clip.name})")


async def stitch_final_video(
    scene_clips: List[Path],
    scene_audios: List[Path],
    scene_durations: List[float],
    ass_path: Path,
    final_output: Path,
    workdir: Path,
    transition_type: str = "fade",
    transition_sec: float = 0.30,
    bgm_path: Optional[Path] = None,
    sfx_events: Optional[List[Tuple[Any, ...]]] = None,
) -> None:
    """
    Professional FFmpeg Composer:
    - Chains consecutive scene clips using smooth FFmpeg xfade transitions (duration=0.3s) or crisp cuts.
    - Burns word-highlighted ASS captions.
    - Merges 3-layer audio mix: Voiceover (100%) + Looped Topic BGM (12% w/ 1.5s fade-out)
      + Timed SFX (with wyzowl/sfx-kit sync.at pre-roll preservation & under_voiceover_db levels).
    """
    audio_list = workdir / "audio_list.txt"
    audio_list.write_text(
        "".join(f"file '{p.resolve().as_posix()}'\n" for p in scene_audios),
        encoding="utf-8",
    )

    total_duration = max(1.0, sum(scene_durations))
    trans_key = (transition_type or "fade").strip().lower()
    if trans_key not in ALLOWED_XFADE_TRANSITIONS:
        trans_key = "fade"
    use_xfade = trans_key != "none" and len(scene_clips) >= 2 and all(d >= 0.9 for d in scene_durations)

    tmp_output = final_output.with_suffix(".rendering.mp4")
    escaped_ass = _escape_ffmpeg_filter_path(ass_path)

    inputs: List[str] = []
    filter_parts: List[str] = []

    if use_xfade:
        for clip in scene_clips:
            inputs.extend(["-i", str(clip)])
        voice_idx = len(scene_clips)
        prev_label = "[0:v]"
        cumulative = 0.0
        for i in range(len(scene_clips) - 1):
            cumulative += scene_durations[i]
            offset = max(0.1, cumulative)
            out_label = f"[vx{i}]"
            filter_parts.append(
                f"{prev_label}[{i + 1}:v]xfade=transition={trans_key}:duration={transition_sec:.2f}:offset={offset:.3f}{out_label}"
            )
            prev_label = out_label
        filter_parts.append(f"{prev_label}ass='{escaped_ass}',format=yuv420p[vout]")
    else:
        video_list = workdir / "video_list.txt"
        video_list.write_text(
            "".join(f"file '{p.resolve().as_posix()}'\n" for p in scene_clips),
            encoding="utf-8",
        )
        inputs.extend(["-f", "concat", "-safe", "0", "-i", str(video_list)])
        voice_idx = 1
        filter_parts.append(f"[0:v]ass='{escaped_ass}',format=yuv420p[vout]")

    # Layer 1: Primary Voiceover (Studio condenser-mic broadcast warmth EQ + gentle vocal compression)
    inputs.extend(["-f", "concat", "-safe", "0", "-i", str(audio_list)])
    filter_parts.append(
        f"[{voice_idx}:a]aresample=44100,aformat=channel_layouts=stereo,"
        f"highpass=f=65,equalizer=f=175:t=q:w=1.0:g=2.2,equalizer=f=3200:t=q:w=1.2:g=1.6,"
        f"acompressor=threshold=-16dB:ratio=2.2:attack=15:release=160:makeup=1.4,volume=1.0[avoice]"
    )
    mix_labels = ["[avoice]"]
    next_input_idx = voice_idx + 1

    # Layer 2: Topic-Matched BGM (looped, 12% volume, smooth 1.5s fade-out at end)
    if bgm_path and bgm_path.exists():
        inputs.extend(["-stream_loop", "-1", "-i", str(bgm_path)])
        fade_out_start = max(0.2, total_duration - 1.5)
        filter_parts.append(
            f"[{next_input_idx}:a]aresample=44100,aformat=channel_layouts=stereo,"
            f"atrim=0:{total_duration:.3f},asetpts=PTS-STARTPTS,"
            f"afade=t=in:st=0:d=0.6,afade=t=out:st={fade_out_start:.3f}:d=1.5,volume=0.12[abgm]"
        )
        mix_labels.append("[abgm]")
        next_input_idx += 1

    # Layer 3: Studio SFX — preserve exact sync.at lead-in for wyzowl/sfx-kit WAVs,
    # trim dead silence for third-party clips, apply per-sound under_voiceover_db gain.
    normalized_sfx: List[Tuple[Path, int, float, bool]] = []
    for ev in (sfx_events or []):
        if not ev or len(ev) < 2:
            continue
        p = ev[0]
        ms = max(0, int(ev[1]))
        vol = max(0.16, min(0.42, float(ev[2]))) if len(ev) >= 3 else 0.28
        is_wyzowl = bool(ev[3]) if len(ev) >= 4 else False
        if p and Path(p).exists():
            normalized_sfx.append((Path(p), ms, vol, is_wyzowl))

    for sfx_i, (sfx_path, delay_ms, sfx_vol, is_wyzowl) in enumerate(normalized_sfx[:12]):
        inputs.extend(["-i", str(sfx_path)])
        sfx_label = f"[asfx{sfx_i}]"
        if is_wyzowl:
            # Preserve exact leading pre-roll so `sync.at` transient hits right on beat!
            filter_parts.append(
                f"[{next_input_idx}:a]aresample=44100,aformat=channel_layouts=stereo,"
                f"atrim=0:2.0,asetpts=PTS-STARTPTS,"
                f"adelay={delay_ms}|{delay_ms},volume={sfx_vol:.3f}{sfx_label}"
            )
        else:
            filter_parts.append(
                f"[{next_input_idx}:a]aresample=44100,aformat=channel_layouts=stereo,"
                f"silenceremove=start_periods=1:start_threshold=-38dB:start_silence=0.01,"
                f"atrim=0:1.9,asetpts=PTS-STARTPTS,"
                f"afade=t=out:st=1.72:d=0.18,dynaudnorm=f=75:g=5,"
                f"adelay={delay_ms}|{delay_ms},volume={sfx_vol:.3f}{sfx_label}"
            )
        mix_labels.append(sfx_label)
        next_input_idx += 1

    if len(mix_labels) > 1:
        filter_parts.append(
            f"{''.join(mix_labels)}amix=inputs={len(mix_labels)}:duration=first:dropout_transition=0:normalize=0,"
            f"loudnorm=I=-16:TP=-1.5:LRA=11[aout]"
        )
    else:
        filter_parts.append("[avoice]loudnorm=I=-16:TP=-1.5:LRA=11[aout]")

    args = [
        *inputs,
        "-filter_complex", ";".join(filter_parts),
        "-map", "[vout]",
        "-map", "[aout]",
        "-c:v", "libx264",
        "-preset", "veryfast",
        "-crf", "22",
        "-pix_fmt", "yuv420p",
        "-c:a", "aac",
        "-b:a", "160k",
        "-ar", "44100",
        "-movflags", "+faststart",
        "-shortest",
        str(tmp_output),
    ]
    try:
        await _run_ffmpeg(args, "final pro stitch (xfade + ASS + 3-layer audio mix)")
        os.replace(tmp_output, final_output)
    finally:
        if tmp_output.exists():
            tmp_output.unlink(missing_ok=True)


# ---------------------------------------------------------------------------
# Full Orchestrated Pipeline Worker
# ---------------------------------------------------------------------------


async def run_video_pipeline(job: JobRecord, request_base_url: str) -> None:
    workdir = Path(tempfile.mkdtemp(prefix=f"job_{job.job_id}_", dir=WORKDIR_BASE))
    try:
        async with queue_manager.semaphore:
            await queue_manager.mark_started(job.job_id)
            width, height = RESOLUTION_MAP[job.aspect_ratio]
            voice = VOICE_MAP[job.language]

            # 1. Topic-Aware AI Video Director Blueprint (Gemini 2.5 Flash)
            stage_label = (
                "Directing scenes & editing plan from your script..."
                if job.mode == "script_to_video"
                else f"Directing {job.language} story & editing blueprint with Gemini 2.5 Flash..."
            )
            await queue_manager.mark_progress(job.job_id, stage_label)
            script = await generate_story_script(
                job.mode, job.text, job.language, job.aspect_ratio, job.target_scenes
            )
            editing_style = script.editing_style or _default_editing_style_for_genre(script.genre)
            scene_count = len(script.scenes)
            logger.info(
                "Job %s directed as genre='%s' | grade='%s' | transition='%s' | scenes=%d",
                job.job_id,
                script.genre,
                editing_style.color_grade,
                editing_style.transition_type,
                scene_count,
            )

            # 2. Scene-by-scene Studio Voiceover (Locked Single Voice Engine & Gender across ALL scenes)
            await queue_manager.mark_progress(
                job.job_id, f"Generating studio {job.language} voiceover & animated captions ({scene_count} scenes)..."
            )

            async with httpx.AsyncClient() as http_client:
                (
                    scene_audios,
                    scene_durations,
                    scene_start_offsets,
                    combined_words,
                ) = await synthesize_scenes_with_locked_voice(
                    scenes=script.scenes,
                    voice=voice,
                    workdir=workdir,
                    language=job.language,
                    voice_persona=job.voice_persona,
                    voice_speed=job.voice_speed,
                    http_client=http_client,
                    genre=script.genre,
                )

                ass_path = build_ass_subtitles(
                    combined_words,
                    width,
                    height,
                    workdir / "captions.ass",
                    job.language,
                    caption_style=job.caption_style,
                    text_style=job.text_style,
                    caption_theme=editing_style.caption_theme,
                    genre=script.genre,
                )

                # 3. Fetch distinct HD visuals per scene + Topic BGM + Scene SFX concurrently
                await queue_manager.mark_progress(
                    job.job_id, f"Fetching HD visuals, BGM & SFX for {scene_count} {script.genre} scenes..."
                )
                bgm_task = asyncio.create_task(
                    _fetch_topic_bgm_audio(http_client, editing_style.bgm_keyword, script.genre, workdir)
                ) if job.bgm_mood != "none" else None

                used_urls: set[str] = set()
                used_paths: set[str] = set()
                used_fingerprints: set[str] = set()
                used_sfx_urls: set[str] = set()
                assets: List[Optional[MediaAsset]] = []
                sfx_events: List[Tuple[Path, int, float, bool]] = []

                for idx, scene in enumerate(script.scenes):
                    asset = await fetch_scene_visual(
                        http_client,
                        scene.visual_keyword,
                        job.aspect_ratio,
                        fallback_keyword=scene.fallback_keyword,
                        visual_prompt=scene.visual_prompt,
                        used_urls=used_urls,
                        used_paths=used_paths,
                        used_fingerprints=used_fingerprints,
                        visual_type=scene.visual_type,
                    )
                    assets.append(asset)
                    if scene.sfx_keyword:
                        sfx_result = await _fetch_scene_sfx_audio(
                            http_client,
                            scene.sfx_keyword,
                            workdir,
                            genre=script.genre,
                            used_sfx_urls=used_sfx_urls,
                        )
                        if sfx_result:
                            sfx_file, sync_at_ms, sfx_vol, is_wyzowl = sfx_result
                            base_ms = int(scene_start_offsets[idx] * 1000)
                            if scene.sfx_timing == "middle":
                                base_ms += int(scene_durations[idx] * 500)
                            aligned_ms = max(0, base_ms - sync_at_ms)
                            sfx_events.append((sfx_file, aligned_ms, sfx_vol, is_wyzowl))

                bgm_path = await bgm_task if bgm_task else None

            # 4. Dynamic Camera Motion + Topic Color Grading Clip Rendering
            transition_sec = 0.30
            trans_key = editing_style.transition_type if editing_style.transition_type in ALLOWED_XFADE_TRANSITIONS else "fade"
            will_xfade = trans_key != "none" and len(assets) >= 2 and all(d >= 0.9 for d in scene_durations)

            scene_clips: List[Path] = []
            for idx, (asset, dur, scene) in enumerate(zip(assets, scene_durations, script.scenes)):
                await queue_manager.mark_progress(
                    job.job_id,
                    f"Editing scene {idx + 1}/{scene_count} ({scene.camera_motion}, {editing_style.color_grade})...",
                )
                clip_path = workdir / f"clip_{idx:02d}.mp4"
                # Pad each clip except the last by transition_sec so xfade overlap stays 100% locked to voiceover!
                render_dur = dur + (transition_sec if (will_xfade and idx < scene_count - 1) else 0.0)
                await render_scene_clip(
                    asset=asset,
                    duration=render_dur,
                    width=width,
                    height=height,
                    output_clip=clip_path,
                    scene_animation=job.scene_animation,
                    camera_motion=scene.camera_motion,
                    color_grade=editing_style.color_grade,
                )
                scene_clips.append(clip_path)

            await queue_manager.mark_progress(
                job.job_id, "Applying transitions, 3-layer audio mix & burning pro captions..."
            )
            final_filename = f"{job.job_id}.mp4"
            final_path = _ensure_within(OUTPUTS_DIR, OUTPUTS_DIR / final_filename)
            await stitch_final_video(
                scene_clips=scene_clips,
                scene_audios=scene_audios,
                scene_durations=scene_durations,
                ass_path=ass_path,
                final_output=final_path,
                workdir=workdir,
                transition_type=trans_key,
                transition_sec=transition_sec,
                bgm_path=bgm_path,
                sfx_events=sfx_events,
            )

            base = PUBLIC_BASE_URL or request_base_url.rstrip("/")
            video_url = f"{base}/outputs/{final_filename}"
            await queue_manager.mark_completed(job.job_id, video_url)
            logger.info("Job %s completed successfully -> %s", job.job_id, final_filename)

    except Exception as exc:
        logger.exception("Job %s failed: %s", job.job_id, exc)
        await queue_manager.mark_failed(job.job_id, str(exc))
    finally:
        shutil.rmtree(workdir, ignore_errors=True)


# ---------------------------------------------------------------------------
# Background Auto-Cleanup Loop (Every 10 Minutes)
# ---------------------------------------------------------------------------


def _cleanup_directory(directory: Path, max_age_seconds: int) -> int:
    now = time.time()
    deleted = 0
    if not directory.exists():
        return 0
    for entry in directory.iterdir():
        try:
            if not entry.is_file():
                continue
            age = now - entry.stat().st_mtime
            if age >= max_age_seconds:
                entry.unlink(missing_ok=True)
                deleted += 1
        except OSError:
            continue
    return deleted


async def background_cleanup_loop() -> None:
    while True:
        await asyncio.sleep(CLEANUP_INTERVAL_SECONDS)
        try:
            removed_outputs = await asyncio.to_thread(
                _cleanup_directory, OUTPUTS_DIR, OUTPUT_TTL_SECONDS
            )
            removed_cache = await asyncio.to_thread(
                _cleanup_directory, MEDIA_CACHE_DIR, MEDIA_CACHE_TTL_SECONDS
            )
            removed_jobs = await queue_manager.prune_old_jobs(JOB_METADATA_TTL_SECONDS)
            removed_rl = await rate_limiter.prune_expired()
            if any((removed_outputs, removed_cache, removed_jobs, removed_rl)):
                logger.info(
                    "Auto-cleanup removed: %d outputs, %d cached media, %d job records, %d rate-limit buckets.",
                    removed_outputs,
                    removed_cache,
                    removed_jobs,
                    removed_rl,
                )
        except Exception:
            logger.exception("Background cleanup encountered an error.")


# ---------------------------------------------------------------------------
# FastAPI App & Endpoints
# ---------------------------------------------------------------------------


@asynccontextmanager
async def lifespan(_app: FastAPI):
    logger.info(
        "Starting AI Text-to-Video Backend | max_concurrent=%d | gemini_keys=%d | pexels_keys=%d | max_per_hour=%d",
        MAX_CONCURRENT_RENDERS,
        gemini_rotator.count,
        pexels_rotator.count,
        MAX_VIDEOS_PER_HOUR,
    )
    cleanup_task = asyncio.create_task(background_cleanup_loop())
    try:
        yield
    finally:
        cleanup_task.cancel()
        try:
            await cleanup_task
        except asyncio.CancelledError:
            pass


app = FastAPI(
    title="ReelCraft AI Text-to-Video Backend",
    version="1.0.0",
    lifespan=lifespan,
)

app.add_middleware(
    CORSMiddleware,
    allow_origins=ALLOWED_ORIGINS,
    allow_credentials=False,
    allow_methods=["GET", "POST", "OPTIONS"],
    allow_headers=["*"],
)

app.mount("/outputs", StaticFiles(directory=str(OUTPUTS_DIR)), name="outputs")


@app.get("/health")
async def health_check() -> dict:
    cached_count = sum(1 for p in MEDIA_CACHE_DIR.iterdir() if p.is_file()) if MEDIA_CACHE_DIR.exists() else 0
    return {
        "status": "ok",
        "active_renders": queue_manager.active_count,
        "max_concurrent_renders": queue_manager.max_concurrent,
        "queued_jobs": len(queue_manager.waiting_ids),
        "gemini_keys_configured": gemini_rotator.count,
        "pexels_keys_configured": pexels_rotator.count,
        "cached_media_files": cached_count,
        "max_videos_per_hour": MAX_VIDEOS_PER_HOUR,
    }


@app.post("/generate", response_model=GenerateResponse)
async def generate_video(
    payload: GenerateRequest,
    request: Request,
    x_device_id: Optional[str] = Header(default=None, alias="X-Device-ID"),
) -> GenerateResponse:
    if not x_device_id or not DEVICE_ID_RE.match(x_device_id.strip()):
        raise HTTPException(
            status_code=400,
            detail="Missing or invalid X-Device-ID header (3-128 chars, alphanumeric/._:-).",
        )
    device_id = x_device_id.strip()

    if gemini_rotator.count == 0:
        raise HTTPException(
            status_code=503,
            detail="Server is missing GEMINI_API_KEYS configuration.",
        )

    if not await queue_manager.has_queue_capacity():
        raise HTTPException(
            status_code=503,
            detail="Render queue is currently full. Please try again in a minute.",
        )

    allowed, retry_after = await rate_limiter.check_and_consume(device_id)
    if not allowed:
        raise HTTPException(
            status_code=429,
            detail=f"Fair-use limit reached ({MAX_VIDEOS_PER_HOUR} videos/hour). Please try again in {retry_after}s.",
            headers={"Retry-After": str(retry_after)},
        )

    job_id = uuid.uuid4().hex
    job = JobRecord(
        job_id=job_id,
        device_id=device_id,
        mode=payload.mode,
        text=payload.text,
        language=payload.language,
        aspect_ratio=payload.aspect_ratio,
        scene_animation=payload.scene_animation,
        caption_style=payload.caption_style,
        text_style=payload.text_style,
        voice_persona=payload.voice_persona,
        bgm_mood=payload.bgm_mood,
        voice_speed=payload.voice_speed,
        target_scenes=payload.target_scenes,
    )
    queue_position = await queue_manager.enqueue(job)
    base_url = str(request.base_url).rstrip("/")
    queue_manager.spawn_job(job, base_url)
    return GenerateResponse(job_id=job_id, queue_position=queue_position)


@app.get("/status/{job_id}", response_model=StatusResponse)
async def get_job_status(job_id: str) -> StatusResponse:
    if not JOB_ID_RE.match(job_id):
        raise HTTPException(status_code=400, detail="Invalid job_id format.")
    status_resp = await queue_manager.get_status(job_id)
    if status_resp is None:
        raise HTTPException(status_code=404, detail="Job not found or expired.")
    return status_resp


if __name__ == "__main__":
    import uvicorn

    uvicorn.run(
        "main:app",
        host=os.getenv("HOST", "0.0.0.0"),
        port=int(os.getenv("PORT", "8000")),
        workers=1,  # Keep 1 worker so in-memory queue, semaphore & rate-limiter stay unified
    )
