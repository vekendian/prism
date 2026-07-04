local Loader = {}

local Prism
local Json
local Crypto
local Paths
local Log

-- Java bindings
local File
local Array
local Byte

function Loader.init(core)
    Prism = core
    Json = core.Json
    Crypto = core.Crypto
    Paths = core.Paths
    Log = core.Log

    File = luajava.bindClass("java.io.File")
    Array = luajava.bindClass("java.lang.reflect.Array")
    Byte = luajava.bindClass("java.lang.Byte")
end

--[[
  Checks file existence/size the same way Void's event.lua does, via plain
  Lua io rather than the Java bridge - simpler and proven to work.
]]
local function fileExists(path)
    local f = io.open(path, "rb")
    if f then f:close(); return true end
    return false
end

local function fileSize(path)
    local f = io.open(path, "rb")
    if not f then return -1 end
    local size = f:seek("end")
    f:close()
    return size or -1
end

local function newByteBuffer(size)
    return Array.newInstance(Byte.TYPE, size)
end

--[[
  Copies a single file from src to dest, creating parent directories as
  needed. Mirrors Builder's copyFile exactly (same proven LuaJava
  pattern - dot-call FileOutputStream.write, not colon-call - see that
  function's comment for why), duplicated here rather than exposed from
  Builder to keep Loader's dependency surface unchanged.
]]
local function copyFileToPath(srcPath, destPath)
    local ok, err = pcall(function()
        local destFile = File(destPath)
        local parent = destFile:getParentFile()
        if parent and not parent:exists() then
            parent:mkdirs()
        end

        local fis = luajava.newInstance("java.io.FileInputStream", srcPath)
        local fos = luajava.newInstance("java.io.FileOutputStream", destPath)
        local buffer = newByteBuffer(8192)

        local bytesRead = fis.read(buffer)
        while bytesRead ~= -1 do
            fos.write(buffer, 0, bytesRead)
            bytesRead = fis.read(buffer)
        end

        fis.close()
        fos.flush()
        fos.close()
    end)

    if not ok then
        Log("copyFileToPath: failed " .. tostring(srcPath) .. " -> " .. tostring(destPath) .. ": " .. tostring(err))
        return false, tostring(err)
    end

    return true
end

