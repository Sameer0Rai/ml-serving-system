FROM python:3.11-slim

WORKDIR /srv

COPY requirements.txt .
RUN pip install --no-cache-dir -r requirements.txt

COPY app ./app
COPY models ./models

ENV MODEL_DIR=/srv/models/clinc150-minilm-onnx-int8
EXPOSE 8001

# Shell form (not exec form) specifically so $PORT expands -- Render (and
# most PaaS Docker hosts) inject PORT at runtime and expect the container
# to bind to it; the :-8001 fallback keeps `docker run`/docker-compose
# local usage (which never sets PORT) working exactly as before.
CMD uvicorn app.main:app --host 0.0.0.0 --port ${PORT:-8001}
