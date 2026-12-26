"""Unit tests for the pure helpers that guard the render pipeline.

These avoid network access and FFmpeg entirely — they cover the input-validation and
path/URL-safety logic that the rendering pipeline relies on.
"""

from __future__ import annotations

import asyncio
from pathlib import Path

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
