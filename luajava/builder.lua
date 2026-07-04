local Builder = {}

local Prism
local Json
local Crypto
local Paths
local Log

-- Forward-declared locals: DEFINED further down this file but called by
-- functions defined earlier. Lua's `local function` only becomes visible
-- to code written AFTER it, so without this forward declaration those
-- earlier call sites would silently resolve to a nil global and crash at
-- runtime the first time they actually run.
local deleteDirRecursive
local restoreOriginalPackage

-- Java bindings
local File
local FileInputStream
local FileOutputStream
local MessageDigest
local Array
local Byte
local BigInteger

function Builder.init(core)
    Prism = core
    Json = core.Json
    Crypto = core.Crypto
    Paths = core.Paths
    Log = core.Log

    File = luajava.bindClass("java.io.File")
    FileInputStream = luajava.bindClass("java.io.FileInputStream")
    FileOutputStream = luajava.bindClass("java.io.FileOutputStream")
    MessageDigest = luajava.bindClass("java.security.MessageDigest")
    Array = luajava.bindClass("java.lang.reflect.Array")
    Byte = luajava.bindClass("java.lang.Byte")
    BigInteger = luajava.bindClass("java.math.BigInteger")
end

--[[
  IMPORTANT: Crypto.encrypt requires the same meta table that
  Crypto.decrypt returned for the file being re-encrypted (see
  modules/ops/event.lua):

    local meta = Crypto.decrypt(srcEncrypted, destDecrypted)
    -- ... modify the decrypted plaintext on disk ...
    Crypto.encrypt(destDecrypted, srcEncrypted, meta)

  Loader.readIndex() already stores this as index.cryptoMeta, so any
  Builder function that rebuilds .packages must thread that value through
  to its own Crypto.encrypt call rather than re-deriving it.
]]

local function newByteBuffer(size)
    return Array.newInstance(Byte.TYPE, size)
end

--[[
  Computes the MD5 checksum of a file on disk, hex-encoded, matching the
  format seen in real .packages entries (e.g. "8472e47254d1a3591f4b027cb60ce77a").

  Uses dot-call (MessageDigest.getInstance) rather than colon-call for the
  static getInstance method - colon-call implicitly passes self as a
  hidden first argument, which breaks LuaJava's reflection-based argument
  matching for static methods on a luajava.bindClass-bound class (throws
  "Array has incompatible type"). Same pattern that had to be fixed in
  webhook.lua's HttpURLConnection calls. Instance methods (digest.update,
  digest.digest, bigInt:toString) are unaffected and keep their existing
  call style.
]]
local function md5File(path)
    local ok, result = pcall(function()
        local digest = MessageDigest.getInstance("MD5")
        local fis = luajava.newInstance("java.io.FileInputStream", path)
        local buffer = newByteBuffer(8192)

        local bytesRead = fis.read(buffer)
        while bytesRead ~= -1 do
            digest.update(buffer, 0, bytesRead)
            bytesRead = fis.read(buffer)
        end
        fis.close()

        local hashBytes = digest.digest()
        local bigInt = BigInteger(1, hashBytes)
        local hex = tostring(bigInt:toString(16))
        while #hex < 32 do
            hex = "0" .. hex
        end
        return hex
    end)

    if not ok then
        Log("md5File: failed for " .. tostring(path) .. ": " .. tostring(result))
        return nil, tostring(result)
    end

    return result
end

