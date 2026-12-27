"""Unit tests for the pure helpers that guard the render pipeline.

These avoid network access and FFmpeg entirely — they cover the input-validation and
path/URL-safety logic that the rendering pipeline relies on.
"""

from __future__ import annotations

import asyncio
import tempfile
from pathlib import Path
from typing import Iterator

import pytest
from pydantic import ValidationError

import main as backend


# ---------------------------------------------------------------------------
# Request validation
# ---------------------------------------------------------------------------


def test_generate_request_rejects_blank_text() -> None:
    with pytest.raises(ValidationError):
        backend.GenerateRequest(text="   ", language="Hindi", aspect_ratio="9:16")


def test_generate_request_normalizes_whitespace_in_text() -> None:
    req = backend.GenerateRequest(
        text="  doremon   story\nbnao ", language="Hindi", aspect_ratio="9:16"
    )
    assert req.text == "doremon story bnao"


def test_generate_request_rejects_unknown_mode() -> None:
    with pytest.raises(ValidationError):
        backend.GenerateRequest(mode="image_to_video", text="hello", language="Hindi")


def test_generate_request_rejects_out_of_range_voice_speed() -> None:
    with pytest.raises(ValidationError):
        backend.GenerateRequest(text="hello", voice_speed=3.0)


# ---------------------------------------------------------------------------
# Path and URL safety
# ---------------------------------------------------------------------------


def test_ensure_within_allows_nested_path(tmp_path: Path) -> None:
    target = tmp_path / "outputs" / "job.mp4"
    assert backend._ensure_within(tmp_path, target) == target.resolve()


def test_ensure_within_blocks_traversal(tmp_path: Path) -> None:
    with pytest.raises(ValueError):
        backend._ensure_within(tmp_path / "outputs", tmp_path / "secret.txt")


def test_is_safe_public_url_blocks_non_http_schemes() -> None:
    assert not backend._is_safe_public_url("file:///etc/passwd")
    assert not backend._is_safe_public_url("ftp://example.com/a.mp4")
    assert not backend._is_safe_public_url("not a url")


def test_is_safe_public_url_blocks_localhost() -> None:
    assert not backend._is_safe_public_url("http://localhost:8000/outputs/a.mp4")
    assert not backend._is_safe_public_url("http://127.0.0.1/a.mp4")


# ---------------------------------------------------------------------------
# Cache keys and ASS subtitle escaping
# ---------------------------------------------------------------------------


def test_sanitize_cache_stem_is_slug_safe_and_stable() -> None:
    first = backend._sanitize_cache_stem("Moon over the City!", "9:16")
    second = backend._sanitize_cache_stem("Moon over the City!", "9:16")
    assert first == second
    assert "/" not in first and "\\" not in first
    assert first.startswith("moon_over_the_city_9x16_")


def test_sanitize_cache_stem_handles_empty_keyword() -> None:
    assert backend._sanitize_cache_stem("!!!", "16:9").startswith("scene_16x9_")


def test_escape_ass_text_neutralises_braces_and_newlines() -> None:
    escaped = backend._escape_ass_text("{\an8}\nhello")
    assert "{" not in escaped.replace("\\{", "")
    assert "\n" not in escaped


def test_sanitize_ass_color_falls_back_on_invalid_input() -> None:
    assert backend._sanitize_ass_color("&H00FFFFFF", "&H00000000") == "&H00FFFFFF"
    assert backend._sanitize_ass_color("red", "&H00000000") == "&H00000000"
    assert backend._sanitize_ass_color(None, "&H00000000") == "&H00000000"


def test_format_ass_time_uses_centiseconds() -> None:
    assert backend._format_ass_time(0) == "0:00:00.00"
    assert backend._format_ass_time(3661.5) == "1:01:01.50"
    assert backend._format_ass_time(-5) == "0:00:00.00"


# ---------------------------------------------------------------------------
# Key rotation and rate limiting
# ---------------------------------------------------------------------------


def test_rotator_cycles_through_keys() -> None:
    rotator = backend.APIKeyRotator("Test", ["k1", "k2", "k3"])
    picks = [rotator.ordered_candidates()[0] for _ in range(3)]
    assert sorted(picks) == ["k1", "k2", "k3"]


