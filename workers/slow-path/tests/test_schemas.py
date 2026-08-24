"""Boundary tests for GenerateRequest -- max_tokens=512 in particular is
what keeps a single request bounded under slow-path's ~1 concurrency
ceiling (see docs/PLAN.md); a silently loosened bound here would be
invisible without a test.
"""
import pytest
from pydantic import ValidationError

from app.schemas import GenerateRequest


def test_defaults_match_the_documented_values():
    request = GenerateRequest(prompt="hello")
    assert request.max_tokens == 128
    assert request.temperature == 0.7


def test_rejects_empty_prompt():
    with pytest.raises(ValidationError):
        GenerateRequest(prompt="")


def test_rejects_prompt_over_4000_chars():
    with pytest.raises(ValidationError):
        GenerateRequest(prompt="x" * 4001)


@pytest.mark.parametrize("max_tokens", [0, -1, 513])
def test_rejects_out_of_range_max_tokens(max_tokens):
    with pytest.raises(ValidationError):
        GenerateRequest(prompt="hi", max_tokens=max_tokens)


@pytest.mark.parametrize("temperature", [-0.1, 2.1])
def test_rejects_out_of_range_temperature(temperature):
    with pytest.raises(ValidationError):
        GenerateRequest(prompt="hi", temperature=temperature)


def test_accepts_boundary_values():
    request = GenerateRequest(prompt="x" * 4000, max_tokens=512, temperature=2.0)
    assert len(request.prompt) == 4000
    assert request.max_tokens == 512
    assert request.temperature == 2.0
