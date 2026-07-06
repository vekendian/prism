package org.vekendian.voidprism;

import android.content.Context;

import java.util.ArrayList;
import java.util.List;

/**
 * Main entry point for the Prism engine.
 * Replaces LuaEngine.java — initializes all paths and wires up
 * PrismLoader, PrismBuilder, and PrismApi.
 *
 * Usage:
 *   PrismEngine engine = new PrismEngine(context);
 *   engine.init(contentPath, logPath);
 *   ApiResult result = engine.install(packPath);
 */
public class PrismEngine {

    private final Context context;
    private PrismPaths paths;
    private PrismLog logger;
    private PrismLoader loader;
    private PrismBuilder builder;
    private PrismApi api;

    private boolean initialized = false;

    public PrismEngine(Context context) {
        this.context = context;
    }

    /**
     * Initializes the engine with the given content_cache path.
     * All paths are derived from this single root.
     */
    public void init(String contentPath, String logPath) {
        paths = new PrismPaths();
        paths.CONTENT = contentPath;
        paths.PACKAGES = contentPath + "packages/";
        paths.INDEX = paths.PACKAGES + ".packages";
        paths.JSON = contentPath + "json/";
        paths.EVENTS = paths.JSON + "events/";
        paths.SEASONS = paths.JSON + "seasons/";
        paths.SHOP = paths.JSON + "shop/";
        paths.LOG = logPath;

        logger = new PrismLog(logPath);
        logger.log("=== Void Prism engine initializing ===");
        logger.log("PrismEngine", "content=" + contentPath);

        loader = new PrismLoader(paths, logger);
        builder = new PrismBuilder(paths, logger, loader);
        api = new PrismApi(paths, logger, loader, builder);

        initialized = true;
        logger.log("=== Void Prism engine ready ===");
    }

    public boolean isInitialized() {
        return initialized;
    }

    // ==================================================================
    // API SURFACE (delegates to PrismApi)
    // ==================================================================

    public PrismApi.ApiResult install(String packPath) {
        return api.install(packPath, Integer.MIN_VALUE);
    }

    public PrismApi.ApiResult uninstall(String packId) {
        return api.uninstall(packId);
    }

    public PrismApi.ApiResult status() {
        return api.status();
    }

    public PrismApi.ApiResult validate(String packPath) {
        return api.validate(packPath, Integer.MIN_VALUE);
    }

    public PrismApi.ApiResult changeOrder(String packId, int newPriority) {
        return api.changeOrder(packId, newPriority);
    }

    // ==================================================================
    // PACK LIST (for UI)
    // ==================================================================

    public static class PackInfo {
        public String id;
        public int priority;
        public int packageCount;
    }

    public List<PackInfo> getInstalledPacks() {
        List<PackInfo> result = new ArrayList<PackInfo>();
        if (!initialized) return result;

        PrismApi.ApiResult statusResult = api.status();
        if (!statusResult.ok || statusResult.packs == null) return result;

        for (PrismApi.StatusPack sp : statusResult.packs) {
            PackInfo pi = new PackInfo();
            pi.id = sp.id;
            pi.priority = sp.priority;
            pi.packageCount = sp.packageCount;
            result.add(pi);
        }
        return result;
    }

    // ==================================================================
    // STATUS FORMATTING (for UI display)
    // ==================================================================

    public static String formatStatus(PrismApi.ApiResult result) {
        if (!result.ok) return "Status error: " + (result.err != null ? result.err : "unknown");
        if (result.packs == null || result.packs.isEmpty()) return "No Prism mod packs installed.";

        StringBuilder sb = new StringBuilder();
        sb.append("Installed packs (").append(result.packs.size()).append(")");
        sb.append(", conflicts: ").append(result.conflictCount).append("\n\n");
        for (PrismApi.StatusPack p : result.packs) {
            sb.append(p.id).append("  [priority ").append(p.priority).append("]\n");
            sb.append("  packages: ");
            for (int i = 0; i < p.packages.size(); i++) {
                if (i > 0) sb.append(", ");
                sb.append(p.packages.get(i));
            }
            sb.append("\n");
        }
        return sb.toString().trim();
    }

    public static String formatInstall(PrismApi.ApiResult r) {
        if (!r.ok) return "Install failed:\n" + (r.err != null ? r.err : "unknown");
        return "Successfully installed:\n" + r.packName + " (" + r.packId + ")\n\n"
            + r.packageCount + " package(s), " + r.totalFiles + " file(s)";
    }

    public static String formatUninstall(PrismApi.ApiResult r) {
        if (!r.ok) return "Uninstall failed:\n" + (r.err != null ? r.err : "unknown");
        return "Successfully uninstalled.";
    }

    public static String formatValidate(PrismApi.ApiResult r) {
        if (!r.ok) return "Validate failed:\n" + (r.err != null ? r.err : "unknown");
        StringBuilder sb = new StringBuilder();
        sb.append(r.packName).append(" (").append(r.packId).append(")\n");
        sb.append("Priority previewed at: ").append(r.priorityUsed).append("\n");
        if (r.alreadyInstalled) sb.append("** ALREADY INSTALLED **\n");
        sb.append("\n");
        sb.append(r.packageCount).append(" package(s), ").append(r.totalFiles).append(" file(s)\n");
        sb.append("  solo (no conflict): ").append(r.soloCount).append("\n");
        sb.append("  merge (JSON append): ").append(r.mergeCount).append("\n");
        sb.append("  already owned by this pack: ").append(r.alreadyOwnedCount).append("\n");
        sb.append("  would WIN a conflict: ").append(r.conflictWinCount).append("\n");
        sb.append("  would LOSE a conflict: ").append(r.conflictLoseCount).append("\n");
        sb.append("  global JSON (events/seasons/shop): ").append(r.globalJsonMergeCount);
        return sb.toString();
    }

    public static String formatChangeOrder(PrismApi.ApiResult r) {
        if (!r.ok) return "Change order failed:\n" + (r.err != null ? r.err : "unknown");
        return "Priority updated.\n" + r.changedPackageCount + " package(s) had file ownership change.";
    }
}
