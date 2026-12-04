package ani.dantotsu.settings

import android.os.Bundle
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import ani.dantotsu.R
import ani.dantotsu.databinding.ActivitySettingsBackupBinding
import ani.dantotsu.initActivity
import ani.dantotsu.navBarHeight
import ani.dantotsu.restartApp
import ani.dantotsu.settings.saving.KujakuBackupManager
import ani.dantotsu.statusBarHeight
import ani.dantotsu.themes.ThemeManager
import ani.dantotsu.toast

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
            backupSettingsRecyclerView.adapter = SettingsAdapter(
                arrayListOf(
                    Settings(
                        type = 1,
                        name = getString(R.string.kujaku_backup_export),
                        desc = getString(R.string.kujaku_backup_export_desc),
                        icon = R.drawable.backup_restore,
                        onClick = {
                            exportLauncher.launch("KujakuBackup.json")
                        },
                    ),
                    Settings(
                        type = 1,
                        name = getString(R.string.kujaku_backup_restore),
                        desc = getString(R.string.kujaku_backup_restore_desc),
                        icon = R.drawable.backup_restore,
                        onClick = {
                            importLauncher.launch(arrayOf("application/json", "text/json", "*/*"))
                        },
                    ),
                )
            )
        }
    }

    private companion object {
        const val MAX_BACKUP_BYTES = 25 * 1024 * 1024
    }
}
