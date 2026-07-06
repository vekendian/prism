package org.vekendian.voidprism;

import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Port of api.lua — public API surface for install, uninstall, status,
 * validate, changeOrder. Handles zip extraction/cleanup and delegates
 * to PrismLoader + PrismBuilder.
 */
public class PrismApi {

    private final PrismPaths paths;
    private final PrismLog log;
    private final PrismLoader loader;
    private final PrismBuilder builder;

    public PrismApi(PrismPaths paths, PrismLog log, PrismLoader loader, PrismBuilder builder) {
        this.paths = paths;
        this.log = log;
        this.loader = loader;
        this.builder = builder;
    }

    // ==================================================================
    // RESULT CLASSES
    // ==================================================================

    public static class ApiResult {
        public boolean ok;
        public String err;
        // install/validate
        public String packId;
        public String packName;
        public int packageCount;
        public int totalFiles;
        // validate
        public boolean alreadyInstalled;
        public int priorityUsed;
        public int mergeCount;
        public int soloCount;
        public int alreadyOwnedCount;
        public int conflictWinCount;
        public int conflictLoseCount;
        public int globalJsonMergeCount;
        // status
        public List<StatusPack> packs;
        public int conflictCount;
        // changeOrder
        public int changedPackageCount;
        // install
        public boolean indexWritten;
        public Map<String, Boolean> perPackage = new HashMap<String, Boolean>();
    }

    public static class StatusPack {
        public String id;
        public int priority;
        public List<String> packages = new ArrayList<String>();
        public boolean priorityMismatch;
        public int packageCount;
    }

    // ==================================================================
    // ZIP RESOLUTION
    // ==================================================================

    private static class ResolvedPath {
        String path;
        boolean extracted;
        String tempDir;
        String err;
    }

    private ResolvedPath resolvePackPath(String packPath) {
        ResolvedPath rp = new ResolvedPath();
        String lower = packPath.toLowerCase();
        if (!lower.endsWith(".zip")) {
            rp.path = packPath;
            return rp;
        }

        log.log("resolvePackPath", "zip detected, extracting " + packPath);

        // Extract base name and parent dir
        int lastSlash = packPath.lastIndexOf('/');
        String baseName = (lastSlash >= 0) ? packPath.substring(lastSlash + 1) : packPath;
        // strip .zip extension (case-insensitive)
        if (baseName.toLowerCase().endsWith(".zip")) {
            baseName = baseName.substring(0, baseName.length() - 4);
        }
        String zipDir = (lastSlash >= 0) ? packPath.substring(0, lastSlash) : ".";
        String tempDir = zipDir + "/.prism_tmp_" + baseName;

        // Clean up stale temp dir
        File existing = new File(tempDir);
        if (existing.exists()) {
            PrismLoader.deleteDirRecursive(tempDir);
        }

        if (!PrismLoader.extractZip(packPath, tempDir)) {
            rp.err = "Failed to extract zip: " + packPath;
            return rp;
        }

        log.log("resolvePackPath", "extracted to " + tempDir);

        // Check for wrapper directory
        File manifestAtRoot = new File(tempDir + "/manifest.json");
        if (!manifestAtRoot.exists()) {
            File tempFile = new File(tempDir);
            File[] children = tempFile.listFiles();
            if (children != null) {
                int dirCount = 0;
                File dirChild = null;
                for (File child : children) {
                    if (child.isDirectory()) {
                        dirCount++;
                        dirChild = child;
                    }
                }
                if (dirCount == 1 && dirChild != null) {
                    File mf = new File(dirChild.getAbsolutePath() + "/manifest.json");
                    if (mf.exists()) {
                        log.log("resolvePackPath", "wrapper dir detected, descending into " + dirChild.getAbsolutePath());
                        rp.path = dirChild.getAbsolutePath();
                        rp.extracted = true;
                        rp.tempDir = tempDir;
                        return rp;
                    }
                }
            }
        }

        rp.path = tempDir;
        rp.extracted = true;
        rp.tempDir = tempDir;
        return rp;
    }

    private void cleanupExtractedDir(String tempDir) {
        if (tempDir == null) return;
        log.log("cleanupExtractedDir", "removing " + tempDir);
        PrismLoader.deleteDirRecursive(tempDir);
    }

    // ==================================================================
    // INSTALL
    // ==================================================================

    public ApiResult install(String packPath, int priority) {
        if (packPath == null || packPath.length() == 0) {
            ApiResult r = new ApiResult();
            r.err = "packPath is required";
            return r;
        }

        ResolvedPath rp = resolvePackPath(packPath);
        if (rp.err != null) {
            ApiResult r = new ApiResult();
            r.err = rp.err;
            return r;
        }

        ApiResult result;
        try {
            result = doInstall(rp.path, priority);
        } catch (Exception e) {
            log.log("Api.install", "crashed: " + e.getMessage());
            result = new ApiResult();
            result.err = e.getMessage();
        }

        if (rp.extracted) cleanupExtractedDir(rp.tempDir);
        return result;
    }

