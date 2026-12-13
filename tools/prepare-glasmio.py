#!/usr/bin/env python3
"""Pin official Glasmio AARs and remove separately licensed artwork from the preview."""
from hashlib import sha256
from io import BytesIO
from pathlib import Path
from urllib.request import urlopen
from zipfile import ZIP_DEFLATED, ZipFile

VERSION = "0.1.6"
HASHES = {
    "core": "e85e2558cbd468b84057b34e8a4c6f7ee03ee66d6422f0f730c33691b3c89bb7",
    "glass": "c4336b073c6470034f0cd5c4c2559d4eed567385c75455b82f39e50c30a19d78",
    "icons": "fe2e69d9e0f01b781f606b27db7e61288d590b256c94dc47d705120e2a755408",
    "ui": "3240c32356d79ee89d60432ecfaaf5dd9c2ee01d8e9f839d94487d0c8ddade9d",
    "scaffold": "e25d85d2cd64c07b46a929559e59756eee7909df67f0a7b84a9b1dcf27e2a0f8",
    "preference": "e7cfcd7f6e00c50491632758551c8693317f113a38879a111cab5422d806eb2a",
}
ARTWORK_PREFIXES = ("glasmio_tapback_", "glasmio_adaptive_audio", "glasmio_listening_")
BASE = "https://repo.maven.apache.org/maven2/io/github/neoruaa/glasmio"
OUTPUT = Path(__file__).resolve().parents[1] / "third-party/glasmio-maven/io/github/neoruaa/glasmio"


def fetch(url: str) -> bytes:
    with urlopen(url, timeout=120) as response:
        return response.read()


def strip_artwork(data: bytes, destination: Path) -> None:
    with ZipFile(BytesIO(data)) as upstream, ZipFile(destination, "w", compresslevel=6) as output:
        for member in upstream.infolist():
            name = member.filename
            leaf = Path(name).name
            if name.startswith("assets/glasmio/sfcompose/") or leaf.startswith(ARTWORK_PREFIXES):
                continue
            raw = upstream.read(member)
            if name in ("R.txt", "public.txt"):
                raw = b"".join(line for line in raw.splitlines(keepends=True)
                               if not any(prefix.encode() in line for prefix in ARTWORK_PREFIXES))
            output.writestr(member, raw, compress_type=ZIP_DEFLATED)


for module, expected_sha256 in HASHES.items():
    artifact = f"glasmio-{module}"
    name = f"{artifact}-{VERSION}"
    output = OUTPUT / artifact / VERSION
    output.mkdir(parents=True, exist_ok=True)
    url = f"{BASE}/{artifact}/{VERSION}/{name}"
    aar = fetch(url + ".aar")
    if sha256(aar).hexdigest() != expected_sha256:
        raise SystemExit(f"{name}: official AAR checksum mismatch")
    (output / f"{name}.pom").write_bytes(fetch(url + ".pom"))
    destination = output / f"{name}.aar"
    if module in ("icons", "ui"):
        strip_artwork(aar, destination)
    else:
        destination.write_bytes(aar)
    print(f"{name} {sha256(destination.read_bytes()).hexdigest()}")