def test_rotator_defers_cooled_down_keys() -> None:
    rotator = backend.APIKeyRotator("Test", ["k1", "k2"], default_cooldown=60)
    rotator.mark_rate_limited("k1")
    assert rotator.ordered_candidates()[-1] == "k1"
    rotator.mark_healthy("k1")
    assert "k1" in rotator.ordered_candidates()[:2]


def test_rotator_with_no_keys_returns_empty_list() -> None:
    assert backend.APIKeyRotator("Test", []).ordered_candidates() == []


def test_rate_limiter_enforces_window_budget() -> None:
    limiter = backend.DeviceRateLimiter(max_requests=2, window_seconds=3600)

    async def scenario() -> list:
        return [
            await limiter.check_and_consume("device-a"),
            await limiter.check_and_consume("device-a"),
            await limiter.check_and_consume("device-a"),
            await limiter.check_and_consume("device-b"),
        ]

    results = asyncio.run(scenario())
    assert [allowed for allowed, _ in results] == [True, True, False, True]
    assert results[2][1] > 0


# ---------------------------------------------------------------------------
# Word timing
# ---------------------------------------------------------------------------


def test_phonetic_word_weight_prefers_longer_words() -> None:
    assert backend._phonetic_word_weight("opportunity") > backend._phonetic_word_weight("the")


def test_phonetic_word_weight_adds_pause_for_sentence_end() -> None:
    assert backend._phonetic_word_weight("सपने।") > backend._phonetic_word_weight("सपने")


def test_estimate_word_timings_stays_inside_duration() -> None:
    timings = backend._estimate_word_timings("Raat ke teen baje ek tara ruka", 6.0)
    assert timings
    assert timings[0].start_sec == pytest.approx(0.0)
    assert timings[-1].end_sec <= 6.0
    assert all(t.end_sec > t.start_sec for t in timings)


def test_estimate_word_timings_handles_empty_narration() -> None:
    assert backend._estimate_word_timings("   ", 5.0) == []


# ---------------------------------------------------------------------------
# Genre presets
# ---------------------------------------------------------------------------


def test_default_editing_style_falls_back_to_facts() -> None:
    assert (
        backend._default_editing_style_for_genre("unknown").target_clip_duration
        == backend._default_editing_style_for_genre("facts").target_clip_duration
    )


def test_default_editing_style_differs_per_genre() -> None:
    assert (
        backend._default_editing_style_for_genre("action").transition_type
        != backend._default_editing_style_for_genre("cartoon").transition_type
    )


# ---------------------------------------------------------------------------
# Visual relevance gate for stock imagery
# ---------------------------------------------------------------------------


def _image(url: str, title: str, tags: list[str], width: int = 1080, height: int = 1620, source: str = "unsplash"):
    return backend.ImageCandidate(url=url, title=title, tags=tags, width=width, height=height, source=source)


def test_image_scoring_rejects_unrelated_high_resolution_photo() -> None:
    tokens = backend._extract_visual_tokens("golden temple sunset water")
    phrases = backend._build_exact_phrases(["golden temple sunset water"])
    unrelated = _image(
        "https://images.unsplash.com/photo-city.jpg",
        "Busy city street with crowds at rush hour",
        ["city", "street", "crowd"],
        width=2160,
        height=3840,
    )
    assert backend._score_image_candidate(unrelated, tokens, [], True, phrases) is None


def test_image_scoring_accepts_multi_noun_match_and_blocks_generic_only_hits() -> None:
    tokens = backend._extract_visual_tokens("golden temple sunset water")
    phrases = backend._build_exact_phrases(["golden temple sunset water"])
    on_topic = _image(
        "https://images.unsplash.com/photo-temple.jpg",
        "Golden temple reflection in calm sunset water",
        ["golden", "temple", "sunset", "water"],
    )
    score = backend._score_image_candidate(on_topic, tokens, [], True, phrases)
    assert score is not None and score >= 48

    generic_only = _image(
        "https://images.example.org/water-bottle.jpg",
        "Cold water bottle on a studio table",
        ["water", "drink"],
    )
    assert backend._score_image_candidate(generic_only, tokens, [], True, phrases) is None


# ---------------------------------------------------------------------------
# Free Edge TTS fallback tier
# ---------------------------------------------------------------------------


