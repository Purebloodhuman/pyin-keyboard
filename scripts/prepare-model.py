"""Fetch the pinned Freococo ONNX export for bundling with the Android app."""
import hashlib
import os
from pathlib import Path
import shutil
from urllib.request import urlopen

dest = Path(__file__).resolve().parents[1] / "app/src/main/assets/freococo.onnx"
expected = "07f445eb6fd7b558e3d59accd8bdbd579f4af13ef15cd2efb8d271eca0209a3c"
source = ("https://huggingface.co/thura2/freococo-myanmar-asr-onnx/resolve/"
          "e5041e673745d9fcd62872710820c22d8ccb9307/freococo.onnx")

def digest(path):
    with path.open("rb") as stream:
        checksum = hashlib.sha256()
        for block in iter(lambda: stream.read(1024 * 1024), b""):
            checksum.update(block)
        return checksum.hexdigest()

if not dest.exists() or digest(dest) != expected:
    dest.parent.mkdir(parents=True, exist_ok=True)
    part = dest.with_suffix(".part")
    with urlopen(source, timeout=90) as response, part.open("wb") as out:
        shutil.copyfileobj(response, out)
    if digest(part) != expected:
        raise SystemExit("Downloaded model failed checksum verification.")
    os.replace(part, dest)
print("Offline Burmese model verified.")
