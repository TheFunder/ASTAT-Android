package app.astat.android.migration

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.UriMatcher
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Binder
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.os.Process
import app.astat.android.BuildConfig
import app.astat.android.data.AppSettings
import app.astat.android.data.MinigameRecords
import app.astat.android.data.RelayRepository
import app.astat.android.data.ServerNode
import app.astat.android.data.StoredRelayState
import app.astat.android.data.Subscription
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.FileNotFoundException
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

/**
 * Strictly read-only, signature-protected ContentProvider enabling future cross-package
 * migration from `com.remontyash.relay` (bridge v7.0.0) to `app.astat.android`.
 *
 * Security model (defense-in-depth):
 * - Manifest requires `com.remontyash.relay.permission.MIGRATE_DATA` (`protectionLevel="signature"`).
 * - Runtime checks verify caller UID matches self OR caller package holds the permission AND its
 *   signing certificate SHA-256 digest set matches our own package's signing certificate digests.
 * - Read-only: `insert`, `update`, `delete` always reject; `openFile` only accepts mode `"r"`.
 * - Payload contains logical app state only (subscriptions, nodes, rules, favorites, settings,
 *   minigame records). Never exposes Keystore private keys, raw prefs paths, or file paths.
 * - Never logs snapshot payloads, URLs, credentials, or secrets.
 */
class MigrationExportProvider : ContentProvider() {

    override fun onCreate(): Boolean = true