def test_edge_voice_selection_is_language_and_gender_locked() -> None:
    assert backend.edge_voice_for("Hindi", "storyteller") == "hi-IN-MadhurNeural"
    assert backend.edge_voice_for("hinglish", "cinematic_deep") == "hi-IN-MadhurNeural"
    assert backend.edge_voice_for("Hindi", "warm_female") == "hi-IN-SwaraNeural"
    assert backend.edge_voice_for("Hindi", "calm_clear") == "hi-IN-SwaraNeural"
    assert backend.edge_voice_for("English", "warm_female").startswith("en-US")
    # Unknown personas and languages degrade to the default narrator, never crash.
    assert backend.edge_voice_for("Tamil", "nonsense") == "en-US-AndrewMultilingualNeural"
    assert backend.edge_voice_for("English", "nonsense") == "en-US-AndrewMultilingualNeural"
    # Blank language keeps the documented English default.
    assert backend.edge_voice_for("", "") == "en-US-AndrewMultilingualNeural"
    assert backend.edge_voice_for("hindi", "") == "hi-IN-MadhurNeural"


def test_edge_tts_writes_audio_only_when_it_is_playable(tmp_path: Path, monkeypatch) -> None:
    out = tmp_path / "scene.mp3"

    class _Communicate:
        def __init__(self, text, voice, rate):
            self.args = (text, voice, rate)

        async def save(self, path):
            Path(path).write_bytes(b"frame" * 400)

    monkeypatch.setattr(backend.edge_tts, "Communicate", _Communicate)
    monkeypatch.setattr(backend, "_probe_audio_duration", lambda *_a, **_k: asyncio.sleep(0, result=4.2))

    assert asyncio.run(backend._try_edge_tts("रात के तीन बजे", "Hindi", "storyteller", 1.18, out)) is True
    assert out.exists() and out.stat().st_size > 512

    # Silent / empty output is rejected and the temp file is cleaned up.
    second_out = tmp_path / "silent.mp3"
    monkeypatch.setattr(backend, "_probe_audio_duration", lambda *_a, **_k: asyncio.sleep(0, result=0.0))
    assert asyncio.run(backend._try_edge_tts("hello", "English", "storyteller", 1.0, second_out)) is False
    assert not second_out.exists()
    assert not list(tmp_path.glob("*.edge.mp3"))

    # Blank narration never reaches the network at all.
    assert asyncio.run(backend._try_edge_tts("   ", "English", "storyteller", 1.0, out)) is False


def test_edge_tts_failure_is_swallowed_into_a_retryable_false(tmp_path: Path, monkeypatch) -> None:
    out = tmp_path / "scene.mp3"

    class _Boom:
        def __init__(self, *a, **k):
            raise RuntimeError("403 from the Edge endpoint")

    monkeypatch.setattr(backend.edge_tts, "Communicate", _Boom)
    assert asyncio.run(backend._try_edge_tts("hello world", "English", "storyteller", 1.0, out)) is False
    assert not out.exists()


def test_scene_voice_falls_through_every_studio_engine_to_edge(monkeypatch, tmp_path: Path) -> None:
    async def _fail(*_a, **_k):
        return False

    async def _edge_ok(*_a, **_k):
        return True

    async def _dur(*_a, **_k):
        return 3.0

    monkeypatch.setattr(backend, "_try_chatterbox_tts", _fail)
    monkeypatch.setattr(backend, "_try_kokoro_tts", _fail)
    monkeypatch.setattr(backend, "_try_gemini_tts", _fail)
    monkeypatch.setattr(backend, "_try_edge_tts", _edge_ok)
    monkeypatch.setattr(backend, "_probe_audio_duration", _dur)

    class _Client:
        pass

    duration, words = asyncio.run(
        backend.synthesize_scene_audio(
            "Raam van mein gaya",
            "voice",
            tmp_path / "scene.mp3",
            language="Hinglish",
            voice_persona="storyteller",
            voice_speed=1.0,
            http_client=_Client(),
            locked_engine=None,
        )
    )
    assert duration == 3.0
    assert words and words[0].end_sec > words[0].start_sec


def test_free_edge_tier_is_always_the_last_voice_candidate(monkeypatch) -> None:
    monkeypatch.setattr(backend.gemini_rotator, "ordered_candidates", lambda: [])

    tried: list[str] = []

    async def _record(*args, **kwargs):
        tried.append(str(kwargs.get("locked_engine")))
        raise RuntimeError("force the wrapper to move on")

    monkeypatch.setattr(backend, "synthesize_scene_audio", _record)
    scenes = [backend.SceneScript(narration="रात के तीन बजे", visual_keyword="night street")]
    with pytest.raises(RuntimeError, match="All voice synthesis engines failed"):
        asyncio.run(
            backend.synthesize_scenes_with_locked_voice(
                scenes=scenes,
                voice="hi-IN-MadhurNeural",
                workdir=Path(tempfile.mkdtemp()),
                language="Hindi",
                voice_persona="storyteller",
                voice_speed=1.0,
                http_client=object(),
            )
        )
    # Every studio engine was tried and the free Azure tier was the last one standing.
    assert tried[-1] == "edge"
    assert tried[0] in ("chatterbox", "kokoro")


