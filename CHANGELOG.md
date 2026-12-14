# Changelog

## v2.0.3 — see the game data even when stat disagrees (2026-12-14)

### Fixed: "Game data not found" while the folder clearly exists
- **The root shell now opens with `--mount-master`** (global mount namespace), falling back to
  plain `su`. An app's own namespace can hide paths that a root shell should see; this is what
  root file managers do.
- **Existence is probed three ways**: `[ -d ]`, `ls -d`, and `cd`. A root-hiding module that
  makes `stat` lie no longer hides the data directory, and `.packages` is checked with `[ -f ]`
  and a plain `cat`.
- **Discovery tries literal paths first** (`/data/user/0`, `/data/data`, `/data/user/10`,
  `/data/user/999`) plus the `/data/user` glob, then `dumpsys` and `pm dump` `dataDir`, then a
  bounded `find`, then `/data/user_de`.
- The same directory reached as `/data/data/<pkg>` and `/data/user/0/<pkg>` is now one install,
  not two, and `dataDir` is derived from the real content path instead of being guessed.
- **The scan report now carries the shell's view**: `id`, SELinux context, `dataDir` from both
  providers, the first entries of `/data/data` and `/data/user`, and three probes of the game's
  data directory. The Root setup screen shows it with a **Copy** button, so a device that still
  fails can be diagnosed from its own output.

------------------------------------------------------------------------------------------------

## v2.0.2 — the root shell no longer dies mid-scan (2026-12-14)

### Fixed: "root shell is closed", and a false "Game not installed"
- **A scan ended with `exit 0` inside the persistent root shell**, which killed the shell.
  The sentinel never printed, so the scan came back as a failure with no output: the UI said
  "Game not installed" and the next scan said "root shell is closed". The script now ends with
  a plain `if`, and a new regression test runs inspect and two scans against one real
  persistent shell and asserts it stays alive.
- **A dead shell is no longer treated as "no root".** `PrismViewModel.ensureShell()` reopens it,
  and detection retries once if the shell dies during inspect or during the game scan.
- **`RootFs` reopens the shell mid-operation** (`reopenShell`), so an install does not fail
  every remaining command because the manager reaped the shell between two files.
- **KernelSU version showed its binary path.** `ksud -V` is now probed and any value containing
  a `/` is rejected, so the pill reads "KernelSU" (or "KernelSU <version>") instead of
  "KernelSU /data/adb/ksu/bin/ksud". Same guard for APatch and Magisk banners.
- `pm path` is accepted as evidence the game is installed, alongside `pm list packages`.

------------------------------------------------------------------------------------------------

## v2.0.1 — game detection and a clearer home screen (2026-12-14)

### Fixed: "HCR2 is installed but no data dir was readable"
- **The root scan no longer assumes user slots 0–10.** It globs `/data/user` instead, so
  dual-app clones and work profiles (slots like 999, 10, 11+) are found. A fixed range miss
  looked exactly like a missing data directory.
- `dumpsys package` now supplies the authoritative `dataDir`, used as a fallback and quoted in
  the report when the path still cannot be reached.
- `/data/user_de` is checked as a last resort.
- The scan reports what it actually saw: the data dir listing and `files/` listing, so a
  `content_cache` in an unexpected place is visible instead of silent.
- Without root, Prism now checks PackageManager and says plainly that Android keeps another
  app's files private, instead of "HCR2 was not found". It names the two ways in: root, or
  running Prism inside the same virtual space as the game.
- Parsing moved to `game/RootScan.kt` and the install model to `game/GameInstall.kt`, both free
  of Android APIs, so the scan is covered by off-device tests against a real shell.

### New home screen
- Prism detects root and the game on open, then shows one status card: **Ready**, **Root
  needed**, **Game data not found** or **Game not installed**, with the install path and a
  single primary action.
- Access modes are now two plain rows (Root / Virtual space) with their requirement and live
  status, instead of two cards with cryptic chips and no explanation of what to do next.
- The "how a pack is applied" wall became a **How it works** dialog, one tap away.
- More than one user slot with the game shows a "choose" action on the card.

------------------------------------------------------------------------------------------------

## v2.0.0 — Kotlin + Compose rewrite (2026-12-14)

### Rewritten in Kotlin with Jetpack Compose
- Whole app is Kotlin now; no Java sources remain.
- UI is Compose + Material 3 with dynamic colour (Material You) on Android 12+ and a
  lavender Prism palette below it. Four screens: mode picker, root setup, virtual-space
  setup, mod loader, plus a streaming console.
