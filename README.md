<p align="center">
  <img src="assets/logo.png" width="150" alt="Prism">
</p>

<h1 align="center">Prism</h1>

<p align="center">
  A mod pack loader for <strong>Hill Climb Racing 2</strong>.
</p>

<p align="center">
  <a href="LICENSE"><img src="https://img.shields.io/github/license/vekendian/prism" alt="License"></a>
  <a href="https://github.com/vekendian/prism/actions/workflows/build.yml"><img src="https://github.com/vekendian/prism/actions/workflows/build.yml/badge.svg?branch=main" alt="Build"></a>
  <img src="https://img.shields.io/badge/Android-7.0%2B-3DDC84?logo=android&amp;logoColor=white" alt="Android 7.0+">
  <img src="https://img.shields.io/badge/Kotlin-2.0-7F52FF?logo=kotlin&amp;logoColor=white" alt="Kotlin 2.0">
</p>

Prism installs community mod packs into Hill Climb Racing 2. It runs on stock
Android, does not modify the game APK, and operates on the game's existing data
directory. Packs use a simple, predictable format: a `manifest.json` plus the
files to replace.

Packs can be installed with root, or without it when the game runs inside a
virtual-space container. In root mode Prism performs every access through `su`
and returns the game's ownership and SELinux labels when the operation ends. In
both modes it checks what it is about to change and keeps a snapshot of the
affected packages.

## Features

- **Two access modes.** Root through Magisk, KernelSU, KernelSU Next, APatch,
  SuperSU or a plain `su`; or no root at all inside a virtual space.
- **One root shell per session.** Prism opens a single persistent shell,
  preferably with `--mount-master`, verifies it with `id -u`, and runs every read
  and write through it. The game's data directory is never set to mode 777 or
  relabeled while the game is reading it.
- **Detection with a report.** Literal slots, `/data/user` globs, `dumpsys
  package`, `pm dump`, a bounded `find` and `/data/user_de` are all tried, and
  every candidate is checked three ways (`[ -d ]`, `ls -d`, `cd`). If detection
  fails, the scan report shows exactly what the root shell saw.
- **One pack format, three layouts.** `package/`, flat, and real-structure
  packs, including `.zip` installs and global JSON routing, all resolved against
  the game's own package index.
- **Safe installs.** Checksums, `.prism` tracking, conflict detection, numeric
  pack priority, and automatic rollback when an operation fails.
- **Offline tutorial.** A bundled **Learn Prism** screen explains how the game
  resolves assets, texture and format conventions, the JSON encryption caveat,
  pack layouts, install/reorder/rollback and troubleshooting. No network is used.
- **Material You UI.** Jetpack Compose, dynamic color on Android 12+, a lavender
  palette below, and a home screen that states the situation: **Ready**,
  **Root needed**, **Game data not found** or **Game not installed**.

## Requirements

- Android 7.0 (API 24) or newer.
- Hill Climb Racing 2 installed.
- Root access, **or** Prism and the game running in the same virtual-space
  container (parallel-space or app-cloner app). Plain Android does not allow one
  app to read another app's data, so one of the two is required.

## Installation