    private ApiResult doInstall(String resolvedPath, int priority) {
        JSONObject manifest = loader.readManifest(resolvedPath);
        if (manifest == null) {
            ApiResult r = new ApiResult();
            r.err = "Invalid or missing manifest.json in: " + resolvedPath;
            return r;
        }

        String packId = manifest.optString("id");
        String packName = manifest.optString("name", packId);

        PrismTracker prism = builder.readPrismFile();
        if (prism.findInstalledPack(packId) != null) {
            ApiResult r = new ApiResult();
            r.err = "Pack '" + packId + "' is already installed";
            return r;
        }

        log.log("Api.install", "reading .packages for " + packId);
        GameIndex index = loader.readIndex();
        if (index == null) {
            ApiResult r = new ApiResult();
            r.err = "Failed to read game index";
            return r;
        }

        log.log("Api.install", "scanning " + resolvedPath);
        Map<String, ScannedPackage> scannedPack = loader.scanPack(resolvedPath, index, packId, false);
        if (scannedPack == null) {
            ApiResult r = new ApiResult();
            r.err = "No content found in pack";
            return r;
        }

        int packageCount = scannedPack.size();
        int totalFiles = 0;
        for (ScannedPackage sp : scannedPack.values()) {
            totalFiles += sp.files.size();
        }
        if (packageCount == 0) {
            ApiResult r = new ApiResult();
            r.err = "No packages found in pack";
            return r;
        }
        if (totalFiles == 0) {
            ApiResult r = new ApiResult();
            r.err = "Package folders found but contain no files";
            return r;
        }

        log.log("Api.install", "installing " + packId + " (" + packageCount + " pkg, " + totalFiles + " files)");

        int usePriority = (priority == Integer.MIN_VALUE) ? Integer.MIN_VALUE : priority;
        PrismBuilder.InstallResult ir = builder.installPack(index, scannedPack, packId, usePriority);

        ApiResult result = new ApiResult();
        result.packId = packId;
        result.packName = packName;
        result.packageCount = packageCount;
        result.totalFiles = totalFiles;
        result.perPackage = ir.perPackage;
        result.indexWritten = ir.indexWritten;

        if (!ir.ok) {
            result.err = ir.err;
            return result;
        }

        result.ok = true;
        return result;
    }

    // ==================================================================
    // UNINSTALL
    // ==================================================================

    public ApiResult uninstall(String packId) {
        if (packId == null || packId.length() == 0) {
            ApiResult r = new ApiResult();
            r.err = "packId is required";
            return r;
        }

        log.log("Api.uninstall", "reading .packages for " + packId);
        GameIndex index = loader.readIndex();
        if (index == null) {
            ApiResult r = new ApiResult();
            r.err = "Failed to read game index";
            return r;
        }

        PrismBuilder.InstallResult ir = builder.uninstallPack(index, packId);

        ApiResult result = new ApiResult();
        result.perPackage = ir.perPackage;
        result.indexWritten = ir.indexWritten;
        if (!ir.ok) {
            result.err = ir.err;
            return result;
        }

        result.ok = true;
        return result;
    }

    // ==================================================================
    // STATUS
    // ==================================================================

    public ApiResult status() {
        PrismTracker prism = builder.readPrismFile();

        Map<String, StatusPack> packsById = new HashMap<String, StatusPack>();

        for (Map.Entry<String, PrismTracker.PackageEntry> e : prism.packages.entrySet()) {
            for (PrismTracker.PackRecord p : e.getValue().packs) {
                StatusPack sp = packsById.get(p.id);
                if (sp == null) {
                    sp = new StatusPack();
                    sp.id = p.id;
                    sp.priority = p.priority;
                    packsById.put(p.id, sp);
                } else if (sp.priority != p.priority) {
                    sp.priorityMismatch = true;
                }
                sp.packages.add(e.getKey());
            }
        }

        // Global JSON buckets
        for (Map.Entry<String, PrismTracker.GlobalJsonBucket> e : prism.globalJson.entrySet()) {
            for (PrismTracker.PackRecord p : e.getValue().packs) {
                StatusPack sp = packsById.get(p.id);
                if (sp == null) {
                    sp = new StatusPack();
                    sp.id = p.id;
                    sp.priority = p.priority;
                    packsById.put(p.id, sp);
                } else if (sp.priority != p.priority) {
                    sp.priorityMismatch = true;
                }
                sp.packages.add(e.getKey());
            }
        }

        List<StatusPack> packs = new ArrayList<StatusPack>(packsById.values());
        // Sort: highest priority first, id alphabetically as tiebreak
        Collections.sort(packs, new Comparator<StatusPack>() {
            @Override
            public int compare(StatusPack a, StatusPack b) {
                if (a.priority != b.priority) return b.priority - a.priority;
                return a.id.compareTo(b.id);
            }
        });

        for (StatusPack sp : packs) {
            sp.packageCount = sp.packages.size();
        }

        int conflictCount = 0;
        for (Map<String, PrismTracker.Conflict> pkgConflicts : prism.conflicts.values()) {
            conflictCount += pkgConflicts.size();
        }

        ApiResult result = new ApiResult();
        result.ok = true;
        result.packs = packs;
        result.conflictCount = conflictCount;
        return result;
    }

