package org.vekendian.voidprism;

import org.json.JSONArray;
import org.json.JSONObject;
import org.vekendian.Crypto;

import java.io.File;
import java.io.FileInputStream;
import java.security.MessageDigest;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Port of builder.lua — installs, uninstalls, reorders mod packs.
 * Handles the void-prism_ prefix model, conflict resolution, JSON merging,
 * .packages re-encryption, and .prism tracking file management.
 */
public class PrismBuilder {

    private final PrismPaths paths;
    private final PrismLog log;
    private final PrismLoader loader;

    public PrismBuilder(PrismPaths paths, PrismLog log, PrismLoader loader) {
        this.paths = paths;
        this.log = log;
        this.loader = loader;
    }

    // ==================================================================
    // MD5
    // ==================================================================

    private String md5File(String path) {
        try {
            MessageDigest digest = MessageDigest.getInstance("MD5");
            FileInputStream fis = new FileInputStream(path);
            byte[] buffer = new byte[8192];
            int bytesRead;
            while ((bytesRead = fis.read(buffer)) != -1) {
                digest.update(buffer, 0, bytesRead);
            }
            fis.close();
            byte[] hashBytes = digest.digest();
            BigInteger bigInt = new BigInteger(1, hashBytes);
            String hex = bigInt.toString(16);
            while (hex.length() < 32) hex = "0" + hex;
            return hex;
        } catch (Exception e) {
            log.log("md5File", "failed for " + path + ": " + e.getMessage());
            return null;
        }
    }

    private String md5String(String input) {
        try {
            MessageDigest digest = MessageDigest.getInstance("MD5");
            byte[] bytes = input.getBytes("UTF-8");
            digest.update(bytes);
            byte[] hashBytes = digest.digest();
            BigInteger bigInt = new BigInteger(1, hashBytes);
            String hex = bigInt.toString(16);
            while (hex.length() < 32) hex = "0" + hex;
            return hex;
        } catch (Exception e) {
            return "";
        }
    }

    // ==================================================================
    // .PRISM FILE READ/WRITE
    // ==================================================================

    public PrismTracker readPrismFile() {
        String path = paths.PACKAGES + PrismPaths.PRISM_FILE_NAME;
        String content = PrismLoader.readFileToString(path);
        if (content == null) {
            return new PrismTracker();
        }
        PrismTracker tracker = PrismTracker.fromJson(content);
        return tracker;
    }

    public boolean writePrismFile(PrismTracker prism) {
        String path = paths.PACKAGES + PrismPaths.PRISM_FILE_NAME;

        boolean hasPackages = !prism.packages.isEmpty();
        boolean hasGlobalJson = !prism.globalJson.isEmpty();

        if (!hasPackages && !hasGlobalJson) {
            new File(path).delete();
            log.log("writePrismFile", "no packages or global JSON tracked, removed " + path);
            return true;
        }

        String encoded = prism.toJson();
        return PrismLoader.writeFileString(path, encoded);
    }

    // ==================================================================
    // ENSURE PREFIXED
    // ==================================================================

    /**
     * Ensures a game package has been renamed to its void-prism_ form.
     * Copies original to prefixed, deletes original, updates .packages entry.
     *
     * @return [prefixedName, gamePackageDir] or null on failure
     */
    public String[] ensurePrefixed(GameIndex index, String originalPackageName, PrismTracker prism) {
        PrismTracker.PackageEntry existing = prism.packages.get(originalPackageName);
        if (existing != null) {
            return new String[] { existing.prefixedName, paths.PACKAGES + existing.prefixedName };
        }

        String prefixed = PrismPaths.prefixedName(originalPackageName);
        String srcDir = paths.PACKAGES + originalPackageName;
        String destDir = paths.PACKAGES + prefixed;

        if (!new File(srcDir).exists()) {
            log.log("ensurePrefixed", "Package directory does not exist: " + srcDir);
            return null;
        }

        if (!PrismLoader.copyDirRecursive(srcDir, destDir)) {
            PrismLoader.deleteDirRecursive(destDir);
            log.log("ensurePrefixed", "Failed to copy " + originalPackageName + " -> " + prefixed);
            return null;
        }

        if (!PrismLoader.deleteDirRecursive(srcDir)) {
            log.log("ensurePrefixed", "FAILED to delete original " + srcDir + " after copying - rolling back");
            PrismLoader.deleteDirRecursive(destDir);
            return null;
        }

        // Update .packages entry name
        JSONObject entry = index.byName.get(originalPackageName);
        if (entry != null) {
            try {
                entry.put("name", prefixed);
            } catch (org.json.JSONException e) {
                throw new RuntimeException("Failed to update package name in index", e);
            }
            index.byName.put(prefixed, entry);
            index.byName.remove(originalPackageName);
        }

        // Record in prism tracker
        PrismTracker.PackageEntry pe = new PrismTracker.PackageEntry();
        pe.prefixedName = prefixed;
        pe.packs = new ArrayList<PrismTracker.PackRecord>();
        prism.packages.put(originalPackageName, pe);

        log.log("ensurePrefixed", originalPackageName + " -> " + prefixed);
        return new String[] { prefixed, destDir };
    }

    // ==================================================================
    // REBUILD PACKAGE ENTRY (checksum + filelist)
    // ==================================================================

    /**
     * Rebuilds the filelist and checksum for a package by walking its
     * real directory. Mutates existingEntry in place if provided.
     */
    public JSONObject rebuildPackageEntry(String packageName, String gamePackageDir, JSONObject existingEntry) {
        List<String> filelist = new ArrayList<String>();

        walkForFilelist(gamePackageDir, gamePackageDir, filelist);
        Collections.sort(filelist);

        // Package checksum: MD5 of concatenated file MD5s
        StringBuilder combined = new StringBuilder();
        for (String relPath : filelist) {
            String absPath = gamePackageDir + "/" + relPath;
            String fileHash = md5File(absPath);
            if (fileHash == null) {
                fileHash = relPath; // fallback: hash the path instead
            }
            combined.append(fileHash);
        }
        String checksum = md5String(combined.toString());
        if (checksum == null || checksum.length() == 0) checksum = "";

        long now = System.currentTimeMillis() / 1000L;

        try {
            if (existingEntry != null) {
                existingEntry.put("filelist", new JSONArray(filelist));
                existingEntry.put("checksum", checksum);
                existingEntry.put("updated", now);
                log.log("rebuildPackageEntry", packageName + " -> " + filelist.size() + " files (mutated existing)");
                return existingEntry;
            }

            JSONObject entry = new JSONObject();
            entry.put("name", packageName);
            entry.put("checksum", checksum);
            entry.put("filelist", new JSONArray(filelist));
            entry.put("updated", now);
            entry.put("safeStartupCount", 0);
            log.log("rebuildPackageEntry", packageName + " -> " + filelist.size() + " files (new entry)");
            return entry;
        } catch (org.json.JSONException e) {
            throw new RuntimeException("Failed to build package entry for " + packageName, e);
        }
    }