- `minSdk` 24, `targetSdk`/`compileSdk` 34, AGP 8.5.2, Kotlin 2.0.21, Gradle 8.7.
- The duplicated `org.vekendian.voidprism` source tree is gone; the rebrand left it as an
  exact copy of `org.vekendian.prism` with a different package name.

### Root compatibility: Magisk, KernelSU, APatch, SuperSU
- **Every read and write now goes through `su`.** The old flow chmod'ed HCR2's data dir to
  777 and re-labelled it with Prism's own SELinux context, which left the game unable to read
  its own files while Prism ran, and does not work at all on Android 11+ where the data dir is
  not traversable. `RootFs` runs `cp`/`rm`/`mv`/`md5sum`/`find` through root and then hands
  each written tree back with `chown -R <game uid>`, `chmod` and `restorecon -R`.
- One persistent root shell for the session (`SuShell`), so there is one su prompt instead of
  one per file. Commands end with a sentinel `echo` so exit codes are real, and stderr is
  folded into stdout at startup.
- Provider detection reports Magisk / KernelSU / KernelSU Next / APatch / SuperSU / generic su
  with its version, `su` path, SELinux state and Android release.
- `su` is tried at every known location (`su`, `/system/bin`, `/system/xbin`, `/sbin`,
  `/debug_ramdisk`, `/data/adb/magisk`, `/data/adb/ksu/bin`, `/data/adb/ap/bin`) and the grant
  is verified with `id -u` rather than an exit code.
- Multi-user: every `/data/user/<slot>/com.fingersoft.hcr2` is enumerated with its uid, and
  the UI lets you pick which slot to mod.
- Batch operations: package checksums hash through one `md5sum` loop, and ownership/labels are
  fixed once per operation instead of once per file.

### Fixed
- **Already-prefixed packages could be deleted.** After the first install the game index
  reports package names with the `prism_` prefix, so the next install resolved to an
  already-prefixed name, `ensurePrefixed` copied the directory onto itself and then deleted it.
  Package names from the index are now normalised back to the original name, and
  `ensurePrefixed` refuses to prefix an already-prefixed path. A lost `.prism` is now adopted
  instead of failing.
- **Index parsing dropped data when `list_updated` was not the first key.** The repair pass for
  the corrupted first block rebuilt the document from `"list_updated"` unconditionally; it now
  parses first and only repairs when the document does not parse.
- **Batch `md5sum` skipped the last file** — the generated list had no trailing newline, so
  `read` dropped the final entry.
- **Zip extraction no longer writes next to the archive.** Packs picked through SAF or living on
  `/sdcard` are extracted into the app's own cache, which scoped storage allows.
- Validation opens the folder picker directly instead of falling back to a typed path.

### Kept
- Pack format is unchanged: same `manifest.json`, same three layouts, same global JSON routing,
  same `.prism` tracking file and conflict/stash model. Existing packs install as before.
- `luajava/` remains as the Lua reference implementation of the format.

------------------------------------------------------------------------------------------------

## v1.0.0 — Pure Java Port (2026-07-06)

### New Architecture
- `PrismEngine.java` — single entry point, replaces LuaEngine
- `PrismApi.java` — install, uninstall, status, validate, changeOrder
- `PrismBuilder.java` — install/uninstall/reorder logic, conflict resolution,
  .packages re-encryption, .prism tracking file, rollback snapshots
- `PrismLoader.java` — .packages decrypt/parse (with CBC corruption repair),
  manifest reading, pack scanning (3 layouts), zip extraction, file utilities
- `PrismTracker.java` — .prism data model with JSON serialize/deserialize
- `GameIndex.java` — .packages index model with by-name + path-to-package lookups
- `PrismPaths.java` — path constants + global JSON routing + prefix helpers
- `PrismLog.java` — timestamped file logger

### Two Access Methods
- **Virtual Space** — auto-detects VM path using VirtualBackup technique
  (getFilesDir + packageName stripping). Uses PackageManager to resolve app
  labels. Verifies content_cache/packages/.packages before continuing. No root needed.
- **ROOT** — uses su to chmod/chown HCR2's data dir. Verifies HCR2 installed
  via `pm list packages`. Saves original ownership via `stat`. Restores
  ownership + permissions on exit (chown -R + chmod 700).

### Java Compatibility
- Java 7 only (no lambdas, no method references, no Java 8 streams)
- Explicit type declarations (no diamond operator on custom generics)
- minSdk 19, targetSdk 26, compileSdk 33

### Docs
- README.md updated for v1.0.0 (architecture table, access methods section)
- GUIDE.md unchanged (mod pack format unchanged)

