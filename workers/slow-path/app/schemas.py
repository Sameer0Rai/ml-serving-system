from pydantic import BaseModel, Field


class GenerateRequest(BaseModel):
    prompt: str = Field(..., min_length=1, max_length=4000)
    max_tokens: int = Field(128, ge=1, le=512)
    temperature: float = Field(0.7, ge=0.0, le=2.0)


class TokenChunk(BaseModel):
    token: str
    index: int


class GenerateDoneEvent(BaseModel):
    done: bool = True
    model_version: str
    latency_ms: float
    tokens_generated: int