    override fun getType(uri: Uri): String {
        val ctx = context ?: throw SecurityException("Provider context unavailable")
        enforceCallerSignature(ctx)
        return when (uriMatcher.match(uri)) {
            CODE_SNAPSHOT -> "application/json"
            CODE_STATUS -> "vnd.android.cursor.item/astat.migration.status"
            else -> throw IllegalArgumentException("Unsupported migration URI")
        }
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor {
        val ctx = context ?: throw SecurityException("Provider context unavailable")
        enforceCallerSignature(ctx)

        val meta = ctx.getSharedPreferences(PREFS_MIGRATION_META, Context.MODE_PRIVATE)
        return when (uriMatcher.match(uri)) {
            CODE_SNAPSHOT -> {
                val exportedAt = System.currentTimeMillis()
                val snapshotJson = buildCurrentSnapshotJson(ctx, exportedAt)
                markMigrationExported(meta, exportedAt)
                MatrixCursor(
                    arrayOf(
                        COL_SCHEMA_VERSION,
                        COL_PACKAGE_NAME,
                        COL_MIGRATION_EXPORTED,
                        COL_EXPORTED_AT_EPOCH_MS,
                        COL_SNAPSHOT_JSON,
                    ),
                ).apply {
                    addRow(
                        arrayOf<Any>(
                            EXPORT_SCHEMA_VERSION,
                            ctx.packageName,
                            1,
                            exportedAt,
                            snapshotJson,
                        ),
                    )
                }
            }
            CODE_STATUS -> {
                val exported = meta.getBoolean(KEY_MIGRATION_EXPORTED, false)
                val exportedAt = meta.getLong(KEY_EXPORTED_AT_EPOCH_MS, 0L)
                MatrixCursor(
                    arrayOf(
                        COL_SCHEMA_VERSION,
                        COL_PACKAGE_NAME,
                        COL_MIGRATION_EXPORTED,
                        COL_EXPORTED_AT_EPOCH_MS,
                    ),
                ).apply {
                    addRow(
                        arrayOf<Any>(
                            EXPORT_SCHEMA_VERSION,
                            ctx.packageName,
                            if (exported) 1 else 0,
                            exportedAt,
                        ),
                    )
                }
            }
            else -> throw IllegalArgumentException("Unsupported migration URI")
        }
    }

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val ctx = context ?: throw SecurityException("Provider context unavailable")
        enforceCallerSignature(ctx)

        val meta = ctx.getSharedPreferences(PREFS_MIGRATION_META, Context.MODE_PRIVATE)
        return when (method) {
            METHOD_EXPORT_SNAPSHOT -> {
                val exportedAt = System.currentTimeMillis()
                val snapshotJson = buildCurrentSnapshotJson(ctx, exportedAt)
                markMigrationExported(meta, exportedAt)
                Bundle().apply {
                    putInt(KEY_SCHEMA_VERSION, EXPORT_SCHEMA_VERSION)
                    putString(KEY_PACKAGE_NAME, ctx.packageName)
                    putBoolean(KEY_MIGRATION_EXPORTED, true)
                    putLong(KEY_EXPORTED_AT_EPOCH_MS, exportedAt)
                    putString(KEY_SNAPSHOT_JSON, snapshotJson)
                }
            }
            METHOD_GET_STATUS -> {
                Bundle().apply {
                    putInt(KEY_SCHEMA_VERSION, EXPORT_SCHEMA_VERSION)
                    putString(KEY_PACKAGE_NAME, ctx.packageName)
                    putBoolean(KEY_MIGRATION_EXPORTED, meta.getBoolean(KEY_MIGRATION_EXPORTED, false))
                    putLong(KEY_EXPORTED_AT_EPOCH_MS, meta.getLong(KEY_EXPORTED_AT_EPOCH_MS, 0L))
                }
            }
            else -> throw IllegalArgumentException("Unsupported migration method")
        }
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val ctx = context ?: throw SecurityException("Provider context unavailable")
        enforceCallerSignature(ctx)

        if (mode != "r") {
            throw SecurityException("MigrationExportProvider is strictly read-only")
        }
        if (uriMatcher.match(uri) != CODE_SNAPSHOT) {
            throw FileNotFoundException("Unknown migration snapshot URI")
        }

        val exportedAt = System.currentTimeMillis()
        val payloadBytes = buildCurrentSnapshotJson(ctx, exportedAt).toByteArray(StandardCharsets.UTF_8)
        markMigrationExported(
            ctx.getSharedPreferences(PREFS_MIGRATION_META, Context.MODE_PRIVATE),
            exportedAt,
        )

        val pipe = ParcelFileDescriptor.createPipe()
        val readSide = pipe[0]
        val writeSide = pipe[1]
        Thread({
            try {
                ParcelFileDescriptor.AutoCloseOutputStream(writeSide).use { out ->
                    out.write(payloadBytes)
                    out.flush()
                }
            } catch (_: Exception) {
                runCatching { writeSide.close() }
            } finally {
                payloadBytes.fill(0)
            }
        }, "astat-migration-pipe").start()
        return readSide
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? {
        val ctx = context ?: throw SecurityException("Provider context unavailable")
        enforceCallerSignature(ctx)
        throw UnsupportedOperationException("MigrationExportProvider is read-only")
    }

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int {
        val ctx = context ?: throw SecurityException("Provider context unavailable")
        enforceCallerSignature(ctx)
        throw UnsupportedOperationException("MigrationExportProvider is read-only")
    }

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int {
        val ctx = context ?: throw SecurityException("Provider context unavailable")
        enforceCallerSignature(ctx)
        throw UnsupportedOperationException("MigrationExportProvider is read-only")
    }

    private fun buildCurrentSnapshotJson(context: Context, exportedAtEpochMs: Long): String {
        val state = RelayRepository(context).loadState()
        val payload = buildExportPayload(
            state = state,
            sourcePackage = context.packageName,
            sourceVersionName = BuildConfig.VERSION_NAME,
            exportedAtEpochMs = exportedAtEpochMs,
        )
        return encodeExportPayload(payload)
    }

    private fun markMigrationExported(
        prefs: android.content.SharedPreferences,
        exportedAtEpochMs: Long,
    ) {
        prefs.edit()
            .putBoolean(KEY_MIGRATION_EXPORTED, true)
            .putLong(KEY_EXPORTED_AT_EPOCH_MS, exportedAtEpochMs)
            .apply()
    }

    private fun enforceCallerSignature(context: Context) {
        val callingUid = Binder.getCallingUid()
        if (callingUid == Process.myUid()) return

        if (context.checkCallingPermission(PERMISSION) != PackageManager.PERMISSION_GRANTED) {
            throw SecurityException("Caller missing required signature permission")
        }

        val pm = context.packageManager
        val callerPackages = pm.getPackagesForUid(callingUid)
        if (callerPackages.isNullOrEmpty()) {
            throw SecurityException("Unable to resolve caller package")
        }

        val ownDigests = signingCertDigests(pm, context.packageName)
        if (ownDigests.isEmpty()) {
            throw SecurityException("Own signing certificate unavailable")
        }

        val verified = callerPackages.any { pkg ->
            val callerDigests = signingCertDigests(pm, pkg)
            hasMatchingSigningCert(ownDigests, callerDigests)
        }
        if (!verified) {
            throw SecurityException("Caller signing certificate mismatch")
        }
    }

    private fun signingCertDigests(pm: PackageManager, packageName: String): Set<String> {
        val info: PackageInfo = try {
            val sigFlags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                PackageManager.GET_SIGNING_CERTIFICATES
            } else {
                @Suppress("DEPRECATION")
                PackageManager.GET_SIGNATURES
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(sigFlags.toLong()))
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(packageName, sigFlags)
            }
        } catch (_: Exception) {
            return emptySet()
        }

