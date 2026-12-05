package com.artmondo.algomodo.core.update

import android.app.Activity
import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import com.google.android.play.core.appupdate.AppUpdateManager
import com.google.android.play.core.appupdate.AppUpdateManagerFactory
import com.google.android.play.core.ktx.requestAppUpdateInfo
import com.google.android.play.core.install.model.AppUpdateType
import com.google.android.play.core.install.InstallState
import com.google.android.play.core.install.model.InstallStatus
import com.google.android.play.core.install.InstallStateUpdatedListener
import com.google.android.play.core.install.model.UpdateAvailability

/**
 * Service for checking and managing Google Play Store updates using the
 * In-App Updates API (play-app-update:2.x).
 *
 * Supports both flexible (user can continue using app) and immediate
 * (full-screen, blocks until update) update flows.
 */
class UpdateCheckService(private val context: Context) {

    private val appUpdateManager: AppUpdateManager = AppUpdateManagerFactory.create(context)

    companion object {
        /** Key for storing last update check timestamp in DataStore */
        const val LAST_UPDATE_CHECK_KEY = "lastUpdateCheckTimestamp"
        /** Minimum interval between update checks (24 hours) */
        const val UPDATE_CHECK_INTERVAL_MS = 24 * 60 * 60 * 1000L
        /** Request code for update flow */
        const val UPDATE_REQUEST_CODE = 8912
    }

    /**
     * Checks if an update is available from the Play Store.
     * Uses a cached result if checked within the last 24 hours.
     *
     * @param forceCheck If true, bypasses the 24-hour cache
     * @return UpdateInfo with availability details, or null if check failed
     */
    suspend fun checkForUpdate(forceCheck: Boolean = false): UpdateInfo? {
        // Check cache first
        if (!forceCheck && !shouldCheckForUpdate()) {
            return null
        }

        try {
            val appUpdateInfo = appUpdateManager.requestAppUpdateInfo()
            val updateAvailable = appUpdateInfo.updateAvailability() == UpdateAvailability.UPDATE_AVAILABLE
            val updateType = if (updateAvailable) {
                // Determine if flexible or immediate update is allowed
                if (appUpdateInfo.isUpdateTypeAllowed(AppUpdateType.FLEXIBLE)) {
                    UpdateType.FLEXIBLE
                } else if (appUpdateInfo.isUpdateTypeAllowed(AppUpdateType.IMMEDIATE)) {
                    UpdateType.IMMEDIATE
                } else {
                    UpdateType.NONE
                }
            } else {
                UpdateType.NONE
            }

            val currentVersion = getCurrentVersionName()
            val storeVersion = appUpdateInfo.availableVersionCode()?.toString() ?: currentVersion

            val result = UpdateInfo(
                isUpdateAvailable = updateAvailable,
                updateType = updateType,
                currentVersion = currentVersion,
                storeVersion = storeVersion,
                packageName = context.packageName
            )
            saveLastCheckTimestamp()
            return result
        } catch (e: Exception) {
            return null
        }
    }

    /**
     * Starts the update flow for the given update type.
     * Must be called from an Activity.
     *
     * @param activity The activity to start the update from
     * @param updateType The type of update (FLEXIBLE or IMMEDIATE)
     * @return True if update flow started successfully
     */
    suspend fun startUpdateFlow(activity: Activity, updateType: UpdateType): Boolean {
        return try {
            val appUpdateInfo = appUpdateManager.requestAppUpdateInfo()
            if (appUpdateInfo.updateAvailability() == UpdateAvailability.UPDATE_AVAILABLE) {
                val type = when (updateType) {
                    UpdateType.FLEXIBLE -> AppUpdateType.FLEXIBLE
                    UpdateType.IMMEDIATE -> AppUpdateType.IMMEDIATE
                    else -> AppUpdateType.FLEXIBLE
                }

                if (appUpdateInfo.isUpdateTypeAllowed(type)) {
                    appUpdateManager.startUpdateFlowForResult(
                        appUpdateInfo,
                        type,
                        activity,
                        UPDATE_REQUEST_CODE
                    )
                }
            }
            true
        } catch (e: Exception) {
            false
        }
    }

    /**
     * Registers a listener for install state updates (for flexible updates).
     * Call this in onResume to monitor flexible update progress.
     */
    fun registerInstallStateListener(listener: InstallStateUpdatedListener) {
        appUpdateManager.registerListener(listener)
    }

    /**
     * Unregisters the install state listener.
     * Call this in onPause.
     */
    fun unregisterInstallStateListener(listener: InstallStateUpdatedListener) {
        appUpdateManager.unregisterListener(listener)
    }

    /**
     * Checks if we should perform an update check based on the last check time.
     */
    private fun shouldCheckForUpdate(): Boolean {
        val prefs = context.getSharedPreferences("update_check_prefs", Context.MODE_PRIVATE)
        val lastCheck = prefs.getLong(LAST_UPDATE_CHECK_KEY, 0L)
        val now = System.currentTimeMillis()
        return (now - lastCheck) >= UPDATE_CHECK_INTERVAL_MS
    }

    /**
     * Saves the current timestamp as the last update check time.
     */
    private fun saveLastCheckTimestamp() {
        val prefs = context.getSharedPreferences("update_check_prefs", Context.MODE_PRIVATE)
        prefs.edit().putLong(LAST_UPDATE_CHECK_KEY, System.currentTimeMillis()).apply()
    }

    /**
     * Gets the current app version name from package info.
     */
    private fun getCurrentVersionName(): String {
        return try {
            val packageInfo: PackageInfo = context.packageManager.getPackageInfo(context.packageName, 0)
            packageInfo.versionName ?: "1.0"
        } catch (e: PackageManager.NameNotFoundException) {
            "1.0"
        }
    }

    /**
     * Forces a fresh update check by clearing the cache.
     */
    fun forceRefresh() {
        val prefs = context.getSharedPreferences("update_check_prefs", Context.MODE_PRIVATE)
        prefs.edit().putLong(LAST_UPDATE_CHECK_KEY, 0L).apply()
    }
}

/**
 * Information about an available update.
 */
data class UpdateInfo(
    val isUpdateAvailable: Boolean,
    val updateType: UpdateType,
    val currentVersion: String,
    val storeVersion: String,
    val packageName: String
)

/**
 * Type of update available from Play Store.
 */
enum class UpdateType {
    NONE,       // No update available
    FLEXIBLE,   // Flexible update (user can continue using app)
    IMMEDIATE   // Immediate update (full-screen, required)
}