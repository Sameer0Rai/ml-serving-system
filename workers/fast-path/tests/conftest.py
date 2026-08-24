import sys
from pathlib import Path

# Ensure the "app" package (workers/fast-path/app) is importable regardless
# of the directory pytest is invoked from.
sys.path.insert(0, str(Path(__file__).resolve().parent.parent))