# ---------------------------------------------------------------------------
# HTTP API contract used by the Android app
# ---------------------------------------------------------------------------


def _client():
    from fastapi.testclient import TestClient

    return TestClient(backend.app)


def test_health_reports_queue_and_key_counts() -> None:
    response = _client().get("/health")
    assert response.status_code == 200
    body = response.json()
    assert body["status"] == "ok"
    for key in (
        "active_renders",
        "max_concurrent_renders",
        "queued_jobs",
        "gemini_keys_configured",
        "pexels_keys_configured",
        "cached_media_files",
        "max_videos_per_hour",
    ):
        assert key in body


def test_generate_requires_a_usable_device_header() -> None:
    client = _client()
    payload = {"text": "doremon story bnao", "language": "Hinglish", "aspect_ratio": "9:16"}

    missing = client.post("/generate", json=payload)
    assert missing.status_code == 400
    assert "X-Device-ID" in missing.json()["detail"]

    injected = client.post("/generate", json=payload, headers={"X-Device-ID": "a;b drop table"})
    assert injected.status_code == 400


def test_generate_rejects_invalid_bodies_before_queueing() -> None:
    client = _client()
    bad = client.post(
        "/generate",
        json={"text": "ok topic", "language": "Hindi", "aspect_ratio": "9:16", "mode": "hologram"},
        headers={"X-Device-ID": "bideo-testdevice"},
    )
    assert bad.status_code == 422

    blank = client.post(
        "/generate",
        json={"text": "   ", "language": "Hindi", "aspect_ratio": "9:16"},
        headers={"X-Device-ID": "bideo-testdevice"},
    )
    assert blank.status_code == 422


@pytest.fixture
def gemini_key() -> Iterator[str]:
    """Temporarily give the rotator one key so endpoints get past the 503 gate."""
    saved = list(backend.gemini_rotator._keys)
    backend.gemini_rotator._keys[:] = ["test-gemini-key"]
    try:
        yield "test-gemini-key"
    finally:
        backend.gemini_rotator._keys[:] = saved


def test_generate_refuses_work_when_the_server_has_no_keys() -> None:
    saved = list(backend.gemini_rotator._keys)
    backend.gemini_rotator._keys[:] = []
    try:
        response = _client().post(
            "/generate",
            json={"text": "space facts", "language": "English", "aspect_ratio": "16:9"},
            headers={"X-Device-ID": "bideo-testdevice"},
        )
        assert response.status_code == 503
        assert "GEMINI_API_KEYS" in response.json()["detail"]
    finally:
        backend.gemini_rotator._keys[:] = saved


def test_generate_returns_a_job_id_and_queue_position(gemini_key, monkeypatch) -> None:
    spawned: list[str] = []

    def _fake_spawn(job, base_url):
        spawned.append(f"{job.job_id}@{base_url}")

    async def _allow(_device_id):
        return True, 0

    monkeypatch.setattr(backend.rate_limiter, "check_and_consume", _allow)
    monkeypatch.setattr(backend.queue_manager, "spawn_job", _fake_spawn)

    response = _client().post(
        "/generate",
        json={
            "text": "Raat ke teen baje sheher mein sannata tha",
            "language": "Hinglish",
            "aspect_ratio": "9:16",
            "voice_persona": "storyteller",
            "target_scenes": 8,
        },
        headers={"X-Device-ID": "bideo-testdevice"},
    )
    assert response.status_code == 200
    body = response.json()
    assert len(body["job_id"]) >= 6
    assert body["queue_position"] >= 0
    # Exactly one job was handed to the render queue.
    assert len(spawned) == 1
    assert spawned[0].startswith(body["job_id"] + "@")