    private void walkForFilelist(String path, String base, List<String> filelist) {
        File d = new File(path);
        if (!d.exists() || !d.isDirectory()) return;
        File[] entries = d.listFiles();
        if (entries == null) return;
        for (File e : entries) {
            String name = e.getName();
            if (name.startsWith(".checksum_tmp") || name.startsWith(".packages_")) continue;
            if (e.isDirectory()) {
                walkForFilelist(e.getAbsolutePath(), base, filelist);
            } else {
                String abs = e.getAbsolutePath();
                String rel = abs.substring(base.length() + 1);
                filelist.add(rel);
            }
        }
    }

    // ==================================================================
    // WRITE INDEX (re-encrypt .packages)
    // ==================================================================

    public boolean writeIndex(GameIndex index, boolean skipSizeCheck) {
        if (index.cryptoMeta == null) {
            log.log("writeIndex", "cryptoMeta missing");
            return false;
        }
        if (index.raw == null) {
            log.log("writeIndex", "raw missing");
            return false;
        }

        long now = System.currentTimeMillis() / 1000L;
        try {
            index.raw.put("list_updated", now);
            if (index.lastAssetUpdated != 0) {
                index.raw.put("last_asset_updated", index.lastAssetUpdated);
            }
            index.raw.put("packages", index.list);
        } catch (org.json.JSONException e) {
            throw new RuntimeException("Failed to update index JSON", e);
        }

        String encoded = index.raw.toString();
        log.log("writeIndex", "encoded " + encoded.length() + " chars");

        if (!skipSizeCheck && index.originalSize > 0
            && encoded.length() < index.originalSize * 0.8) {
            log.log("writeIndex", "ABORTING - size suspiciously smaller");
            return false;
        }

        String scratchPath = paths.PACKAGES + ".packages_rebuilt";
        if (!PrismLoader.writeFileString(scratchPath, encoded)) {
            log.log("writeIndex", "Cannot write scratch file");
            return false;
        }

        boolean ok = false;
        try {
            ok = Crypto.encrypt(scratchPath, paths.INDEX, index.cryptoMeta);
        } catch (Exception e) {
            log.log("writeIndex", "encrypt exception: " + e.getMessage());
        }
        new File(scratchPath).delete();

        if (!ok) {
            log.log("writeIndex", "encrypt failed");
            return false;
        }

        log.log("writeIndex", "wrote " + index.list.length() + " entries");
        return true;
    }

    // ==================================================================
    // APPLY PACK TO PACKAGE
    // ==================================================================

    /**
     * Applies one pack's files for one real game package.
     * Handles solo overwrites, JSON array merges, and conflict resolution.
     */
    public boolean applyPackToPackage(GameIndex index, PrismTracker prism,
            String originalPackageName, List<ScannedFile> packFiles,
            String packId, int priority) {

        log.log("applyPackToPackage", originalPackageName + ", " + packFiles.size()
            + " files, packId=" + packId + ", priority=" + priority);

        String[] prefixed = ensurePrefixed(index, originalPackageName, prism);
        if (prefixed == null) return false;
        String gamePackageDir = prefixed[1];

        PrismTracker.PackageEntry pkgEntry = prism.packages.get(originalPackageName);

        // Find or create pack record
        PrismTracker.PackRecord packRecord = null;
        for (PrismTracker.PackRecord p : pkgEntry.packs) {
            if (p.id.equals(packId)) { packRecord = p; break; }
        }
        if (packRecord == null) {
            packRecord = new PrismTracker.PackRecord();
            packRecord.id = packId;
            packRecord.priority = priority;
            pkgEntry.packs.add(packRecord);
        } else {
            packRecord.priority = priority;
        }

        // Ensure conflicts map exists
        if (!prism.conflicts.containsKey(originalPackageName)) {
            prism.conflicts.put(originalPackageName, new HashMap<String, PrismTracker.Conflict>());
        }
        Map<String, PrismTracker.Conflict> conflictsForPkg = prism.conflicts.get(originalPackageName);

        for (ScannedFile file : packFiles) {
            String relPath = file.relativePath;
            String destPath = gamePackageDir + "/" + relPath;
            boolean isJson = relPath.endsWith(".json");

            // Try JSON array merge
            Object mergeDecoded = null;
            if (isJson) {
                String packContent = PrismLoader.readFileToString(file.absolutePath);
                if (packContent != null) {
                    try {
                        JSONArray arr = new JSONArray(packContent);
                        mergeDecoded = arr;
                    } catch (Exception e) {
                        // not a JSON array, treat as solo copy
                    }
                }
            }

            if (mergeDecoded != null) {
                // JSON array merge: read current, append pack entries
                String curContent = PrismLoader.readFileToString(destPath);
                JSONArray base = new JSONArray();
                if (curContent != null) {
                    try {
                        base = new JSONArray(curContent);
                    } catch (Exception e) {
                        base = new JSONArray();
                    }
                }

                JSONArray merged = new JSONArray();
                JSONArray mergeArr = (JSONArray) mergeDecoded;
                boolean mergeOk = true;
                try {
                    for (int j = 0; j < base.length(); j++) merged.put(base.get(j));
                    for (int j = 0; j < mergeArr.length(); j++) merged.put(mergeArr.get(j));
                } catch (org.json.JSONException e) {
                    log.log("applyPackToPackage", "JSON merge failed for " + relPath + ": " + e.getMessage());
                    mergeOk = false;
                }

                if (mergeOk) {
                    File parent = new File(destPath).getParentFile();
                    if (parent != null && !parent.exists()) parent.mkdirs();
                    PrismLoader.writeFileString(destPath, merged.toString());

                    packRecord.mergeFiles.put(relPath, mergeArr.length());
                    log.log("applyPackToPackage", relPath + " merged, +" + mergeArr.length()
                        + " entries (" + base.length() + " -> " + merged.length() + ")");
                    mergeDecoded = null; // consumed, skip solo copy
                }
            }

            if (mergeDecoded == null) {
                // Solo file copy with conflict handling
                String existingOwnerPackId = null;
                for (PrismTracker.PackRecord p : pkgEntry.packs) {
                    if (!p.id.equals(packId)) {
                        for (String sf : p.soloFiles) {
                            if (sf.equals(relPath)) { existingOwnerPackId = p.id; break; }
                        }
                    }
                    if (existingOwnerPackId != null) break;
                }

                if (existingOwnerPackId != null || conflictsForPkg.containsKey(relPath)) {
                    PrismTracker.Conflict conflict = conflictsForPkg.get(relPath);
                    if (conflict == null) {
                        conflict = new PrismTracker.Conflict();
                        conflict.owner = existingOwnerPackId;
                        conflict.contenders = new ArrayList<PrismTracker.Contender>();
                        conflictsForPkg.put(relPath, conflict);
                    }

                    // Stash existing owner if not already stashed
                    if (existingOwnerPackId != null && conflict.contenders.isEmpty()) {
                        int ownerPriority = 0;
                        for (PrismTracker.PackRecord p : pkgEntry.packs) {
                            if (p.id.equals(existingOwnerPackId)) ownerPriority = p.priority;
                        }
                        String stashPath = paths.PACKAGES + PrismPaths.PRISM_STASH_DIR
                            + "/" + existingOwnerPackId + "/" + originalPackageName + "/" + relPath;
                        if (PrismLoader.copyFile(destPath, stashPath)) {
                            PrismTracker.Contender cont = new PrismTracker.Contender();
                            cont.id = existingOwnerPackId;
                            cont.priority = ownerPriority;
                            cont.stashPath = stashPath;
                            conflict.contenders.add(cont);
                        }
                        // Remove from owner's soloFiles
                        for (PrismTracker.PackRecord p : pkgEntry.packs) {
                            if (p.id.equals(existingOwnerPackId)) {
                                p.soloFiles.remove(relPath);
                            }
                        }
                    }

                    // Decide winner
                    boolean incomingWins = true;
                    int ownerPr = -1;
                    if (conflict.owner != null) {
                        for (PrismTracker.PackRecord p : pkgEntry.packs) {
                            if (p.id.equals(conflict.owner)) ownerPr = p.priority;
                        }
                        if (ownerPr >= priority) incomingWins = false;
                    }

                    if (incomingWins) {
                        // Stash outgoing owner if needed
                        if (conflict.owner != null && !conflict.owner.equals(packId)) {
                            boolean alreadyStashed = false;
                            for (PrismTracker.Contender c : conflict.contenders) {
                                if (c.id.equals(conflict.owner)) { alreadyStashed = true; break; }
                            }
                            if (!alreadyStashed) {
                                String stashPath = paths.PACKAGES + PrismPaths.PRISM_STASH_DIR
                                    + "/" + conflict.owner + "/" + originalPackageName + "/" + relPath;
                                if (PrismLoader.copyFile(destPath, stashPath)) {
                                    PrismTracker.Contender cont = new PrismTracker.Contender();
                                    cont.id = conflict.owner;
                                    cont.priority = ownerPr;
                                    cont.stashPath = stashPath;
                                    conflict.contenders.add(cont);
                                }
                            }
                        }
                        // Copy incoming file
                        if (!PrismLoader.copyFile(file.absolutePath, destPath)) {
                            return false;
                        }
                        conflict.owner = packId;
                        // Remove pack from contenders
                        for (int k = conflict.contenders.size() - 1; k >= 0; k--) {
                            if (conflict.contenders.get(k).id.equals(packId)) {
                                conflict.contenders.remove(k);
                            }
                        }
                        packRecord.soloFiles.add(relPath);
                    } else {
                        // Incoming loses: stash it
                        String stashPath = paths.PACKAGES + PrismPaths.PRISM_STASH_DIR
                            + "/" + packId + "/" + originalPackageName + "/" + relPath;
                        if (PrismLoader.copyFile(file.absolutePath, stashPath)) {
                            for (int k = conflict.contenders.size() - 1; k >= 0; k--) {
                                if (conflict.contenders.get(k).id.equals(packId)) {
                                    conflict.contenders.remove(k);
                                }
                            }
                            PrismTracker.Contender cont = new PrismTracker.Contender();
                            cont.id = packId;
                            cont.priority = priority;
                            cont.stashPath = stashPath;
                            conflict.contenders.add(cont);
                        }
                    }
                } else {
                    // No conflict: simple copy
                    if (!PrismLoader.copyFile(file.absolutePath, destPath)) {
                        return false;
                    }
                    packRecord.soloFiles.add(relPath);
                }
            }
        }

        // Write .prism tracking file — without this, the install copies files
        // and updates .packages, but nothing is recorded as installed.
        // status() shows nothing, uninstall can't find the pack, and the
        // pack list stays empty. Matches builder.lua line 728.
        if (!writePrismFile(prism)) {
            log.log("applyPackToPackage", "Applied files but failed to write .prism");
            return false;
        }

        return true;
    }

