package app.astat.android

import android.app.ActivityManager
import android.app.Application
import android.system.Os
import com.github.kr328.clash.core.CitrusEngine
import app.astat.android.data.LegacyPrefsMigrator
import app.astat.android.vpn.GeoDatabaseManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class AstatApp : Application() {
    private val appScope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    override fun onCreate() {
        super.onCreate()
        // One-time atomic migration from legacy v6.x SharedPreferences names.
        LegacyPrefsMigrator.migrateAll(this)
        // Tune Go runtime memory footprint before libclash.so initializes.
        runCatching {
            val am = getSystemService(ACTIVITY_SERVICE) as? ActivityManager
            val lowRam = am?.isLowRamDevice == true
            Os.setenv("GOGC", "50", true)
            Os.setenv("GOMEMLIMIT", if (lowRam) "48MiB" else "80MiB", true)
        }
        // Load native core & compact .mrs rules off the main thread for instant cold start.
        appScope.launch {
            runCatching { GeoDatabaseManager.ensureBundledGeoDatabases(this@AstatApp) }
            runCatching { CitrusEngine.init(this@AstatApp) }
            coreReady.complete(Unit)
        }
    }

    companion object {
        val coreReady = CompletableDeferred<Unit>()
    }
}
