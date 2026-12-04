package ani.dantotsu.settings

import android.app.AlertDialog
import android.content.Context
import android.os.Bundle
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.documentfile.provider.DocumentFile
import androidx.recyclerview.widget.LinearLayoutManager
import ani.dantotsu.R
import ani.dantotsu.databinding.ActivitySettingsBackupBinding
import ani.dantotsu.initActivity
import ani.dantotsu.navBarHeight
import ani.dantotsu.restartApp
import ani.dantotsu.settings.saving.KujakuAutoBackupScheduler
import ani.dantotsu.settings.saving.KujakuBackupManager
import ani.dantotsu.statusBarHeight
import ani.dantotsu.themes.ThemeManager
import ani.dantotsu.toast
import java.text.DateFormat
import java.util.Date

class SettingsBackupActivity : AppCompatActivity() {
    private lateinit var binding: ActivitySettingsBackupBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ThemeManager(this).applyTheme()
        initActivity(this)
        binding = ActivitySettingsBackupBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val exportLauncher = registerForActivityResult(
            ActivityResultContracts.CreateDocument("application/json")
        ) { uri ->
            if (uri != null) {
                runCatching {
                    val backup = KujakuBackupManager.export(this)
                    val output = contentResolver.openOutputStream(uri)
                        ?: throw IllegalStateException("Unable to open the selected file.")
                    output.bufferedWriter(Charsets.UTF_8).use { it.write(backup) }
                }.onSuccess {
                    toast(getString(R.string.kujaku_backup_exported))
                }.onFailure {
                    toast(getString(R.string.kujaku_backup_export_failed, it.message ?: "Unknown error"))
                }
            }
        }

        val importLauncher = registerForActivityResult(
            ActivityResultContracts.OpenDocument()
        ) { uri ->
            if (uri != null) {
                runCatching {
                    val bytes = contentResolver.openInputStream(uri)?.use { it.readBytes() }
                        ?: throw IllegalStateException("Unable to read the selected file.")
                    require(bytes.size <= MAX_BACKUP_BYTES) {
                        "This backup is larger than the supported 25 MiB limit."
                    }
                    KujakuBackupManager.restore(this, bytes.toString(Charsets.UTF_8))
                }.onSuccess { result ->
                    toast(
                        getString(
                            R.string.kujaku_backup_restored,
                            result.importedManga,
                            result.totalReadingHistory,
                        )
                    )
                    restartApp()
                }.onFailure {
                    toast(getString(R.string.kujaku_backup_restore_failed, it.message ?: "Unknown error"))
                }
            }
        }

        val folderLauncher = registerForActivityResult(
            ActivityResultContracts.OpenDocumentTree()
        ) { uri ->
            if (uri != null) {
                runCatching {
                    contentResolver.takePersistableUriPermission(
                        uri,
                        android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or
                            android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                    )
                    backupPrefs().edit().putString(
                        KujakuAutoBackupScheduler.KEY_FOLDER_URI,
                        uri.toString(),
                    ).apply()
                    val frequency = backupPrefs().getString(
                        KujakuAutoBackupScheduler.KEY_FREQUENCY,
                        KujakuAutoBackupScheduler.OFF,
                    ) ?: KujakuAutoBackupScheduler.OFF
                    KujakuAutoBackupScheduler.schedule(this, frequency)
                }.onSuccess {
                    toast(getString(R.string.kujaku_auto_backup_folder_saved))
                    renderSettings(exportLauncher, importLauncher, folderLauncher)
                }.onFailure {
                    toast(getString(R.string.kujaku_auto_backup_folder_failed, it.message ?: "Unknown error"))
                }
            }
        }