    // ==================================================================
    // APPLY GLOBAL JSON
    // ==================================================================

    public boolean applyGlobalJson(PrismTracker prism, String bucketKey,
            List<ScannedFile> packFiles, String packId, int priority) {

        log.log("applyGlobalJson", bucketKey + ", " + packFiles.size() + " files, packId=" + packId);

        String targetDir = paths.getGlobalJsonTargetDir(bucketKey);
        String stripPrefix = PrismPaths.getGlobalJsonStripPrefix(bucketKey);
        if (targetDir == null) return false;

        // Initialize globalJson tracking
        PrismTracker.GlobalJsonBucket bucket = prism.globalJson.get(bucketKey);
        if (bucket == null) {
            bucket = new PrismTracker.GlobalJsonBucket();
            prism.globalJson.put(bucketKey, bucket);
        }

        // Find or create pack record
        PrismTracker.PackRecord packRecord = null;
        for (PrismTracker.PackRecord p : bucket.packs) {
            if (p.id.equals(packId)) { packRecord = p; break; }
        }
        if (packRecord == null) {
            packRecord = new PrismTracker.PackRecord();
            packRecord.id = packId;
            packRecord.priority = priority;
            bucket.packs.add(packRecord);
        } else {
            packRecord.priority = priority;
        }

        for (ScannedFile file : packFiles) {
            String relPath = file.relativePath;
            String targetRelPath = relPath.substring(stripPrefix.length());
            String destPath = targetDir + "/" + targetRelPath;
            boolean isJson = relPath.endsWith(".json");

            Object mergeDecoded = null;
            if (isJson) {
                String packContent = PrismLoader.readFileToString(file.absolutePath);
                if (packContent != null) {
                    try {
                        JSONArray arr = new JSONArray(packContent);
                        mergeDecoded = arr;
                    } catch (Exception e) {
                        // not an array
                    }
                }
            }

            if (mergeDecoded != null) {
                String curContent = PrismLoader.readFileToString(destPath);
                JSONArray base = new JSONArray();
                if (curContent != null) {
                    try {
                        base = new JSONArray(curContent);
                    } catch (Exception e) {
                        base = new JSONArray();
                    }
                }

                JSONArray merged = new JSONArray();
                JSONArray mergeArr = (JSONArray) mergeDecoded;
                boolean mergeOk = true;
                try {
                    for (int j = 0; j < base.length(); j++) merged.put(base.get(j));
                    for (int j = 0; j < mergeArr.length(); j++) merged.put(mergeArr.get(j));
                } catch (org.json.JSONException e) {
                    log.log("applyGlobalJson", "JSON merge failed for " + relPath + ": " + e.getMessage());
                    mergeOk = false;
                }

                if (mergeOk) {
                    File parent = new File(destPath).getParentFile();
                    if (parent != null && !parent.exists()) parent.mkdirs();
                    PrismLoader.writeFileString(destPath, merged.toString());

                    packRecord.mergeFiles.put(targetRelPath, mergeArr.length());
                    log.log("applyGlobalJson", relPath + " merged, +" + mergeArr.length());
                    mergeDecoded = null; // consumed, skip solo copy
                }
            }

            if (mergeDecoded == null) {
                File parent = new File(destPath).getParentFile();
                if (parent != null && !parent.exists()) parent.mkdirs();
                if (!PrismLoader.copyFile(file.absolutePath, destPath)) {
                    return false;
                }
                packRecord.soloFiles.add(targetRelPath);
                log.log("applyGlobalJson", relPath + " copied to " + destPath);
            }
        }

        if (!writePrismFile(prism)) {
            return false;
        }

        log.log("applyGlobalJson", "done, " + packFiles.size() + " file(s) into " + bucketKey);
        return true;
    }

