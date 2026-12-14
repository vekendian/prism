# Prism

> The first mod pack loader for Hill Climb Racing 2.

Prism is an open-source mod pack loader and format designed for Hill Climb Racing 2. It is part of the VEKENDIAN ecosystem and is designed as a standalone project for mod pack creators.

Version 2.0.3. Kotlin and Jetpack Compose throughout, Material You, one root shell for the whole
session, and no assumption about which root manager you run.

## Features

- **Root mode that works on every manager** — Magisk, KernelSU, KernelSU Next, APatch, SuperSU or any plain `su`. Prism opens one root shell with `--mount-master` (falling back to plain `su`), verifies it with `id -u`, and performs every read and write through it, so it never has to chmod or re-label the game's data directory.
- **Virtual space mode** — no root needed. Detects HCR2 inside parallel-space / app-cloner containers, including multi-user slots and `rootfs`-nested layouts.
- **Game detection that does not guess** — globs `/data/user`, tries literal slots, asks `dumpsys` and `pm dump` for the authoritative `dataDir`, falls back to `/data/user_de`, and probes each candidate three ways (`[ -d ]`, `ls -d`, `cd`) so a root-hiding module that lies about `stat` cannot hide the folder.
- **A scan report you can send** — `id`, SELinux context, both `dataDir` answers, the first entries of `/data/data` and `/data/user`, and three probes of the game's data dir, with a Copy button. If detection ever fails on your device, the report says why.
- **Material You UI** — dynamic colour from the wallpaper on Android 12+ and a lavender Prism palette below that.
- **A home screen that states the situation** — one status card (Ready / Root needed / Game data not found / Game not installed) with the install path and a single primary action.
- Simple `manifest.json` format
- **.zip support** — install packs directly from a `.zip` file, no manual extraction needed
- Modular package-based structure
- `package/` and flat layout support — drop files at pack root or inside `package/`, Prism auto-resolves which real game package they belong to
- Global JSON routing — `json/events/`, `json/seasons/`, `json/shop/` files go straight to the game's shared directories
- JSON merging for supported game data
- Automatic `.packages` generation and checksum handling
- Multiple mod packs with configurable priority
- Lua reference implementation of the format in `luajava/`

## Access modes

**Root** — Prism asks `su` for a shell once, then drives the whole install through it (`cp`,
`md5sum`, `find`, `restorecon`). Files it creates are handed back to the game's uid and label
before the operation ends, so the game keeps reading its own data and nothing stays mislabelled
after you exit. This replaces the old chmod-777 + `chcon` dance, which fought SELinux and broke
on Android 11+ where the data dir is not traversable.

The shell is a live process, and managers do reap them. If it dies, Prism reopens it instead of
reporting "no root", and `RootFs` reopens it mid-install so one reaped shell cannot fail every
remaining file.

**Virtual space** — when Prism runs inside a container alongside HCR2, it finds the guest's
`content_cache` by swapping its own package name for the game's, by reading
`ApplicationInfo.dataDir` for the container host, by walking `/data/user/<slot>/`, and finally
by listing sibling app directories. If all of that fails you can type the path.

## Game detection

Android has several places an app's data can live, and they disagree more often than you would
expect: app twins and dual apps get a slot like `999`, work profiles get `10` or `11`, and some
root-hiding modules make `stat` report ENOENT for paths that `opendir` happily lists.

`game/RootScripts.kt` therefore probes in this order, through the root shell:

1. `/data/user/0/<pkg>`, `/data/data/<pkg>`, `/data/user/10/<pkg>`, `/data/user/999/<pkg>`
2. every `/data/user/*/<pkg>` the glob can see
3. `dumpsys package <pkg>` and `pm dump <pkg>` for `dataDir=`
4. a bounded `find` under `/data/user` and `/data/user_de`
5. `/data/user_de/0/<pkg>`

Each candidate counts as present if **any** of `[ -d ]`, `ls -d` or `cd` succeeds, and the index
is confirmed with `[ -f ]` or a plain `cat`. `/data/data/<pkg>` and `/data/user/0/<pkg>` are
recognised as the same directory, so the same install never appears twice.

## Pack Layouts

Prism supports three layouts, and a single pack can mix all three:

