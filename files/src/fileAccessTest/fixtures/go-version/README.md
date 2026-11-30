# Go version fixtures

`main.go` generates the Go 1.25, 1.26 and 1.27 executables in
`../../resources/go-version-tc`. Each version covers Darwin, Linux and Windows
on amd64 and arm64. The tests read these committed files; they do not install Go,
download dependencies or execute the fixtures.

## Regenerate

On Linux/amd64 with Python 3.12 or newer, run from the repository root:

```sh
python3 files/src/fileAccessTest/fixtures/go-version/generate.py
```

The generator downloads the official SDK archives pinned in `toolchains.json`,
checks their SHA-256 and size, and keeps SDKs and compilation caches outside the
repository. Use `--cache-dir /path/to/cache` to choose the cache directory and
`--offline` to require previously downloaded archives. Go module downloads and
automatic toolchain switching are disabled throughout compilation.

The program uses built-in `println` to keep the binaries small. `-s -w` strips
symbol tables and DWARF; the executable layout, runtime and Go build information
remain intact. `-trimpath`, `-buildvcs=false`, disabled cgo and fixed architecture
levels make the output independent of the checkout path and local Git state.

`../../resources/go-version-tc/manifest.json` records the source hashes, pinned
toolchains, build flags, executable hashes and complete `debug/buildinfo.ReadFile`
results. The generator validates every executable with that standard-library
reader before replacing the committed fixtures. `toolchains.json` records the
latest stable patch in each selected release line as verified on 2026-11-30.

The existing Go 1.13–1.24 fixtures are retained unchanged. Their original source
is not present in this repository, so this generator does not recreate them.

The executables include the Go runtime; its license is reproduced in
`GO-LICENSE.txt`.
