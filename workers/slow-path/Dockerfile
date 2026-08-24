# The default filename on purpose -- Render (and most hosts that build
# straight from a repo) auto-detect a file named exactly "Dockerfile" and
# don't reliably expose a way to point at a different one, so this is the
# variant that needs to work with zero extra configuration: downloads the
# GGUF model during the build (a RUN step, becoming part of the built
# image the same way fast-path's smaller ONNX files are COPY'd in) rather
# than relying on a bind mount, since most free-tier hosts have no
# persistent disk to bind-mount from anyway.
#
# For local dev / an Oracle-style VM, see Dockerfile.local instead
# (bind-mounts workers/slow-path/models/ at runtime so rebuilding on a
# code change doesn't also rebuild/push a ~470MB layer) -- that's what
# infra/docker-compose.yml actually builds. See choices.md for the full
# story, including why this used to be the other way around.
FROM python:3.11-slim

WORKDIR /srv

COPY requirements.txt .
RUN pip install --no-cache-dir -r requirements.txt

COPY app ./app

# Same repo_id/filename choices.md records for the original local
# download -- see "Model: Qwen2.5-0.5B-Instruct-GGUF, Q4_K_M quant".
RUN python -c "from huggingface_hub import hf_hub_download; hf_hub_download(repo_id='Qwen/Qwen2.5-0.5B-Instruct-GGUF', filename='qwen2.5-0.5b-instruct-q4_k_m.gguf', local_dir='/srv/models')"

ENV MODEL_PATH=/srv/models/qwen2.5-0.5b-instruct-q4_k_m.gguf
EXPOSE 8002

CMD uvicorn app.main:app --host 0.0.0.0 --port ${PORT:-8002}
