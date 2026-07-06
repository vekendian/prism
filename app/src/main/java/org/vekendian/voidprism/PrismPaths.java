package org.vekendian.voidprism;

/**
 * Holds all filesystem paths the Prism engine works with.
 * Set once at init time by PrismEngine.
 */
public class PrismPaths {
    public String CONTENT;
    public String PACKAGES;
    public String INDEX;
    public String JSON;
    public String EVENTS;
    public String SEASONS;
    public String SHOP;
    public String LOG;

    public static final String PRISM_PREFIX = "void-prism_";
    public static final String PRISM_FILE_NAME = ".prism";
    public static final String PRISM_STASH_DIR = ".prism_stash";

    // Global JSON routing: files under these prefixes don't belong to any
    // single game package — they live under the game's shared json root.
    public static final String[][] GLOBAL_JSON_ROUTES = {
        { "json/events/", "__json_events__", "EVENTS" },
        { "json/seasons/", "__json_seasons__", "SEASONS" },
        { "json/shop/", "__json_shop__", "SHOP" },
    };

    /** Returns true if the key is a global JSON pseudo-package bucket. */
    public static boolean isGlobalJsonKey(String key) {
        for (int i = 0; i < GLOBAL_JSON_ROUTES.length; i++) {
            if (GLOBAL_JSON_ROUTES[i][1].equals(key)) return true;
        }
        return false;
    }

    /** Returns the target directory path for a global JSON bucket key. */
    public String getGlobalJsonTargetDir(String bucketKey) {
        for (int i = 0; i < GLOBAL_JSON_ROUTES.length; i++) {
            if (GLOBAL_JSON_ROUTES[i][1].equals(bucketKey)) {
                String pathsKey = GLOBAL_JSON_ROUTES[i][2];
                if ("EVENTS".equals(pathsKey)) return EVENTS;
                if ("SEASONS".equals(pathsKey)) return SEASONS;
                if ("SHOP".equals(pathsKey)) return SHOP;
            }
        }
        return null;
    }

    /** Returns the strip prefix for a global JSON bucket key. */
    public static String getGlobalJsonStripPrefix(String bucketKey) {
        for (int i = 0; i < GLOBAL_JSON_ROUTES.length; i++) {
            if (GLOBAL_JSON_ROUTES[i][1].equals(bucketKey)) {
                return GLOBAL_JSON_ROUTES[i][0];
            }
        }
        return null;
    }

    /** Applies the void-prism_ prefix to a package name (idempotent). */
    public static String prefixedName(String packageName) {
        if (packageName.startsWith(PRISM_PREFIX)) return packageName;
        return PRISM_PREFIX + packageName;
    }

    /** Strips the void-prism_ prefix if present (idempotent). */
    public static String originalName(String packageName) {
        if (packageName.startsWith(PRISM_PREFIX)) {
            return packageName.substring(PRISM_PREFIX.length());
        }
        return packageName;
    }
}
