--- START OF FILE void-prism/luajava/main.lua ---

-- Prism
local Prism = {}

-- External Lua imports
Prism.Json = require("json")

-- Java imports
Prism.Crypto = luajava.bindClass("org.vekendian.Crypto")
local File = luajava.bindClass("java.io.File")

-- Paths
Prism.Paths = {}
Prism.Paths.CONTENT = "/data/user/0/com.waxmoon.ma.gp/rootfs/data/user/0/com.fingersoft.hcr2/files/content_cache/"
Prism.Paths.PACKAGES = Prism.Paths.CONTENT .. "packages/"
Prism.Paths.INDEX = Prism.Paths.PACKAGES .. ".packages"
Prism.Paths.JSON = Prism.Paths.CONTENT .. "json/"
Prism.Paths.EVENTS = Prism.Paths.JSON .. "events/"
Prism.Paths.SEASONS = Prism.Paths.JSON .. "seasons/"
Prism.Paths.SHOP = Prism.Paths.JSON .. "shop/"

-- Logging
Prism.Paths.LOG = gg.getFile():gsub("[^/]+$", "prism.log")

local function log(msg)
    local f = io.open(Prism.Paths.LOG, "a")
    if f then
        f:write("[" .. os.date("%H:%M:%S") .. "] " .. tostring(msg) .. "\n")
        f:close()
    end
end
Prism.Log = log

-- Modules
Prism.Loader = require("loader")
Prism.Builder = require("builder")
Prism.Validator = require("validator")

-- Initialize modules
Prism.Loader.init(Prism)
Prism.Builder.init(Prism)
Prism.Validator.init(Prism)

-- ======================================================================
-- PUBLIC API
--
-- Everything below this point (Prism.install, Prism.uninstall,
-- Prism.status, Prism.validate, Prism.changeOrder, Prism.help) is pure
-- logic - see luajava/api.lua. It never calls gg.alert/gg.choice/etc.
-- itself, so it's exactly what a separate script (e.g. VOID) can
-- require()/embed and call into directly. The UI section further below
-- is just ONE caller of it - the interactive gg.choice menu.
-- ======================================================================

local Api = require("api")
Api.init(Prism)

Prism.install = Api.install
Prism.uninstall = Api.uninstall
Prism.status = Api.status
Prism.validate = Api.validate
Prism.changeOrder = Api.changeOrder
Prism.help = Api.help

-- ======================================================================
-- USER INTERFACE
--
-- Thin gg.choice/gg.prompt/gg.alert callers around Prism.*. No pack
-- scanning, no .packages/.prism reads or writes happen here directly -
-- that all lives in api.lua/loader.lua/builder.lua now.
-- ======================================================================

local function uiInstallPackInner()
    local defaultPath = "/storage/sdcard0/#Vekendian/void-prism/examples/CoolModPack"

    local prompt = gg.prompt(
        {"Enter Mod Pack Path (folder or .zip):"},
        {defaultPath},
        {"text"}
    )
    if not prompt then return end
    local packPath = prompt[1]

    gg.toast("Installing from " .. packPath .. (packPath:lower():sub(-4) == ".zip" and " (zip)" or "") .. "...")
    log("UI: Installing from " .. packPath)

    local ok, result = Prism.install(packPath)

    if ok then
        gg.alert("Successfully installed:\n" .. tostring(result.packName) .. " (" .. tostring(result.packId) .. ")\n\n"
            .. tostring(result.packageCount) .. " package(s), " .. tostring(result.totalFiles) .. " file(s)")
        log("UI: Install SUCCESS for " .. tostring(result.packId))
    else
        gg.alert("Install failed:\n" .. tostring(result and result.err))
        log("UI: Install FAIL - " .. tostring(result and result.err))
    end
end

--[[
  uiInstallPack()

  xpcall diagnostic wrapper: a raw Lua error anywhere inside install must
  never be allowed to kill the script silently. Any crash is caught,
  logged with a full traceback, and surfaced to the user instead of just
  vanishing.
]]
local function uiInstallPack()
    local ok, err = xpcall(uiInstallPackInner, debug.traceback)
    if not ok then
        log("UI: Install CRASHED - " .. tostring(err))
        gg.alert("Install crashed - see prism.log for details:\n" .. tostring(err))
    end
