FROM python:3.11-slim

WORKDIR /srv

COPY requirements.txt .
RUN pip install --no-cache-dir -r requirements.txt

COPY app ./app

# Unlike fast-path (23MB int8 ONNX baked into the image via COPY models),
# the GGUF here is ~470MB -- bind-mounted at runtime instead (see
# infra/docker-compose.yml) so rebuilding the image doesn't rebuild/push a
# huge layer every time.
ENV MODEL_PATH=/srv/models/qwen2.5-0.5b-instruct-q4_k_m.gguf
EXPOSE 8002

# Shell form (not exec form) specifically so $PORT expands -- see
# fast-path/Dockerfile's identical comment.
CMD uvicorn app.main:app --host 0.0.0.0 --port ${PORT:-8002}