    // ==================================================================
    // DIR HAS ANY FILE (defensive check)
    // ==================================================================

    /** Recursively checks if a directory contains any real file. */
    private boolean dirHasAnyFile(String path) {
        File d = new File(path);
        if (!d.exists() || !d.isDirectory()) return false;
        File[] entries = d.listFiles();
        if (entries == null) return false;
        for (File e : entries) {
            if (e.isDirectory()) {
                if (dirHasAnyFile(e.getAbsolutePath())) return true;
            } else {
                return true;
            }
        }
        return false;
    }

    // ==================================================================
    // REMOVE PACK FROM PACKAGE
    // ==================================================================

    public boolean removePackFromPackage(GameIndex index, PrismTracker prism,
            String originalPackageName, String packId) {

        PrismTracker.PackageEntry pkgEntry = prism.packages.get(originalPackageName);
        if (pkgEntry == null) return false;

        String gamePackageDir = paths.PACKAGES + pkgEntry.prefixedName;

        PrismTracker.PackRecord packRecord = null;
        int packIdx = -1;
        for (int i = 0; i < pkgEntry.packs.size(); i++) {
            if (pkgEntry.packs.get(i).id.equals(packId)) {
                packRecord = pkgEntry.packs.get(i);
                packIdx = i;
                break;
            }
        }
        if (packRecord == null) return false;

        // Delete solo files
        for (String relPath : packRecord.soloFiles) {
            String destPath = gamePackageDir + "/" + relPath;
            new File(destPath).delete();
            // prune empty parents
            int lastSlash = relPath.lastIndexOf('/');
            String dirPart = (lastSlash > 0) ? relPath.substring(0, lastSlash) : null;
            while (dirPart != null && dirPart.length() > 0) {
                String absDir = gamePackageDir + "/" + dirPart;
                File d = new File(absDir);
                if (!d.exists() || !d.isDirectory()) break;
                File[] entries = d.listFiles();
                if (entries != null && entries.length > 0) break;
                d.delete();
                lastSlash = dirPart.lastIndexOf('/');
                dirPart = (lastSlash > 0) ? dirPart.substring(0, lastSlash) : null;
            }
            log.log("removePackFromPackage", "deleted solo file " + relPath);
        }

        // Handle conflicts
        Map<String, PrismTracker.Conflict> conflictsForPkg = prism.conflicts.get(originalPackageName);
        if (conflictsForPkg != null) {
            // Need to iterate over a copy of keys since we modify the map
            List<String> conflictPaths = new ArrayList<String>(conflictsForPkg.keySet());
            for (String relPath : conflictPaths) {
                PrismTracker.Conflict conflict = conflictsForPkg.get(relPath);
                if (conflict == null) continue;

                boolean wasOwner = packId.equals(conflict.owner);
                int contenderIdx = -1;
                for (int i = 0; i < conflict.contenders.size(); i++) {
                    if (conflict.contenders.get(i).id.equals(packId)) {
                        contenderIdx = i;
                        break;
                    }
                }

                if (wasOwner) {
                    String destPath = gamePackageDir + "/" + relPath;
                    if (!conflict.contenders.isEmpty()) {
                        // Promote highest-priority contender
                        PrismTracker.Contender best = conflict.contenders.get(0);
                        int bestIdx = 0;
                        for (int i = 1; i < conflict.contenders.size(); i++) {
                            if (conflict.contenders.get(i).priority > best.priority) {
                                best = conflict.contenders.get(i);
                                bestIdx = i;
                            }
                        }
                        if (PrismLoader.copyFile(best.stashPath, destPath)) {
                            new File(best.stashPath).delete();
                            conflict.contenders.remove(bestIdx);
                            conflict.owner = best.id;
                            if (conflict.contenders.isEmpty()) {
                                for (PrismTracker.PackRecord p : pkgEntry.packs) {
                                    if (p.id.equals(best.id)) p.soloFiles.add(relPath);
                                }
                                conflictsForPkg.remove(relPath);
                            }
                            log.log("removePackFromPackage", relPath + " promoted " + best.id);
                        }
                    } else {
                        new File(destPath).delete();
                        conflictsForPkg.remove(relPath);
                        log.log("removePackFromPackage", relPath + " deleted, no contenders");
                    }
                } else if (contenderIdx >= 0) {
                    new File(conflict.contenders.get(contenderIdx).stashPath).delete();
                    conflict.contenders.remove(contenderIdx);
                }
            }
        }

        // Trim merge files
        for (Map.Entry<String, Integer> mfEntry : packRecord.mergeFiles.entrySet()) {
            String relPath = mfEntry.getKey();
            int addedCount = mfEntry.getValue();
            String destPath = gamePackageDir + "/" + relPath;
            String content = PrismLoader.readFileToString(destPath);
            if (content != null) {
                try {
                    JSONArray decoded = new JSONArray(content);
                    int newLen = Math.max(0, decoded.length() - addedCount);
                    JSONArray trimmed = new JSONArray();
                    for (int i = 0; i < newLen; i++) trimmed.put(decoded.get(i));
                    PrismLoader.writeFileString(destPath, trimmed.toString());
                    log.log("removePackFromPackage", relPath + " trimmed " + addedCount
                        + " entries (" + decoded.length() + " -> " + newLen + ")");
                } catch (Exception e) {
                    log.log("removePackFromPackage", "WARNING could not decode " + destPath);
                }
            }
        }

        // Clean up stash
        PrismLoader.deleteDirRecursive(paths.PACKAGES + PrismPaths.PRISM_STASH_DIR
            + "/" + packId + "/" + originalPackageName);

        // Remove pack record
        pkgEntry.packs.remove(packIdx);

        // If no packs left, restore original name.
        // Matches Lua: log a warning if restore fails but still return true —
        // the pack's files have already been removed from the directory,
        // so rolling back the whole uninstall (which is what returning false
        // would trigger) is wrong. The rename failure is a bookkeeping issue,
        // not a removal failure.
        if (pkgEntry.packs.isEmpty()) {
            if (!restoreOriginalPackage(index, prism, originalPackageName)) {
                log.log("removePackFromPackage", "WARNING failed to restore original name for " + originalPackageName);
            }
        }

        // Defensive fallback: even if .prism still lists packs, check if the
        // prefixed directory is actually empty. If so, restore the original
        // name and clear the stale pack list — matches Lua's dirHasAnyFile.
        if (!pkgEntry.packs.isEmpty()) {
            String gamePkgDir = paths.PACKAGES + pkgEntry.prefixedName;
            if (!dirHasAnyFile(gamePkgDir)) {
                log.log("removePackFromPackage", "WARNING " + originalPackageName
                    + " .prism still lists " + pkgEntry.packs.size()
                    + " pack(s), but " + pkgEntry.prefixedName
                    + " has no files left on disk - restoring original name anyway");
                pkgEntry.packs.clear();
                if (!restoreOriginalPackage(index, prism, originalPackageName)) {
                    log.log("removePackFromPackage", "WARNING failed to restore original name for " + originalPackageName);
                }
            }
        }

        return true;
    }