--[[
  Loader.readIndex()

  Reads the game's .packages index file, decrypts it via Prism.Crypto,
  and parses the resulting JSON into a Lua table.

  Returns:
    index (table|nil) - decoded .packages contents, keyed both by
                         numeric order (index.list) and by package
                         name (index.byName) for fast lookup
    err (string|nil)  - error message if reading/decrypting/parsing failed
]]
function Loader.readIndex()
    Log("readIndex: start, path=" .. tostring(Paths.INDEX))

    if not fileExists(Paths.INDEX) then
        Log("readIndex: index file not found")
        return nil, "File does not exist: " .. tostring(Paths.INDEX)
    end
    if fileSize(Paths.INDEX) <= 0 then
        Log("readIndex: index file is empty")
        return nil, "Index file is empty: " .. tostring(Paths.INDEX)
    end

    -- Crypto.decrypt is file-to-file (src, dest) -> meta|nil, matching the
    -- pattern used in modules/ops/event.lua. It is NOT a string transform.
    local decryptedPath = Paths.PACKAGES .. ".packages_decrypted"

    local ok, meta = pcall(function()
        return Crypto.decrypt(Paths.INDEX, decryptedPath)
    end)
    if not ok or not meta then
        Log("readIndex: decrypt failed: " .. tostring(meta))
        return nil, "Failed to decrypt .packages: " .. tostring(meta)
    end
    Log("readIndex: decrypted ok, meta=" .. tostring(meta))

    local decFile = io.open(decryptedPath, "rb")
    if not decFile then
        Log("readIndex: cannot open decrypted file: " .. decryptedPath)
        return nil, "Cannot open decrypted file: " .. decryptedPath
    end

    local decrypted = decFile:read("*a")
    decFile:close()
    os.remove(decryptedPath)

    Log("readIndex: read " .. tostring(#decrypted) .. " chars from decrypted file, prefix=" .. decrypted:sub(1, 40))

    -- Known issue: Crypto.decrypt (AES-CBC) garbles exactly the first
    -- plaintext block (~16 bytes) due to an IV/offset bug on the native
    -- side. Every block after the first decrypts correctly (CBC only
    -- corrupts the single block tied to a bad IV, self-correcting from the
    -- second block onward). Rather than try to byte-patch the corrupted
    -- region back to its original text, we just discard it: find the start
    -- of "list_updated" (the first key we know decrypts cleanly, since it's
    -- past block 1) and rebuild a minimal, valid object from there.
    local cleanStart = decrypted:find('"list_updated"')
    if not cleanStart then
        Log("readIndex: could not locate clean JSON start after corrupted header")
        return nil, "Decrypted .packages header is corrupted and could not be repaired"
    end

    if cleanStart > 1 then
        Log("readIndex: discarding corrupted header (" .. tostring(cleanStart - 1) .. " bytes), rebuilding from list_updated")
        decrypted = "{ " .. decrypted:sub(cleanStart)
    end

    local okDecode, decoded = pcall(Json.decode, decrypted)
    if not okDecode or not decoded then
        Log("readIndex: json decode failed: " .. tostring(decoded))
        return nil, "Failed to parse .packages JSON: " .. tostring(decoded)
    end

    -- Confirmed real .packages shape (verified against an actual on-device
    -- dump): a top-level object, not a bare array.
    --   {
    --     "last_asset_updated": <unix ts>,
    --     "list_updated": <unix ts>,
    --     "packages": [ { name, checksum, filelist, updated, safeStartupCount }, ... ]
    --   }
    if type(decoded) ~= "table" or type(decoded.packages) ~= "table" then
        Log("readIndex: unexpected .packages shape, missing 'packages' array")
        return nil, "Unexpected .packages structure: no 'packages' array found"
    end

    local list = decoded.packages
    Log("readIndex: found " .. tostring(#list) .. " package entries, last_asset_updated=" .. tostring(decoded.last_asset_updated) .. ", list_updated=" .. tostring(decoded.list_updated))

    local index = {
        list = list,
        byName = {},
        lastAssetUpdated = decoded.last_asset_updated,
        listUpdated = decoded.list_updated,
        -- Full decoded object, kept alive so Builder.writeIndex can mutate
        -- the SAME table in place (only touching index.list) and re-encode
        -- it whole, rather than reconstructing a new table from scratch.
        -- Reconstructing from scratch silently drops any top-level or
        -- per-entry fields we didn't know to carry over - this is what
        -- caused .packages to shrink from 296KB to 109KB on write. Mirrors
        -- the proven-working pattern in modules/ops/event.lua, which
        -- decodes the full object, mutates only specific fields, and
        -- re-encodes the same table.
        raw = decoded,
        -- Original decrypted plaintext size, used by Builder.writeIndex as
        -- a sanity check against silent data loss on re-encode.
        originalSize = #decrypted,
        -- Crypto.encrypt requires the same meta object Crypto.decrypt
        -- returned (see modules/ops/event.lua: Crypto.encrypt(src, dest, meta)).
        -- Carried through here so Builder can re-encrypt .packages later
        -- without needing to call Loader.readIndex's internals again.
        cryptoMeta = meta,
    }

    for i = 1, #list do
        local entry = list[i]
        if entry and entry.name then
            index.byName[entry.name] = entry
        end
    end

    Log("readIndex: done, indexed " .. tostring(#list) .. " entries")
    return index, nil
end

--[[
  Recursively lists all files under a directory using java.io.File.

  Params:
    dirPath (string) - absolute path to the directory to scan

  Returns:
    files (table) - flat array of { absolutePath, relativePath } entries,
                     relative to dirPath
]]
local function listFilesRecursive(dirPath, basePath)
    basePath = basePath or dirPath
    local files = {}

    local dir = File(dirPath)
    if not dir:exists() or not dir:isDirectory() then
        Log("listFilesRecursive: not a dir: " .. tostring(dirPath))
        return files
    end

    local entries = dir:listFiles()
    if not entries then
        Log("listFilesRecursive: listFiles() returned nil for " .. tostring(dirPath))
        return files
    end

    for i = 1, #entries do
        local entry = entries[i]
        local absPath = tostring(entry:getAbsolutePath())

        if entry:isDirectory() then
            Log("listFilesRecursive: descending into " .. absPath)
            local nested = listFilesRecursive(absPath, basePath)
            for j = 1, #nested do
                table.insert(files, nested[j])
            end
        else
            -- relative path, stripped of basePath prefix and leading slash
            local relPath = absPath:sub(#basePath + 1):gsub("^/", "")
            Log("listFilesRecursive: found file " .. relPath)
            table.insert(files, {
                absolutePath = absPath,
                relativePath = relPath,
            })
        end
    end

    return files
end


--[[
  Loader.extractZip(zipPath, destDir)

  Extracts a .zip archive to destDir using Java's java.util.zip.ZipInputStream
  via luajava. Creates destDir and all needed subdirectories. Each zip entry
  is written as a file under destDir preserving the archive's internal path
  structure.

  This enables installing packs distributed as .zip files instead of folders:
  Api.install / Api.validate detect a .zip path, call this to extract to a
  temp directory, then run the normal folder-based flow on the extracted dir.

  Params:
    zipPath (string) - absolute path to the .zip file
    destDir (string) - absolute path to the directory to extract into
                         (created if it doesn't exist)

  Returns:
    ok (boolean)
    err  (string|nil) - error message on failure
]]
function Loader.extractZip(zipPath, destDir)
    Log("extractZip: " .. tostring(zipPath) .. " -> " .. tostring(destDir))

    if not fileExists(zipPath) then
        return false, "Zip file not found: " .. tostring(zipPath)
    end

    -- Ensure destDir exists
    local destFile = File(destDir)
    if not destFile:exists() then
        local made = destFile:mkdirs()
        if not made then
            return false, "Failed to create extraction directory: " .. tostring(destDir)
        end
    end

    local fileCount = 0
    local ok, err = pcall(function()
        local ZipInputStream = luajava.bindClass("java.util.zip.ZipInputStream")
        local fis = luajava.newInstance("java.io.FileInputStream", zipPath)
        local zis = luajava.newInstance("java.util.zip.ZipInputStream", fis)
        local buffer = newByteBuffer(8192)

        -- NOTE: dot-call (not colon-call) for read/write/close/flush on the
        -- Java stream objects below - same reason as copyFileToPath's
        -- FileInputStream/FileOutputStream calls: colon-call breaks LuaJava's
        -- overloaded-method resolution here (fails with "no coercible public
        -- method"). entry:getName()/isDirectory() stay colon-call since those
        -- are plain no-arg getters, same as the File entries in
        -- listFilesRecursive.
        local entry = zis.getNextEntry()
        while entry do
            local entryName = tostring(entry:getName())

            -- Skip directory entries (they're implied by file entries)
            if entryName:sub(-1) ~= "/" then
                local outPath = destDir .. "/" .. entryName
                local outFile = File(outPath)
                local parent = outFile:getParentFile()
                if parent and not parent:exists() then
                    parent:mkdirs()
                end

                local fos = luajava.newInstance("java.io.FileOutputStream", outPath)
                local bytesRead = zis.read(buffer)
                while bytesRead ~= -1 do
                    fos.write(buffer, 0, bytesRead)
                    bytesRead = zis.read(buffer)
                end
                fos.flush()
                fos.close()

                fileCount = fileCount + 1
            end

            zis.closeEntry()
            entry = zis.getNextEntry()
        end

        zis.close()
        fis.close()
    end)

    if not ok then
        Log("extractZip: failed: " .. tostring(err))
        return false, "Zip extraction failed: " .. tostring(err)
    end

    Log("extractZip: done, " .. tostring(fileCount) .. " file(s) extracted to " .. destDir)
    return true, nil
end
--[[
  Reserved names at a pack's root that are never treated as moddable
  content in any scan stage.

  "packages" is reserved because it's handled by the real-structure scan
  stage (stage 1) — the flat scan must not walk it as a loose directory.
  "package" (singular) is reserved because it's handled by its own scan
  stage (stage 2) — the flat scan must not walk it either, or every
  relative path would come out prefixed with "package/" and never match a
  real filelist entry in pathToPackage.
]]
local RESERVED_ROOT_NAMES = {
    ["packages"]      = true,
    ["package"]       = true,
    ["manifest.json"] = true,
    ["README.md"]     = true,
    ["CHANGELOG.md"]  = true,
}

--[[
  Global JSON routing: files under these relative-path prefixes don't
  belong to any single game package — they live directly under the
  game's shared json root (Prism.Paths.EVENTS / SEASONS / SHOP, already
  defined in main.lua). During scanPack, files whose relative path starts
  with one of these prefixes are routed into a reserved pseudo-package
  bucket (key) instead of being fed through the path-to-package
  resolution / fallback logic. Builder handles these buckets separately
  from real packages, writing/merging directly into the matching Paths
  directory rather than through ensurePrefixed.

  The pathsKey field maps to a key on the Prism.Paths table so Builder
  can look up the destination directory without hardcoding paths here.
]]
local GLOBAL_JSON_ROUTES = {
    { prefix = "json/events/", key = "__json_events__", pathsKey = "EVENTS" },
    { prefix = "json/seasons/", key = "__json_seasons__", pathsKey = "SEASONS" },
    { prefix = "json/shop/",    key = "__json_shop__",    pathsKey = "SHOP" },
}

-- Quick lookup set: is a given package key a global JSON bucket?
local GLOBAL_JSON_KEYS = {}
for _, route in ipairs(GLOBAL_JSON_ROUTES) do
    GLOBAL_JSON_KEYS[route.key] = true
end

-- Exposed so Builder can access the routes and key set through the Prism
-- core table (Prism.Loader.GLOBAL_JSON_ROUTES / .GLOBAL_JSON_KEYS).
Loader.GLOBAL_JSON_ROUTES = GLOBAL_JSON_ROUTES
Loader.GLOBAL_JSON_KEYS = GLOBAL_JSON_KEYS

--[[
  Builds a relativePath -> packageName lookup from an already-loaded
  index (see Loader.readIndex), by walking every package's filelist.

  This is the piece that lets a flat pack "just work" without the author
  naming the real game package: Prism already knows, from the game's own
  index, which package owns which file.

  Params:
    index (table) - result of Loader.readIndex()

  Returns:
    pathToPackage (table) - { [relativePath] = packageName, ... }
]]
local function buildPathToPackageMap(index)
    local map = {}
    local list = index and index.list or {}

    for i = 1, #list do
        local entry = list[i]
        if entry and entry.name and type(entry.filelist) == "table" then
            for j = 1, #entry.filelist do
                local relPath = entry.filelist[j]
                if type(relPath) == "string" then
                    -- First package to claim a path wins; real .packages
                    -- data shouldn't have genuine collisions across
                    -- packages, so this is just a defensive default.
                    if not map[relPath] then
                        map[relPath] = entry.name
                    end
                end
            end
        end
    end

    return map
end

--[[
  resolveFlatFiles(files, pathToPackage, fallbackName, fallbackGameDir, dryRun, packages)

  Shared resolution logic used by both the flat (pack-root) scan stage and
  the package/ scan stage. For each file in the provided list:

    1. If its relative path starts with a global-JSON prefix
       (json/events/, json/seasons/, json/shop/), route it into the
       matching reserved pseudo-package bucket (__json_events__, etc.)
       instead of trying to resolve it against a game package filelist.
       Builder.installPack recognizes these keys and writes/merges the
       files directly under Prism.Paths.EVENTS / SEASONS / SHOP.

    2. Otherwise, look up the relative path in pathToPackage. If a real
       game package claims it, add the file to that package's entry.

    3. If no package claims it, bucket it into the fallback package
       (<packId>.zip) and (unless dryRun) physically materialize a
       placeholder copy into the fallback game directory so
       Builder.ensurePrefixed has a source directory to work with during
       install. The file entry always points at the ORIGINAL file under
       packPath, never the staged copy (see the long comment in the old
       inlined code for why — the staged directory gets renamed/deleted
       mid-install by ensurePrefixed).

  Params:
    files (table)           - array of { absolutePath, relativePath } entries
                              (already walked with the correct base path)
    pathToPackage (table)   - result of buildPathToPackageMap(index)
    fallbackName (string)   - fallback bucket name ("<packId>.zip")
    fallbackGameDir (string)- fallback game directory path
    dryRun (boolean)        - when true, skips placeholder materialization
    packages (table)        - the output table to populate (mutated in place)

  Returns:
    matched (number)     - count of files matched to an existing package
    fellBack (number)    - count of files sent to the fallback bucket
    globalJson (number)  - count of files routed to global JSON buckets
    copyFailed (boolean) - true if any fallback materialization failed
]]
local function resolveFlatFiles(files, pathToPackage, fallbackName, fallbackGameDir, dryRun, packages)
    local matched = 0
    local fellBack = 0
    local globalJson = 0
    local copyFailed = false

    for j = 1, #files do
        local file = files[j]
        local relPath = file.relativePath

        -- 1. Global JSON routing: these paths don't belong to any game
        --    package — they live under the game's shared json root.
        local globalKey = nil
        for _, route in ipairs(GLOBAL_JSON_ROUTES) do
            if relPath:sub(1, #route.prefix) == route.prefix then
                globalKey = route.key
                break
            end
        end

        if globalKey then
            globalJson = globalJson + 1
            packages[globalKey] = packages[globalKey] or { files = {} }
            table.insert(packages[globalKey].files, {
                absolutePath = file.absolutePath,
                relativePath = relPath,
            })
        else
            -- 2. Try matching against real package filelists
            local matchedPackage = pathToPackage[relPath]
            if matchedPackage then
                matched = matched + 1
                packages[matchedPackage] = packages[matchedPackage] or { files = {} }
                table.insert(packages[matchedPackage].files, file)
            else
                -- 3. Fallback: new package bucket
                fellBack = fellBack + 1
                -- Builder.ensurePrefixed requires the real game package
                -- directory (Paths.PACKAGES .. fallbackName) to already
                -- exist on disk before install — it renames an existing
                -- folder, it does not create one from nothing. So for
                -- files with no matching game package, we physically
                -- materialize a placeholder copy into that directory here,
                -- purely so ensurePrefixed has a source directory to
                -- copy-then-delete when installPack runs.
                --
                -- dryRun (Prism.validate) skips this copy entirely — a
                -- dry-run scan must never write into Paths.PACKAGES. The
                -- returned file entry is identical either way, so
                -- validate's report is accurate without the write.
                --
                -- IMPORTANT: the file entry returned to the caller (and
                -- eventually read by Builder.applyPackToPackage's own
                -- per-file copyFile) must still point at
                -- file.absolutePath — the ORIGINAL file on the SD card
                -- under packPath, not this staged copy. The staged copy
                -- lives under Paths.PACKAGES, which ensurePrefixed
                -- renames/deletes as its very first step when installPack
                -- runs; a file entry pointing there would go stale
                -- mid-install. The pack-root file is permanent for the
                -- duration of the install and is exactly what real
                -- structure packages already point at, so this keeps both
                -- code paths consistent.
                local copied, copyErr = true, nil
                if not dryRun then
                    local destAbsPath = fallbackGameDir .. "/" .. relPath
                    copied, copyErr = copyFileToPath(file.absolutePath, destAbsPath)
                end
                if not copied then
                    Log("scanPack: FAILED to materialize fallback file " .. relPath .. ": " .. tostring(copyErr))
                    copyFailed = true
                else
                    packages[fallbackName] = packages[fallbackName] or { files = {} }
                    table.insert(packages[fallbackName].files, {
                        absolutePath = file.absolutePath,
                        relativePath = relPath,
                    })
                end
            end
        end
    end

    return matched, fellBack, globalJson, copyFailed
end

--[[
  Loader.readManifest(packPath)

  Reads and decodes <packPath>/manifest.json. Pure read, no side effects.
  Shared by Prism.install and Prism.validate so both agree on what makes
  a manifest valid.

  Returns:
    manifest (table|nil) - decoded manifest.json, guaranteed to have a
                            string .id if ok
    err (string|nil)
]]
function Loader.readManifest(packPath)
    local manifestPath = packPath .. "/manifest.json"
    local f = io.open(manifestPath, "rb")
    if not f then
        return nil, "Failed to find manifest.json in: " .. tostring(packPath)
    end
    local content = f:read("*a")
    f:close()

    local ok, manifest = pcall(Json.decode, content)
    if not ok or type(manifest) ~= "table" or not manifest.id then
        return nil, "Invalid manifest.json (missing 'id'): " .. tostring(manifestPath)
    end

    return manifest, nil
end

--[[
  Loader.scanPack(packPath, index, packId, dryRun)

  Scans a Prism mod pack and reports which game packages it touches and
  which files it provides for each. Supports three layouts, any of which
  can be present in the same pack simultaneously:

  1. Real-structure (packages/<realPackageName>/<realPath>) — the pack
     author names the actual game package directly, e.g.:
       packages/remote_vehicle_paints_2.zip/textures/cars/jeep/epic/...
     This is the legacy layout retained for backward compatibility; the
     primary layout going forward is package/ (stage 2 below), per
     docs/GUIDE.md.

  2. package/ (singular) — the primary documented layout (see
     docs/GUIDE.md). Category folders sit directly inside package/:
       package/textures/cars/jeep/epic/jeep_evil_epic/chassis.png
       package/json/events/halloween_2024.json
     Files are walked with package/ itself as the base, so relative paths
     come out as textures/cars/... (not package/textures/...), and are
     then resolved against the game's .packages index exactly like flat
     files. Global-JSON prefixes (json/events/, json/seasons/,
     json/shop/) are routed to reserved pseudo-package buckets.

  3. Flat (files directly at pack root, alongside manifest.json), e.g.:
       textures/cars/jeep/epic/jeep_evil_epic/chassis.png
       json/vehicles/additional_customizations.json
     For flat files, Prism auto-resolves which real game package each one
     belongs to by matching its relative path against every existing
     package's filelist (via the game's decrypted .packages index). If no
     existing package claims that path, the file is bucketed into a single
     new package folder, named "<packId>.zip".

  Stages 2 and 3 share the same resolution logic (resolveFlatFiles):
  pathToPackage lookup, global-JSON routing, and fallback bucketing with
  dryRun-aware placeholder materialization for unmatched files.

  This does NOT read or modify the game's .packages index — it only
  describes the pack's own contents on disk. index is read-only here.

  Params:
    packPath (string) - absolute path to the root of a Prism pack
                         (the folder containing manifest.json)
    index (table)      - result of Loader.readIndex(), used to resolve
                          flat and package/ files against real package
                          filelists
    packId (string)    - installing pack's manifest id, used as the
                          fallback bucket name ("<packId>.zip") for files
                          that match no existing package
    dryRun (boolean)   - when true (used by Prism.validate), SKIPS the
                          physical placeholder-file materialization step
                          for fallback files (see resolveFlatFiles) — the
                          scan result is identical either way (every
                          returned file entry always points at the
                          original file under packPath, never the staged
                          copy), only the disk write into Paths.PACKAGES
                          is skipped. Real-structure and matched files
                          never touch disk during scanning regardless of
                          this flag, since they only ever read from
                          packPath.

  Returns:
    packages (table|nil) - {
                              [packageName] = {
                                files = { { absolutePath, relativePath }, ... }
                              },
                              ...
                            }
                            May contain reserved pseudo-package keys
                            (__json_events__, __json_seasons__,
                            __json_shop__) for global-JSON-routed files;
                            Builder handles these separately from real
                            packages.
    err (string|nil)
]]
function Loader.scanPack(packPath, index, packId, dryRun)
    Log("scanPack: start, packPath=" .. tostring(packPath) .. ", dryRun=" .. tostring(dryRun))

    local packages = {}
    local sawAnyDir = false
    local totalMatched = 0
    local totalFellBack = 0
    local totalGlobalJson = 0
    local anyCopyFailed = false

    -- ── 1. Real-structure: packages/<realPackageName>/<realPath> ──────────────
    -- Legacy layout, retained for backward compatibility. The primary
    -- layout going forward is package/ (stage 2 below).
    local packagesDir = packPath .. "/packages"
    local dir = File(packagesDir)

    if dir:exists() and dir:isDirectory() then
        local entries = dir:listFiles()
        if entries then
            Log("scanPack: found " .. tostring(#entries) .. " entries in packages/")
            for i = 1, #entries do
                local entry = entries[i]
                if entry:isDirectory() then
                    sawAnyDir = true
                    local packageName = tostring(entry:getName())
                    local absPath = tostring(entry:getAbsolutePath())
                    Log("scanPack: found package dir " .. packageName)

                    packages[packageName] = packages[packageName] or { files = {} }
                    local found = listFilesRecursive(absPath, absPath)
                    for j = 1, #found do
                        table.insert(packages[packageName].files, found[j])
                    end
                    Log("scanPack: " .. packageName .. " -> " .. tostring(#packages[packageName].files) .. " files")
                else
                    Log("scanPack: skipping non-directory entry " .. tostring(entry:getName()))
                end
            end
        else
            Log("scanPack: listFiles() returned nil for packages/")
        end
    else
        Log("scanPack: no packages/ dir found, skipping real-structure scan")
    end

    -- Prepare resolution context shared by stages 2 and 3.
    -- Both package/ and flat files are resolved the same way: pathToPackage
    -- lookup, global-JSON routing, fallback bucketing.
    local pathToPackage = nil
    local fallbackName = nil
    local fallbackGameDir = nil

    if index then
        pathToPackage = buildPathToPackageMap(index)
        fallbackName = tostring(packId or "unknown") .. ".zip"
        fallbackGameDir = Paths.PACKAGES .. fallbackName
    else
        Log("scanPack: no index provided — flat and package/ resolution will be skipped")
    end

    -- ── 2. package/ (singular): primary documented layout ─────────────────────
    -- Category folders sit directly inside package/. We walk with package/
    -- itself as the base so relative paths come out as textures/cars/...
    -- (not package/textures/cars/...), which is what pathToPackage keys on.
    local packageDir = packPath .. "/package"
    local pkgDir = File(packageDir)

    if pkgDir:exists() and pkgDir:isDirectory() then
        sawAnyDir = true
        Log("scanPack: found package/ dir, scanning with base=" .. packageDir)
        local pkgFiles = listFilesRecursive(packageDir, packageDir)

        if pathToPackage then
            local matched, fellBack, gj, copyFailed = resolveFlatFiles(
                pkgFiles, pathToPackage, fallbackName, fallbackGameDir, dryRun, packages)
            totalMatched = totalMatched + matched
            totalFellBack = totalFellBack + fellBack
            totalGlobalJson = totalGlobalJson + gj
            if copyFailed then anyCopyFailed = true end

            Log("scanPack: package/ scan done - " .. tostring(#pkgFiles) .. " file(s), "
                .. tostring(matched) .. " matched, "
                .. tostring(fellBack) .. " fell back, "
                .. tostring(gj) .. " global JSON")
        else
            Log("scanPack: package/ files present but no index — skipping resolution")
        end
    else
        Log("scanPack: no package/ dir found, skipping package/ scan")
    end

    -- ── 3. Flat: files directly at pack root, auto-resolved via index ─────────
    -- "package" and "packages" are in RESERVED_ROOT_NAMES so the flat loop
    -- skips them (they're handled by stages 1 and 2 above).
    local rootDir = File(packPath)
    local rootEntries = rootDir:exists() and rootDir:isDirectory() and rootDir:listFiles() or nil

    if rootEntries then
        if not pathToPackage then
            Log("scanPack: flat files may be present but no index was provided - skipping flat resolution")
        else
            local flatFilesFound = 0
            local flatDirs = 0

            for i = 1, #rootEntries do
                local entry = rootEntries[i]
                local name = tostring(entry:getName())

                if not RESERVED_ROOT_NAMES[name] and not name:match("^%.") then
                    if entry:isDirectory() then
                        sawAnyDir = true
                        flatDirs = flatDirs + 1
                        local absPath = tostring(entry:getAbsolutePath())
                        local found = listFilesRecursive(absPath, packPath)
                        flatFilesFound = flatFilesFound + #found

                        local matched, fellBack, gj, copyFailed = resolveFlatFiles(
                            found, pathToPackage, fallbackName, fallbackGameDir, dryRun, packages)
                        totalMatched = totalMatched + matched
                        totalFellBack = totalFellBack + fellBack
                        totalGlobalJson = totalGlobalJson + gj
                        if copyFailed then anyCopyFailed = true end
                    end
                    -- loose files directly at pack root (not inside any
                    -- top-level dir) are intentionally not scanned — a
                    -- relative path with no directory component can't
                    -- meaningfully match a game filelist entry, and isn't
                    -- expected content for either layout.
                end
            end

            Log("scanPack: flat scan done - " .. tostring(flatDirs) .. " dir(s), "
                .. tostring(flatFilesFound) .. " file(s), "
                .. tostring(totalMatched) .. " matched, "
                .. tostring(totalFellBack) .. " fell back, "
                .. tostring(totalGlobalJson) .. " global JSON")

            if anyCopyFailed then
                return nil, "Failed to materialize one or more new-package files for " .. fallbackName .. " (see log)"
            end
        end
    end

    local packageCount = 0
    for _ in pairs(packages) do packageCount = packageCount + 1 end

    if not sawAnyDir or packageCount == 0 then
        Log("scanPack: no content found in any layout")
        return nil, "Pack has no content: no packages/, package/, or recognizable flat content at pack root"
    end

    Log("scanPack: done, " .. tostring(packageCount) .. " package(s) total")
    return packages, nil
end

return Loader
