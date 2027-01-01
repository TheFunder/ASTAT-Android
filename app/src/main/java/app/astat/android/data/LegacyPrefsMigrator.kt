package app.astat.android.data

import android.content.Context
import android.content.SharedPreferences

/**
 * One-time atomic migration from legacy SharedPreferences names used by v6.x
 * to clean `astat_*` names in v7.0.0 ("Prism").
 *
 * `relay_state.json` and Android Keystore alias `astat_relay_state_key_v1` remain
 * untouched so in-place upgrades from v6.3.1 preserve all subscriptions, nodes, and settings.
 */
object LegacyPrefsMigrator {
    internal const val LEGACY_RUNTIME_PREFS = "remontyash_relay_runtime"
    internal const val TARGET_RUNTIME_PREFS = "astat_runtime"

    internal const val LEGACY_GEO_PREFS = "remontyash_geo_meta"
    internal const val TARGET_GEO_PREFS = "astat_geo_meta"

    internal const val KEY_MIGRATED_SENTINEL = "__astat_migrated_from_legacy_v7"

    /** Minimal key-value abstraction so migration logic is unit-testable on the JVM. */
    interface KeyValueStore {
        fun allEntries(): Map<String, Any?>
        fun getBoolean(key: String, defaultValue: Boolean): Boolean
        fun writeAllAndCommit(entries: Map<String, Any?>, sentinelKey: String): Boolean
        fun clearAndCommit(): Boolean
    }

    private class AndroidSharedPrefsStore(private val prefs: SharedPreferences) : KeyValueStore {
        override fun allEntries(): Map<String, Any?> = prefs.all

        override fun getBoolean(key: String, defaultValue: Boolean): Boolean =
            prefs.getBoolean(key, defaultValue)

        override fun writeAllAndCommit(entries: Map<String, Any?>, sentinelKey: String): Boolean {
            val editor = prefs.edit()
            for ((key, value) in entries) {
                when (value) {
                    is Boolean -> editor.putBoolean(key, value)
                    is Int -> editor.putInt(key, value)
                    is Long -> editor.putLong(key, value)
                    is Float -> editor.putFloat(key, value)
                    is String -> editor.putString(key, value)
                    is Set<*> -> {
                        val strings = value.filterIsInstance<String>().toSet()
                        editor.putStringSet(key, strings)
                    }
                    null -> editor.remove(key)
                }
            }
            editor.putBoolean(sentinelKey, true)
            return editor.commit()
        }

        override fun clearAndCommit(): Boolean = prefs.edit().clear().commit()
    }

    /**
     * Atomically copies all entries from [legacy] to [target] once:
     * - If [target] already carries [sentinelKey] == true: ensures [legacy] is cleared and skips copy.
     * - If [target] already contains any user keys: leaves [target] untouched and skips copy.
     * - If [legacy] is empty: leaves both untouched and returns false.
     * - Otherwise copies all entries + [sentinelKey] = true, commits [target], and only on commit
     *   success clears and commits [legacy].
     *
     * @return true if entries were migrated on this call, false if skipped or commit failed.
     */
    fun migrateStore(
        legacy: KeyValueStore,
        target: KeyValueStore,
        sentinelKey: String = KEY_MIGRATED_SENTINEL,
    ): Boolean {
        val targetEntries = target.allEntries()
        val legacyEntries = legacy.allEntries()

        if (target.getBoolean(sentinelKey, false)) {
            if (legacyEntries.isNotEmpty()) {
                legacy.clearAndCommit()
            }
            return false
        }
        if (targetEntries.isNotEmpty()) {
            return false
        }
        if (legacyEntries.isEmpty()) {
            return false
        }

        // Defensively copy string sets so mutating legacy maps cannot affect target.
        val snapshot = LinkedHashMap<String, Any?>(legacyEntries.size)
        for ((k, v) in legacyEntries) {
            snapshot[k] = if (v is Set<*>) v.filterIsInstance<String>().toSet() else v
        }

        val committed = target.writeAllAndCommit(snapshot, sentinelKey)
        if (committed) {
            legacy.clearAndCommit()
        }
        return committed
    }

    fun migrateAll(context: Context) {
        synchronized(this) {
            runCatching { migrateRuntimePrefs(context) }
            runCatching { migrateGeoPrefs(context) }
        }
    }

    fun migrateRuntimePrefs(context: Context): Boolean = synchronized(this) {
        val app = context.applicationContext ?: context
        migrateSharedPreferences(app, LEGACY_RUNTIME_PREFS, TARGET_RUNTIME_PREFS)
    }

    fun migrateGeoPrefs(context: Context): Boolean = synchronized(this) {
        val app = context.applicationContext ?: context
        migrateSharedPreferences(app, LEGACY_GEO_PREFS, TARGET_GEO_PREFS)
    }

    internal fun migrateSharedPreferences(
        context: Context,
        legacyName: String,
        targetName: String,
    ): Boolean {
        val legacy = context.getSharedPreferences(legacyName, Context.MODE_PRIVATE)
        val target = context.getSharedPreferences(targetName, Context.MODE_PRIVATE)
        return migrateStore(
            legacy = AndroidSharedPrefsStore(legacy),
            target = AndroidSharedPrefsStore(target),
        )
    }
}