    // ==================================================================
    // REMOVE GLOBAL JSON
    // ==================================================================

    public boolean removeGlobalJson(PrismTracker prism, String bucketKey, String packId) {
        PrismTracker.GlobalJsonBucket bucket = prism.globalJson.get(bucketKey);
        if (bucket == null) return true;

        PrismTracker.PackRecord packRecord = null;
        int packIdx = -1;
        for (int i = 0; i < bucket.packs.size(); i++) {
            if (bucket.packs.get(i).id.equals(packId)) {
                packRecord = bucket.packs.get(i);
                packIdx = i;
                break;
            }
        }
        if (packRecord == null) return true;

        String targetDir = paths.getGlobalJsonTargetDir(bucketKey);
        if (targetDir != null) {
            // Delete solo files
            for (String relPath : packRecord.soloFiles) {
                String destPath = targetDir + "/" + relPath;
                new File(destPath).delete();
                // prune empty parents
                int lastSlash = relPath.lastIndexOf('/');
                String dirPart = (lastSlash > 0) ? relPath.substring(0, lastSlash) : null;
                while (dirPart != null && dirPart.length() > 0) {
                    String absDir = targetDir + "/" + dirPart;
                    File d = new File(absDir);
                    if (!d.exists() || !d.isDirectory()) break;
                    File[] entries = d.listFiles();
                    if (entries != null && entries.length > 0) break;
                    d.delete();
                    lastSlash = dirPart.lastIndexOf('/');
                    dirPart = (lastSlash > 0) ? dirPart.substring(0, lastSlash) : null;
                }
                log.log("removeGlobalJson", "deleted solo file " + relPath);
            }

            // Trim merge files
            for (Map.Entry<String, Integer> mfEntry : packRecord.mergeFiles.entrySet()) {
                String relPath = mfEntry.getKey();
                int addedCount = mfEntry.getValue();
                String destPath = targetDir + "/" + relPath;
                String content = PrismLoader.readFileToString(destPath);
                if (content != null) {
                    try {
                        JSONArray decoded = new JSONArray(content);
                        int newLen = Math.max(0, decoded.length() - addedCount);
                        JSONArray trimmed = new JSONArray();
                        for (int i = 0; i < newLen; i++) trimmed.put(decoded.get(i));
                        PrismLoader.writeFileString(destPath, trimmed.toString());
                        log.log("removeGlobalJson", relPath + " trimmed " + addedCount);
                    } catch (Exception e) {
                        log.log("removeGlobalJson", "WARNING could not decode " + destPath);
                    }
                }
            }
        }

        bucket.packs.remove(packIdx);
        if (bucket.packs.isEmpty()) {
            prism.globalJson.remove(bucketKey);
        }

        return true;
    }

    // ==================================================================
    // RESTORE ORIGINAL PACKAGE
    // ==================================================================

    private boolean restoreOriginalPackage(GameIndex index, PrismTracker prism, String originalPackageName) {
        PrismTracker.PackageEntry pkgEntry = prism.packages.get(originalPackageName);
        if (pkgEntry == null) return true;

        String prefixedDir = paths.PACKAGES + pkgEntry.prefixedName;
        String originalDir = paths.PACKAGES + originalPackageName;

        if (new File(originalDir).exists()) {
            PrismLoader.deleteDirRecursive(originalDir);
        }

        // Try rename, verify, fall back to copy+delete
        new File(prefixedDir).renameTo(new File(originalDir));
        boolean renameWorked = new File(originalDir).exists() && !new File(prefixedDir).exists();

        if (!renameWorked) {
            log.log("restoreOriginalPackage", "renameTo didn't work, falling back to copy+delete");
            if (new File(originalDir).exists()) PrismLoader.deleteDirRecursive(originalDir);
            if (!PrismLoader.copyDirRecursive(prefixedDir, originalDir)) {
                return false;
            }
            if (!PrismLoader.deleteDirRecursive(prefixedDir)) {
                PrismLoader.deleteDirRecursive(originalDir);
                return false;
            }
            // Final verification after copy+delete fallback too
            if (!new File(originalDir).exists() || new File(prefixedDir).exists()) {
                log.log("restoreOriginalPackage", "copy+delete fallback completed but filesystem state wrong");
                return false;
            }
        }

        // Update .packages entry
        JSONObject entry = index.byName.get(pkgEntry.prefixedName);
        if (entry != null) {
            try {
                entry.put("name", originalPackageName);
            } catch (org.json.JSONException e) {
                throw new RuntimeException("Failed to restore package name in index", e);
            }
            index.byName.put(originalPackageName, entry);
            index.byName.remove(pkgEntry.prefixedName);
        }

        prism.packages.remove(originalPackageName);
        prism.conflicts.remove(originalPackageName);

        log.log("restoreOriginalPackage", pkgEntry.prefixedName + " -> " + originalPackageName);
        return true;
    }

    // ==================================================================
    // DEFAULT PRIORITY
    // ==================================================================

    public int defaultPriority(PrismTracker prism, Map<String, ScannedPackage> scannedPack) {
        int highest = -1;
        for (String pkgName : scannedPack.keySet()) {
            PrismTracker.PackageEntry pe = prism.packages.get(pkgName);
            if (pe != null) {
                for (PrismTracker.PackRecord p : pe.packs) {
                    if (p.priority > highest) highest = p.priority;
                }
            }
            PrismTracker.GlobalJsonBucket gj = prism.globalJson.get(pkgName);
            if (gj != null) {
                for (PrismTracker.PackRecord p : gj.packs) {
                    if (p.priority > highest) highest = p.priority;
                }
            }
        }
        return highest + 1;
    }