    // ==================================================================
    // VALIDATE (dry run)
    // ==================================================================

    public ApiResult validate(String packPath, int priority) {
        if (packPath == null || packPath.length() == 0) {
            ApiResult r = new ApiResult();
            r.err = "packPath is required";
            return r;
        }

        ResolvedPath rp = resolvePackPath(packPath);
        if (rp.err != null) {
            ApiResult r = new ApiResult();
            r.err = rp.err;
            return r;
        }

        ApiResult result;
        try {
            result = doValidate(rp.path, priority);
        } catch (Exception e) {
            log.log("Api.validate", "crashed: " + e.getMessage());
            result = new ApiResult();
            result.err = e.getMessage();
        }

        if (rp.extracted) cleanupExtractedDir(rp.tempDir);
        return result;
    }

    private ApiResult doValidate(String resolvedPath, int priority) {
        JSONObject manifest = loader.readManifest(resolvedPath);
        if (manifest == null) {
            ApiResult r = new ApiResult();
            r.err = "Invalid or missing manifest.json in: " + resolvedPath;
            return r;
        }

        String packId = manifest.optString("id");
        String packName = manifest.optString("name", packId);

        PrismTracker prism = builder.readPrismFile();
        PrismTracker.InstalledPackInfo installed = prism.findInstalledPack(packId);

        log.log("Api.validate", "reading .packages for " + packId);
        GameIndex index = loader.readIndex();
        if (index == null) {
            ApiResult r = new ApiResult();
            r.err = "Failed to read game index";
            return r;
        }

        log.log("Api.validate", "dry-run scanning " + resolvedPath);
        Map<String, ScannedPackage> scannedPack = loader.scanPack(resolvedPath, index, packId, true);
        if (scannedPack == null) {
            ApiResult r = new ApiResult();
            r.err = "No content found in pack";
            return r;
        }

        int usePriority = (priority == Integer.MIN_VALUE)
            ? builder.defaultPriority(prism, scannedPack) : priority;

        int packageCount = scannedPack.size();
        int totalFiles = 0;
        int mergeCount = 0, soloCount = 0, alreadyOwnedCount = 0;
        int winCount = 0, loseCount = 0, globalJsonMergeCount = 0;

        for (Map.Entry<String, ScannedPackage> e : scannedPack.entrySet()) {
            List<PrismBuilder.PredictResult> outcomes =
                builder.predictApply(prism, e.getKey(), e.getValue().files, packId, usePriority);

            for (PrismBuilder.PredictResult o : outcomes) {
                totalFiles++;
                if ("merge".equals(o.kind)) mergeCount++;
                else if ("solo".equals(o.kind)) soloCount++;
                else if ("already_owned".equals(o.kind)) alreadyOwnedCount++;
                else if ("conflict_win".equals(o.kind)) winCount++;
                else if ("conflict_lose".equals(o.kind)) loseCount++;
                else if ("global_json_merge".equals(o.kind)) globalJsonMergeCount++;
            }
        }

        ApiResult result = new ApiResult();
        result.ok = true;
        result.packId = packId;
        result.packName = packName;
        result.alreadyInstalled = (installed != null);
        result.priorityUsed = usePriority;
        result.packageCount = packageCount;
        result.totalFiles = totalFiles;
        result.mergeCount = mergeCount;
        result.soloCount = soloCount;
        result.alreadyOwnedCount = alreadyOwnedCount;
        result.conflictWinCount = winCount;
        result.conflictLoseCount = loseCount;
        result.globalJsonMergeCount = globalJsonMergeCount;
        return result;
    }

    // ==================================================================
    // CHANGE ORDER
    // ==================================================================

    public ApiResult changeOrder(String packId, int newPriority) {
        if (packId == null || packId.length() == 0) {
            ApiResult r = new ApiResult();
            r.err = "packId is required";
            return r;
        }

        log.log("Api.changeOrder", "reading .packages for " + packId);
        GameIndex index = loader.readIndex();
        if (index == null) {
            ApiResult r = new ApiResult();
            r.err = "Failed to read game index";
            return r;
        }

        PrismBuilder.InstallResult ir = builder.changeOrder(index, packId, newPriority);

        ApiResult result = new ApiResult();
        result.perPackage = ir.perPackage;
        result.indexWritten = ir.indexWritten;
        if (!ir.ok) {
            result.err = ir.err;
            return result;
        }

        result.ok = true;
        // Count changed packages
        for (Boolean v : ir.perPackage.values()) {
            if (v) result.changedPackageCount++;
        }
        return result;
    }
}