def test_generate_honours_the_fair_use_limit(gemini_key, monkeypatch) -> None:
    async def _deny(_device_id):
        return False, 45

    monkeypatch.setattr(backend.rate_limiter, "check_and_consume", _deny)
    response = _client().post(
        "/generate",
        json={"text": "space facts", "language": "English", "aspect_ratio": "16:9"},
        headers={"X-Device-ID": "bideo-testdevice"},
    )
    assert response.status_code == 429
    assert response.headers.get("retry-after") == "45"
    assert "videos/hour" in response.json()["detail"]


def test_generate_does_not_run_a_renders_before_the_queue_accepts_it(gemini_key, monkeypatch) -> None:
    """A full queue must be rejected before any job record or file is created."""
    async def _no_capacity():
        return False

    spawned: list = []
    monkeypatch.setattr(backend.queue_manager, "has_queue_capacity", _no_capacity)
    monkeypatch.setattr(backend.queue_manager, "spawn_job", lambda *_a: spawned.append(1))

    response = _client().post(
        "/generate",
        json={"text": "space facts", "language": "English", "aspect_ratio": "16:9"},
        headers={"X-Device-ID": "bideo-testdevice"},
    )
    assert response.status_code == 503
    assert "queue is currently full" in response.json()["detail"]
    assert spawned == []


def test_status_endpoint_validates_and_reports_missing_jobs() -> None:
    client = _client()
    assert client.get("/status/not-a-real-job-id!!").status_code == 400
    missing = client.get("/status/" + ("a" * 32))
    assert missing.status_code == 404
    assert "not found" in missing.json()["detail"].lower()


def test_unknown_style_strings_fall_back_instead_of_failing_a_rend() -> None:
    """Pickers evolve faster than the backend: a value it has never seen must not break."""
    base = {"text": "topic", "language": "Hindi", "aspect_ratio": "9:16"}
    for field, odd_value in (
        ("caption_style", "bubble"),
        ("text_style", "comic_sans"),
        ("scene_animation", "spin"),
        ("voice_persona", "dj"),
        ("bgm_mood", "metal"),
        ("style", "vhs"),
    ):
        request = backend.GenerateRequest(**{**base, field: odd_value})
        assert getattr(request, field) == odd_value

    # The consumers resolve every one of those to their safest default.
    assert backend.edge_voice_for("English", "dj") == backend.edge_voice_for("English", "storyteller")
    words = [backend.WordTiming(text="रात", start_sec=0.0, end_sec=0.6)]
    ass = build_ass_with_styles(words, caption_style="bubble", text_style="comic_sans", language="Hindi")
    assert "Noto Sans Devanagari" in ass


def build_ass_with_styles(words, caption_style: str, text_style: str, language: str) -> str:
    out = Path(tempfile.mkdtemp()) / "caps.ass"
    backend.build_ass_subtitles(
        all_words=words,
        width=720,
        height=1280,
        output_ass=out,
        language=language,
        caption_style=caption_style,
        text_style=text_style,
    )
    return out.read_text(encoding="utf-8")


def test_hindi_captions_get_a_devanagari_font() -> None:
    words = [
        backend.WordTiming(text="रात", start_sec=0.0, end_sec=0.5),
        backend.WordTiming(text="तीन", start_sec=0.5, end_sec=1.0),
    ]
    hindi = build_ass_with_styles(words, "pop", "bold", "Hindi")
    english = build_ass_with_styles(words, "pop", "bold", "English")
    assert "Noto Sans Devanagari" in hindi
    assert "Noto Sans Devanagari" not in english
    assert "DejaVu Sans" in english
    for body in (hindi, english):
        assert "[Script Info]" in body and "[Events]" in body
        assert "Dialogue:" in body


def test_caption_text_escapes_ass_control_sequences() -> None:
    words = [backend.WordTiming(text="open" + chr(123) + "brace} close", start_sec=0.0, end_sec=0.4)]
    body = build_ass_with_styles(words, "pop", "bold", "English")
    events = body.split("[Events]")[1]
    assert "open" + chr(123) + "brace" not in events


# ---------------------------------------------------------------------------
# Hinglish: Roman subtitles, spoken Hindi
# ---------------------------------------------------------------------------


def _record_voice_engine(monkeypatch, captured: dict) -> None:
    """Make the first studio engine succeed and remember exactly what text it was asked to speak."""

    async def _chatterbox(client, narration, language, voice_persona, voice_speed, output_mp3, genre=""):
        captured["spoken"] = narration
        captured["language"] = language
        output_mp3.write_bytes(b"\xff\xfb\x90\x64" * 512)
        return True

    async def _dur(_path):
        return 2.0

    monkeypatch.setattr(backend, "_try_chatterbox_tts", _chatterbox)
    monkeypatch.setattr(backend, "_probe_audio_duration", _dur)