    // ==================================================================
    // PREDICT APPLY (for validate/dry-run)
    // ==================================================================

    public static class PredictResult {
        public String relativePath;
        public String kind; // "merge", "solo", "already_owned", "conflict_win", "conflict_lose", "global_json_merge"
        public int addedCount;
        public String opponent;
        public int opponentPriority;
    }

    public List<PredictResult> predictApply(PrismTracker prism, String originalPackageName,
            List<ScannedFile> packFiles, String packId, int priority) {

        List<PredictResult> results = new ArrayList<PredictResult>();

        // Global JSON bucket
        if (PrismPaths.isGlobalJsonKey(originalPackageName)) {
            for (ScannedFile file : packFiles) {
                PredictResult r = new PredictResult();
                r.relativePath = file.relativePath;
                r.kind = "global_json_merge";
                r.addedCount = 0;
                if (file.relativePath.endsWith(".json")) {
                    String content = PrismLoader.readFileToString(file.absolutePath);
                    if (content != null) {
                        try {
                            JSONArray arr = new JSONArray(content);
                            r.addedCount = arr.length();
                        } catch (Exception e) {
                            // not an array
                        }
                    }
                }
                results.add(r);
            }
            return results;
        }

        PrismTracker.PackageEntry pkgEntry = prism.packages.get(originalPackageName);
        List<PrismTracker.PackRecord> packs = (pkgEntry != null) ? pkgEntry.packs : new ArrayList<PrismTracker.PackRecord>();
        Map<String, PrismTracker.Conflict> conflictsForPkg = prism.conflicts.get(originalPackageName);
        if (conflictsForPkg == null) conflictsForPkg = new HashMap<String, PrismTracker.Conflict>();

        for (ScannedFile file : packFiles) {
            String relPath = file.relativePath;
            PredictResult r = new PredictResult();
            r.relativePath = relPath;

            // Check JSON array
            boolean isMerge = false;
            int mergeCount = 0;
            if (relPath.endsWith(".json")) {
                String content = PrismLoader.readFileToString(file.absolutePath);
                if (content != null) {
                    try {
                        JSONArray arr = new JSONArray(content);
                        isMerge = true;
                        mergeCount = arr.length();
                    } catch (Exception e) {
                        // not an array
                    }
                }
            }

            if (isMerge) {
                r.kind = "merge";
                r.addedCount = mergeCount;
            } else {
                // Check if another pack owns this path
                String existingOwnerPackId = null;
                for (PrismTracker.PackRecord p : packs) {
                    if (!p.id.equals(packId)) {
                        for (String sf : p.soloFiles) {
                            if (sf.equals(relPath)) { existingOwnerPackId = p.id; break; }
                        }
                    }
                    if (existingOwnerPackId != null) break;
                }

                PrismTracker.Conflict existingConflict = conflictsForPkg.get(relPath);
                String ownerId = (existingConflict != null && existingConflict.owner != null)
                    ? existingConflict.owner : existingOwnerPackId;

                if (packId.equals(ownerId)) {
                    r.kind = "already_owned";
                } else if (ownerId != null) {
                    int ownerPr = -1;
                    for (PrismTracker.PackRecord p : packs) {
                        if (p.id.equals(ownerId)) ownerPr = p.priority;
                    }
                    r.kind = (priority > ownerPr) ? "conflict_win" : "conflict_lose";
                    r.opponent = ownerId;
                    r.opponentPriority = ownerPr;
                } else {
                    r.kind = "solo";
                }
            }

            results.add(r);
        }

        return results;
    }

    // ==================================================================
    // INSTALL PACK
    // ==================================================================

    public static class InstallResult {
        public boolean ok;
        public String err;
        public Map<String, Boolean> perPackage = new HashMap<String, Boolean>();
        public boolean indexWritten;
    }

    public InstallResult installPack(GameIndex index, Map<String, ScannedPackage> scannedPack,
                                      String packId, int priority) {
        InstallResult result = new InstallResult();

        if (index == null || index.cryptoMeta == null) {
            result.err = "index.cryptoMeta missing";
            return result;
        }

        PrismTracker prism = readPrismFile();

        if (priority == Integer.MIN_VALUE) {
            priority = defaultPriority(prism, scannedPack);
            log.log("installPack", "no priority given, defaulting to " + priority);
        }

        Set<String> touchedPackages = new HashSet<String>();
        Set<String> touchedGlobalJson = new HashSet<String>();
        boolean anyFailure = false;

        for (Map.Entry<String, ScannedPackage> e : scannedPack.entrySet()) {
            String pkgName = e.getKey();
            List<ScannedFile> files = e.getValue().files;

            if (PrismPaths.isGlobalJsonKey(pkgName)) {
                boolean ok = applyGlobalJson(prism, pkgName, files, packId, priority);
                if (ok) {
                    touchedGlobalJson.add(pkgName);
                    result.perPackage.put(pkgName, true);
                } else {
                    anyFailure = true;
                    result.perPackage.put(pkgName, false);
                }
            } else {
                boolean ok = applyPackToPackage(index, prism, pkgName, files, packId, priority);
                if (ok) {
                    touchedPackages.add(pkgName);
                    result.perPackage.put(pkgName, true);
                } else {
                    anyFailure = true;
                    result.perPackage.put(pkgName, false);
                }
            }
        }

        if (anyFailure) {
            result.err = "one or more packages failed to apply";
            return result;
        }

        if (touchedPackages.isEmpty() && touchedGlobalJson.isEmpty()) {
            result.err = "no packages were modified";
            return result;
        }

        // Rebuild checksums for touched real packages
        for (String pkgName : touchedPackages) {
            PrismTracker.PackageEntry pe = prism.packages.get(pkgName);
            String prefixedName = (pe != null) ? pe.prefixedName : pkgName;
            String gamePackageDir = paths.PACKAGES + prefixedName;
            JSONObject existingEntry = index.byName.get(prefixedName);

            JSONObject rebuilt = rebuildPackageEntry(prefixedName, gamePackageDir, existingEntry);
            if (existingEntry == null) {
                // New entry — add to list
                index.list.put(rebuilt);
                index.byName.put(prefixedName, rebuilt);
                log.log("installPack", "registered new .packages entry for " + prefixedName);
            }
        }

        // Write .packages if real packages were touched
        if (!touchedPackages.isEmpty()) {
            if (!writeIndex(index, false)) {
                result.err = "index write failed";
                return result;
            }
            result.indexWritten = true;
        }

        result.ok = true;
        return result;
    }

    // ==================================================================
    // UNINSTALL PACK
    // ==================================================================

