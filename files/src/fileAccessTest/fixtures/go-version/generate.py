#!/usr/bin/env python3
"""Regenerate the Go 1.25+ executable fixtures on Linux/amd64 (Python 3.12+)."""

import argparse
import hashlib
import json
import os
from pathlib import Path
import platform
import shutil
import subprocess
import tarfile
import tempfile
import urllib.request


SOURCE = Path(__file__).resolve().parent
OUTPUT = SOURCE.parent.parent / "resources" / "go-version-tc"
TARGETS = [(goos, arch) for goos in ("darwin", "linux", "windows")
           for arch in ("amd64", "arm64")]
BUILD_FLAGS = ["-trimpath", "-buildvcs=false", "-ldflags=-s -w"]


def sha256(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def toolchain(spec, cache, offline):
    archive = cache / spec["url"].rsplit("/", 1)[1]
    if not archive.exists():
        if offline:
            raise RuntimeError(f"Missing cached archive: {archive}")
        print(f"Downloading {spec['url']}", flush=True)
        temporary = archive.with_suffix(".download")
        try:
            with urllib.request.urlopen(spec["url"], timeout=60) as response:
                with temporary.open("wb") as destination:
                    shutil.copyfileobj(response, destination)
            if (temporary.stat().st_size != spec["size_bytes"]
                    or sha256(temporary) != spec["sha256"]):
                raise RuntimeError(f"Archive verification failed: {spec['version']}")
            temporary.replace(archive)
        finally:
            temporary.unlink(missing_ok=True)
    if archive.stat().st_size != spec["size_bytes"] or sha256(archive) != spec["sha256"]:
        raise RuntimeError(f"Cached archive verification failed: {archive}")
    # Keep SDKs and compiled packages outside the repository for repeat generation.
    sdk = cache / spec["version"]
    go = sdk / "go" / "bin" / "go"
    if not go.is_file():
        with tarfile.open(archive) as distribution:
            distribution.extractall(sdk, filter="data")
    return go


def environment(cache, goos="linux", arch="amd64"):
    # Avoid inheriting machine-specific Go flags, workspaces or toolchain selection.
    env = {key: value for key, value in os.environ.items()
           if not key.startswith(("GO", "CGO"))}
    env.update({
        "GOENV": "off", "GOWORK": "off", "GOTOOLCHAIN": "local",
        "GOPROXY": "off", "GOSUMDB": "off", "GOFLAGS": "",
        "CGO_ENABLED": "0", "GOOS": goos, "GOARCH": arch,
        "GOAMD64": "v1", "GOARM64": "v8.0", "GOMAXPROCS": "2",
        "GOCACHE": str(cache / "build-cache"), "GOPATH": str(cache / "gopath"),
    })
    return env


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--cache-dir", type=Path,
                        default=Path(tempfile.gettempdir()) / "executables-go-fixtures")
    parser.add_argument("--offline", action="store_true",
                        help="Require the pinned SDK archives to be cached already")
    args = parser.parse_args()
    if platform.system() != "Linux" or platform.machine() not in ("x86_64", "amd64"):
        parser.error("The pinned SDK archives require a Linux/amd64 host")
    cache = args.cache_dir.resolve()
    cache.mkdir(parents=True, exist_ok=True)
    lock = json.loads((SOURCE / "toolchains.json").read_text())
    sdks = [(spec, toolchain(spec, cache, args.offline)) for spec in lock["toolchains"]]
    host_env = environment(cache)
    for spec, go in sdks:
        actual = subprocess.check_output([str(go), "version"], env=host_env, text=True).strip()
        if actual != f"go version {spec['version']} linux/amd64":
            raise RuntimeError(f"Unexpected toolchain: {actual}")

    OUTPUT.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="go-fixture-", dir=cache) as temporary:
        staging = Path(temporary)
        inspector = staging / "inspect"
        subprocess.run([str(sdks[-1][1]), "build", *BUILD_FLAGS,
                        "-o", str(inspector), "./inspect"],
                       cwd=SOURCE, env=host_env, check=True)
        fixtures = []
        for spec, go in sdks:
            minor = ".".join(spec["version"].removeprefix("go").split(".")[:2])
            for goos, arch in TARGETS:
                filename = f"hello_{minor}_{goos}_{arch}"
                if goos == "windows":
                    filename += ".exe"
                executable = staging / filename
                subprocess.run([str(go), "build", *BUILD_FLAGS,
                                "-o", str(executable), "."],
                               cwd=SOURCE, env=environment(cache, goos, arch), check=True)
                info = json.loads(subprocess.check_output([str(inspector), str(executable)]))
                settings = {entry["Key"]: entry["Value"] for entry in info["Settings"]}
                if not (
                    info["GoVersion"] == spec["version"]
                    and info["Path"] == "example.com/executables/go-version-fixture"
                    and info["Main"]["Path"] == info["Path"]
                    and info["Main"]["Version"] == "(devel)"
                    and not info.get("Deps")
                    and settings["GOOS"] == goos and settings["GOARCH"] == arch
                ):
                    raise RuntimeError(f"Unexpected build information: {filename}")
                fixtures.append({
                    "file": filename,
                    "sha256": sha256(executable),
                    "size_bytes": executable.stat().st_size,
                    "build_info": info,
                })
                print(f"{filename}: {executable.stat().st_size:,} bytes", flush=True)

        # Publish only after every executable passes the standard-library reader.
        for fixture in fixtures:
            shutil.copyfile(staging / fixture["file"], OUTPUT / fixture["file"])
        manifest = {
            "toolchains": lock,
            "source_sha256": {name: sha256(SOURCE / name)
                              for name in ("main.go", "go.mod", "inspect/main.go")},
            "build_flags": BUILD_FLAGS,
            "environment": {"CGO_ENABLED": "0", "GOAMD64": "v1", "GOARM64": "v8.0"},
            "build_info_reader": {"package": "debug/buildinfo", "go_version": sdks[-1][0]["version"]},
            "fixtures": fixtures,
        }
        (OUTPUT / "manifest.json").write_text(json.dumps(manifest, indent=2) + "\n")
    print(f"Generated {len(fixtures)} fixtures ({sum(f['size_bytes'] for f in fixtures):,} bytes)")


if __name__ == "__main__":
    main()