def test_hinglish_scene_speaks_devanagari_but_captions_stay_roman(monkeypatch, tmp_path: Path) -> None:
    captured: dict = {}
    _record_voice_engine(monkeypatch, captured)
    scenes = [
        backend.SceneScript(
            narration="Raat me achanak magic hua",
            voiceover_narration="रात में अचानक मैजिक हुआ",
            visual_keyword="night street",
        )
    ]

    audio, durations, offsets, words = asyncio.run(
        backend.synthesize_scenes_with_locked_voice(
            scenes=scenes,
            voice="hi-IN-MadhurNeural",
            workdir=tmp_path,
            language="Hinglish",
            voice_persona="storyteller",
            voice_speed=1.0,
            http_client=object(),
        )
    )

    assert captured["spoken"] == "रात में अचानक मैजिक हुआ"
    assert captured["language"] == "Hinglish"
    # Subtitles are built from the on-screen Roman words, never from the spoken Hindi line.
    assert [word.text for word in words] == ["Raat", "me", "achanak", "magic", "hua"]
    assert durations == [2.0] and offsets == [0.0] and len(audio) == 1


def test_scene_without_voiceover_still_speaks_its_narration(monkeypatch, tmp_path: Path) -> None:
    captured: dict = {}
    _record_voice_engine(monkeypatch, captured)
    scenes = [backend.SceneScript(narration="Rok de zamana", visual_keyword="city")]

    asyncio.run(
        backend.synthesize_scenes_with_locked_voice(
            scenes=scenes,
            voice="hi-IN-MadhurNeural",
            workdir=tmp_path,
            language="Hinglish",
            voice_persona="storyteller",
            voice_speed=1.0,
            http_client=object(),
        )
    )

    assert captured["spoken"] == "Rok de zamana"


def test_hindi_and_english_never_get_a_second_transliteration_pass(gemini_key, monkeypatch) -> None:
    calls: list[list[str]] = []
    script = backend.StoryScript(
        scenes=[backend.SceneScript(narration="Rok de zamana", visual_keyword="city")]
    )

    monkeypatch.setattr(backend, "_call_gemini_sync", lambda *_a, **_k: script)
    monkeypatch.setattr(
        backend,
        "_call_gemini_transliteration_sync",
        lambda api_key, lines: calls.append(list(lines)) or [""] * len(lines),
    )

    for language in ("Hindi", "English"):
        generated = asyncio.run(
            backend.generate_story_script("script_to_video", "Rok de zamana", language, "9:16")
        )
        assert generated.scenes[0].voiceover_narration == ""
    assert calls == []

    asyncio.run(backend.generate_story_script("script_to_video", "Rok de zamana", "Hinglish", "9:16"))
    assert calls == [["Rok de zamana"]]


def test_missing_hinglish_voiceovers_are_filled_by_one_extra_pass(monkeypatch) -> None:
    def _fake_transliterate(api_key, lines):
        assert lines == ["Raat me achanak magic hua"]
        return ["रात में अचानक मैजिक हुआ"]

    monkeypatch.setattr(backend, "_call_gemini_transliteration_sync", _fake_transliterate)
    script = backend.StoryScript(
        scenes=[
            backend.SceneScript(
                narration="Raat me achanak magic hua",
                visual_keyword="night street",
            )
        ]
    )

    filled = asyncio.run(backend._ensure_hinglish_voiceovers(script, "key"))

    assert filled.scenes[0].narration == "Raat me achanak magic hua"
    assert filled.scenes[0].voiceover_narration == "रात में अचानक मैजिक हुआ"


def test_failed_transliteration_leaves_the_scene_speakable(monkeypatch) -> None:
    # A short/partial answer must never drop the scene or blank its subtitle text.
    monkeypatch.setattr(backend, "_call_gemini_transliteration_sync", lambda api_key, lines: [""])
    script = backend.StoryScript(
        scenes=[backend.SceneScript(narration="Rok de zamana", visual_keyword="city")]
    )

    unchanged = asyncio.run(backend._ensure_hinglish_voiceovers(script, "key"))

    assert unchanged.scenes[0].narration == "Rok de zamana"
    assert unchanged.scenes[0].voiceover_narration == ""