    public InstallResult uninstallPack(GameIndex index, String packId) {
        InstallResult result = new InstallResult();

        if (index == null || index.cryptoMeta == null) {
            result.err = "index.cryptoMeta missing";
            return result;
        }

        PrismTracker prism = readPrismFile();

        // Find target packages
        Set<String> targetPackages = new HashSet<String>();
        for (Map.Entry<String, PrismTracker.PackageEntry> e : prism.packages.entrySet()) {
            for (PrismTracker.PackRecord p : e.getValue().packs) {
                if (p.id.equals(packId)) {
                    targetPackages.add(e.getKey());
                    break;
                }
            }
        }

        // Find target global JSON buckets
        Set<String> targetGlobalJson = new HashSet<String>();
        for (Map.Entry<String, PrismTracker.GlobalJsonBucket> e : prism.globalJson.entrySet()) {
            for (PrismTracker.PackRecord p : e.getValue().packs) {
                if (p.id.equals(packId)) {
                    targetGlobalJson.add(e.getKey());
                    break;
                }
            }
        }

        if (targetPackages.isEmpty() && targetGlobalJson.isEmpty()) {
            result.err = "Pack '" + packId + "' is not installed";
            return result;
        }

        // Snapshot .prism for rollback
        PrismTracker prismSnapshot = prism.deepCopy();

        // Snapshot directories for rollback
        Map<String, String> dirSnapshots = new HashMap<String, String>();
        for (String pkgName : targetPackages) {
            PrismTracker.PackageEntry pe = prism.packages.get(pkgName);
            String liveDir = paths.PACKAGES + pe.prefixedName;
            String backupDir = liveDir + "_uninstall_backup";
            PrismLoader.deleteDirRecursive(backupDir);
            PrismLoader.copyDirRecursive(liveDir, backupDir);
            dirSnapshots.put(pkgName, backupDir);
        }

        boolean anyFailure = false;
        String failureReason = null;

        Set<String> touchedPackages = new HashSet<String>();

        for (String pkgName : targetPackages) {
            boolean ok = removePackFromPackage(index, prism, pkgName, packId);
            if (!ok) {
                anyFailure = true;
                failureReason = "removing from " + pkgName;
                result.perPackage.put(pkgName, false);
            } else {
                touchedPackages.add(pkgName);
                result.perPackage.put(pkgName, true);
            }
        }

        for (String bucketKey : targetGlobalJson) {
            boolean ok = removeGlobalJson(prism, bucketKey, packId);
            if (!ok) {
                anyFailure = true;
                failureReason = "removing global JSON from " + bucketKey;
                result.perPackage.put(bucketKey, false);
            } else {
                result.perPackage.put(bucketKey, true);
            }
        }

        if (anyFailure) {
            // Rollback
            log.log("uninstallPack", "ROLLING BACK - " + failureReason);
            prism = prismSnapshot;
            for (Map.Entry<String, String> snap : dirSnapshots.entrySet()) {
                PrismTracker.PackageEntry pe = prism.packages.get(snap.getKey());
                if (pe != null) {
                    String liveDir = paths.PACKAGES + pe.prefixedName;
                    PrismLoader.deleteDirRecursive(liveDir);
                    PrismLoader.copyDirRecursive(snap.getValue(), liveDir);
                }
                PrismLoader.deleteDirRecursive(snap.getValue());
            }
            writePrismFile(prism);
            result.err = "uninstall failed - mod pack restored";
            return result;
        }

        // Rebuild checksums and write .packages
        if (!touchedPackages.isEmpty()) {
            for (String pkgName : touchedPackages) {
                PrismTracker.PackageEntry pe = prism.packages.get(pkgName);
                String currentName = (pe != null) ? pe.prefixedName : pkgName;
                String gamePackageDir = paths.PACKAGES + currentName;
                JSONObject existingEntry = index.byName.get(currentName);
                if (existingEntry != null) {
                    rebuildPackageEntry(currentName, gamePackageDir, existingEntry);
                }
            }

            if (!writeIndex(index, true)) {
                // Rollback
                log.log("uninstallPack", "ROLLING BACK - index write failed");
                prism = prismSnapshot;
                for (Map.Entry<String, String> snap : dirSnapshots.entrySet()) {
                    PrismTracker.PackageEntry pe = prism.packages.get(snap.getKey());
                    if (pe != null) {
                        String liveDir = paths.PACKAGES + pe.prefixedName;
                        PrismLoader.deleteDirRecursive(liveDir);
                        PrismLoader.copyDirRecursive(snap.getValue(), liveDir);
                    }
                    PrismLoader.deleteDirRecursive(snap.getValue());
                }
                writePrismFile(prism);
                result.err = "index write failed - mod pack restored";
                return result;
            }
            result.indexWritten = true;
        }

        writePrismFile(prism);

        // Clean up snapshots
        for (String backupDir : dirSnapshots.values()) {
            PrismLoader.deleteDirRecursive(backupDir);
        }

        result.ok = true;
        return result;
    }

    // ==================================================================
    // CHANGE ORDER
    // ==================================================================