        binding.apply {
            backupSettingsLayout.setPadding(
                backupSettingsLayout.paddingLeft,
                statusBarHeight,
                backupSettingsLayout.paddingRight,
                navBarHeight,
            )
            backupSettingsBack.setOnClickListener {
                onBackPressedDispatcher.onBackPressed()
            }
            backupSettingsRecyclerView.layoutManager =
                LinearLayoutManager(this@SettingsBackupActivity, LinearLayoutManager.VERTICAL, false)
            backupSettingsRecyclerView.setHasFixedSize(true)
        }
        renderSettings(exportLauncher, importLauncher, folderLauncher)
    }

    private fun renderSettings(
        exportLauncher: androidx.activity.result.ActivityResultLauncher<String>,
        importLauncher: androidx.activity.result.ActivityResultLauncher<Array<String>>,
        folderLauncher: androidx.activity.result.ActivityResultLauncher<android.net.Uri?>,
    ) {
        val prefs = backupPrefs()
        val frequency = prefs.getString(
            KujakuAutoBackupScheduler.KEY_FREQUENCY,
            KujakuAutoBackupScheduler.OFF,
        ) ?: KujakuAutoBackupScheduler.OFF
        val folderUri = prefs.getString(KujakuAutoBackupScheduler.KEY_FOLDER_URI, null)
        val folderName = folderUri?.let {
            runCatching {
                DocumentFile.fromTreeUri(this, android.net.Uri.parse(it))?.name
            }.getOrNull()
        }
        val lastBackup = prefs.getLong(KujakuAutoBackupScheduler.KEY_LAST_SUCCESS, 0L)
        val frequencyDescription = buildString {
            append(getString(R.string.kujaku_auto_backup_frequency_desc, KujakuAutoBackupScheduler.frequencyLabel(frequency)))
            if (lastBackup > 0L) {
                append("\n")
                append(getString(
                    R.string.kujaku_auto_backup_last_success,
                    DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(lastBackup)),
                ))
            }
        }
        val folderDescription = if (folderName.isNullOrBlank()) {
            getString(R.string.kujaku_auto_backup_folder_desc)
        } else {
            getString(R.string.kujaku_auto_backup_folder_selected, folderName)
        }

        binding.backupSettingsRecyclerView.adapter = SettingsAdapter(
            arrayListOf(
                Settings(
                    type = 1,
                    name = getString(R.string.kujaku_backup_export),
                    desc = getString(R.string.kujaku_backup_export_desc),
                    icon = R.drawable.backup_restore,
                    onClick = { exportLauncher.launch("KujakuBackup.json") },
                ),
                Settings(
                    type = 1,
                    name = getString(R.string.kujaku_backup_restore),
                    desc = getString(R.string.kujaku_backup_restore_desc),
                    icon = R.drawable.backup_restore,
                    onClick = { importLauncher.launch(arrayOf("application/json", "text/json", "*/*")) },
                ),
                Settings(
                    type = 1,
                    name = getString(R.string.kujaku_auto_backup_frequency),
                    desc = frequencyDescription,
                    icon = R.drawable.backup_restore,
                    onClick = { showFrequencyDialog(frequency, folderUri != null) },
                ),
                Settings(
                    type = 1,
                    name = getString(R.string.kujaku_auto_backup_folder),
                    desc = folderDescription,
                    icon = R.drawable.backup_restore,
                    onClick = { folderLauncher.launch(null) },
                ),
            )
        )
    }

    private fun showFrequencyDialog(current: String, hasFolder: Boolean) {
        val values = arrayOf(
            KujakuAutoBackupScheduler.OFF,
            KujakuAutoBackupScheduler.DAILY,
            KujakuAutoBackupScheduler.WEEKLY,
            KujakuAutoBackupScheduler.MONTHLY,
        )
        val labels = values.map { KujakuAutoBackupScheduler.frequencyLabel(it) }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle(R.string.kujaku_auto_backup_frequency)
            .setSingleChoiceItems(labels, values.indexOf(current).coerceAtLeast(0)) { dialog, which ->
                val selected = values[which]
                if (selected != KujakuAutoBackupScheduler.OFF && !hasFolder) {
                    toast(getString(R.string.kujaku_auto_backup_choose_folder_first))
                    dialog.dismiss()
                    return@setSingleChoiceItems
                }
                backupPrefs().edit()
                    .putString(KujakuAutoBackupScheduler.KEY_FREQUENCY, selected)
                    .apply()
                KujakuAutoBackupScheduler.schedule(this, selected)
                dialog.dismiss()
                recreate()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun backupPrefs() = getSharedPreferences(
        KujakuAutoBackupScheduler.PREFS_NAME,
        Context.MODE_PRIVATE,
    )

    private companion object {
        const val MAX_BACKUP_BYTES = 25 * 1024 * 1024
    }
}
