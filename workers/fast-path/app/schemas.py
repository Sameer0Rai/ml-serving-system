from pydantic import BaseModel, Field


class ClassifyRequest(BaseModel):
    texts: list[str] = Field(..., min_length=1, max_length=64)


class ClassifyResult(BaseModel):
    label: str
    label_id: int
    score: float


class ClassifyResponse(BaseModel):
    results: list[ClassifyResult]
    model_version: str
    latency_ms: float


class BatchConfigRequest(BaseModel):
    max_batch: int = Field(..., ge=1, le=1024)
    max_wait_ms: float = Field(..., ge=0, le=5000)


class BatchStatsResponse(BaseModel):
    max_batch: int
    max_wait_ms: float
    total_batches: int
    total_items: int
    avg_batch_size: float
