--[[
  api.lua - Prism's public API surface.

  Every function here follows one rule: pure logic, no gg.alert / gg.toast
  / gg.choice / gg.prompt anywhere. Every function returns (ok, result) or
  (ok, err-table) - never throws past its own boundary, never talks to
  the user directly. This is what main.lua's UI calls into, and it's
  what an entirely separate script (e.g. VOID) can require() and call
  into directly, since GG has no cross-process IPC - "cross-script" here
  means "embedded as a library in the caller's own Lua state", per the
  README's stated design ("designed to be embedded into Void while
  remaining a standalone project").

  Mounted onto the Prism core table by main.lua as Prism.install,
  Prism.uninstall, Prism.status, Prism.validate, Prism.changeOrder,
  Prism.help - callers never need to know this file exists.
]]

local Api = {}

local Loader
local Builder
local Log

function Api.init(core)
    Loader = core.Loader
    Builder = core.Builder
    Log = core.Log
end

--[[
  resolvePackPath(packPath)

  If packPath points to a .zip file, extracts it to a temp directory
  and returns the extracted folder path. Otherwise returns packPath
  unchanged. The caller is responsible for calling cleanupExtractedDir
  with the returned (path, isExtracted) pair when done.

  Params:
    packPath (string) - absolute path to a folder OR a .zip file

  Returns:
    resolvedPath (string) - path to use for manifest/scan operations
    isExtracted   (boolean) - true if a temp dir was created
    tempDir       (string|nil) - the temp dir path if extracted, for cleanup
    err           (string|nil) - error message if extraction failed
]]
local function resolvePackPath(packPath)
    -- Detect .zip extension (case-insensitive)
    local lower = packPath:lower()
    if lower:sub(-4) ~= ".zip" then
        return packPath, false, nil, nil
    end

    Log("resolvePackPath: zip detected, extracting " .. packPath)

    -- Create a temp directory next to the zip file
    -- e.g. /path/to/CoolModPack.zip -> /path/to/.prism_tmp_CoolModPack
    local baseName = packPath:match("([^/]+)%.[zZ][iI][pP]$") or "unknown"
    local zipDir = packPath:match("^(.*)/[^/]+$") or "."
    local tempDir = zipDir .. "/.prism_tmp_" .. baseName

    -- Clean up stale temp dir if it exists from a previous failed run
    local File = luajava.bindClass("java.io.File")
    local existing = File(tempDir)
    if existing:exists() then
        Log("resolvePackPath: removing stale temp dir " .. tempDir)
        -- Best-effort cleanup; if it fails, extraction will try to overwrite
        pcall(function()
            local entries = existing:listFiles()
            if entries then
                for i = 1, #entries do
                    entries[i]:delete()
                end
            end
            existing:delete()
        end)
    end

    local ok, err = Loader.extractZip(packPath, tempDir)
    if not ok then
        return nil, false, nil, err
    end

    Log("resolvePackPath: extracted to " .. tempDir)

    -- Check for a wrapper directory: if manifest.json is not at the temp
    -- root, but there is exactly one subdirectory that DOES contain
    -- manifest.json, descend into it. This handles zips created by
    -- "zip this folder" workflows (Android, Windows Explorer, etc.) where
    -- the zip contains a top-level folder matching the zip's name.
    --   e.g. CoolModPack.zip extracts to:
    --     .prism_tmp_CoolModPack/CoolModPack/manifest.json  <- wrapper
    --   instead of:
    --     .prism_tmp_CoolModPack/manifest.json              <- no wrapper
    local manifestAtRoot = io.open(tempDir .. "/manifest.json", "rb")
    if manifestAtRoot then manifestAtRoot:close() end

    if not manifestAtRoot then
        local tempFile = File(tempDir)
        local children = tempFile:listFiles()
        if children then
            local dirCount, dirChild = 0, nil
            for i = 1, #children do
                if children[i]:isDirectory() then
                    dirCount = dirCount + 1
                    dirChild = children[i]
                end
            end
            -- Only descend if there's exactly one subdirectory AND it
            -- contains manifest.json. Ambiguous layouts stay at temp root
            -- and let readManifest produce the usual error.
            if dirCount == 1 and dirChild then
                local childPath = tostring(dirChild:getAbsolutePath())
                local mf = io.open(childPath .. "/manifest.json", "rb")
                if mf then
                    mf:close()
                    Log("resolvePackPath: wrapper dir detected, descending into " .. childPath)
                    return childPath, true, tempDir, nil
                end
            end
        end
    end

    return tempDir, true, tempDir, nil
