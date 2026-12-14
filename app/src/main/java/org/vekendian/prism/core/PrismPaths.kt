package org.vekendian.prism.core

/**
 * Every path the Prism engine touches, derived from one content root
 * (the game's `files/content_cache/` directory).
 */
class PrismPaths(contentRoot: String) {

    val CONTENT: String = if (contentRoot.endsWith("/")) contentRoot else "$contentRoot/"
    val PACKAGES: String = CONTENT + "packages/"
    val INDEX: String = PACKAGES + ".packages"
    val JSON: String = CONTENT + "json/"
    val EVENTS: String = JSON + "events/"
    val SEASONS: String = JSON + "seasons/"
    val SHOP: String = JSON + "shop/"
    val LOG: String = CONTENT + "prism.log"

    /** Pack files under these prefixes live in the game's shared json dirs. */
    data class GlobalJsonRoute(val prefix: String, val bucket: String, val target: String)

    fun globalJsonTargetDir(bucket: String): String? = when (bucket) {
        BUCKET_EVENTS -> EVENTS
        BUCKET_SEASONS -> SEASONS
        BUCKET_SHOP -> SHOP
        else -> null
    }

    companion object {
        const val PRISM_PREFIX = "prism_"
        const val PRISM_FILE_NAME = ".prism"
        const val PRISM_STASH_DIR = ".prism_stash"

        const val BUCKET_EVENTS = "__json_events__"
        const val BUCKET_SEASONS = "__json_seasons__"
        const val BUCKET_SHOP = "__json_shop__"

        val GLOBAL_JSON_ROUTES = listOf(
            GlobalJsonRoute("json/events/", BUCKET_EVENTS, "EVENTS"),
            GlobalJsonRoute("json/seasons/", BUCKET_SEASONS, "SEASONS"),
            GlobalJsonRoute("json/shop/", BUCKET_SHOP, "SHOP")
        )

        fun isGlobalJsonKey(key: String): Boolean = GLOBAL_JSON_ROUTES.any { it.bucket == key }

        fun globalJsonStripPrefix(bucket: String): String? =
            GLOBAL_JSON_ROUTES.firstOrNull { it.bucket == bucket }?.prefix

        fun globalJsonBucketFor(relativePath: String): String? =
            GLOBAL_JSON_ROUTES.firstOrNull { relativePath.startsWith(it.prefix) }?.bucket

        /** Applies the prism_ prefix to a package name (idempotent). */
        fun prefixedName(packageName: String): String =
            if (packageName.startsWith(PRISM_PREFIX)) packageName else PRISM_PREFIX + packageName

        /** Strips the prism_ prefix if present (idempotent). */
        fun originalName(packageName: String): String =
            if (packageName.startsWith(PRISM_PREFIX)) packageName.substring(PRISM_PREFIX.length) else packageName
    }
}