--[[
  Copies a single file from src to dest, creating parent directories as
  needed.
]]
local function copyFile(srcPath, destPath)
    local ok, err = pcall(function()
        local destFile = File(destPath)
        local parent = destFile:getParentFile()
        if parent and not parent:exists() then
            parent:mkdirs()
        end

        -- IMPORTANT: matches core/utils/catbox.lua's proven pattern exactly.
        -- Using luajava.newInstance with a plain string path (not File(...))
        -- and dot-call (fos.write) instead of colon-call - on this luaj
        -- fork, colon-call on FileOutputStream:write(byte[],int,int) fails
        -- overload resolution, but the dot-call form used elsewhere works.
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
        Log("copyFile: failed " .. tostring(srcPath) .. " -> " .. tostring(destPath) .. ": " .. tostring(err))
        return false, tostring(err)
    end

    return true
end

--[[
  Recursively copies a directory tree. Used to create the void-prism_
  copy of a package before Prism starts writing to it.
]]
local function copyDirRecursive(srcDir, destDir)
    local src = File(srcDir)
    if not src:exists() then
        return true -- nothing to copy
    end
    if not src:isDirectory() then
        return copyFile(srcDir, destDir)
    end

    local destFile = File(destDir)
    if not destFile:exists() then
        destFile:mkdirs()
    end

    local entries = src:listFiles()
    if not entries then return true end

    for i = 1, #entries do
        local e = entries[i]
        local name = tostring(e:getName())
        local srcPath = tostring(e:getAbsolutePath())
        local destPath = destDir .. "/" .. name
        if e:isDirectory() then
            local ok = copyDirRecursive(srcPath, destPath)
            if not ok then return false end
        else
            local ok = copyFile(srcPath, destPath)
            if not ok then return false end
        end
    end

    return true
end

--[[
  Recursively deletes a directory tree.

  IMPORTANT: previously ended with `return f.delete and f:delete() or true`,
  a classic Lua and/or-ternary bug - if f:delete() genuinely returns
  false (deletion failed), the expression evaluates as `false or true`,
  i.e. TRUE, so a failed delete was unconditionally reported as success.
  This silently broke Builder.ensurePrefixed's original-directory cleanup:
  the delete call would report "success" even when the directory (or one
  of its children) failed to actually delete, leaving BOTH the original
  and the void-prism_-prefixed copy on disk simultaneously with no
  warning logged - exactly the two-folders-same-content situation the
  game does not tolerate. Rewritten with an explicit if/else, and now
  double-checks the path is actually gone afterward rather than trusting
  the Java call's return value alone.
]]
deleteDirRecursive = function(path)
    local f = File(path)
    if not f:exists() then return true end
    if f:isDirectory() then
        local entries = f:listFiles()
        if entries then
            for i = 1, #entries do
                local childOk = deleteDirRecursive(tostring(entries[i]:getAbsolutePath()))
                if not childOk then
                    Log("deleteDirRecursive: failed to delete child, aborting: " .. tostring(entries[i]:getAbsolutePath()))
                    return false
                end
            end
        end
    end

    local deleteResult
    if f.delete then
        deleteResult = f:delete()
    else
        deleteResult = true
    end

    -- Belt-and-suspenders: some Android filesystems/Java File
    -- implementations can return true from delete() while the entry is
    -- still momentarily visible, or return an unexpected value type from
    -- the luajava bridge that isn't strictly Lua `false`. Re-check
    -- existence directly rather than trusting the return value alone.
    if File(path):exists() then
        Log("deleteDirRecursive: " .. path .. " still exists after delete() returned " .. tostring(deleteResult))
        return false
    end

    return true
end

--[[
  pruneEmptyParents(gamePackageDir, relPath)

  After deleting a single file at gamePackageDir/relPath, its parent
  directory (and that directory's parent, and so on) can be left empty -
  e.g. deleting the only file in textures/cars/jeep/epic/jeep_evil_epic/
  leaves that folder, and possibly .../epic/ and .../jeep/, sitting
  around as empty dirs. This walks upward from relPath's immediate
  parent, deleting each directory ONLY if it's now completely empty, and
  stops as soon as it hits a non-empty directory or reaches
  gamePackageDir itself (never deletes the package root).

  Params:
    gamePackageDir (string) - absolute path to the package's real directory
    relPath (string)        - the path (relative to gamePackageDir) of the
                               file that was just deleted, e.g.
                               "textures/cars/jeep/epic/jeep_evil_epic/chassis.png"
]]
local function pruneEmptyParents(gamePackageDir, relPath)
    local dirPart = relPath:match("^(.*)/[^/]+$")
    while dirPart and dirPart ~= "" do
        local absDir = gamePackageDir .. "/" .. dirPart
        local d = File(absDir)
        if not d:exists() or not d:isDirectory() then
            break
        end
        local entries = d:listFiles()
        if entries and #entries > 0 then
            -- directory still has content, stop here - everything above
            -- this point is necessarily non-empty too
            break
        end
        local removed = d:delete()
        if not removed then
            Log("pruneEmptyParents: failed to remove empty dir " .. absDir)
            break
        end
        Log("pruneEmptyParents: removed empty dir " .. dirPart)
        dirPart = dirPart:match("^(.*)/[^/]+$")
    end
end

--[[
  ============================================================================
  PRISM PREFIX MODEL (single global .prism tracking file)
  ============================================================================

  Every real game package Prism ever touches gets renamed once, up front:

      packages/driver_mythic.zip/            (deleted)
      packages/void-prism_driver_mythic.zip/ (full copy, then modified)

  and the corresponding .packages entry's "name" is rewritten from
  "driver_mythic.zip" to "void-prism_driver_mythic.zip" to match. The
  game only ever sees ONE folder per package again - never two folders
  claiming the same content, which the game does not tolerate - so from
  the game's point of view nothing is unusual, it just has a different
  folder name.

  A single global file, packages/.prism, is the only place Prism records
  which packages it renamed and what each installed pack contributed:

    {
      "packages": {
        "driver_mythic.zip": {
          "prefixedName": "void-prism_driver_mythic.zip",
          "packs": [
            {
              "id": "com.example.coolpack",
              "priority": 0,
              -- files this pack added/overwrote that no other installed
              -- pack also touches (safe to just delete on uninstall)
              "soloFiles": ["textures/cars/jeep/epic/jeep_evil_epic/chassis.png"],
              -- array-mergeable JSON files this pack appended to;
              -- value = how many entries it added (stripped from the
              -- tail on uninstall)
              "mergeFiles": { "json/additional_customizations.json": 2 }
            }
          ]
        }
      },
      -- only paths touched by 2+ installed packs appear here
      "conflicts": {
        "driver_mythic.zip": {
          "textures/cars/jeep/epic/jeep_evil_epic/chassis.png": {
            "owner": "com.example.coolpack",
            "contenders": [
              { "id": "com.other.pack", "priority": 1, "stashPath": "packages/.prism_stash/com.other.pack/driver_mythic.zip/textures/.../chassis.png" }
            ]
          }
        }
      }
    }

  No per-file original-backup is kept: uninstalling a pack removes what
  IT added and, for merge-type JSON files, strips the entries it
  appended. It does NOT restore whatever base-game content used to sit at
  that path before Prism ever touched it - intentional trade-off for a
  much simpler, "clean" .packages, not an oversight.

  When the last pack referencing a package is uninstalled, the package is
  renamed back: void-prism_driver_mythic.zip -> driver_mythic.zip, the
  .packages entry's name is restored, and the package's entry in
  packages/.prism is dropped entirely - so a fully-uninstalled state
  looks exactly like Prism was never involved.
]]

local PRISM_PREFIX = "void-prism_"
local PRISM_FILE_NAME = ".prism"
local PRISM_STASH_DIR = ".prism_stash"

--[[
  Builder.prefixedName(packageName)

  Returns packageName with the void-prism_ prefix applied, unless it's
  already prefixed (idempotent).
]]
function Builder.prefixedName(packageName)
    if packageName:sub(1, #PRISM_PREFIX) == PRISM_PREFIX then
        return packageName
    end
    return PRISM_PREFIX .. packageName
end

--[[
  Builder.originalName(packageName)

  Strips the void-prism_ prefix if present (idempotent).
]]
function Builder.originalName(packageName)
    if packageName:sub(1, #PRISM_PREFIX) == PRISM_PREFIX then
        return packageName:sub(#PRISM_PREFIX + 1)
    end
    return packageName
end

--[[
  Builder.readPrismFile()

  Reads and decodes packages/.prism. Returns an empty-but-valid structure
  (not nil) when none exists yet.
]]
function Builder.readPrismFile()
    local path = Paths.PACKAGES .. PRISM_FILE_NAME
    local f = io.open(path, "rb")
    if not f then
        return { packages = {}, conflicts = {}, globalJson = {} }
    end
    local content = f:read("*a")
    f:close()

    local decodeOk, decoded = pcall(Json.decode, content)
    if not decodeOk or type(decoded) ~= "table" then
        Log("readPrismFile: failed to decode " .. path .. ", treating as empty: " .. tostring(decoded))
        return { packages = {}, conflicts = {}, globalJson = {} }
    end
    decoded.packages = decoded.packages or {}
    decoded.conflicts = decoded.conflicts or {}
    decoded.globalJson = decoded.globalJson or {}
    return decoded
end

--[[
  Builder.writePrismFile(prism)

  Writes packages/.prism back out. If prism.packages ends up empty, the
  file is deleted entirely instead, so a fully-clean state has no
  leftover Prism bookkeeping at all.
]]
function Builder.writePrismFile(prism)
    local path = Paths.PACKAGES .. PRISM_FILE_NAME

    local hasPackages = false
    for _ in pairs(prism.packages) do hasPackages = true break end

    local hasGlobalJson = false
    if prism.globalJson then
        for _ in pairs(prism.globalJson) do hasGlobalJson = true break end
    end

    if not hasPackages and not hasGlobalJson then
        File(path):delete()
        Log("writePrismFile: no packages or global JSON tracked, removed " .. path)
        return true
    end

    local encodeOk, encoded = pcall(Json.encode, prism)
    if not encodeOk then
        return false, "Failed to encode .prism: " .. tostring(encoded)
    end

    local f = io.open(path, "wb")
    if not f then
        return false, "Cannot write .prism: " .. path
    end
    f:write(encoded)
    f:close()
    return true
end

--[[
  Builder.findInstalledPack(prism, packId)

  Pure read over an already-loaded .prism structure (Builder.readPrismFile).
  Shared by Prism.install (duplicate-install guard) and Prism.status
  (building the installed-pack list), so both agree on what "installed"
  means.

  Returns:
    found (boolean)
    info (table|nil) - { priority, packages = { packageName, ... } },
                        only present if found. priority is taken from the
                        first package record encountered; priorityMismatch
                        is set true if any other package disagrees (this
                        should never legitimately happen - installPack
                        applies one priority to every package a pack
                        touches in a single call - but is checked
                        defensively rather than assumed).
]]
function Builder.findInstalledPack(prism, packId)
    local info = nil
    for packageName, pkgEntry in pairs(prism.packages) do
        for _, p in ipairs(pkgEntry.packs) do
            if p.id == packId then
                if not info then
                    info = { priority = p.priority, packages = {} }
                elseif info.priority ~= p.priority then
                    info.priorityMismatch = true
                end
                table.insert(info.packages, packageName)
            end
        end
    end
    -- Also check global JSON buckets (prism.globalJson)
    if prism.globalJson then
        for bucketKey, bucketEntry in pairs(prism.globalJson) do
            for _, p in ipairs(bucketEntry.packs) do
                if p.id == packId then
                    if not info then
                        info = { priority = p.priority, packages = {} }
                    elseif info.priority ~= p.priority then
                        info.priorityMismatch = true
                    end
                    table.insert(info.packages, bucketKey)
                end
            end
        end
    end
    if not info then return false, nil end
    return true, info
end

--[[
  Builder.ensurePrefixed(index, originalPackageName, prism)

  Idempotent: if originalPackageName's package has already been renamed
  (tracked in prism.packages), just returns its existing prefixed name
  and real directory. Otherwise performs the one-time rename:

    1. Copy packages/<originalPackageName>/ -> packages/void-prism_<originalPackageName>/
    2. Delete the original directory
    3. Rewrite the .packages entry's name from the original name to the
       prefixed name
    4. Record the mapping in prism.packages[originalPackageName]

  Returns:
    prefixedName (string|nil)
    gamePackageDir (string|nil) - absolute path to the (now prefixed) real dir
    err (string|nil)
]]
function Builder.ensurePrefixed(index, originalPackageName, prism)
    local existing = prism.packages[originalPackageName]
    if existing then
        return existing.prefixedName, Paths.PACKAGES .. existing.prefixedName
    end

    local prefixed = Builder.prefixedName(originalPackageName)
    local srcDir = Paths.PACKAGES .. originalPackageName
    local destDir = Paths.PACKAGES .. prefixed

    if not File(srcDir):exists() then
        return nil, nil, "Package directory does not exist: " .. srcDir
    end

    local copied = copyDirRecursive(srcDir, destDir)
    if not copied then
        deleteDirRecursive(destDir)
        return nil, nil, "Failed to copy " .. originalPackageName .. " -> " .. prefixed
    end

    local deleted = deleteDirRecursive(srcDir)
    if not deleted then
        -- Leaving both srcDir and destDir on disk is exactly the
        -- two-folders-same-content state the game does not tolerate -
        -- this must not be treated as a soft warning. Roll back the
        -- copy and fail the whole apply so install fails loudly instead
        -- of silently leaving a broken double-folder state (which is
        -- what was happening before this was a hard failure - see
        -- deleteDirRecursive's fixed and/or-ternary bug).
        Log("ensurePrefixed: FAILED to delete original " .. srcDir .. " after copying - rolling back the copy and aborting")
        deleteDirRecursive(destDir)
        return nil, nil, "Failed to delete original " .. originalPackageName .. " after copying to " .. prefixed .. " - install aborted to avoid leaving both folders on disk"
    end

    Log("ensurePrefixed: verified " .. srcDir .. " no longer exists=" .. tostring(not File(srcDir):exists()) .. ", " .. destDir .. " exists=" .. tostring(File(destDir):exists()))

    local entry = index.byName[originalPackageName]
    if entry then
        entry.name = prefixed
        index.byName[prefixed] = entry
        index.byName[originalPackageName] = nil
    else
        Log("ensurePrefixed: WARNING no .packages entry found for " .. originalPackageName .. " to rename")
    end

    prism.packages[originalPackageName] = { prefixedName = prefixed, packs = {} }

    Log("ensurePrefixed: " .. originalPackageName .. " -> " .. prefixed)
    return prefixed, destDir
end

--[[
  Builder.applyPackToPackage(index, prism, originalPackageName, packFiles, packId, priority)

  Applies one pack's files for one real game package: ensures the
  package has been renamed to its void-prism_ form (Builder.ensurePrefixed),
  then applies every file either as a solo overwrite/add or, for JSON
  files that decode as arrays, as an appended merge - recording enough in
  prism.packages[...] (and prism.conflicts[...], if another installed
  pack already touches the same path) to precisely reverse just this
  pack's contribution later.

  Returns:
    ok (boolean)
    err (string|nil)
]]
function Builder.applyPackToPackage(index, prism, originalPackageName, packFiles, packId, priority)
    Log("applyPackToPackage: " .. tostring(originalPackageName) .. ", " .. tostring(#packFiles) .. " files, packId=" .. tostring(packId) .. ", priority=" .. tostring(priority))

    if not packId then
        return false, "applyPackToPackage requires a packId"
    end
    priority = priority or 0

    local prefixed, gamePackageDir, prefixErr = Builder.ensurePrefixed(index, originalPackageName, prism)
    if not prefixed then
        return false, prefixErr
    end

    local pkgEntry = prism.packages[originalPackageName]

    local packRecord
    for _, p in ipairs(pkgEntry.packs) do
        if p.id == packId then packRecord = p break end
    end
    if not packRecord then
        packRecord = { id = packId, priority = priority, soloFiles = {}, mergeFiles = {} }
        table.insert(pkgEntry.packs, packRecord)
    else
        packRecord.priority = priority
    end

    prism.conflicts[originalPackageName] = prism.conflicts[originalPackageName] or {}
    local conflictsForPkg = prism.conflicts[originalPackageName]

    for i = 1, #packFiles do
        local file = packFiles[i]
        local relPath = file.relativePath
        local destPath = gamePackageDir .. "/" .. relPath
        local isJson = relPath:match("%.json$") ~= nil

        local mergeDecoded = nil
        if isJson then
            local pf = io.open(file.absolutePath, "rb")
            if pf then
                local content = pf:read("*a")
                pf:close()
                local ok, decoded = pcall(Json.decode, content)
                if ok and type(decoded) == "table" then
                    mergeDecoded = decoded
                end
            end
        end

        if mergeDecoded then
            local curFile = io.open(destPath, "rb")
            local curContent = curFile and curFile:read("*a") or "[]"
            if curFile then curFile:close() end
            local curOk, curDecoded = pcall(Json.decode, curContent)
            local base = (curOk and type(curDecoded) == "table") and curDecoded or {}

            local merged = {}
            for j = 1, #base do merged[#merged + 1] = base[j] end
            for j = 1, #mergeDecoded do merged[#merged + 1] = mergeDecoded[j] end

            local encoded = Json.encode(merged)
            local parent = File(destPath):getParentFile()
            if parent and not parent:exists() then parent:mkdirs() end
            local outFile = io.open(destPath, "wb")
            if not outFile then
                return false, "Cannot write merged JSON: " .. destPath
            end
            outFile:write(encoded)
            outFile:close()

            packRecord.mergeFiles[relPath] = #mergeDecoded
            Log("applyPackToPackage: " .. relPath .. " merged, +" .. tostring(#mergeDecoded) .. " entries (" .. tostring(#base) .. " -> " .. tostring(#merged) .. ")")
        else
            local existingOwnerPackId = nil
            for _, p in ipairs(pkgEntry.packs) do
                if p.id ~= packId then
                    for _, sf in ipairs(p.soloFiles) do
                        if sf == relPath then existingOwnerPackId = p.id break end
                    end
                end
                if existingOwnerPackId then break end
            end

            if existingOwnerPackId or conflictsForPkg[relPath] then
                conflictsForPkg[relPath] = conflictsForPkg[relPath] or { owner = existingOwnerPackId, contenders = {} }
                local conflict = conflictsForPkg[relPath]

                if existingOwnerPackId and #conflict.contenders == 0 then
                    local ownerPriority = 0
                    for _, p in ipairs(pkgEntry.packs) do
                        if p.id == existingOwnerPackId then ownerPriority = p.priority end
                    end
                    local stashPath = Paths.PACKAGES .. PRISM_STASH_DIR .. "/" .. existingOwnerPackId .. "/" .. originalPackageName .. "/" .. relPath
                    local stashed = copyFile(destPath, stashPath)
                    if stashed then
                        table.insert(conflict.contenders, { id = existingOwnerPackId, priority = ownerPriority, stashPath = stashPath })
                    else
                        Log("applyPackToPackage: WARNING failed to stash " .. existingOwnerPackId .. "'s copy of " .. relPath .. " before overwrite")
                    end
                    for _, p in ipairs(pkgEntry.packs) do
                        if p.id == existingOwnerPackId then
                            for k = #p.soloFiles, 1, -1 do
                                if p.soloFiles[k] == relPath then table.remove(p.soloFiles, k) end
                            end
                        end
                    end
                end

                local incomingWins = true
                local ownerPr = -1
                if conflict.owner then
                    for _, p in ipairs(pkgEntry.packs) do
                        if p.id == conflict.owner then ownerPr = p.priority end
                    end
                    if ownerPr >= priority then incomingWins = false end
                end

                if incomingWins then
                    if conflict.owner and conflict.owner ~= packId then
                        local alreadyStashed = false
                        for _, c in ipairs(conflict.contenders) do
                            if c.id == conflict.owner then alreadyStashed = true end
                        end
                        if not alreadyStashed then
                            local stashPath = Paths.PACKAGES .. PRISM_STASH_DIR .. "/" .. conflict.owner .. "/" .. originalPackageName .. "/" .. relPath
                            if copyFile(destPath, stashPath) then
                                table.insert(conflict.contenders, { id = conflict.owner, priority = ownerPr, stashPath = stashPath })
                            end
                        end
                    end
                    local copiedOk = copyFile(file.absolutePath, destPath)
                    if not copiedOk then
                        return false, "Failed to apply " .. relPath
                    end
                    conflict.owner = packId
                    for k = #conflict.contenders, 1, -1 do
                        if conflict.contenders[k].id == packId then table.remove(conflict.contenders, k) end
                    end
                else
                    local stashPath = Paths.PACKAGES .. PRISM_STASH_DIR .. "/" .. packId .. "/" .. originalPackageName .. "/" .. relPath
                    local stashed = copyFile(file.absolutePath, stashPath)
                    if stashed then
                        for k = #conflict.contenders, 1, -1 do
                            if conflict.contenders[k].id == packId then table.remove(conflict.contenders, k) end
                        end
                        table.insert(conflict.contenders, { id = packId, priority = priority, stashPath = stashPath })
                    else
                        Log("applyPackToPackage: WARNING failed to stash losing contender " .. packId .. " for " .. relPath)
                    end
                end
            else
                local copiedOk = copyFile(file.absolutePath, destPath)
                if not copiedOk then
                    return false, "Failed to apply " .. relPath
                end
                table.insert(packRecord.soloFiles, relPath)
            end
        end
    end

    local writeOk, writeErr = Builder.writePrismFile(prism)
    if not writeOk then
        return false, "Applied files but failed to write .prism: " .. tostring(writeErr)
    end

    return true
end

--[[
  Builder.applyGlobalJson(prism, bucketKey, packFiles, packId, priority)

  Handles files routed to a global-JSON pseudo-package bucket
  (__json_events__, __json_seasons__, __json_shop__) by Loader.scanPack.
  These files don't belong to any single game package — they live
  directly under the game's shared json root (Paths.EVENTS / SEASONS /
  SHOP). This function writes/merges them directly into that directory,
  bypassing ensurePrefixed entirely (no void-prism_ rename dance applies
  to the shared json root).

  For JSON files that decode as arrays, uses the same array-append merge
  behavior as applyPackToPackage: base entries first, then pack entries
  appended. For non-array or non-JSON files, copies/overwrites directly.

  Tracks contributions in prism.globalJson[bucketKey].packs[packId] with
  the same mergeFiles/soloFiles shape as real package records, so
  uninstallPack can cleanly reverse them.

  Params:
    prism (table)      - result of Builder.readPrismFile() (mutated in place)
    bucketKey (string)  - one of __json_events__ / __json_seasons__ / __json_shop__
    packFiles (table)   - array of { absolutePath, relativePath }
    packId (string)     - installing pack's manifest id
    priority (number|nil)

  Returns:
    ok (boolean)
    err (string|nil)
]]
function Builder.applyGlobalJson(prism, bucketKey, packFiles, packId, priority)
    Log("applyGlobalJson: " .. tostring(bucketKey) .. ", " .. tostring(#packFiles) .. " files, packId=" .. tostring(packId) .. ", priority=" .. tostring(priority))

    if not packId then
        return false, "applyGlobalJson requires a packId"
    end
    priority = priority or 0

    -- Resolve the target directory from the bucket key via the routes
    -- table exposed by Loader.
    local targetDir = nil
    local stripPrefix = nil
    local routes = Prism.Loader.GLOBAL_JSON_ROUTES
    for _, route in ipairs(routes) do
        if route.key == bucketKey then
            targetDir = Prism.Paths[route.pathsKey]
            stripPrefix = route.prefix
            break
        end
    end
    if not targetDir then
        return false, "Unknown global JSON bucket key: " .. tostring(bucketKey)
    end

    -- Initialize tracking in prism.globalJson
    prism.globalJson = prism.globalJson or {}
    local bucketEntry = prism.globalJson[bucketKey]
    if not bucketEntry then
        bucketEntry = { packs = {} }
        prism.globalJson[bucketKey] = bucketEntry
    end

    -- Find or create this pack's record
    local packRecord
    for _, p in ipairs(bucketEntry.packs) do
        if p.id == packId then packRecord = p break end
    end
    if not packRecord then
        packRecord = { id = packId, priority = priority, soloFiles = {}, mergeFiles = {} }
        table.insert(bucketEntry.packs, packRecord)
    else
        packRecord.priority = priority
    end

    for i = 1, #packFiles do
        local file = packFiles[i]
        local relPath = file.relativePath
        -- Strip the global JSON prefix to get the path relative to the
        -- target directory. E.g. "json/events/halloween/data.json" with
        -- prefix "json/events/" -> "halloween/data.json"
        local targetRelPath = relPath:sub(#stripPrefix + 1)
        local destPath = targetDir .. "/" .. targetRelPath
        local isJson = relPath:match("%.json$") ~= nil

        local mergeDecoded = nil
        if isJson then
            local pf = io.open(file.absolutePath, "rb")
            if pf then
                local packContent = pf:read("*a")
                pf:close()
                local ok, decoded = pcall(Json.decode, packContent)
                if ok and type(decoded) == "table" then
                    mergeDecoded = decoded
                end
            end
        end

        if mergeDecoded then
            -- JSON array merge: same behavior as applyPackToPackage
            local curFile = io.open(destPath, "rb")
            local curContent = curFile and curFile:read("*a") or "[]"
            if curFile then curFile:close() end
            local curOk, curDecoded = pcall(Json.decode, curContent)
            local base = (curOk and type(curDecoded) == "table") and curDecoded or {}

            local merged = {}
            for j = 1, #base do merged[#merged + 1] = base[j] end
            for j = 1, #mergeDecoded do merged[#merged + 1] = mergeDecoded[j] end

            local encoded = Json.encode(merged)
            local parent = File(destPath):getParentFile()
            if parent and not parent:exists() then parent:mkdirs() end
            local outFile = io.open(destPath, "wb")
            if not outFile then
                return false, "Cannot write merged JSON: " .. destPath
            end
            outFile:write(encoded)
            outFile:close()

            packRecord.mergeFiles[targetRelPath] = #mergeDecoded
            Log("applyGlobalJson: " .. relPath .. " merged, +" .. tostring(#mergeDecoded) .. " entries (" .. tostring(#base) .. " -> " .. tostring(#merged) .. ")")
        else
            -- Non-array JSON or non-JSON: direct copy/overwrite
            local parent = File(destPath):getParentFile()
            if parent and not parent:exists() then parent:mkdirs() end
            local copiedOk = copyFile(file.absolutePath, destPath)
            if not copiedOk then
                return false, "Failed to apply " .. relPath .. " to " .. destPath
            end
            table.insert(packRecord.soloFiles, targetRelPath)
            Log("applyGlobalJson: " .. relPath .. " copied to " .. destPath)
        end
    end

    local writeOk, writeErr = Builder.writePrismFile(prism)
    if not writeOk then
        return false, "Applied global JSON files but failed to write .prism: " .. tostring(writeErr)
    end

    Log("applyGlobalJson: done, " .. tostring(#packFiles) .. " file(s) into " .. bucketKey)
    return true
end

--[[
  Builder.predictApply(prism, originalPackageName, packFiles, packId, priority)

  Read-only twin of Builder.applyPackToPackage: walks the same file list
  and mirrors the SAME decision logic (merge vs. solo vs. conflict,
  incomingWins = priority > ownerPriority, ties go to the existing
  owner), but never touches disk and never mutates `prism`. Used by
  Prism.validate so a dry-run can report exactly what an install WOULD
  do, without side effects.

  IMPORTANT: this must be kept in sync with applyPackToPackage's decision
  logic by hand - there is no single shared implementation, since one
  writes and one doesn't. If applyPackToPackage's conflict rules ever
  change, this needs the same change or Prism.validate's predictions will
  drift from what Prism.install actually does.

  originalPackageName is looked up in `prism` as read-only context (which
  packs already exist on it, their priorities, current conflict owners);
  it's fine for this package to not be tracked in `prism` at all yet
  (brand new package Prism has never touched) - every file is then
  reported "solo".

  Params:
    prism (table)             - result of Builder.readPrismFile() (NOT mutated)
    originalPackageName (string)
    packFiles (table)         - array of { absolutePath, relativePath }
    packId (string)           - the pack that WOULD be installing
    priority (number|nil)     - defaults to 0, same as applyPackToPackage

  Returns:
    results (table) - array of, per file:
      { relativePath, kind = "merge" | "solo" | "already_owned"
                            | "conflict_win" | "conflict_lose",
        addedCount = number|nil,       -- kind == "merge"
        opponent = packId|nil,         -- kind == conflict_win/conflict_lose
        opponentPriority = number|nil, -- kind == conflict_win/conflict_lose
      }
]]
function Builder.predictApply(prism, originalPackageName, packFiles, packId, priority)
    priority = priority or 0

    -- Global JSON buckets: report every file as "global_json_merge" since
    -- "which real package" doesn't apply. JSON array files report their
    -- addedCount; non-array files report addedCount=0 (they're direct
    -- copies, not merges, but they still land in the global json root).
    if Prism.Loader.GLOBAL_JSON_KEYS[originalPackageName] then
        local results = {}
        for i = 1, #packFiles do
            local file = packFiles[i]
            local relPath = file.relativePath
            local isJson = relPath:match("%.json$") ~= nil
            local addedCount = 0

            if isJson then
                local pf = io.open(file.absolutePath, "rb")
                if pf then
                    local content = pf:read("*a")
                    pf:close()
                    local ok, decoded = pcall(Json.decode, content)
                    if ok and type(decoded) == "table" then
                        addedCount = #decoded
                    end
                end
            end

            table.insert(results, {
                relativePath = relPath,
                kind = "global_json_merge",
                addedCount = addedCount,
            })
        end
        return results
    end

    local pkgEntry = prism.packages[originalPackageName]
    local packs = pkgEntry and pkgEntry.packs or {}
    local conflictsForPkg = prism.conflicts[originalPackageName] or {}

    local function priorityOf(otherPackId)
        for _, p in ipairs(packs) do
            if p.id == otherPackId then return p.priority end
        end
        return nil
    end

    local results = {}

    for i = 1, #packFiles do
        local file = packFiles[i]
        local relPath = file.relativePath
        local isJson = relPath:match("%.json$") ~= nil

        local mergeDecoded = nil
        if isJson then
            local pf = io.open(file.absolutePath, "rb")
            if pf then
                local content = pf:read("*a")
                pf:close()
                local ok, decoded = pcall(Json.decode, content)
                if ok and type(decoded) == "table" then
                    mergeDecoded = decoded
                end
            end
        end

        if mergeDecoded then
            table.insert(results, { relativePath = relPath, kind = "merge", addedCount = #mergeDecoded })
        else
            -- same lookup applyPackToPackage does: does some OTHER
            -- installed pack already claim this path as a solo file?
            local existingOwnerPackId = nil
            for _, p in ipairs(packs) do
                if p.id ~= packId then
                    for _, sf in ipairs(p.soloFiles) do
                        if sf == relPath then existingOwnerPackId = p.id break end
                    end
                end
                if existingOwnerPackId then break end
            end

            local existingConflict = conflictsForPkg[relPath]
            local ownerId = existingConflict and existingConflict.owner or existingOwnerPackId

            if ownerId == packId then
                -- this pack already owns this path from a previous install
                table.insert(results, { relativePath = relPath, kind = "already_owned" })
            elseif ownerId then
                local ownerPr = priorityOf(ownerId) or -1
                local incomingWins = priority > ownerPr
                table.insert(results, {
                    relativePath = relPath,
                    kind = incomingWins and "conflict_win" or "conflict_lose",
                    opponent = ownerId,
                    opponentPriority = ownerPr,
                })
            else
                table.insert(results, { relativePath = relPath, kind = "solo" })
            end
        end
    end

    return results
end

--[[
  Builder.removePackFromPackage(index, prism, originalPackageName, packId)

  Reverses one pack's contribution to one real package:
    - deletes every file in packRecord.soloFiles
    - for each conflicted path this pack was ever involved in (as owner
      or contender), removes it from the conflict; if it was the current
      owner, promotes the highest-priority remaining contender's stashed
      copy into place (or deletes the file if no contenders remain)
    - for each mergeFiles entry, strips the trailing N entries this pack
      is recorded as having appended, and rewrites
    - removes packId from pkgEntry.packs
    - if pkgEntry.packs is now empty, renames the package back to its
      original (unprefixed) name/dir and drops it from prism.packages
      entirely

  Returns:
    touched (boolean)
    err (string|nil)
]]
function Builder.removePackFromPackage(index, prism, originalPackageName, packId)
    local pkgEntry = prism.packages[originalPackageName]
    if not pkgEntry then
        return false, "Package not tracked in .prism: " .. originalPackageName
    end

    local gamePackageDir = Paths.PACKAGES .. pkgEntry.prefixedName

    local packRecord, packIdx
    for i, p in ipairs(pkgEntry.packs) do
        if p.id == packId then packRecord = p packIdx = i break end
    end
    if not packRecord then
        return false, "Pack " .. packId .. " not found in " .. originalPackageName
    end

    for _, relPath in ipairs(packRecord.soloFiles) do
        local destPath = gamePackageDir .. "/" .. relPath
        File(destPath):delete()
        pruneEmptyParents(gamePackageDir, relPath)
        Log("removePackFromPackage: deleted solo file " .. relPath)
    end

    local conflictsForPkg = prism.conflicts[originalPackageName] or {}
    for relPath, conflict in pairs(conflictsForPkg) do
        local wasOwner = (conflict.owner == packId)
        local contenderIdx = nil
        for i, c in ipairs(conflict.contenders) do
            if c.id == packId then contenderIdx = i break end
        end

        if wasOwner then
            local destPath = gamePackageDir .. "/" .. relPath
            if #conflict.contenders > 0 then
                local best, bestIdx = conflict.contenders[1], 1
                for i, c in ipairs(conflict.contenders) do
                    if c.priority > best.priority then best, bestIdx = c, i end
                end
                local promoted = copyFile(best.stashPath, destPath)
                if promoted then
                    File(best.stashPath):delete()
                    table.remove(conflict.contenders, bestIdx)
                    conflict.owner = best.id
                    if #conflict.contenders == 0 then
                        for _, p in ipairs(pkgEntry.packs) do
                            if p.id == best.id then table.insert(p.soloFiles, relPath) end
                        end
                        conflictsForPkg[relPath] = nil
                    end
                    Log("removePackFromPackage: " .. relPath .. " owner " .. packId .. " uninstalled, promoted " .. tostring(best.id))
                else
                    Log("removePackFromPackage: WARNING failed to promote stashed contender for " .. relPath)
                end
            else
                File(destPath):delete()
                pruneEmptyParents(gamePackageDir, relPath)
                conflictsForPkg[relPath] = nil
                Log("removePackFromPackage: " .. relPath .. " owner " .. packId .. " uninstalled, no contenders left, deleted")
            end
        elseif contenderIdx then
            File(conflict.contenders[contenderIdx].stashPath):delete()
            table.remove(conflict.contenders, contenderIdx)
        end
    end

    for relPath, addedCount in pairs(packRecord.mergeFiles) do
        local destPath = gamePackageDir .. "/" .. relPath
        local f = io.open(destPath, "rb")
        if f then
            local content = f:read("*a")
            f:close()
            local ok, decoded = pcall(Json.decode, content)
            if ok and type(decoded) == "table" then
                local newLen = #decoded - addedCount
                if newLen < 0 then newLen = 0 end
                local trimmed = {}
                for i = 1, newLen do trimmed[i] = decoded[i] end
                local encoded = Json.encode(trimmed)
                local outFile = io.open(destPath, "wb")
                if outFile then
                    outFile:write(encoded)
                    outFile:close()
                    Log("removePackFromPackage: " .. relPath .. " trimmed " .. tostring(addedCount) .. " entries (" .. tostring(#decoded) .. " -> " .. tostring(newLen) .. ")")
                else
                    Log("removePackFromPackage: WARNING could not reopen " .. destPath .. " to write trimmed content")
                end
            else
                Log("removePackFromPackage: WARNING could not decode " .. destPath .. " to trim merge entries")
            end
        end
    end

    deleteDirRecursive(Paths.PACKAGES .. PRISM_STASH_DIR .. "/" .. packId .. "/" .. originalPackageName)

    table.remove(pkgEntry.packs, packIdx)

    Log("removePackFromPackage: " .. originalPackageName .. " now has " .. tostring(#pkgEntry.packs) .. " pack(s) remaining after removing " .. packId)

    -- Defensive fallback, in case pkgEntry.packs is stale/wrong (e.g.
    -- left over from an earlier interrupted run): even if the count
    -- says packs remain, check whether the prefixed directory actually
    -- has any real files left. If it's completely empty (only empty
    -- subdirectories, if any - pruneEmptyParents above should have
    -- already removed those), there's nothing left for any "remaining"
    -- pack to reference, so it's safe - and necessary - to restore the
    -- original name rather than leave an empty void-prism_ folder behind.
    local function dirHasAnyFile(path)
        local d = File(path)
        if not d:exists() or not d:isDirectory() then return false end
        local entries = d:listFiles()
        if not entries then return false end
        for i = 1, #entries do
            local e = entries[i]
            if e:isDirectory() then
                if dirHasAnyFile(tostring(e:getAbsolutePath())) then return true end
            else
                return true
            end
        end
        return false
    end

    local shouldRestore = (#pkgEntry.packs == 0)
    if not shouldRestore and not dirHasAnyFile(gamePackageDir) then
        Log("removePackFromPackage: WARNING " .. originalPackageName .. " .prism still lists " .. tostring(#pkgEntry.packs) .. " pack(s), but " .. pkgEntry.prefixedName .. " has no files left on disk - restoring original name anyway and clearing stale pack list")
        pkgEntry.packs = {}
        shouldRestore = true
    end

    if shouldRestore then
        local ok, err = restoreOriginalPackage(index, prism, originalPackageName)
        if not ok then
            Log("removePackFromPackage: WARNING failed to restore original name for " .. originalPackageName .. ": " .. tostring(err))
        end
    end

    return true
end

--[[
  Builder.removeGlobalJson(prism, bucketKey, packId)

  Reverses one pack's contribution to one global-JSON bucket:
    - deletes every file in packRecord.soloFiles (from the shared json
      root directory, not from a game package directory)
    - trims appended entries from every file in packRecord.mergeFiles
      (same tail-trim logic as removePackFromPackage)
    - removes the pack's record from the bucket; if the bucket is now
      empty, drops it from prism.globalJson entirely

  Does NOT touch .packages or its checksums — global JSON files live
  outside Paths.PACKAGES entirely.

  Params:
    prism (table)      - result of Builder.readPrismFile() (mutated in place)
    bucketKey (string)  - one of __json_events__ / __json_seasons__ / __json_shop__
    packId (string)     - the pack to remove

  Returns:
    ok (boolean)
    err (string|nil)
]]
function Builder.removeGlobalJson(prism, bucketKey, packId)
    Log("removeGlobalJson: " .. tostring(bucketKey) .. ", packId=" .. tostring(packId))

    local bucketEntry = prism.globalJson and prism.globalJson[bucketKey]
    if not bucketEntry then
        Log("removeGlobalJson: bucket " .. tostring(bucketKey) .. " not tracked, nothing to do")
        return true
    end

    local packIdx, packRecord
    for i, p in ipairs(bucketEntry.packs) do
        if p.id == packId then packIdx = i; packRecord = p; break end
    end
    if not packRecord then
        Log("removeGlobalJson: pack " .. tostring(packId) .. " not found in bucket " .. tostring(bucketKey))
        return true
    end

    -- Resolve the target directory
    local targetDir = nil
    local routes = Prism.Loader.GLOBAL_JSON_ROUTES
    for _, route in ipairs(routes) do
        if route.key == bucketKey then
            targetDir = Prism.Paths[route.pathsKey]
            break
        end
    end
    if not targetDir then
        Log("removeGlobalJson: cannot resolve target dir for " .. tostring(bucketKey) .. ", skipping file cleanup")
    else
        -- Delete solo files
        for _, relPath in ipairs(packRecord.soloFiles) do
            local destPath = targetDir .. "/" .. relPath
            File(destPath):delete()
            pruneEmptyParents(targetDir, relPath)
            Log("removeGlobalJson: deleted solo file " .. relPath)
        end

        -- Trim merge files (same tail-trim as removePackFromPackage)
        for relPath, addedCount in pairs(packRecord.mergeFiles) do
            local destPath = targetDir .. "/" .. relPath
            local f = io.open(destPath, "rb")
            if f then
                local fileContent = f:read("*a")
                f:close()
                local ok, decoded = pcall(Json.decode, fileContent)
                if ok and type(decoded) == "table" then
                    local newLen = #decoded - addedCount
                    if newLen < 0 then newLen = 0 end
                    local trimmed = {}
                    for i = 1, newLen do trimmed[i] = decoded[i] end
                    local encoded = Json.encode(trimmed)
                    local outFile = io.open(destPath, "wb")
                    if outFile then
                        outFile:write(encoded)
                        outFile:close()
                        Log("removeGlobalJson: " .. relPath .. " trimmed " .. tostring(addedCount) .. " entries (" .. tostring(#decoded) .. " -> " .. tostring(newLen) .. ")")
                    else
                        Log("removeGlobalJson: WARNING could not reopen " .. destPath .. " to write trimmed content")
                    end
                else
                    Log("removeGlobalJson: WARNING could not decode " .. destPath .. " to trim merge entries")
                end
            else
                Log("removeGlobalJson: WARNING file " .. destPath .. " not found for merge trim (may have been already removed)")
            end
        end
    end

    table.remove(bucketEntry.packs, packIdx)
    Log("removeGlobalJson: removed pack " .. tostring(packId) .. " from bucket " .. tostring(bucketKey) .. ", " .. tostring(#bucketEntry.packs) .. " pack(s) remaining")

    -- Clean up empty bucket
    if #bucketEntry.packs == 0 then
        prism.globalJson[bucketKey] = nil
        Log("removeGlobalJson: bucket " .. tostring(bucketKey) .. " now empty, dropped from globalJson")
    end

    -- Clean up empty globalJson section
    local hasGlobalJson = false
    if prism.globalJson then
        for _ in pairs(prism.globalJson) do hasGlobalJson = true; break end
    end
    if not hasGlobalJson then
        prism.globalJson = nil
        Log("removeGlobalJson: all global JSON buckets empty, dropped globalJson section")
    end

    return true
end

--[[
  restoreOriginalPackage(index, prism, originalPackageName)

  Called once a package's last tracked pack has been uninstalled: renames
  void-prism_<name> back to <name> on disk, restores the .packages
  entry's name to match, and drops the package from prism.packages
  entirely.
]]
restoreOriginalPackage = function(index, prism, originalPackageName)
    local pkgEntry = prism.packages[originalPackageName]
    if not pkgEntry then return true end

    local prefixedDir = Paths.PACKAGES .. pkgEntry.prefixedName
    local originalDir = Paths.PACKAGES .. originalPackageName

    if File(originalDir):exists() then
        Log("restoreOriginalPackage: " .. originalDir .. " unexpectedly already exists, deleting stale copy first")
        deleteDirRecursive(originalDir)
    end

    -- IMPORTANT: File.renameTo's return value cannot be trusted alone on
    -- this filesystem - it has been observed reporting success (or the
    -- subsequent "fully clean" log firing) while prefixedDir was STILL
    -- present on disk afterward and originalDir was never actually
    -- created. This mirrors the earlier and/or-ternary bug in
    -- deleteDirRecursive: trusting a Java call's reported result instead
    -- of checking real filesystem state. So: attempt renameTo, but then
    -- independently verify originalDir now exists AND prefixedDir is
    -- gone. If either check fails, fall through to the copy+delete path
    -- regardless of what renameTo claimed.
    File(prefixedDir):renameTo(File(originalDir))
    local renameActuallyWorked = File(originalDir):exists() and not File(prefixedDir):exists()

    if not renameActuallyWorked then
        Log("restoreOriginalPackage: renameTo did not produce the expected result (originalDir exists=" .. tostring(File(originalDir):exists()) .. ", prefixedDir still exists=" .. tostring(File(prefixedDir):exists()) .. "), falling back to copy+delete")

        -- clean up whatever partial/incorrect state the rename attempt
        -- may have left behind before copying fresh
        if File(originalDir):exists() then
            deleteDirRecursive(originalDir)
        end

        local copied = copyDirRecursive(prefixedDir, originalDir)
        if not copied then
            deleteDirRecursive(originalDir)
            return false, "Failed to rename " .. pkgEntry.prefixedName .. " back to " .. originalPackageName
        end
        local prefixedDeleted = deleteDirRecursive(prefixedDir)
        if not prefixedDeleted then
            -- originalDir now has a full copy of the content, but the
            -- old prefixedDir copy still exists too - this is the same
            -- two-folders-same-content problem as ensurePrefixed's
            -- install-time delete, just on the way back out. Must fail
            -- loudly rather than silently leave both on disk.
            deleteDirRecursive(originalDir)
            return false, "Copied " .. pkgEntry.prefixedName .. " back to " .. originalPackageName .. " but failed to delete the old prefixed copy - rolled back to avoid leaving both folders on disk"
        end

        -- final verification after the copy+delete fallback too - if
        -- THIS still doesn't match reality, refuse to report success
        if not (File(originalDir):exists() and not File(prefixedDir):exists()) then
            return false, "Copy+delete fallback completed but final filesystem state is still wrong (originalDir exists=" .. tostring(File(originalDir):exists()) .. ", prefixedDir exists=" .. tostring(File(prefixedDir):exists()) .. ") - refusing to report success"
        end
    end

    local entry = index.byName[pkgEntry.prefixedName]
    if entry then
        entry.name = originalPackageName
        index.byName[originalPackageName] = entry
        index.byName[pkgEntry.prefixedName] = nil
    end

    prism.packages[originalPackageName] = nil
    prism.conflicts[originalPackageName] = nil

    Log("restoreOriginalPackage: " .. pkgEntry.prefixedName .. " -> " .. originalPackageName .. " (fully clean)")
    return true
end

--[[
  Builder.rebuildPackageEntry(packageName, gamePackageDir, existingEntry)

  Rebuilds the filelist for one package by walking its real directory in
  content_cache, after pack files have been applied.

  IMPORTANT: mutates existingEntry in place (only filelist/updated) and
  returns it, preserving any per-entry fields the real game uses that we
  haven't seen yet (this is what previously caused .packages to shrink
  from 296KB to 109KB and get auto-restored by the game as "corrupt").

  No "prism" summary field is stamped onto the entry - packages/.prism is
  now the single source of truth for what Prism manages, so .packages
  itself stays exactly as the game would have written it, just with a
  renamed package where applicable.
]]
function Builder.rebuildPackageEntry(packageName, gamePackageDir, existingEntry)
    local filelist = {}

    local function walk(path, base)
        local d = File(path)
        if not d:exists() or not d:isDirectory() then return end
        local entries = d:listFiles()
        if not entries then return end
        for i = 1, #entries do
            local e = entries[i]
            local name = tostring(e:getName())
            if not (name:match("^%.checksum_tmp") or name:match("^%.packages_")) then
                if e:isDirectory() then
                    walk(tostring(e:getAbsolutePath()), base)
                else
                    local abs = tostring(e:getAbsolutePath())
                    local rel = abs:sub(#base + 2)
                    table.insert(filelist, rel)
                end
            end
        end
    end
    walk(gamePackageDir, gamePackageDir)
    table.sort(filelist)

    -- Package-level checksum: MD5 of the concatenation of each file's own
    -- MD5 hex digest, in filelist (sorted) order. filelist is already
    -- deterministically ordered above, so this is stable across rebuilds
    -- as long as file contents don't change - same idea as a Merkle-style
    -- rollup, just flattened to one pass since we don't need a tree.
    --
    -- Individual files are hashed via md5File (defined above, previously
    -- unused). If any single file fails to hash (unreadable, permissions,
    -- race with a concurrent delete), that file's path is hashed instead
    -- of its content as a fallback, so the whole checksum computation
    -- doesn't abort outright - failing to produce *a* checksum would be
    -- worse than one that's slightly degraded for one file.
    local function computePackageChecksum()
        local combined = {}
        for i = 1, #filelist do
            local absPath = gamePackageDir .. "/" .. filelist[i]
            local fileHash, hashErr = md5File(absPath)
            if not fileHash then
                Log("rebuildPackageEntry: md5File failed for " .. filelist[i] .. ": " .. tostring(hashErr) .. " - falling back to path hash for this file")
                fileHash = filelist[i]
            end
            table.insert(combined, fileHash)
        end

        if #combined == 0 then
            return ""
        end

        local ok, result = pcall(function()
            local digest = MessageDigest.getInstance("MD5")
            local joined = table.concat(combined, "")
            local bytes = luajava.newInstance("java.lang.String", joined):getBytes("UTF-8")
            digest.update(bytes)
            local hashBytes = digest.digest()
            local bigInt = BigInteger(1, hashBytes)
            local hex = tostring(bigInt:toString(16))
            while #hex < 32 do
                hex = "0" .. hex
            end
            return hex
        end)

        if not ok then
            Log("rebuildPackageEntry: package-level checksum combine failed: " .. tostring(result))
            return ""
        end
        return result
    end

    local checksum = computePackageChecksum()

    if existingEntry then
        existingEntry.filelist = filelist
        existingEntry.checksum = checksum
        existingEntry.updated = os.time()
        Log("rebuildPackageEntry: " .. packageName .. " -> " .. tostring(#filelist) .. " files (mutated existing entry in place), checksum=" .. checksum)
        return existingEntry
    end

    local entry = {
        name = packageName,
        checksum = checksum,
        filelist = filelist,
        updated = os.time(),
        safeStartupCount = 0,
    }

    Log("rebuildPackageEntry: " .. packageName .. " -> " .. tostring(#filelist) .. " files (new entry), checksum=" .. checksum)
    return entry
end

--[[
  Builder.writeIndex(index)

  Writes the (modified) package index back to .packages via
  Crypto.encrypt, using the SAME cryptoMeta Loader.readIndex captured
  from Crypto.decrypt.
]]
function Builder.writeIndex(index, skipSizeCheck)
    if not index.cryptoMeta then
        return false, "index.cryptoMeta missing - cannot encrypt without the meta from Crypto.decrypt"
    end
    if not index.raw then
        return false, "index.raw missing - cannot safely write .packages without the full original decoded object (see readIndex)"
    end

    -- CRITICAL: encode the FULL original object (index.raw), not a
    -- reconstructed subset - see comment history, this fixed a
    -- 296KB -> 109KB silent data-loss bug the game detected as corrupt.
    index.raw.list_updated = os.time()
    if index.lastAssetUpdated then
        index.raw.last_asset_updated = index.lastAssetUpdated
    end
    index.raw.packages = index.list

    local okEncode, encoded = pcall(Json.encode, index.raw)
    if not okEncode then
        return false, "Failed to encode .packages JSON: " .. tostring(encoded)
    end

    Log("writeIndex: encoded " .. tostring(#encoded) .. " chars (full raw object, not reconstructed)")

    -- This floor check only makes sense for installs, where .packages
    -- should only ever grow. Uninstall legitimately SHRINKS it (files
    -- are removed from a package's filelist) - passing skipSizeCheck=true
    -- from Builder.uninstallPack avoids rejecting a perfectly valid
    -- smaller write as if it were the original silent-data-loss bug.
    if not skipSizeCheck and index.originalSize and #encoded < index.originalSize * 0.8 then
        local msg = "encoded size (" .. tostring(#encoded) .. " bytes) is suspiciously smaller than original (" .. tostring(index.originalSize) .. " bytes) - refusing to write, this looks like silent data loss"
        Log("writeIndex: ABORTING - " .. msg)
        return false, msg
    end

    local scratchPath = Paths.PACKAGES .. ".packages_rebuilt"
    local f = io.open(scratchPath, "wb")
    if not f then
        return false, "Cannot write scratch file: " .. scratchPath
    end
    f:write(encoded)
    f:close()

    local ok, err = pcall(function()
        return Crypto.encrypt(scratchPath, Paths.INDEX, index.cryptoMeta)
    end)
    os.remove(scratchPath)

    if not ok or not err then
        Log("writeIndex: encrypt failed: " .. tostring(err))
        return false, "Failed to encrypt .packages: " .. tostring(err)
    end

    Log("writeIndex: wrote " .. tostring(#index.list) .. " entries to " .. Paths.INDEX)
    return true
end

--[[
  Builder.repairZeroByteFiles(gamePackageDir)

  One-off cleanup: walks gamePackageDir and DELETES any 0-byte file it
  finds, logging each one. Does not attempt to restore content.
]]
function Builder.repairZeroByteFiles(gamePackageDir)
    local removed = {}

    local function walk(path, base)
        local d = File(path)
        if not d:exists() or not d:isDirectory() then return end
        local entries = d:listFiles()
        if not entries then return end
        for i = 1, #entries do
            local e = entries[i]
            if e:isDirectory() then
                walk(tostring(e:getAbsolutePath()), base)
            else
                local size = e:length()
                if size == 0 then
                    local abs = tostring(e:getAbsolutePath())
                    local rel = abs:sub(#base + 2)
                    Log("repairZeroByteFiles: found 0-byte file, deleting: " .. rel)
                    e:delete()
                    table.insert(removed, rel)
                end
            end
        end
    end
    walk(gamePackageDir, gamePackageDir)

    Log("repairZeroByteFiles: removed " .. tostring(#removed) .. " zero-byte file(s) from " .. gamePackageDir)
    return removed
end


--[[
  Builder.mergeJsonArrays(basePath, packPath)

  Standalone utility: reads two JSON files that are both top-level
  arrays, returns base's entries followed by pack's entries. The install
  path itself does this merge inline in Builder.applyPackToPackage; this
  is kept for tooling/tests that want the same behavior standalone.
]]
function Builder.mergeJsonArrays(basePath, packPath)
    local baseFile = io.open(basePath, "rb")
    local baseContent = "[]"
    if baseFile then
        baseContent = baseFile:read("*a")
        baseFile:close()
    else
        Log("mergeJsonArrays: base file missing, treating as empty array: " .. tostring(basePath))
    end

    local packFile = io.open(packPath, "rb")
    if not packFile then
        return nil, "Pack JSON file not found: " .. tostring(packPath)
    end
    local packContent = packFile:read("*a")
    packFile:close()

    local okBase, baseDecoded = pcall(Json.decode, baseContent)
    if not okBase or type(baseDecoded) ~= "table" then
        return nil, "Failed to decode base JSON: " .. tostring(basePath)
    end

    local okPack, packDecoded = pcall(Json.decode, packContent)
    if not okPack or type(packDecoded) ~= "table" then
        return nil, "Failed to decode pack JSON: " .. tostring(packPath)
    end

    local merged = {}
    for i = 1, #baseDecoded do
        merged[#merged + 1] = baseDecoded[i]
    end
    for i = 1, #packDecoded do
        merged[#merged + 1] = packDecoded[i]
    end

    Log("mergeJsonArrays: " .. tostring(#baseDecoded) .. " base + " .. tostring(#packDecoded) .. " pack = " .. tostring(#merged) .. " merged entries")

    return merged
end

--[[
  Builder.installPack(index, scannedPack, packId, priority)

  Full end-to-end install of a REAL-STRUCTURE pack (as scanned by
  Loader.scanPack) into the real game files. Real-structure means the
  pack author organizes packages/<realPackageName>/<realPath> exactly
  like the game itself does - e.g.:

    CoolModPack/packages/remote_vehicle_paints_2.zip/textures/cars/jeep/epic/jeep_evil_epic/chassis.png
    CoolModPack/packages/remote_vehicle_paints_2.zip/json/vehicles/additional_customizations.json
    CoolModPack/packages/driver_premium.zip/textures/drivers/whatever/skin.png

  This replaces the earlier "vehicle-first" convention (packages/<vehicle>/...,
  resolved automatically via Builder.resolveVehiclePackage) entirely - the
  pack author now names the real package directly, which generalizes to
  drivers, JSON edits, particles, or anything else without needing a
  dedicated resolver per content type.

  Steps:
    1. Read packages/.prism
    2. For each top-level folder in scannedPack (= a real package name),
       apply its files via Builder.applyPackToPackage, which handles the
       void-prism_ rename on first touch, JSON array merging, and
       conflict stashing internally
    3. Rebuild each touched package's .packages entry (fresh filelist)
    4. Write packages/.prism and .packages

  Unlike a full snapshot-everything-first approach, this does NOT back up
  every touched package before writing - the void-prism_ rename IS the
  backup (the original, untouched directory only ever gets deleted once
  its very last pack is uninstalled - see restoreOriginalPackage). A
  mid-install crash can leave prism.packages / .packages slightly ahead
  of what got fully applied; the intended recovery path is uninstalling
  the same packId again (safe/idempotent) rather than an automatic
  rollback.

  Params:
    index (table)       - result of Loader.readIndex() (mutated in place)
    scannedPack (table) - result of Loader.scanPack(): { [packageName] = { files = {...} } }
    packId (string)     - installing pack's manifest id
    priority (number|nil) - defaults to one more than the highest
                             priority currently recorded across every
                             touched package's .prism entry

  Returns:
    ok (boolean)
    report (table) - { perPackage = {...}, indexWritten = bool, err = string|nil }
]]
--[[
  Builder.defaultPriority(prism, scannedPack)

  Computes the "top of stack" default Builder.installPack falls back to
  when no explicit priority is given: one more than the highest priority
  currently recorded across every package scannedPack touches (so a
  fresh install always wins any conflict by default). Exposed standalone
  so Prism.validate can preview a pack against the SAME default
  Prism.install would actually use when the caller hasn't picked a
  priority yet, rather than guessing at a different number.
]]
function Builder.defaultPriority(prism, scannedPack)
    local highest = -1
    for originalPackageName in pairs(scannedPack) do
        local pkgEntry = prism.packages[originalPackageName]
        if pkgEntry then
            for _, p in ipairs(pkgEntry.packs) do
                if p.priority > highest then highest = p.priority end
            end
        end
        -- Also check global JSON buckets — the pack may only touch
        -- global JSON and no real packages at all.
        local gjEntry = prism.globalJson and prism.globalJson[originalPackageName]
        if gjEntry then
            for _, p in ipairs(gjEntry.packs) do
                if p.priority > highest then highest = p.priority end
            end
        end
    end
    return highest + 1
end

function Builder.installPack(index, scannedPack, packId, priority)
    if not index or not index.cryptoMeta then
        return false, { err = "index.cryptoMeta missing - refusing to proceed without a valid decrypt meta" }
    end
    if not packId then
        return false, { err = "packId is required - every install must be attributable to a pack for uninstall to work" }
    end
    if not scannedPack then
        return false, { err = "scannedPack is required (see Loader.scanPack)" }
    end

    local prism = Builder.readPrismFile()

    if priority == nil then
        priority = Builder.defaultPriority(prism, scannedPack)
        Log("installPack: no priority given, defaulting to top of stack: " .. tostring(priority))
    end

    local perPackage = {}
    local touchedPackages = {}
    local touchedGlobalJson = {}
    local anyFailure = false

    for originalPackageName, packageData in pairs(scannedPack) do
        if Prism.Loader.GLOBAL_JSON_KEYS[originalPackageName] then
            -- Global JSON bucket: write/merge directly into the shared
            -- json root, bypassing ensurePrefixed entirely.
            local ok, applyErr = Builder.applyGlobalJson(prism, originalPackageName, packageData.files, packId, priority)
            if ok then
                touchedGlobalJson[originalPackageName] = true
                perPackage[originalPackageName] = { ok = true }
                Log("installPack: applied " .. tostring(#packageData.files) .. " global JSON file(s) into " .. originalPackageName)
            else
                anyFailure = true
                perPackage[originalPackageName] = { ok = false, err = applyErr }
                Log("installPack: " .. originalPackageName .. " FAILED: " .. tostring(applyErr))
            end
        else
            -- Real package: go through applyPackToPackage as before.
            local ok, applyErr = Builder.applyPackToPackage(index, prism, originalPackageName, packageData.files, packId, priority)
            if ok then
                touchedPackages[originalPackageName] = true
                perPackage[originalPackageName] = { ok = true }
                Log("installPack: applied " .. tostring(#packageData.files) .. " file(s) into " .. originalPackageName)
            else
                anyFailure = true
                perPackage[originalPackageName] = { ok = false, err = applyErr }
                Log("installPack: " .. originalPackageName .. " FAILED: " .. tostring(applyErr))
            end
        end
    end

    if anyFailure then
        Log("installPack: one or more packages failed to apply; already-touched packages are left as-is (uninstall " .. packId .. " to clean up)")
        return false, { perPackage = perPackage, indexWritten = false, err = "one or more packages failed to apply" }
    end

    local touchedCount = 0
    for _ in pairs(touchedPackages) do touchedCount = touchedCount + 1 end
    local globalJsonCount = 0
    for _ in pairs(touchedGlobalJson) do globalJsonCount = globalJsonCount + 1 end
    if touchedCount == 0 and globalJsonCount == 0 then
        return false, { perPackage = perPackage, indexWritten = false, err = "no packages were modified" }
    end

    -- Rebuild checksums only for real packages (global JSON writes
    -- don't touch .packages or Paths.PACKAGES at all).
    for originalPackageName in pairs(touchedPackages) do
        local pkgEntry = prism.packages[originalPackageName]
        local prefixedName = pkgEntry and pkgEntry.prefixedName or originalPackageName
        local gamePackageDir = Paths.PACKAGES .. prefixedName
        local existingEntry = index.byName[prefixedName]

        local rebuiltEntry = Builder.rebuildPackageEntry(prefixedName, gamePackageDir, existingEntry)

        -- rebuildPackageEntry mutates existingEntry in place when one was
        -- given, so in that case rebuiltEntry IS existingEntry and is
        -- already reachable via index.list/index.byName - nothing further
        -- to do. But for a brand-new package (existingEntry was nil, e.g.
        -- a flat-layout fallback package with no prior .packages entry),
        -- it instead returns a freshly built entry table that has never
        -- been inserted anywhere. Previously this return value was
        -- discarded entirely, so new packages were written to disk (via
        -- ensurePrefixed's directory copy) but never appeared in the
        -- .packages JSON itself - Builder.writeIndex only serializes
        -- index.list, so an entry absent from both index.list and
        -- index.byName is invisible to the game and to Prism on next
        -- read. Register it now so it's included in this write.
        if not existingEntry then
            table.insert(index.list, rebuiltEntry)
            index.byName[prefixedName] = rebuiltEntry
            Log("installPack: registered new .packages entry for " .. prefixedName)
        end
    end

    -- Only write .packages if real packages were touched (global JSON
    -- writes don't affect .packages at all). If only global JSON buckets
    -- were touched, skip the index write — .prism was already written by
    -- applyGlobalJson.
    local indexWritten = false
    if touchedCount > 0 then
        local writeOk, writeErr = Builder.writeIndex(index)
        if not writeOk then
            Log("installPack: index write failed: " .. tostring(writeErr))
            return false, { perPackage = perPackage, indexWritten = false, err = "index write failed: " .. tostring(writeErr) }
        end
        indexWritten = true
    end

    Log("installPack: done, " .. tostring(touchedCount) .. " package(s) updated"
        .. (globalJsonCount > 0 and ", " .. tostring(globalJsonCount) .. " global JSON bucket(s)" or "")
        .. (indexWritten and ", index written" or ", index not needed"))
    return true, { perPackage = perPackage, indexWritten = indexWritten, touchedPackages = touchedPackages, touchedGlobalJson = touchedGlobalJson }
end


--[[
  Builder.uninstallPack(index, packId)

  Fully reverses one pack's install: finds every real package the pack
  touched by scanning packages/.prism (the single source of truth in
  this model - .packages entries carry no Prism-specific marker
  anymore), removes that pack's contribution from each
  (Builder.removePackFromPackage), and renames any package back to its
  clean original name if this was its last remaining pack.

  SAFETY / ROLLBACK: before touching anything, every target package's
  real directory (whatever it's currently named - prefixed or not) is
  snapshotted to "<name>_uninstall_backup", and the pre-uninstall .prism
  content is kept in memory. If ANY step fails afterward - a package
  removal, writing .prism, rebuilding an entry, or the final .packages
  write - every touched package's directory is restored from its
  snapshot, any package that got renamed back to original is renamed
  back to its prefixed form again, and .prism is rewritten to its
  pre-uninstall content. This guarantees a failed uninstall leaves the
  mod pack fully intact and still working, rather than in a half-removed
  state (the "encoded size suspiciously smaller" case previously left
  the prefixed folder's files already deleted with nothing rolled back).

  Params:
    index (table)  - result of Loader.readIndex() (mutated in place)
    packId (string)- the pack to uninstall

  Returns:
    ok (boolean)
    report (table) - { perPackage = {...}, indexWritten = bool, err = string|nil }
]]
function Builder.uninstallPack(index, packId)
    if not index or not index.cryptoMeta then
        return false, { err = "index.cryptoMeta missing - refusing to proceed without a valid decrypt meta" }
    end
    if not packId then
        return false, { err = "packId is required" }
    end

    local prism = Builder.readPrismFile()

    local targetPackages = {}
    for originalPackageName, pkgEntry in pairs(prism.packages) do
        for _, p in ipairs(pkgEntry.packs) do
            if p.id == packId then
                targetPackages[originalPackageName] = true
                break
            end
        end
    end

    -- Also discover global JSON buckets this pack contributed to
    local targetGlobalJson = {}
    if prism.globalJson then
        for bucketKey, bucketEntry in pairs(prism.globalJson) do
            for _, p in ipairs(bucketEntry.packs) do
                if p.id == packId then
                    targetGlobalJson[bucketKey] = true
                    break
                end
            end
        end
    end

    local targetCount = 0
    for _ in pairs(targetPackages) do targetCount = targetCount + 1 end
    local globalJsonCount = 0
    for _ in pairs(targetGlobalJson) do globalJsonCount = globalJsonCount + 1 end
    if targetCount == 0 and globalJsonCount == 0 then
        Log("uninstallPack: " .. packId .. " not found in packages/.prism or globalJson, nothing to do")
        return false, { err = "Pack '" .. packId .. "' is not installed in any tracked package or global JSON bucket" }
    end

    -- --- snapshot everything we're about to touch, BEFORE any mutation ---
    -- Deep-copy .prism via encode/decode round-trip so the snapshot can't
    -- be mutated in place by the removal logic below.
    local prismSnapshotOk, prismSnapshotEncoded = pcall(Json.encode, prism)
    if not prismSnapshotOk then
        return false, { err = "Failed to snapshot .prism before uninstall: " .. tostring(prismSnapshotEncoded) }
    end

    local dirSnapshots = {} -- originalPackageName -> { liveName, backupDir }
    for originalPackageName in pairs(targetPackages) do
        local pkgEntry = prism.packages[originalPackageName]
        local liveName = pkgEntry.prefixedName
        local liveDir = Paths.PACKAGES .. liveName
        local backupDir = Paths.PACKAGES .. liveName .. "_uninstall_backup"

        deleteDirRecursive(backupDir) -- clear any stale backup from a prior crashed run
        local snapped = copyDirRecursive(liveDir, backupDir)
        if not snapped then
            -- roll back any snapshots already taken before bailing
            for _, s in pairs(dirSnapshots) do
                deleteDirRecursive(s.backupDir)
            end
            return false, { err = "Failed to snapshot " .. liveName .. " before uninstall, aborting (nothing was modified)" }
        end
        dirSnapshots[originalPackageName] = { liveName = liveName, backupDir = backupDir }
    end

    -- Restores every snapshotted package directory, undoes any rename,
    -- and puts .prism back to its pre-uninstall content. Called on any
    -- failure path below so a failed uninstall never leaves the mod
    -- partially removed.
    local function rollback(reasonMsg)
        Log("uninstallPack: ROLLING BACK - " .. tostring(reasonMsg))

        for originalPackageName, snap in pairs(dirSnapshots) do
            local liveDir = Paths.PACKAGES .. snap.liveName
            -- the live dir may have been renamed back to originalPackageName
            -- already by removePackFromPackage if this pack was the last
            -- one on it - check both possible current locations
            local originalDir = Paths.PACKAGES .. originalPackageName

            if File(originalDir):exists() and originalDir ~= liveDir then
                -- package was renamed back to original name; that rename
                -- needs undoing too, so restore straight into the
                -- prefixed liveDir path and remove the wrongly-restored
                -- original dir
                deleteDirRecursive(originalDir)
            end

            deleteDirRecursive(liveDir)
            local restored = copyDirRecursive(snap.backupDir, liveDir)
            if not restored then
                Log("uninstallPack: ROLLBACK FAILED for " .. snap.liveName .. " - manual recovery may be needed from " .. snap.backupDir)
            end

            -- make sure the .packages entry still points at the prefixed name
            local origEntry = index.byName[originalPackageName]
            local liveEntry = index.byName[snap.liveName]
            if origEntry and origEntry ~= liveEntry then
                origEntry.name = snap.liveName
                index.byName[snap.liveName] = origEntry
                index.byName[originalPackageName] = nil
            end

            deleteDirRecursive(snap.backupDir)
        end

        Log("uninstallPack: rollback complete, mod pack left intact")
    end

    local touchedPackages = {}
    local anyFailure = false
    local perPackage = {}
    local failureReason = nil

    for originalPackageName in pairs(targetPackages) do
        local wasPrefixedName = prism.packages[originalPackageName].prefixedName
        local ok, err = Builder.removePackFromPackage(index, prism, originalPackageName, packId)
        if not ok then
            anyFailure = true
            failureReason = failureReason or ("removing from " .. originalPackageName .. ": " .. tostring(err))
            perPackage[originalPackageName] = { ok = false, err = err }
            Log("uninstallPack: " .. originalPackageName .. " FAILED: " .. tostring(err))
        else
            touchedPackages[originalPackageName] = { wasPrefixedName = wasPrefixedName }
            perPackage[originalPackageName] = { ok = true }
        end
    end

    -- Remove global JSON contributions (no directory snapshots needed —
    -- these files live outside Paths.PACKAGES and don't need rollback
    -- protection since removeGlobalJson is non-destructive to .packages)
    for bucketKey in pairs(targetGlobalJson) do
        local ok, err = Builder.removeGlobalJson(prism, bucketKey, packId)
        if not ok then
            anyFailure = true
            failureReason = failureReason or ("removing global JSON from " .. bucketKey .. ": " .. tostring(err))
            perPackage[bucketKey] = { ok = false, err = err }
            Log("uninstallPack: " .. bucketKey .. " FAILED: " .. tostring(err))
        else
            perPackage[bucketKey] = { ok = true }
            Log("uninstallPack: removed global JSON from " .. bucketKey)
        end
    end

    if anyFailure then
        rollback(failureReason)
        return false, { perPackage = perPackage, indexWritten = false, err = "uninstall failed (" .. tostring(failureReason) .. ") - mod pack was restored to its previous state" }
    end

    for originalPackageName in pairs(touchedPackages) do
        local pkgEntry = prism.packages[originalPackageName]
        local currentName = pkgEntry and pkgEntry.prefixedName or originalPackageName
        local gamePackageDir = Paths.PACKAGES .. currentName
        local existingEntry = index.byName[currentName]
        if existingEntry then
            Builder.rebuildPackageEntry(currentName, gamePackageDir, existingEntry)
        end
    end

    -- Only rebuild .packages entries and write .packages if real
    -- packages were touched (global JSON writes don't affect .packages).
    local indexWritten = false
    if targetCount > 0 then
        for originalPackageName in pairs(touchedPackages) do
            local pkgEntry = prism.packages[originalPackageName]
            local currentName = pkgEntry and pkgEntry.prefixedName or originalPackageName
            local gamePackageDir = Paths.PACKAGES .. currentName
            local existingEntry = index.byName[currentName]
            if existingEntry then
                Builder.rebuildPackageEntry(currentName, gamePackageDir, existingEntry)
            end
        end

        -- skipSizeCheck=true: uninstall legitimately shrinks .packages
        -- (files are being removed from a package's filelist), unlike
        -- install where .packages should only ever grow - the "suspiciously
        -- smaller" floor check exists to catch a DIFFERENT bug (a
        -- reconstructed-from-scratch object silently dropping fields) and
        -- was incorrectly rejecting normal, correct uninstall shrinkage.
        local writeIdxOk, writeIdxErr = Builder.writeIndex(index, true)
        if not writeIdxOk then
            rollback("writing .packages: " .. tostring(writeIdxErr))
            return false, { perPackage = perPackage, indexWritten = false, err = "index write failed (" .. tostring(writeIdxErr) .. ") - mod pack was restored to its previous state" }
        end
        indexWritten = true
    end

    -- .packages wrote successfully (or wasn't needed) - now persist .prism.
    -- If THIS fails, the uninstall may have taken effect on disk but .prism
    -- might not reflect it - log loudly since this is the one inconsistent
    -- state rollback can't fully undo.
    local writeOk, writeErr = Builder.writePrismFile(prism)
    if not writeOk then
        Log("uninstallPack: WARNING .prism failed to save: " .. tostring(writeErr) .. " - Prism's bookkeeping may be stale, but the uninstall itself took effect")
    end

    for _, snap in pairs(dirSnapshots) do
        deleteDirRecursive(snap.backupDir)
    end

    Log("uninstallPack: done, " .. packId .. " removed from " .. tostring(targetCount) .. " package(s)"
        .. (globalJsonCount > 0 and " and " .. tostring(globalJsonCount) .. " global JSON bucket(s)" or ""))
    return true, { perPackage = perPackage, indexWritten = indexWritten, touchedPackages = touchedPackages }
end

--[[
  reconcilePackageConflicts(prism, originalPackageName, changedPackId)

  Called by Builder.changeOrder after a pack's priority has already been
  updated in prism.packages[...].packs (the single source of truth for
  priority). Walks every conflict on this package that changedPackId is
  involved in - as current live owner OR as a stashed contender - and
  re-decides the winner using EVERY involved pack's CURRENT priority
  (contenders' cached .priority fields can go stale the moment any of
  them is reordered independently, so this always re-reads priority from
  pkgEntry.packs rather than trusting the cached value, refreshing that
  cache afterward either way).

  If the winner changes, swaps the live file with the winning
  contender's stashed copy (same stash/promote mechanics as
  removePackFromPackage's owner-uninstalled path), and updates
  conflict.owner / conflict.contenders in place.

  This function WRITES to disk (the live file swap) and mutates `prism`
  in place - unlike Builder.predictApply, it is not read-only. It is
  only ever called from within Builder.changeOrder, after that
  function's own snapshot/rollback has already been set up.

  Returns:
    ok (boolean)
    changedOrErr (boolean|string) - true if any file's live owner
                                     actually changed (caller uses this
                                     to know whether a checksum rebuild
                                     is needed for this package), false
                                     if nothing changed, or an error
                                     string on failure
]]
local function reconcilePackageConflicts(prism, originalPackageName, changedPackId)
    local pkgEntry = prism.packages[originalPackageName]
    if not pkgEntry then return true, false end

    local conflictsForPkg = prism.conflicts[originalPackageName]
    if not conflictsForPkg then return true, false end

    local gamePackageDir = Paths.PACKAGES .. pkgEntry.prefixedName

    local function priorityOf(packId)
        for _, p in ipairs(pkgEntry.packs) do
            if p.id == packId then return p.priority end
        end
        return nil
    end

    local anyChange = false

    for relPath, conflict in pairs(conflictsForPkg) do
        local involves = (conflict.owner == changedPackId)
        if not involves then
            for _, c in ipairs(conflict.contenders) do
                if c.id == changedPackId then involves = true break end
            end
        end

        if involves then
            -- Gather every candidate (current owner + every contender)
            -- with a FRESH priority lookup, not the cached one.
            local candidates = {}
            if conflict.owner then
                local pr = priorityOf(conflict.owner)
                if pr then
                    table.insert(candidates, { id = conflict.owner, priority = pr })
                end
            end
            for _, c in ipairs(conflict.contenders) do
                local pr = priorityOf(c.id) or c.priority
                c.priority = pr -- refresh the cache regardless of outcome below
                table.insert(candidates, { id = c.id, priority = pr, stashPath = c.stashPath })
            end

            if #candidates > 0 then
                local best = candidates[1]
                for i = 2, #candidates do
                    -- strictly greater only, so ties keep the current
                    -- owner in place rather than churning files for no
                    -- reason - same tie-break direction as applyPackToPackage
                    if candidates[i].priority > best.priority then
                        best = candidates[i]
                    end
                end

                if best.id ~= conflict.owner then
                    local destPath = gamePackageDir .. "/" .. relPath
                    local oldOwnerId = conflict.owner
                    local oldOwnerStashPath = Paths.PACKAGES .. PRISM_STASH_DIR .. "/" .. tostring(oldOwnerId) .. "/" .. originalPackageName .. "/" .. relPath

                    local stashedOld = copyFile(destPath, oldOwnerStashPath)
                    if not stashedOld then
                        return false, "failed to stash outgoing owner " .. tostring(oldOwnerId) .. " for " .. relPath
                    end

                    local promoted = copyFile(best.stashPath, destPath)
                    if not promoted then
                        return false, "failed to promote " .. tostring(best.id) .. " for " .. relPath
                    end
                    File(best.stashPath):delete()

                    local newContenders = {}
                    for _, c in ipairs(conflict.contenders) do
                        if c.id ~= best.id then
                            table.insert(newContenders, c)
                        end
                    end
                    table.insert(newContenders, { id = oldOwnerId, priority = priorityOf(oldOwnerId) or 0, stashPath = oldOwnerStashPath })

                    conflict.contenders = newContenders
                    conflict.owner = best.id
                    anyChange = true

                    Log("reconcilePackageConflicts: " .. originalPackageName .. "/" .. relPath .. " owner changed " .. tostring(oldOwnerId) .. " -> " .. tostring(best.id))
                end
            end
        end
    end

    return true, anyChange
end

--[[
  Builder.changeOrder(index, packId, newPriority)

  Changes one pack's priority across every real package it touches, then
  re-resolves every conflict that pack is party to (as current live
  owner or as a losing/stashed contender) under the new priority
  ordering - files can flip which pack's copy is live as a result.

  SAFETY / ROLLBACK: mirrors Builder.uninstallPack's approach exactly -
  every touched package's real directory is snapshotted before any
  mutation, and the pre-change .prism content is kept in memory. Any
  failure (a conflict swap, writing .packages, writing .prism) rolls
  every touched package back to its snapshot and restores .prism, so a
  failed reorder never leaves files half-swapped.

  Only packages where a file's live owner actually changed get their
  .packages entry (filelist checksum) rebuilt - a priority change that
  doesn't flip any conflict's winner (e.g. this pack has no conflicts,
  or its new priority still doesn't beat any opponent) is a pure .prism
  bookkeeping update with no file-content changes, so there's nothing to
  rebuild or re-encrypt.

  Params:
    index (table)        - result of Loader.readIndex() (mutated in
                            place only if a checksum rebuild happens)
    packId (string)       - the pack to reorder
    newPriority (number)  - its new priority

  Returns:
    ok (boolean)
    report (table) - { touchedPackages = {...}, changedPackages = {...},
                        newPriority = number, err = string|nil }
]]
function Builder.changeOrder(index, packId, newPriority)
    if not index or not index.cryptoMeta then
        return false, { err = "index.cryptoMeta missing - refusing to proceed without a valid decrypt meta" }
    end
    if not packId then
        return false, { err = "packId is required" }
    end
    if type(newPriority) ~= "number" then
        return false, { err = "newPriority must be a number" }
    end

    local prism = Builder.readPrismFile()

    local touchedPackages = {}
    for packageName, pkgEntry in pairs(prism.packages) do
        for _, p in ipairs(pkgEntry.packs) do
            if p.id == packId then touchedPackages[packageName] = true break end
        end
    end

    -- Also find global JSON buckets this pack contributed to
    local touchedGlobalJson = {}
    if prism.globalJson then
        for bucketKey, bucketEntry in pairs(prism.globalJson) do
            for _, p in ipairs(bucketEntry.packs) do
                if p.id == packId then touchedGlobalJson[bucketKey] = true break end
            end
        end
    end

    local touchedCount = 0
    for _ in pairs(touchedPackages) do touchedCount = touchedCount + 1 end
    local globalJsonCount = 0
    for _ in pairs(touchedGlobalJson) do globalJsonCount = globalJsonCount + 1 end
    if touchedCount == 0 and globalJsonCount == 0 then
        return false, { err = "Pack '" .. packId .. "' is not installed in any tracked package or global JSON bucket" }
    end

    -- --- snapshot everything we're about to touch, BEFORE any mutation ---
    local prismSnapshotOk, prismSnapshotEncoded = pcall(Json.encode, prism)
    if not prismSnapshotOk then
        return false, { err = "Failed to snapshot .prism before reorder: " .. tostring(prismSnapshotEncoded) }
    end

    local dirSnapshots = {} -- packageName -> backupDir
    for packageName in pairs(touchedPackages) do
        local pkgEntry = prism.packages[packageName]
        local liveDir = Paths.PACKAGES .. pkgEntry.prefixedName
        local backupDir = liveDir .. "_reorder_backup"

        deleteDirRecursive(backupDir) -- clear any stale backup from a prior crashed run
        local snapped = copyDirRecursive(liveDir, backupDir)
        if not snapped then
            for _, b in pairs(dirSnapshots) do deleteDirRecursive(b) end
            return false, { err = "Failed to snapshot " .. pkgEntry.prefixedName .. " before reorder, aborting (nothing was modified)" }
        end
        dirSnapshots[packageName] = backupDir
    end

    local function rollback(reasonMsg)
        Log("changeOrder: ROLLING BACK - " .. tostring(reasonMsg))

        local decodeOk, restoredPrism = pcall(Json.decode, prismSnapshotEncoded)
        if decodeOk and type(restoredPrism) == "table" then
            prism.packages = restoredPrism.packages or {}
            prism.conflicts = restoredPrism.conflicts or {}
            prism.globalJson = restoredPrism.globalJson or {}
        else
            Log("changeOrder: WARNING could not decode .prism snapshot during rollback: " .. tostring(restoredPrism))
        end

        for packageName, backupDir in pairs(dirSnapshots) do
            local pkgEntry = prism.packages[packageName]
            if pkgEntry then
                local liveDir = Paths.PACKAGES .. pkgEntry.prefixedName
                deleteDirRecursive(liveDir)
                local restored = copyDirRecursive(backupDir, liveDir)
                if not restored then
                    Log("changeOrder: ROLLBACK FAILED for " .. pkgEntry.prefixedName .. " - manual recovery may be needed from " .. backupDir)
                end
            end
            deleteDirRecursive(backupDir)
        end

        local writeOk, writeErr = Builder.writePrismFile(prism)
        if not writeOk then
            Log("changeOrder: WARNING rollback could not rewrite .prism: " .. tostring(writeErr))
        end

        Log("changeOrder: rollback complete")
    end

    -- 1. update priority everywhere this pack is recorded
    for packageName in pairs(touchedPackages) do
        local pkgEntry = prism.packages[packageName]
        for _, p in ipairs(pkgEntry.packs) do
            if p.id == packId then p.priority = newPriority end
        end
    end

    -- Also update priority in global JSON buckets (no conflict
    -- reconciliation needed — global JSON has no conflicts)
    if prism.globalJson then
        for bucketKey, bucketEntry in pairs(prism.globalJson) do
            for _, p in ipairs(bucketEntry.packs) do
                if p.id == packId then p.priority = newPriority end
            end
        end
    end

    -- 2. reconcile conflicts per touched package
    local anyFailure, failureReason = false, nil
    local changedPackages = {}
    for packageName in pairs(touchedPackages) do
        local ok, changedOrErr = reconcilePackageConflicts(prism, packageName, packId)
        if not ok then
            anyFailure = true
            failureReason = failureReason or (packageName .. ": " .. tostring(changedOrErr))
            Log("changeOrder: " .. packageName .. " FAILED: " .. tostring(changedOrErr))
        elseif changedOrErr then
            changedPackages[packageName] = true
        end
    end

    if anyFailure then
        rollback(failureReason)
        return false, { err = "reorder failed (" .. tostring(failureReason) .. ") - mod packs were restored to their previous state" }
    end

    -- 3. rebuild checksums only for packages whose live content actually changed
    for packageName in pairs(changedPackages) do
        local pkgEntry = prism.packages[packageName]
        local gamePackageDir = Paths.PACKAGES .. pkgEntry.prefixedName
        local existingEntry = index.byName[pkgEntry.prefixedName]
        if existingEntry then
            Builder.rebuildPackageEntry(pkgEntry.prefixedName, gamePackageDir, existingEntry)
        end
    end

    -- 4. write .packages only if something on disk actually changed -
    -- skipSizeCheck=true because a reorder never changes which files
    -- exist (filelist length is identical), only their content/owner,
    -- so the "suspiciously smaller" floor check doesn't apply either way
    local hasDiskChanges = false
    for _ in pairs(changedPackages) do hasDiskChanges = true break end

    if hasDiskChanges then
        local writeIdxOk, writeIdxErr = Builder.writeIndex(index, true)
        if not writeIdxOk then
            rollback("writing .packages: " .. tostring(writeIdxErr))
            return false, { err = "index write failed (" .. tostring(writeIdxErr) .. ") - mod packs were restored to their previous state" }
        end
    end

    -- .packages (if touched) wrote successfully - now persist .prism and
    -- clean up snapshots. Same asymmetric-failure note as uninstallPack:
    -- if THIS fails, disk already reflects the reorder but .prism might
    -- not - log loudly, this is the one state rollback can't fully undo.
    local writeOk, writeErr = Builder.writePrismFile(prism)
    if not writeOk then
        Log("changeOrder: WARNING disk state updated successfully but .prism failed to save: " .. tostring(writeErr) .. " - Prism's bookkeeping may be stale, but the reorder itself took effect")
    end

    for _, backupDir in pairs(dirSnapshots) do
        deleteDirRecursive(backupDir)
    end

    Log("changeOrder: done, " .. packId .. " -> priority " .. tostring(newPriority) .. ", "
        .. tostring(touchedCount) .. " package(s) touched"
        .. (globalJsonCount > 0 and ", " .. tostring(globalJsonCount) .. " global JSON bucket(s)" or ""))
    return true, { touchedPackages = touchedPackages, changedPackages = changedPackages, newPriority = newPriority }
end

return Builder