**`package/` (primary)** — category folders sit directly inside `package/` (see `docs/GUIDE.md`):
```
MyPack/
├── manifest.json
└── package/
    └── textures/
        └── cars/jeep/epic/jeep_evil_epic/chassis.png
```

**Flat** — drop files straight at pack root, next to `manifest.json`:
```
MyPack/
├── manifest.json
├── README.md
└── textures/
    └── cars/jeep/epic/jeep_evil_epic/chassis.png
```

**Real-structure (legacy)** — name the actual game package directly:
```
packages/remote_vehicle_paints_2.zip/textures/cars/jeep/epic/jeep_evil_epic/chassis.png
```

For `package/` and flat packs, Prism reads the game's own `.packages` index and matches each file's relative path against every existing package's filelist. A match gets appended to that package automatically — no need to know or hardcode the real package name. Unmatched files fall back into one new package, named `<packId>.zip`.

Files under `json/events/`, `json/seasons/`, or `json/shop/` are routed directly to the game's shared global JSON directories instead of into a game package — these don't belong to any single package.

Simple to author, still precise under the hood.

## Architecture

| File | Role |
| --- | --- |
| `core/PrismEngine.kt` | Entry point: wires paths, filesystem, logger and API |
| `core/PrismApi.kt` | `install`, `uninstall`, `status`, `validate`, `changeOrder` |
| `core/PrismBuilder.kt` | Install/uninstall/reorder, conflict resolution, `.packages` re-encryption, rollback snapshots |
| `core/PrismLoader.kt` | `.packages` decrypt/parse, manifest reading, 3-layout scanning, zip extraction |
| `core/PrismTracker.kt` | `.prism` data model |
| `core/Crypto.kt` | AES container decrypt/encrypt for `.packages` and `gamestatus` |
| `core/PrismFs.kt` | Filesystem abstraction: `LocalFs` (direct) |
| `root/SuShell.kt` | One persistent root shell with real exit codes, `--mount-master` first, reopenable |
| `root/RootScripts.kt` | Every shell script Prism runs: provider inspect, game scan, ownership, restorecon |
| `root/RootManager.kt` | Root provider detection (Magisk / KernelSU / APatch / SuperSU) and version parsing |
| `root/RootFs.kt` | `PrismFs` implementation that runs everything through `su` |
| `game/GameLocator.kt` | Finds HCR2 and its `content_cache` in root and virtual-space modes |
| `game/RootScan.kt` | Parses the scan output into installs, a report and diagnostics |
| `game/GameInstall.kt` | The install model shared by both modes |
| `ui/PrismViewModel.kt` | State, detection, shell lifetime, engine lifecycle |
| `ui/` | Compose screens, components and the Material You theme |

The engine only talks to `PrismFs`, which is why root and virtual-space mode share one code
path and why the whole install/uninstall cycle can be tested off-device.

## Build

Requires JDK 17 and Android SDK 34.

```bash
./gradlew :app:assembleDebug
```

`minSdk` is 24 (Compose's floor is 21; 24 keeps the file APIs modern), `targetSdk` 34.

## Testing

`PrismFs` is the only boundary the engine has, so the pipeline runs on a plain JVM. The harness
in `tools/harness` compiles the app's own sources (`core/`, `root/`, `game/RootScan.kt`,
`game/GameInstall.kt`) against a stub for `android.util.Log` and the real `org.json`, then runs
six suites:

```bash
gradle -p tools/harness run         # install, uninstall, reorder, rollback
gradle -p tools/harness rootFs      # the root filesystem against a local sh
gradle -p tools/harness rootEngine  # the engine driven entirely through RootFs
gradle -p tools/harness scripts     # the su script lines and their parsing
gradle -p tools/harness scan        # the game scan: slots, dedupe, diagnostics
gradle -p tools/harness shell       # the persistent shell survives inspect and scans
gradle -p tools/harness allChecks   # all of the above
```

The `shell` suite opens a real persistent shell, runs the provider inspect and two game scans
through it, and asserts it is still alive: that is the regression test for a script that calls
`exit` inside the session shell and silently kills root for the rest of the run.

The UI and the root flow still need a device; nothing here replaces trying it on real hardware.
