# Changelog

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
  to `void-prism_<pkgName>/package/textures/...` instead of
  `void-prism_<pkgName>/textures/...`. Stage 1 now detects a `package/`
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
