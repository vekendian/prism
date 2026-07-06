package org.vekendian.voidprism;

import org.json.JSONArray;
import org.json.JSONObject;
import org.vekendian.Crypto;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Port of loader.lua — reads the game's encrypted .packages index,
 * reads mod pack manifests, scans packs, and extracts zips.
 */
public class PrismLoader {

    private final PrismPaths paths;
    private final PrismLog log;

    private static final Set<String> RESERVED_ROOT_NAMES = new HashSet<String>();
    static {
        RESERVED_ROOT_NAMES.add("packages");
        RESERVED_ROOT_NAMES.add("package");
        RESERVED_ROOT_NAMES.add("manifest.json");
        RESERVED_ROOT_NAMES.add("README.md");
        RESERVED_ROOT_NAMES.add("CHANGELOG.md");
    }

    public PrismLoader(PrismPaths paths, PrismLog log) {
        this.paths = paths;
        this.log = log;
    }

    // ==================================================================
    // FILE HELPERS
    // ==================================================================

    public static boolean fileExists(String path) {
        File f = new File(path);
        return f.exists() && f.isFile();
    }

    public static long fileSize(String path) {
        File f = new File(path);
        if (!f.exists() || !f.isFile()) return -1;
        return f.length();
    }

    public static String readFileToString(String path) {
        try {
            File f = new File(path);
            byte[] data = new byte[(int) f.length()];
            FileInputStream fis = new FileInputStream(f);
            fis.read(data);
            fis.close();
            return new String(data, "UTF-8");
        } catch (Exception e) {
            return null;
        }
    }