        val rawSigs = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val signingInfo = info.signingInfo ?: return emptySet()
            if (signingInfo.hasMultipleSigners()) {
                signingInfo.apkContentsSigners
            } else {
                signingInfo.signingCertificateHistory
            }
        } else {
            @Suppress("DEPRECATION")
            info.signatures
        } ?: return emptySet()

        return rawSigs.mapTo(LinkedHashSet()) { sha256Hex(it.toByteArray()) }
    }

    @Serializable
    data class MigrationExportPayload(
        val schemaVersion: Int = EXPORT_SCHEMA_VERSION,
        val sourcePackage: String,
        val sourceVersionName: String,
        val exportedAtEpochMs: Long,
        val subscriptions: List<Subscription> = emptyList(),
        val nodes: List<ServerNode> = emptyList(),
        val customRules: List<String> = emptyList(),
        val favoriteServerIds: List<String> = emptyList(),
        val settings: AppSettings = AppSettings(),
        val records: MinigameRecords = MinigameRecords(),
    )

    companion object {
        const val AUTHORITY = "com.remontyash.relay.migration"
        const val PERMISSION = "com.remontyash.relay.permission.MIGRATE_DATA"
        const val EXPORT_SCHEMA_VERSION = 1

        const val PATH_SNAPSHOT = "snapshot"
        const val PATH_STATUS = "status"

        const val METHOD_EXPORT_SNAPSHOT = "export_snapshot"
        const val METHOD_GET_STATUS = "get_status"

        const val PREFS_MIGRATION_META = "astat_migration_meta"
        const val KEY_MIGRATION_EXPORTED = "migration_exported"
        const val KEY_EXPORTED_AT_EPOCH_MS = "exported_at_epoch_ms"
        const val KEY_SNAPSHOT_JSON = "snapshot_json"
        const val KEY_SCHEMA_VERSION = "schema_version"
        const val KEY_PACKAGE_NAME = "package_name"

        const val COL_SCHEMA_VERSION = "schema_version"
        const val COL_PACKAGE_NAME = "package_name"
        const val COL_MIGRATION_EXPORTED = "migration_exported"
        const val COL_EXPORTED_AT_EPOCH_MS = "exported_at_epoch_ms"
        const val COL_SNAPSHOT_JSON = "snapshot_json"

        private const val CODE_SNAPSHOT = 1
        private const val CODE_STATUS = 2

        private val uriMatcher = UriMatcher(UriMatcher.NO_MATCH).apply {
            addURI(AUTHORITY, PATH_SNAPSHOT, CODE_SNAPSHOT)
            addURI(AUTHORITY, PATH_STATUS, CODE_STATUS)
        }

        private val payloadJson = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
            prettyPrint = false
        }

        val SNAPSHOT_URI: Uri
            get() = Uri.parse("content://$AUTHORITY/$PATH_SNAPSHOT")

        val STATUS_URI: Uri
            get() = Uri.parse("content://$AUTHORITY/$PATH_STATUS")

        fun buildExportPayload(
            state: StoredRelayState,
            sourcePackage: String,
            sourceVersionName: String,
            exportedAtEpochMs: Long,
        ): MigrationExportPayload = MigrationExportPayload(
            schemaVersion = EXPORT_SCHEMA_VERSION,
            sourcePackage = sourcePackage,
            sourceVersionName = sourceVersionName,
            exportedAtEpochMs = exportedAtEpochMs,
            subscriptions = state.subscriptions,
            nodes = state.nodes,
            customRules = state.settings.customRules,
            favoriteServerIds = state.settings.favoriteServerIds,
            settings = state.settings,
            records = state.records,
        )

        fun encodeExportPayload(payload: MigrationExportPayload): String =
            payloadJson.encodeToString(MigrationExportPayload.serializer(), payload)

        fun decodeExportPayload(rawJson: String): MigrationExportPayload =
            payloadJson.decodeFromString(MigrationExportPayload.serializer(), rawJson)

        fun hasMatchingSigningCert(
            ownDigests: Set<String>,
            callerDigests: Set<String>,
        ): Boolean = ownDigests.isNotEmpty() && callerDigests.isNotEmpty() && ownDigests == callerDigests

        internal fun sha256Hex(bytes: ByteArray): String {
            val md = MessageDigest.getInstance("SHA-256")
            return md.digest(bytes).joinToString("") { "%02x".format(it) }
        }
    }
}