------------------------------------------------------------------------------------------------

## v0.0.1 — luajava-based

- Initial release with LuaJava scripts executed via Pivot
- Virtual Space mode with manual path entry
- ROOT mode with su-based permission changes

### Fixed
- **Files installed to wrong path with `packages/` layout** — when a
  pack uses the `packages/<pkgName>/` layout and the package directory
  contains a `package/` subdirectory (e.g.
  `packages/art.artty.pack.zip/package/textures/...`), the `package/`
  prefix was kept in the relative path, causing files to be installed
  to `prism_<pkgName>/package/textures/...` instead of
  `prism_<pkgName>/textures/...`. Stage 1 now detects a `package/`
  subdirectory inside each `packages/<pkgName>/` entry and treats it as
  the scan root, matching the convention already used by the `package/`
  singular layout.

- **Zip wrapper directory not detected** — zips created by "zip this
  folder" workflows (Android, Windows Explorer, `zip -r CoolModPack.zip
  CoolModPack/`) contain a top-level directory matching the folder name.
  After extraction, `manifest.json` was at
  `.prism_tmp_CoolModPack/CoolModPack/manifest.json` but the loader looked
  for it at the temp root. `resolvePackPath` now detects this: if the
  manifest is not at the temp root but there is exactly one subdirectory
  that contains it, it descends into that wrapper directory automatically.

- **Zip extraction crash** — `Loader.extractZip` used colon-call
  (`fos:write(...)`, `zis:read(...)`, etc.) on the Java stream objects,
  which breaks LuaJava's overloaded-method resolution on this runtime
  (`"no coercible public method (method 'write')"`). Switched to the
  same dot-call pattern the existing (working) `copyFileToPath` already
  uses for `FileInputStream`/`FileOutputStream`.
- **Install/validate crash after a successful zip extraction** —
  `Api.install`/`Api.validate` captured `pcall(fn)`'s result as
  `local ok, result = pcall(...)`, but when `fn` itself returns two
  values (`true, report`), `pcall` returns them as separate values
  (`pcallOk, true, report`), not packed into a table - so `result` was
  just the raw boolean `true`, and `result[1]`/`result[2]` crashed with
  `attempt to index a boolean value`. Now captures
  `pcallOk, innerOk, innerResult` directly.

### Added
- **.zip install support** — `Prism.install()` and `Prism.validate()`
  now accept a `.zip` file path directly. The zip is extracted to a temp
  directory (`<zipDir>/.prism_tmp_<name>`), processed normally, and cleaned
  up automatically — even on errors. Uses `java.util.zip.ZipInputStream`
  via luajava. The UI prompts in `main.lua` now say "folder or .zip".

### Fixed
- **`package/` (singular) layout now works** — `Loader.scanPack` previously
  didn't recognize `package/` as a special directory. It fell into the flat-scan
  branch with the pack root as the base, so every relative path came out
  prefixed with `package/` and could never match a real filelist entry. Added
  `"package"` to `RESERVED_ROOT_NAMES` and a dedicated scan stage that walks
  `package/` with itself as the base path, producing correct relative paths
  like `textures/cars/...`.

- **`json/events/`, `json/seasons/`, `json/shop/` now route correctly** — these
  files don't belong to any single game package. They were previously dumped
  into the generic `<packId>.zip` fallback bucket. Now they're intercepted
  before path-to-package resolution and routed into reserved pseudo-package
  buckets (`__json_events__`, `__json_seasons__`, `__json_shop__`).
  `Builder.installPack` writes/merges them directly into the game's shared
  `Paths.EVENTS` / `SEASONS` / `SHOP` directories, bypassing `ensurePrefixed`.
  Uninstall cleanly reverses them via `Builder.removeGlobalJson`.

### Changed
- Refactored the flat-scan resolution logic into a shared
  `resolveFlatFiles` helper, used by both the flat (pack-root) and `package/`
  scan stages.
- `Builder.predictApply` reports `global_json_merge` as a distinct kind for
  global JSON files (not `merge` or `solo`).
- `Api.validate` includes `globalJsonMergeCount` in its result.
- `Api.status` includes global JSON bucket contributions in the packs listing.
- `Builder.installPack`'s checksum-rebuild step only rebuilds real per-package
  entries; global JSON writes (which don't touch `.packages`) are skipped.
- `Builder.uninstallPack` and `Builder.changeOrder` discover and handle
  global JSON buckets alongside real packages.
- Real-structure (`packages/` plural) scanning retained as a legacy path for
  backward compatibility; `package/` (singular) is the primary documented
  layout per `docs/GUIDE.md`.
