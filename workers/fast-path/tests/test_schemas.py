"""Boundary tests for the pydantic request schemas -- these constraints are
what the gateway's admin API (BatchConfigRequest) and public API
(ClassifyRequest) rely on to keep inputs sane; a silently loosened Field
constraint here would be invisible without a test.
"""
import pytest
from pydantic import ValidationError

from app.schemas import BatchConfigRequest, ClassifyRequest


def test_classify_request_rejects_empty_texts_list():
    with pytest.raises(ValidationError):
        ClassifyRequest(texts=[])


def test_classify_request_rejects_more_than_64_texts():
    with pytest.raises(ValidationError):
        ClassifyRequest(texts=["x"] * 65)


def test_classify_request_accepts_up_to_64_texts():
    request = ClassifyRequest(texts=["x"] * 64)
    assert len(request.texts) == 64


@pytest.mark.parametrize("max_batch", [0, -1, 1025])
def test_batch_config_rejects_out_of_range_max_batch(max_batch):
    with pytest.raises(ValidationError):
        BatchConfigRequest(max_batch=max_batch, max_wait_ms=10)


@pytest.mark.parametrize("max_wait_ms", [-1, 5001])
def test_batch_config_rejects_out_of_range_max_wait_ms(max_wait_ms):
    with pytest.raises(ValidationError):
        BatchConfigRequest(max_batch=16, max_wait_ms=max_wait_ms)


def test_batch_config_accepts_boundary_values():
    low = BatchConfigRequest(max_batch=1, max_wait_ms=0)
    high = BatchConfigRequest(max_batch=1024, max_wait_ms=5000)
    assert low.max_batch == 1
    assert high.max_wait_ms == 5000