    public static boolean writeFileString(String path, String content) {
        try {
            File f = new File(path);
            File parent = f.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();
            FileOutputStream fos = new FileOutputStream(f);
            fos.write(content.getBytes("UTF-8"));
            fos.close();
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    public static boolean copyFile(String srcPath, String destPath) {
        try {
            File destFile = new File(destPath);
            File parent = destFile.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();

            FileInputStream fis = new FileInputStream(srcPath);
            FileOutputStream fos = new FileOutputStream(destPath);
            byte[] buffer = new byte[8192];
            int bytesRead;
            while ((bytesRead = fis.read(buffer)) != -1) {
                fos.write(buffer, 0, bytesRead);
            }
            fis.close();
            fos.flush();
            fos.close();
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    public static boolean copyDirRecursive(String srcDir, String destDir) {
        File src = new File(srcDir);
        if (!src.exists()) return true;
        if (!src.isDirectory()) return copyFile(srcDir, destDir);

        File destFile = new File(destDir);
        if (!destFile.exists()) destFile.mkdirs();

        File[] entries = src.listFiles();
        if (entries == null) return true;

        for (File e : entries) {
            String childSrc = e.getAbsolutePath();
            String childDest = destDir + "/" + e.getName();
            if (e.isDirectory()) {
                if (!copyDirRecursive(childSrc, childDest)) return false;
            } else {
                if (!copyFile(childSrc, childDest)) return false;
            }
        }
        return true;
    }

    public static boolean deleteDirRecursive(String path) {
        File f = new File(path);
        if (!f.exists()) return true;
        if (f.isDirectory()) {
            File[] entries = f.listFiles();
            if (entries != null) {
                for (File child : entries) {
                    if (!deleteDirRecursive(child.getAbsolutePath())) return false;
                }
            }
        }
        boolean deleted = f.delete();
        // belt-and-suspenders: verify it's actually gone
        return !new File(path).exists();
    }

    private void pruneEmptyParents(String baseDir, String relPath) {
        int lastSlash = relPath.lastIndexOf('/');
        String dirPart = (lastSlash > 0) ? relPath.substring(0, lastSlash) : null;
        while (dirPart != null && dirPart.length() > 0) {
            String absDir = baseDir + "/" + dirPart;
            File d = new File(absDir);
            if (!d.exists() || !d.isDirectory()) break;
            File[] entries = d.listFiles();
            if (entries != null && entries.length > 0) break;
            d.delete();
            log.log("pruneEmptyParents: removed empty dir " + dirPart);
            lastSlash = dirPart.lastIndexOf('/');
            dirPart = (lastSlash > 0) ? dirPart.substring(0, lastSlash) : null;
        }
    }

    // ==================================================================
    // READ INDEX (.packages decrypt + parse)
    // ==================================================================

    /**
     * Reads and decrypts the game's .packages index.
     * Handles the known CBC first-block corruption by finding "list_updated"
     * and rebuilding the JSON from there.
     *
     * @return GameIndex or null on failure (err array gets [0]=message)
     */
    public GameIndex readIndex() {
        String tag = "readIndex";
        log.log(tag, "start, path=" + paths.INDEX);

        if (!fileExists(paths.INDEX)) {
            log.log(tag, "index file not found");
            return null;
        }
        if (fileSize(paths.INDEX) <= 0) {
            log.log(tag, "index file is empty");
            return null;
        }

        String decryptedPath = paths.PACKAGES + ".packages_decrypted";

        java.util.HashMap<String, Object> meta = null;
        try {
            meta = Crypto.decrypt(paths.INDEX, decryptedPath);
        } catch (Exception e) {
            log.log(tag, "decrypt exception: " + e.getMessage());
            return null;
        }
        if (meta == null) {
            log.log(tag, "decrypt failed (returned null)");
            return null;
        }
        log.log(tag, "decrypted ok");

        String decrypted = readFileToString(decryptedPath);
        new File(decryptedPath).delete();

        if (decrypted == null) {
            log.log(tag, "cannot read decrypted file");
            return null;
        }

        log.log(tag, "read " + decrypted.length() + " chars, prefix="
            + decrypted.substring(0, Math.min(40, decrypted.length())));

        // Known issue: Crypto.decrypt garbles the first plaintext block
        // (~16 bytes) due to an IV/offset bug. Find "list_updated" and
        // rebuild a valid JSON object from there.
        int cleanStart = decrypted.indexOf("\"list_updated\"");
        if (cleanStart < 0) {
            log.log(tag, "could not locate clean JSON start");
            return null;
        }
        if (cleanStart > 0) {
            log.log(tag, "discarding corrupted header (" + (cleanStart - 1) + " bytes)");
            decrypted = "{ " + decrypted.substring(cleanStart);
        }

        JSONObject decoded;
        try {
            decoded = new JSONObject(decrypted);
        } catch (Exception e) {
            log.log(tag, "json decode failed: " + e.getMessage());
            return null;
        }

        JSONArray pkgList = decoded.optJSONArray("packages");
        if (pkgList == null) {
            log.log(tag, "unexpected .packages shape, no 'packages' array");
            return null;
        }

        log.log(tag, "found " + pkgList.length() + " package entries");

        GameIndex index = new GameIndex();
        index.list = pkgList;
        index.byName = new HashMap<String, JSONObject>();
        index.raw = decoded;
        index.lastAssetUpdated = decoded.optLong("last_asset_updated", 0);
        index.listUpdated = decoded.optLong("list_updated", 0);
        index.originalSize = decrypted.length();
        index.cryptoMeta = meta;
        index.buildByNameMap();

        log.log(tag, "done, indexed " + pkgList.length() + " entries");
        return index;
    }

    // ==================================================================
    // READ MANIFEST
    // ==================================================================

    /**
     * Reads and parses a mod pack's manifest.json.
     * @return JSONObject or null on failure
     */
    public JSONObject readManifest(String packPath) {
        String manifestPath = packPath + "/manifest.json";
        String content = readFileToString(manifestPath);
        if (content == null) {
            return null;
        }
        try {
            JSONObject manifest = new JSONObject(content);
            if (!manifest.has("id")) return null;
            return manifest;
        } catch (Exception e) {
            return null;
        }
    }

    // ==================================================================
    // SCAN PACK
    // ==================================================================

    /**
     * Recursively lists all files under a directory.
     * @return flat list of ScannedFile entries
     */
    private List<ScannedFile> listFilesRecursive(String dirPath, String basePath) {
        List<ScannedFile> files = new ArrayList<ScannedFile>();
        File dir = new File(dirPath);
        if (!dir.exists() || !dir.isDirectory()) return files;

        File[] entries = dir.listFiles();
        if (entries == null) return files;

        for (File entry : entries) {
            if (entry.isDirectory()) {
                files.addAll(listFilesRecursive(entry.getAbsolutePath(), basePath));
            } else {
                String absPath = entry.getAbsolutePath();
                // relative path = absPath minus basePath prefix minus leading slash
                String relPath = absPath.substring(basePath.length());
                if (relPath.startsWith("/")) relPath = relPath.substring(1);
                files.add(new ScannedFile(absPath, relPath));
            }
        }
        return files;
    }

    /**
     * Resolves flat/package/ files against the game index.
     * Routes global JSON files, matches to existing packages, or buckets
     * into a fallback package.
     */
    private static class ResolveResult {
        int matched;
        int fellBack;
        int globalJson;
        boolean copyFailed;
    }

    private ResolveResult resolveFlatFiles(List<ScannedFile> files,
                                           Map<String, String> pathToPackage,
                                           String fallbackName,
                                           String fallbackGameDir,
                                           boolean dryRun,
                                           Map<String, ScannedPackage> packages) {
        ResolveResult result = new ResolveResult();

        for (ScannedFile file : files) {
            String relPath = file.relativePath;

            // 1. Global JSON routing
            String globalKey = null;
            for (int i = 0; i < PrismPaths.GLOBAL_JSON_ROUTES.length; i++) {
                String prefix = PrismPaths.GLOBAL_JSON_ROUTES[i][0];
                if (relPath.startsWith(prefix)) {
                    globalKey = PrismPaths.GLOBAL_JSON_ROUTES[i][1];
                    break;
                }
            }

            if (globalKey != null) {
                result.globalJson++;
                if (!packages.containsKey(globalKey)) {
                    packages.put(globalKey, new ScannedPackage());
                }
                packages.get(globalKey).files.add(file);
                continue;
            }

            // 2. Match against real package filelists
            String matchedPackage = pathToPackage.get(relPath);
            if (matchedPackage != null) {
                result.matched++;
                if (!packages.containsKey(matchedPackage)) {
                    packages.put(matchedPackage, new ScannedPackage());
                }
                packages.get(matchedPackage).files.add(file);
            } else {
                // 3. Fallback: new package bucket
                result.fellBack++;
                if (!dryRun) {
                    String destAbsPath = fallbackGameDir + "/" + relPath;
                    if (!copyFile(file.absolutePath, destAbsPath)) {
                        log.log("scanPack", "FAILED to materialize fallback file " + relPath);
                        result.copyFailed = true;
                        continue;
                    }
                }
                if (!packages.containsKey(fallbackName)) {
                    packages.put(fallbackName, new ScannedPackage());
                }
                packages.get(fallbackName).files.add(file);
            }
        }

        return result;
    }

    /**
     * Scans a mod pack and reports which game packages it touches.
     * Supports three layouts: packages/, package/, and flat root.
     *
     * @param packPath path to the pack root (containing manifest.json)
     * @param index    result of readIndex() (read-only here)
     * @param packId   installing pack's manifest id (for fallback bucket name)
     * @param dryRun   when true, skips placeholder materialization
     * @return map of packageName -> ScannedPackage, or null on error
     */
    public Map<String, ScannedPackage> scanPack(String packPath, GameIndex index,
                                                 String packId, boolean dryRun) {
        log.log("scanPack", "start, packPath=" + packPath + ", dryRun=" + dryRun);

        Map<String, ScannedPackage> packages = new HashMap<String, ScannedPackage>();
        boolean sawAnyDir = false;
        boolean anyCopyFailed = false;

        // 1. Real-structure: packages/<realPackageName>/<realPath>
        File packagesDir = new File(packPath + "/packages");
        if (packagesDir.exists() && packagesDir.isDirectory()) {
            File[] entries = packagesDir.listFiles();
            if (entries != null) {
                log.log("scanPack", "found " + entries.length + " entries in packages/");
                for (File entry : entries) {
                    if (entry.isDirectory()) {
                        sawAnyDir = true;
                        String packageName = entry.getName();
                        log.log("scanPack", "found package dir " + packageName);

                        if (!packages.containsKey(packageName)) {
                            packages.put(packageName, new ScannedPackage());
                        }
                        List<ScannedFile> found = listFilesRecursive(entry.getAbsolutePath(), entry.getAbsolutePath());
                        packages.get(packageName).files.addAll(found);
                        log.log("scanPack", packageName + " -> " + packages.get(packageName).files.size() + " files");
                    }
                }
            }
        } else {
            log.log("scanPack", "no packages/ dir found");
        }

        // Prepare resolution context for stages 2 and 3
        Map<String, String> pathToPackage = null;
        String fallbackName = null;
        String fallbackGameDir = null;

        if (index != null) {
            pathToPackage = index.buildPathToPackageMap();
            fallbackName = ((packId != null) ? packId : "unknown") + ".zip";
            fallbackGameDir = paths.PACKAGES + fallbackName;
        }

        // 2. package/ (singular): primary documented layout
        File packageDir = new File(packPath + "/package");
        if (packageDir.exists() && packageDir.isDirectory()) {
            sawAnyDir = true;
            log.log("scanPack", "found package/ dir, scanning with base=" + packageDir.getAbsolutePath());
            List<ScannedFile> pkgFiles = listFilesRecursive(packageDir.getAbsolutePath(), packageDir.getAbsolutePath());

            if (pathToPackage != null) {
                ResolveResult rr = resolveFlatFiles(pkgFiles, pathToPackage, fallbackName, fallbackGameDir, dryRun, packages);
                if (rr.copyFailed) anyCopyFailed = true;
                log.log("scanPack", "package/ scan done - " + pkgFiles.size() + " files, "
                    + rr.matched + " matched, " + rr.fellBack + " fell back, " + rr.globalJson + " global JSON");
            }
        }

        // 3. Flat: files directly at pack root
        File rootDir = new File(packPath);
        File[] rootEntries = (rootDir.exists() && rootDir.isDirectory()) ? rootDir.listFiles() : null;

        if (rootEntries != null && pathToPackage != null) {
            int flatDirs = 0;
            int flatFiles = 0;

            for (File entry : rootEntries) {
                String name = entry.getName();
                if (RESERVED_ROOT_NAMES.contains(name) || name.startsWith(".")) continue;

                if (entry.isDirectory()) {
                    sawAnyDir = true;
                    flatDirs++;
                    List<ScannedFile> found = listFilesRecursive(entry.getAbsolutePath(), packPath);
                    flatFiles += found.size();
                    ResolveResult rr2 = resolveFlatFiles(found, pathToPackage, fallbackName, fallbackGameDir, dryRun, packages);
                    if (rr2.copyFailed) anyCopyFailed = true;
                }
            }
            if (flatDirs > 0) {
                log.log("scanPack", "flat scan done - " + flatDirs + " dirs, " + flatFiles + " files");
            }
        }

        if (anyCopyFailed) {
            log.log("scanPack", "failed to materialize one or more fallback files");
            return null;
        }

        if (!sawAnyDir && packages.isEmpty()) {
            log.log("scanPack", "no content found in any layout");
            return null;
        }

        int count = packages.size();
        log.log("scanPack", "done, " + count + " package(s) total");
        return packages;
    }

    // ==================================================================
    // EXTRACT ZIP
    // ==================================================================

    /**
     * Extracts a .zip archive to destDir.
     */
    public static boolean extractZip(String zipPath, String destDir) {
        try {
            File destFile = new File(destDir);
            if (!destFile.exists()) destFile.mkdirs();

            FileInputStream fis = new FileInputStream(zipPath);
            ZipInputStream zis = new ZipInputStream(fis);
            byte[] buffer = new byte[8192];
            ZipEntry entry;

            while ((entry = zis.getNextEntry()) != null) {
                String entryName = entry.getName();
                if (entryName.endsWith("/")) {
                    zis.closeEntry();
                    continue;
                }

                String outPath = destDir + "/" + entryName;
                File outFile = new File(outPath);
                File parent = outFile.getParentFile();
                if (parent != null && !parent.exists()) parent.mkdirs();

                FileOutputStream fos = new FileOutputStream(outFile);
                int bytesRead;
                while ((bytesRead = zis.read(buffer)) != -1) {
                    fos.write(buffer, 0, bytesRead);
                }
                fos.flush();
                fos.close();
                zis.closeEntry();
            }

            zis.close();
            fis.close();
            return true;
        } catch (Exception e) {
            return false;
        }
    }
}