    public InstallResult changeOrder(GameIndex index, String packId, int newPriority) {
        InstallResult result = new InstallResult();

        if (index == null || index.cryptoMeta == null) {
            result.err = "index.cryptoMeta missing";
            return result;
        }

        PrismTracker prism = readPrismFile();

        // Find touched packages
        Set<String> touchedPackages = new HashSet<String>();
        for (Map.Entry<String, PrismTracker.PackageEntry> e : prism.packages.entrySet()) {
            for (PrismTracker.PackRecord p : e.getValue().packs) {
                if (p.id.equals(packId)) {
                    touchedPackages.add(e.getKey());
                    break;
                }
            }
        }

        Set<String> touchedGlobalJson = new HashSet<String>();
        for (Map.Entry<String, PrismTracker.GlobalJsonBucket> e : prism.globalJson.entrySet()) {
            for (PrismTracker.PackRecord p : e.getValue().packs) {
                if (p.id.equals(packId)) {
                    touchedGlobalJson.add(e.getKey());
                    break;
                }
            }
        }

        if (touchedPackages.isEmpty() && touchedGlobalJson.isEmpty()) {
            result.err = "Pack '" + packId + "' is not installed";
            return result;
        }

        // Snapshot for rollback
        PrismTracker prismSnapshot = prism.deepCopy();
        Map<String, String> dirSnapshots = new HashMap<String, String>();
        for (String pkgName : touchedPackages) {
            PrismTracker.PackageEntry pe = prism.packages.get(pkgName);
            String liveDir = paths.PACKAGES + pe.prefixedName;
            String backupDir = liveDir + "_reorder_backup";
            PrismLoader.deleteDirRecursive(backupDir);
            PrismLoader.copyDirRecursive(liveDir, backupDir);
            dirSnapshots.put(pkgName, backupDir);
        }

        // Update priority everywhere
        for (String pkgName : touchedPackages) {
            PrismTracker.PackageEntry pe = prism.packages.get(pkgName);
            for (PrismTracker.PackRecord p : pe.packs) {
                if (p.id.equals(packId)) p.priority = newPriority;
            }
        }
        for (String bucketKey : touchedGlobalJson) {
            PrismTracker.GlobalJsonBucket bucket = prism.globalJson.get(bucketKey);
            if (bucket != null) {
                for (PrismTracker.PackRecord p : bucket.packs) {
                    if (p.id.equals(packId)) p.priority = newPriority;
                }
            }
        }

        // Reconcile conflicts for touched packages
        Set<String> changedPackages = new HashSet<String>();
        for (String pkgName : touchedPackages) {
            boolean[] anyChange = new boolean[1];
            reconcilePackageConflicts(prism, pkgName, packId, anyChange);
            if (anyChange[0]) changedPackages.add(pkgName);
        }

        // Rebuild checksums only for changed packages
        // skipSizeCheck=true: a reorder never changes which files exist
        // (filelist length is identical), only their content/owner,
        // so the "suspiciously smaller" floor check doesn't apply.
        if (!changedPackages.isEmpty()) {
            for (String pkgName : changedPackages) {
                PrismTracker.PackageEntry pe = prism.packages.get(pkgName);
                String currentName = (pe != null) ? pe.prefixedName : pkgName;
                String gamePackageDir = paths.PACKAGES + currentName;
                JSONObject existingEntry = index.byName.get(currentName);
                if (existingEntry != null) {
                    rebuildPackageEntry(currentName, gamePackageDir, existingEntry);
                }
            }
            if (!writeIndex(index, true)) {
                // Rollback
                prism = prismSnapshot;
                for (Map.Entry<String, String> snap : dirSnapshots.entrySet()) {
                    PrismTracker.PackageEntry pe = prism.packages.get(snap.getKey());
                    if (pe != null) {
                        String liveDir = paths.PACKAGES + pe.prefixedName;
                        PrismLoader.deleteDirRecursive(liveDir);
                        PrismLoader.copyDirRecursive(snap.getValue(), liveDir);
                    }
                    PrismLoader.deleteDirRecursive(snap.getValue());
                }
                writePrismFile(prism);
                result.err = "index write failed - reorder rolled back";
                return result;
            }
            result.indexWritten = true;
        }

        writePrismFile(prism);

        for (String backupDir : dirSnapshots.values()) {
            PrismLoader.deleteDirRecursive(backupDir);
        }

        // Populate perPackage so the API layer can count changed packages
        for (String pkgName : touchedPackages) {
            result.perPackage.put(pkgName, changedPackages.contains(pkgName));
        }

        result.ok = true;
        return result;
    }

    /**
     * Re-resolves conflicts after a priority change.
     */
    private boolean reconcilePackageConflicts(PrismTracker prism, String originalPackageName,
                                               String changedPackId, boolean[] anyChange) {
        PrismTracker.PackageEntry pkgEntry = prism.packages.get(originalPackageName);
        if (pkgEntry == null) return true;

        Map<String, PrismTracker.Conflict> conflictsForPkg = prism.conflicts.get(originalPackageName);
        if (conflictsForPkg == null) return true;

        String gamePackageDir = paths.PACKAGES + pkgEntry.prefixedName;
        anyChange[0] = false;

        for (String relPath : new ArrayList<String>(conflictsForPkg.keySet())) {
            PrismTracker.Conflict conflict = conflictsForPkg.get(relPath);
            if (conflict == null) continue;

            boolean involves = changedPackId.equals(conflict.owner);
            if (!involves) {
                for (PrismTracker.Contender c : conflict.contenders) {
                    if (c.id.equals(changedPackId)) { involves = true; break; }
                }
            }
            if (!involves) continue;

            // Gather candidates with fresh priority
            List<PrismTracker.Contender> candidates = new ArrayList<PrismTracker.Contender>();
            if (conflict.owner != null) {
                int pr = getPriority(pkgEntry.packs, conflict.owner);
                if (pr >= 0) {
                    PrismTracker.Contender c = new PrismTracker.Contender();
                    c.id = conflict.owner;
                    c.priority = pr;
                    candidates.add(c);
                }
            }
            for (PrismTracker.Contender c : conflict.contenders) {
                int pr = getPriority(pkgEntry.packs, c.id);
                if (pr >= 0) c.priority = pr;
                candidates.add(c);
            }

            if (candidates.isEmpty()) continue;

            // Find best (highest priority, ties keep current owner)
            PrismTracker.Contender best = candidates.get(0);
            for (int i = 1; i < candidates.size(); i++) {
                if (candidates.get(i).priority > best.priority) {
                    best = candidates.get(i);
                }
            }

            if (!best.id.equals(conflict.owner)) {
                String destPath = gamePackageDir + "/" + relPath;
                String oldOwnerId = conflict.owner;
                int oldOwnerPr = getPriority(pkgEntry.packs, oldOwnerId);

                // Stash outgoing owner
                String oldOwnerStashPath = paths.PACKAGES + PrismPaths.PRISM_STASH_DIR
                    + "/" + oldOwnerId + "/" + originalPackageName + "/" + relPath;
                if (!PrismLoader.copyFile(destPath, oldOwnerStashPath)) {
                    log.log("reconcilePackageConflicts", "failed to stash outgoing owner " + oldOwnerId + " for " + relPath);
                    return false;
                }

                // Promote best from stash
                PrismTracker.Contender bestContender = null;
                for (PrismTracker.Contender c : conflict.contenders) {
                    if (c.id.equals(best.id)) { bestContender = c; break; }
                }
                if (bestContender != null) {
                    if (!PrismLoader.copyFile(bestContender.stashPath, destPath)) {
                        log.log("reconcilePackageConflicts", "failed to promote " + best.id + " for " + relPath);
                        return false;
                    }
                    new File(bestContender.stashPath).delete();
                }

                // Rebuild contenders list
                List<PrismTracker.Contender> newContenders = new ArrayList<PrismTracker.Contender>();
                for (PrismTracker.Contender c : conflict.contenders) {
                    if (!c.id.equals(best.id)) newContenders.add(c);
                }
                PrismTracker.Contender oldOwnerCont = new PrismTracker.Contender();
                oldOwnerCont.id = oldOwnerId;
                oldOwnerCont.priority = (oldOwnerPr >= 0) ? oldOwnerPr : 0;
                oldOwnerCont.stashPath = oldOwnerStashPath;
                newContenders.add(oldOwnerCont);

                conflict.contenders = newContenders;
                conflict.owner = best.id;
                anyChange[0] = true;

                log.log("reconcilePackageConflicts", originalPackageName + "/" + relPath
                    + " owner changed " + oldOwnerId + " -> " + best.id);
            }
        }

        return true;
    }

    private int getPriority(List<PrismTracker.PackRecord> packs, String packId) {
        for (PrismTracker.PackRecord p : packs) {
            if (p.id.equals(packId)) return p.priority;
        }
        return -1;
    }
}