APKs are published through
[GitHub Releases](https://github.com/vekendian/prism/releases) and as artifacts
of the latest successful
[build run](https://github.com/vekendian/prism/actions/workflows/build.yml).

| Build | File | Notes |
| --- | --- | --- |
| Debug | `prism-debug.apk` (CI) / `app-debug.apk` (local) | Signed with the standard Android debug key; installs directly. |
| Release | `prism-release-unsigned.apk` (CI) / `app-release-unsigned.apk` (local) | Unsigned; sign it with your own keystore before installing. |

```bash
adb install prism-debug.apk
```

To sign the release build yourself:

```bash
apksigner sign --ks my-release.keystore --out prism-release.apk prism-release-unsigned.apk
```

## Usage

1. Launch Prism. It detects root and the game, then shows a single status card
   with the install path and the next action.
2. Pick an access mode. In root mode, grant the `su` prompt once; Prism keeps the
   shell for the whole session. In virtual-space mode, Prism locates the game's
   `content_cache` inside the container, with manual path entry as a fallback.
3. Open the mod loader and add a pack: **Browse folder**, **Browse .zip**, or
   **Enter a path**.
4. **Validate** runs the full pipeline without changing the game's files;
   **Install** applies the pack. Installed packs can be reordered by priority
   (higher wins; a new pack defaults to one above the current maximum) or
   uninstalled.
5. **Learn Prism** on the home screen opens the bundled offline tutorial, from
   asset resolution through pack creation and recovery.
6. The in-app console shows the live log, and the root setup screen produces a
   scan report you can copy into a bug report.

## Mod packs

A pack is a `manifest.json` and a tree of replacement files. The recommended
layout puts the assets under `package/`:

```text
CoolModPack/
├── manifest.json
└── package/
    └── textures/cars/jeep/epic/jeep_evil_epic/chassis.png
```

```json
{
  "manifestVersion": 1,
  "id": "com.example.coolpack",
  "name": "Cool Mod Pack",
  "version": "1.0.0",
  "author": "Author",
  "description": "What the pack changes.",
  "minGameVersion": "1.73.0"
}
```

| Field | Required | Notes |
| --- | --- | --- |
| `id` | yes | Unique pack identifier; used for tracking and uninstall. |
| `name` | no | Display name; defaults to `id`. |
| `manifestVersion` | no | Format version, currently `1`. |
| `version` | no | Pack version string. |
| `author` | no | Shown in pack metadata. |
| `description` | no | Short summary of the pack. |
| `minGameVersion` | no | Minimum HCR2 version the pack targets. |

Pack priority is not a manifest field: it is assigned per installed pack
(defaulting to one above the highest existing priority) and stored in the game's
`packages/.prism` tracking file.

Prism also accepts two other layouts, and a single pack may mix all three:

- **Flat** — assets sit at the pack root, next to `manifest.json`.
- **Real-structure (legacy)** — assets live under the actual game package name,
  e.g. `packages/remote_vehicle_paints_2.zip/textures/...`.

For `package/` and flat packs, Prism matches each file against the game's own
package index and appends it to the correct package automatically. Files that
match nothing fall back into one new package named after the pack. Files under
`json/events/`, `json/seasons/` and `json/shop/` are routed to the game's shared
global directories instead of a package.

JSON assets in HCR2 1.76.0 are encrypted containers, not plain text. Prism
copies pack files verbatim and does not wrap JSON replacements in that
container; it only treats a plain top-level JSON array from the pack as mergeable
and writes plain JSON, appending only to a parseable plain destination array.
Prefer PNG, XML plist, shaders and audio for reliable packs.

The full asset reference is in [`docs/GUIDE.md`](docs/GUIDE.md).

## How it works

**Root.** All access goes through `RootFs`, a `PrismFs` implementation backed by
the persistent shell. Files are copied, hashed and removed as root; once an
operation finishes, the written trees are handed back to the game with
`chown -R <game uid>`, `chmod 700` on directories, `chmod 600` on files and
`restorecon -R`. The shell is reopened automatically if the root manager reaps
it mid-operation.

**Detection.** Game data lives in different places on different devices: app
twins and dual apps use slots like `999`, work profiles use `10` or `11`, and
virtual-space containers nest the whole tree under a `rootfs` path. The scan
probes each candidate in order, treats a directory as present if any of the
three checks succeeds, and recognizes `/data/data/<pkg>` and
`/data/user/0/<pkg>` as the same install.

**Install pipeline.** Prism reads the game's encrypted `.packages` index,
resolves pack files into packages, rewrites the index with correct checksums,
records the change in `packages/.prism`, and snapshots the affected packages.
The AES key material the game client uses is embedded in `core/Crypto.kt`, so
the index is decrypted and re-encrypted locally. Every game package a pack
touches is renamed `prism_<name>` and owned by one pack at a time; when two
packs want the same relative path, the higher numeric priority wins and the
loser is stashed under `packages/.prism_stash/` so a later reorder can promote
it. If an operation fails, the index and directories are rolled back from the
snapshot.

**Virtual space.** With no root, Prism finds the guest's `content_cache` by
swapping its own package name for the game's, reading the container host's
`dataDir`, walking `/data/user/<slot>/`, and finally listing sibling app
directories.

The engine only ever talks to a `PrismFs`, which is why both modes share one
code path and why the install pipeline is testable off-device.

## Project layout

```text
app/                    Android app (Kotlin, Jetpack Compose)
  src/main/java/org/vekendian/prism/
    core/               engine, API, loader, builder, crypto, filesystem
    root/               su shell, provider detection, root filesystem
    game/               game location, scan parsing, install model
    ui/                 screens, view model, Material You theme
luajava/                Lua reference implementation of the format
tools/harness/          off-device JVM test harness
docs/                   mod pack guide and GitHub Pages site
examples/               sample packs
.github/workflows/      CI build and release
```

| Module | Role |
| --- | --- |
| `core/PrismEngine.kt` | Wires paths, filesystem, logger and API together. |
| `core/PrismApi.kt` | `install`, `uninstall`, `status`, `validate`, `changeOrder`. |
| `core/PrismBuilder.kt` | Install/uninstall/reorder, conflict resolution, index re-encryption, rollback. |
| `core/PrismLoader.kt` | Index decryption, manifest reading, layout scanning, zip extraction. |
| `core/PrismTracker.kt` | `.prism` tracking model. |
| `core/Crypto.kt` | AES containers for `.packages` and `gamestatus`. |
| `root/SuShell.kt` | Persistent root shell with real exit codes, reopenable. |
| `root/RootScripts.kt` | Every shell script Prism runs. |
| `root/RootFs.kt` | `PrismFs` implementation that runs through `su`. |
| `game/GameLocator.kt` | Finds HCR2 and its `content_cache` in both modes. |
| `game/RootScan.kt` | Parses scan output into installs, report and diagnostics. |
| `ui/PrismViewModel.kt` | App state, detection, shell lifetime, engine lifecycle. |

## Building

Requires JDK 17 and Android SDK 34 (set `sdk.dir` in `local.properties` or
export `ANDROID_HOME`). The build uses Gradle 8.7, AGP 8.5.2 and Kotlin 2.0.21.

```bash
./gradlew :app:assembleDebug
./gradlew :app:assembleRelease
```

Outputs:

- `app/build/outputs/apk/debug/app-debug.apk`
- `app/build/outputs/apk/release/app-release-unsigned.apk`

CI publishes the same binaries as `prism-debug.apk` and
`prism-release-unsigned.apk`. It runs on every push and pull request
([`build.yml`](.github/workflows/build.yml)), uploads both APKs as artifacts,
and publishes a GitHub release when a `v*` tag is pushed. It does not run the
harness suites.

## Testing

The engine depends only on `PrismFs`, so the install pipeline runs on a plain
JVM. The harness in `tools/harness` compiles the app's own `core/`, `root/` and
non-Android `game/` sources against a stub for `android.util.Log` and the real
`org.json`. It is a separate Gradle project, so it needs Gradle 8.x installed
(the wrapper is for the app build):

```bash
gradle -p tools/harness run         # install, uninstall, reorder, rollback
gradle -p tools/harness rootFs      # root filesystem against a local sh
gradle -p tools/harness rootEngine  # engine driven entirely through RootFs
gradle -p tools/harness scripts     # su scripts and their parsing
gradle -p tools/harness scan        # scan slots, dedupe and diagnostics
gradle -p tools/harness shell       # the persistent shell stays alive
gradle -p tools/harness allChecks   # every suite, including scan
```

The `scan` suite creates fixtures under `/data/user`, so it needs root or write
permission there; the other suites run as a normal user. UI and the real root
flow still need a device.

## Documentation

- [`docs/GUIDE.md`](docs/GUIDE.md) — mod pack format and asset reference.
- [`CHANGELOG.md`](CHANGELOG.md) — release history and technical notes.
- [vekendian.github.io/prism](https://vekendian.github.io/prism/) — project
  page.

## Contributing

Bug reports are most useful with the scan report from the root setup screen.
Pack issues should include the pack's `manifest.json` and the loader's log
output. Pull requests should build with `:app:assembleDebug` and keep the
harness suites green locally; CI currently builds only, so run
`gradle -p tools/harness allChecks` before opening one.

## License

[MIT](LICENSE) © 2026 Vekendian Organization
