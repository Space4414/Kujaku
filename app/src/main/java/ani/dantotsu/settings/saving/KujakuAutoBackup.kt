package ani.dantotsu.settings.saving

import android.content.Context
import androidx.documentfile.provider.DocumentFile
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Schedules portable Kujaku backups in a user-selected SAF folder.
 * WorkManager runs these opportunistically, subject to Android battery/background limits.
 */
object KujakuAutoBackupScheduler {
    const val PREFS_NAME = "kujaku_auto_backup"
    const val KEY_FOLDER_URI = "folder_uri"
    const val KEY_FREQUENCY = "frequency"
    const val KEY_LAST_SUCCESS = "last_success"
    const val WORK_NAME = "kujaku_periodic_backup"

    const val OFF = "off"
    const val DAILY = "daily"
    const val WEEKLY = "weekly"
    const val MONTHLY = "monthly"

    fun schedule(context: Context, frequency: String) {
        val manager = WorkManager.getInstance(context.applicationContext)
        if (frequency == OFF || frequency !in setOf(DAILY, WEEKLY, MONTHLY)) {
            manager.cancelUniqueWork(WORK_NAME)
            return
        }

        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (prefs.getString(KEY_FOLDER_URI, null).isNullOrBlank()) {
            manager.cancelUniqueWork(WORK_NAME)
            return
        }

        val days = when (frequency) {
            DAILY -> 1L
            WEEKLY -> 7L
            MONTHLY -> 30L
            else -> return
        }
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.NOT_REQUIRED)
            .setRequiresBatteryNotLow(true)
            .build()
        val request = PeriodicWorkRequestBuilder<KujakuAutoBackupWorker>(days, TimeUnit.DAYS)
            .setConstraints(constraints)
            .build()
        manager.enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.REPLACE, request)
    }

    fun frequencyLabel(frequency: String): String = when (frequency) {
        DAILY -> "Daily"
        WEEKLY -> "Weekly"
        MONTHLY -> "Monthly (every 30 days)"
        else -> "Off"
    }
}

class KujakuAutoBackupWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val prefs = applicationContext.getSharedPreferences(
            KujakuAutoBackupScheduler.PREFS_NAME,
            Context.MODE_PRIVATE,
        )
        val folderUri = prefs.getString(KujakuAutoBackupScheduler.KEY_FOLDER_URI, null)
            ?: return Result.failure()

        return try {
            val tree = DocumentFile.fromTreeUri(applicationContext, android.net.Uri.parse(folderUri))
                ?: return Result.failure()
            if (!tree.canWrite()) return Result.failure()

            val timestamp = SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.US).format(Date())
            val backupFile = tree.createFile(
                "application/json",
                "Kujaku-Auto-Backup-$timestamp.json",
            ) ?: return Result.retry()

            try {
                val json = KujakuBackupManager.export(applicationContext)
                applicationContext.contentResolver.openOutputStream(backupFile.uri, "w")?.use {
                    it.write(json.toByteArray(Charsets.UTF_8))
                    it.flush()
                } ?: throw IllegalStateException("Unable to open the automatic backup file.")

                // Rotate only after a complete backup has been written successfully.
                val backups = tree.listFiles()
                    .filter { file ->
                        val name = file.name
                        file.isFile && name != null &&
                            name.startsWith("Kujaku-Auto-Backup-") && name.endsWith(".json")
                    }
                    .sortedByDescending { it.lastModified() }
                backups.drop(MAX_AUTOMATIC_BACKUPS).forEach { it.delete() }

                prefs.edit()
                    .putLong(KujakuAutoBackupScheduler.KEY_LAST_SUCCESS, System.currentTimeMillis())
                    .apply()
                Result.success()
            } catch (error: Exception) {
                backupFile.delete()
                throw error
            }
        } catch (error: SecurityException) {
            // The user may have revoked folder access. Do not spin forever retrying.
            Result.failure()
        } catch (error: Exception) {
            Result.retry()
        }
    }

    private companion object {
        const val MAX_AUTOMATIC_BACKUPS = 10
    }
}