end
--[[
  cleanupExtractedDir(tempDir)

  Removes a temp extraction directory created by resolvePackPath.
  Best-effort: logs a warning on failure but never throws.
]]
local function cleanupExtractedDir(tempDir)
    if not tempDir then return end
    Log("cleanupExtractedDir: removing " .. tempDir)
    local File = luajava.bindClass("java.io.File")
    local function removeRecursive(f)
        if not f:exists() then return end
        if f:isDirectory() then
            local entries = f:listFiles()
            if entries then
                for i = 1, #entries do
                    removeRecursive(entries[i])
                end
            end
        end
        f:delete()
    end
    local dir = File(tempDir)
    removeRecursive(dir)
end


--[[
  Api.install(packPath, priority)

  Full end-to-end install: reads the pack's manifest, refuses if that
  packId is already installed, reads the game's .packages index, scans
  the pack (real-structure and/or flat layout), and applies it via
  Builder.installPack.

  Params:
    packPath (string)     - absolute path to the pack root OR a .zip file (containing
                             manifest.json) OR a path to a .zip file
                             (extracted to a temp dir automatically)
    priority (number|nil) - defaults to top-of-stack, see
                             Builder.defaultPriority

  Returns:
    ok (boolean)
    result (table) - on success: Builder.installPack's report, plus
                      packId, packName, packageCount, totalFiles
                    - on failure: { err = string }
]]
function Api.install(packPath, priority)
    if type(packPath) ~= "string" or packPath == "" then
        return false, { err = "packPath is required" }
    end

    -- If packPath is a .zip file, extract it to a temp dir first
    local resolvedPath, isExtracted, tempDir, zipErr = resolvePackPath(packPath)
    if not resolvedPath then
        return false, { err = "Failed to extract zip: " .. tostring(zipErr) }
    end

    -- Wrap in pcall so we always clean up the temp dir (if extracted).
    -- NOTE: pcall(f) returns (pcallOk, ...f's own return values...) as
    -- SEPARATE values, not packed into a table - so we must capture the
    -- inner function's two return values (innerOk, innerResult) directly
    -- here, not as a single "result" table (indexing result[1]/result[2]
    -- on that would break, since result would just be the first raw
    -- return value, e.g. the boolean `true`).
    local pcallOk, innerOk, innerResult = pcall(function()
        local manifest, manifestErr = Loader.readManifest(resolvedPath)
        if not manifest then
            return false, { err = manifestErr }
        end
        local packId = manifest.id
        local packName = manifest.name or packId

        local prismCheck = Builder.readPrismFile()
        if Builder.findInstalledPack(prismCheck, packId) then
            return false, { err = "Pack '" .. packId .. "' is already installed" }
        end

        Log("Api.install: reading .packages for " .. packId)
        local index, indexErr = Loader.readIndex()
        if not index then
            return false, { err = "Failed to read game index: " .. tostring(indexErr) }
        end

        Log("Api.install: scanning " .. tostring(resolvedPath))
        local scannedPack, scanErr = Loader.scanPack(resolvedPath, index, packId)
        if not scannedPack then
            return false, { err = scanErr }
        end

        local packageCount, totalFiles = 0, 0
        for _, packageData in pairs(scannedPack) do
            packageCount = packageCount + 1
            totalFiles = totalFiles + #packageData.files
        end
        if packageCount == 0 then
            return false, { err = "No content found in pack: no packages/ directory and no recognizable flat content at pack root" }
        end
        if totalFiles == 0 then
            return false, { err = "Package folder(s) found, but they contain no files" }
        end

        Log("Api.install: installing " .. packId .. " (" .. packageCount .. " package(s), " .. totalFiles .. " file(s))")
        local installOk, report = Builder.installPack(index, scannedPack, packId, priority)
        if not installOk then
            return false, report
        end

        report.packId = packId
        report.packName = packName
        report.packageCount = packageCount
        report.totalFiles = totalFiles
        return true, report
    end)

    -- Always clean up temp dir if we extracted one
    if isExtracted then
        cleanupExtractedDir(tempDir)
    end

    if not pcallOk then
        -- pcall caught a raw Lua error (innerOk here is actually the error message)
        Log("Api.install: crashed - " .. tostring(innerOk))
        return false, { err = tostring(innerOk) }
    end

    return innerOk, innerResult
end

--[[
  Api.uninstall(packId)

  Returns:
    ok (boolean)
    result (table) - Builder.uninstallPack's report, or { err = string }
]]
function Api.uninstall(packId)
    if type(packId) ~= "string" or packId == "" then
        return false, { err = "packId is required" }
    end

    Log("Api.uninstall: reading .packages for " .. packId)
    local index, indexErr = Loader.readIndex()
    if not index then
        return false, { err = "Failed to read game index: " .. tostring(indexErr) }
    end

    return Builder.uninstallPack(index, packId)
end

--[[
  Api.status()

  Lists every currently-installed pack from packages/.prism. Read-only -
  never touches .packages.

  Returns:
    ok (boolean) - always true (an empty install is not an error)
    result (table) - {
      packs = {
        { id, priority, packages = { packageName, ... },
          priorityMismatch = true|nil },
        ...
      }, -- sorted highest priority first, id alphabetically as tiebreak
      conflictCount = number, -- total contested paths across all packages
    }
]]
function Api.status()
    local prism = Builder.readPrismFile()

    local packsById = {}
    for packageName, pkgEntry in pairs(prism.packages) do
        for _, p in ipairs(pkgEntry.packs) do
            local entry = packsById[p.id]
            if not entry then
                entry = { id = p.id, priority = p.priority, packages = {} }
                packsById[p.id] = entry
            elseif entry.priority ~= p.priority then
                -- should never legitimately happen - installPack applies
                -- one priority to every package a pack touches in a
                -- single call, and changeOrder updates all of them
                -- together too - flagged defensively rather than assumed
                entry.priorityMismatch = true
            end
            table.insert(entry.packages, packageName)
        end
    end

    -- Also include global JSON bucket contributions
    if prism.globalJson then
        for bucketKey, bucketEntry in pairs(prism.globalJson) do
            for _, p in ipairs(bucketEntry.packs) do
                local entry = packsById[p.id]
                if not entry then
                    entry = { id = p.id, priority = p.priority, packages = {} }
                    packsById[p.id] = entry
                elseif entry.priority ~= p.priority then
                    entry.priorityMismatch = true
                end
                table.insert(entry.packages, bucketKey)
            end
        end
    end

    local packs = {}
    for _, entry in pairs(packsById) do
        table.insert(packs, entry)
    end
    table.sort(packs, function(a, b)
        if a.priority ~= b.priority then return a.priority > b.priority end
        return a.id < b.id
    end)

    local conflictCount = 0
    for _, conflictsForPkg in pairs(prism.conflicts) do
        for _ in pairs(conflictsForPkg) do
            conflictCount = conflictCount + 1
        end
    end

    return true, { packs = packs, conflictCount = conflictCount }
end

--[[
  Api.validate(packPath, priority)

  Dry-run scan: reports what installing this pack WOULD do, without
  writing anything to disk (Loader.scanPack is called with dryRun=true,
  Builder.predictApply never mutates state or touches disk). Uses this
  for pre-install sanity checks and conflict previews.

  Params:
    packPath (string)     - absolute path to the pack root
    priority (number|nil) - defaults to the SAME top-of-stack value
                             Api.install would use if left unset (see
                             Builder.defaultPriority), so win/lose
                             predictions match what an unqualified
                             Api.install(packPath) call would actually do

  Returns:
    ok (boolean)
    result (table) - on success: {
        packId, packName,
        alreadyInstalled (boolean),
        priorityUsed (number),  -- the priority these predictions were made against
        packageCount, totalFiles,
        mergeCount, soloCount, alreadyOwnedCount,
        conflictWinCount, conflictLoseCount,
        packages = {
          [packageName] = {
            files = { { relativePath, kind, addedCount|opponent|opponentPriority }, ... }
          },
          ...
        },
      }
    - on failure: { err = string }
]]
function Api.validate(packPath, priority)
    if type(packPath) ~= "string" or packPath == "" then
        return false, { err = "packPath is required" }
    end

    -- If packPath is a .zip file, extract it to a temp dir first
    local resolvedPath, isExtracted, tempDir, zipErr = resolvePackPath(packPath)
    if not resolvedPath then
        return false, { err = "Failed to extract zip: " .. tostring(zipErr) }
    end

    -- Wrap in pcall so we always clean up the temp dir (if extracted).
    -- NOTE: same pcall multi-return caveat as Api.install above - capture
    -- the inner function's two return values directly, don't index a
    -- packed "result" table.
    local pcallOk, innerOk, innerResult = pcall(function()
        local manifest, manifestErr = Loader.readManifest(resolvedPath)
        if not manifest then
            return false, { err = manifestErr }
        end
        local packId = manifest.id
        local packName = manifest.name or packId

        local prism = Builder.readPrismFile()
        local alreadyInstalled = Builder.findInstalledPack(prism, packId)

        Log("Api.validate: reading .packages for " .. packId)
        local index, indexErr = Loader.readIndex()
        if not index then
            return false, { err = "Failed to read game index: " .. tostring(indexErr) }
        end

        Log("Api.validate: dry-run scanning " .. tostring(resolvedPath))
        local scannedPack, scanErr = Loader.scanPack(resolvedPath, index, packId, true) -- dryRun
        if not scannedPack then
            return false, { err = scanErr }
        end

        if priority == nil then
            priority = Builder.defaultPriority(prism, scannedPack)
        end

        local packages = {}
        local packageCount, totalFiles = 0, 0
        local mergeCount, soloCount, alreadyOwnedCount, winCount, loseCount = 0, 0, 0, 0, 0
        local globalJsonMergeCount = 0

        for packageName, packageData in pairs(scannedPack) do
            packageCount = packageCount + 1
            local outcomes = Builder.predictApply(prism, packageName, packageData.files, packId, priority)

            for _, o in ipairs(outcomes) do
                totalFiles = totalFiles + 1
                if o.kind == "merge" then mergeCount = mergeCount + 1
                elseif o.kind == "solo" then soloCount = soloCount + 1
                elseif o.kind == "already_owned" then alreadyOwnedCount = alreadyOwnedCount + 1
                elseif o.kind == "conflict_win" then winCount = winCount + 1
                elseif o.kind == "conflict_lose" then loseCount = loseCount + 1
                elseif o.kind == "global_json_merge" then globalJsonMergeCount = globalJsonMergeCount + 1
                end
            end

            packages[packageName] = { files = outcomes }
        end

        return true, {
            packId = packId,
            packName = packName,
            alreadyInstalled = alreadyInstalled,
            priorityUsed = priority,
            packageCount = packageCount,
            totalFiles = totalFiles,
            mergeCount = mergeCount,
            soloCount = soloCount,
            alreadyOwnedCount = alreadyOwnedCount,
            conflictWinCount = winCount,
            conflictLoseCount = loseCount,
            globalJsonMergeCount = globalJsonMergeCount,
            packages = packages,
        }
    end)

    -- Always clean up temp dir if we extracted one
    if isExtracted then
        cleanupExtractedDir(tempDir)
    end

    if not pcallOk then
        Log("Api.validate: crashed - " .. tostring(innerOk))
        return false, { err = tostring(innerOk) }
    end

    return innerOk, innerResult
end

--[[
  Api.changeOrder(packId, newPriority)

  Returns:
    ok (boolean)
    result (table) - Builder.changeOrder's report, or { err = string }
]]
function Api.changeOrder(packId, newPriority)
    if type(packId) ~= "string" or packId == "" then
        return false, { err = "packId is required" }
    end
    if type(newPriority) ~= "number" then
        return false, { err = "newPriority is required and must be a number" }
    end

    Log("Api.changeOrder: reading .packages for " .. packId)
    local index, indexErr = Loader.readIndex()
    if not index then
        return false, { err = "Failed to read game index: " .. tostring(indexErr) }
    end

    return Builder.changeOrder(index, packId, newPriority)
end

--[[
  Api.help()

  Static reference for the whole Prism API surface. No side effects,
  never fails - callers (e.g. main.lua's UI, or another script) can
  display result.text directly.
]]
function Api.help()
    local lines = {
        "Prism.install(packPath, priority?)",
        "  Installs a mod pack from packPath (a folder OR .zip file containing manifest.json).",
        "  priority defaults to top-of-stack (always wins new conflicts).",
        "",
        "Prism.uninstall(packId)",
        "  Fully reverses a pack's install across every package it touched.",
        "",
        "Prism.status()",
        "  Lists installed packs, their priority, and which packages they touch.",
        "  Read-only, never writes .packages.",
        "",
        "Prism.validate(packPath, priority?)",
        "  Dry-run scan: reports matched/merge/solo/conflict outcomes for every",
        "  file the pack would touch, without writing anything to disk.",
        "",
        "Prism.changeOrder(packId, newPriority)",
        "  Changes a pack's priority and re-resolves any conflicts it's party to.",
        "  Only rewrites .packages for packages whose live file content actually",
        "  changed as a result.",
        "",
        "Prism.help()",
        "  This text.",
        "",
        "Every function returns (ok, result). On failure, result.err is a",
        "human-readable string. None of these functions call gg.alert/gg.toast/",
        "gg.choice/gg.prompt - callers own all user interaction.",
    }
    return true, { text = table.concat(lines, "\n"), lines = lines }
end

return Api