end

--[[
  Prompts with a gg.choice over Prism.status()'s installed-pack list.
  Returns the chosen packId, or nil if the user cancelled or nothing is
  installed (an alert is shown for the latter).
]]
local function pickInstalledPack(prompt)
    local ok, statusResult = Prism.status()
    if not ok or #statusResult.packs == 0 then
        gg.alert("No Prism mod packs are currently installed!")
        return nil
    end

    local labels = {}
    for i, p in ipairs(statusResult.packs) do
        labels[i] = p.id .. "  (priority " .. tostring(p.priority) .. ", " .. tostring(#p.packages) .. " package(s))"
    end

    local choice = gg.choice(labels, nil, prompt)
    if not choice then return nil end

    return statusResult.packs[choice].id
end

local function uiUninstallPackInner()
    local packId = pickInstalledPack("Select a mod pack to UNINSTALL:")
    if not packId then return end

    gg.toast("Uninstalling " .. packId .. "...")
    log("UI: Uninstalling pack ID: " .. packId)

    local ok, result = Prism.uninstall(packId)

    if ok then
        gg.alert("Successfully uninstalled:\n" .. packId)
        log("UI: Uninstall SUCCESS for " .. packId)
    else
        gg.alert("Uninstall failed:\n" .. tostring(result and result.err))
        log("UI: Uninstall FAIL for " .. packId .. " - " .. tostring(result and result.err))
    end
end

--[[
  uiUninstallPack()

  Diagnostic wrapper around uiUninstallPackInner. Uninstall was silently
  killing the whole GG script mid-function with nothing written to
  prism.log after "readIndex: done" - meaning the error was a raw Lua
  runtime error escaping uncaught (GG's script host appears to just abort
  silently on an uncaught error rather than showing anything), not a
  reported/handled failure. xpcall + debug.traceback catches that error
  instead of letting it kill the script, and logs exactly which line
  and what the error was, so this stays fixed for future regressions too.
]]
local function uiUninstallPack()
    local ok, err = xpcall(uiUninstallPackInner, debug.traceback)
    if not ok then
        log("UI: Uninstall CRASHED - " .. tostring(err))
        gg.alert("Uninstall crashed - see prism.log for details:\n" .. tostring(err))
    end
end

local function uiValidatePackInner()
    local defaultPath = "/storage/sdcard0/#Vekendian/void-prism/examples/CoolModPack"

    local prompt = gg.prompt(
        {"Enter Mod Pack Path to validate (folder or .zip):"},
        {defaultPath},
        {"text"}
    )
    if not prompt then return end
    local packPath = prompt[1]

    gg.toast("Validating " .. packPath .. "...")
    log("UI: Validating " .. packPath)

    local ok, result = Prism.validate(packPath)

    if not ok then
        gg.alert("Validate failed:\n" .. tostring(result and result.err))
        log("UI: Validate FAIL - " .. tostring(result and result.err))
        return
    end

    local msg = tostring(result.packName) .. " (" .. tostring(result.packId) .. ")\n"
        .. "Priority previewed at: " .. tostring(result.priorityUsed) .. "\n"
        .. (result.alreadyInstalled and "** ALREADY INSTALLED **\n" or "")
        .. "\n"
        .. tostring(result.packageCount) .. " package(s), " .. tostring(result.totalFiles) .. " file(s)\n"
        .. "  solo (no conflict): " .. tostring(result.soloCount) .. "\n"
        .. "  merge (JSON append): " .. tostring(result.mergeCount) .. "\n"
        .. "  already owned by this pack: " .. tostring(result.alreadyOwnedCount) .. "\n"
        .. "  would WIN a conflict: " .. tostring(result.conflictWinCount) .. "\n"
        .. "  would LOSE a conflict: " .. tostring(result.conflictLoseCount) .. "\n"
        .. "  global JSON (events/seasons/shop): " .. tostring(result.globalJsonMergeCount)

    gg.alert(msg)
    log("UI: Validate done for " .. tostring(result.packId) .. " - win=" .. tostring(result.conflictWinCount) .. " lose=" .. tostring(result.conflictLoseCount))
end

local function uiValidatePack()
    local ok, err = xpcall(uiValidatePackInner, debug.traceback)
    if not ok then
        log("UI: Validate CRASHED - " .. tostring(err))
        gg.alert("Validate crashed - see prism.log for details:\n" .. tostring(err))
    end
end

local function uiStatusInner()
    local ok, result = Prism.status()
    if not ok then
        gg.alert("Status failed unexpectedly.")
        return
    end

    if #result.packs == 0 then
        gg.alert("No Prism mod packs are currently installed.")
        return
    end

    local lines = { "Installed packs (" .. tostring(#result.packs) .. "), conflicts: " .. tostring(result.conflictCount), "" }
    for _, p in ipairs(result.packs) do
        table.insert(lines, p.id .. "  [priority " .. tostring(p.priority) .. "]")
        table.insert(lines, "  packages: " .. table.concat(p.packages, ", "))
    end

    gg.alert(table.concat(lines, "\n"))
end

local function uiStatus()
    local ok, err = xpcall(uiStatusInner, debug.traceback)
    if not ok then
        log("UI: Status CRASHED - " .. tostring(err))
        gg.alert("Status crashed - see prism.log for details:\n" .. tostring(err))
    end
end

local function uiChangeOrderInner()
    local packId = pickInstalledPack("Select a mod pack to REORDER:")
    if not packId then return end

    local prompt = gg.prompt(
        {"New priority for " .. packId .. " (higher wins conflicts):"},
        {"0"},
        {"number"}
    )
    if not prompt then return end
    local newPriority = tonumber(prompt[1])
    if not newPriority then
        gg.alert("Priority must be a number.")
        return
    end

    gg.toast("Reordering " .. packId .. "...")
    log("UI: Changing priority of " .. packId .. " to " .. tostring(newPriority))

    local ok, result = Prism.changeOrder(packId, newPriority)

    if ok then
        local changedCount = 0
        for _ in pairs(result.changedPackages or {}) do changedCount = changedCount + 1 end
        gg.alert("Priority updated:\n" .. packId .. " -> " .. tostring(newPriority)
            .. "\n\n" .. tostring(changedCount) .. " package(s) had their live file ownership change.")
        log("UI: changeOrder SUCCESS for " .. packId .. ", " .. tostring(changedCount) .. " package(s) changed")
    else
        gg.alert("Reorder failed:\n" .. tostring(result and result.err))
        log("UI: changeOrder FAIL for " .. packId .. " - " .. tostring(result and result.err))
    end
end

local function uiChangeOrder()
    local ok, err = xpcall(uiChangeOrderInner, debug.traceback)
    if not ok then
        log("UI: changeOrder CRASHED - " .. tostring(err))
        gg.alert("Reorder crashed - see prism.log for details:\n" .. tostring(err))
    end
end

local function mainMenu()
    -- Hide GG overlay so prompts/choices show up cleanly
    gg.setVisible(false)

    while true do
        local choice = gg.choice(
            {
                "[+] Install Mod Pack",
                "[-] Uninstall Mod Pack",
                "[?] Validate Mod Pack (dry-run)",
                "[=] Status",
                "[^] Change Priority",
                "[!] Run Diagnostics",
                "[x] Exit",
            },
            nil,
            "Void Prism - Mod Loader\nLog path: " .. Prism.Paths.LOG
        )

        if not choice or choice == 7 then
            gg.toast("Exiting Prism.")
            break
        elseif choice == 1 then
            uiInstallPack()
        elseif choice == 2 then
            uiUninstallPack()
        elseif choice == 3 then
            uiValidatePack()
        elseif choice == 4 then
            uiStatus()
        elseif choice == 5 then
            uiChangeOrder()
        elseif choice == 6 then
            gg.alert("Diagnostics:\n" ..
                     "Content Dir: " .. tostring(File(Prism.Paths.CONTENT):exists()) .. "\n" ..
                     "Packages Dir: " .. tostring(File(Prism.Paths.PACKAGES):exists()) .. "\n" ..
                     "Index Exists: " .. tostring(File(Prism.Paths.INDEX):exists()))
        end
    end
end

-- Start the UI
log("==========================================")
log("             PRISM STARTED                ")
log("==========================================")

mainMenu()

return Prism
--- END OF FILE void-prism/luajava/main.lua ---
