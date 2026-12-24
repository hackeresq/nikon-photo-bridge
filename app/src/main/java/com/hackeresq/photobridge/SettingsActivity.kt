package com.hackeresq.photobridge

import android.Manifest
import android.app.StatusBarManager
import android.content.ComponentName
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Bundle
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
import com.hackeresq.photobridge.location.PhoneLocation
import android.view.View
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.hackeresq.photobridge.databinding.ActivitySettingsBinding

/** Edits everything the app remembers. Changes are saved when leaving the page. */
class SettingsActivity : AppCompatActivity() {
    private lateinit var binding: ActivitySettingsBinding
    private val wifi = WifiFields(this)
    private lateinit var ftp: FtpFields
    private val askLocation =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            if (!PhoneLocation(this).allowed()) {
                binding.tagLocation.isChecked = false
                Toast.makeText(this, R.string.tag_location_denied, Toast.LENGTH_LONG).show()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.root.padForSystemBars()

        binding.toolbar.setNavigationOnClickListener { finish() }
        binding.activeNote.visibility = if (BridgeState.state.value.running) View.VISIBLE else View.GONE
        binding.licenses.setOnClickListener { showLicenses() }
        binding.version.text = getString(R.string.version, packageManager.getPackageInfo(packageName, 0).versionName)
        binding.openFolder.setOnClickListener { openFolder() }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            binding.addTile.setOnClickListener { addTile() }
        } else {
            binding.addTile.visibility = View.GONE
        }
        binding.tagLocation.setOnClickListener {
            if (binding.tagLocation.isChecked && !PhoneLocation(this).allowed()) {
                askLocation.launch(
                    arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION),
                )
            }
        }
        binding.runSetup.setOnClickListener {
            startActivity(Intent(this, SetupActivity::class.java))
            finish()
        }

        wifi.attach(binding.wifi)
        ftp = FtpFields(binding.ftp)
        binding.storageFolder.doAfterTextChanged { showStorageResult() }
        binding.storageBase.addOnButtonCheckedListener { _, _, checked -> if (checked) showStorageResult() }

        binding.transferMethod.addOnButtonCheckedListener { _, _, checked -> if (checked) showMethod() }

        // After a rotation the fields restore themselves, including anything not saved yet.
        if (savedInstanceState == null) show(Settings.load(this))
    }

    override fun onPostCreate(savedInstanceState: Bundle?) {
        super.onPostCreate(savedInstanceState)
        wifi.updateAvailability()
        showMethod()
    }

    override fun onPause() {
        super.onPause()
        Settings.save(this, read())
    }

    override fun onDestroy() {
        wifi.close()
        super.onDestroy()
    }

    private fun show(s: Settings) {
        wifi.show(s)
        ftp.show(s)
        binding.transferMethod.check(if (s.useFtp) R.id.methodFtp else R.id.methodDirect)
        binding.storageBase.check(if (s.storageBase == Settings.PICTURES) R.id.basePictures else R.id.baseDcim)
        binding.storageFolder.setText(s.storageFolder)
        binding.skipInstructions.isChecked = s.skipInstructions
        binding.tagLocation.isChecked = s.tagLocation
    }

    /** What is on screen. Fields showing an error keep their last saved value. */
    private fun read(): Settings {
        val saved = Settings.load(this)
        val folder = binding.storageFolder.text.toString().trim()
        val fields = ftp.readInto(wifi.readInto(saved))
        return fields.copy(
            useFtp = usesFtp(),
            ftpPort = fields.ftpPort.takeIf { it != 0 } ?: saved.ftpPort,
            storageBase = selectedBase(),
            storageFolder = folder.takeIf { Settings.folderProblem(it) == null } ?: saved.storageFolder,
            skipInstructions = binding.skipInstructions.isChecked,
            tagLocation = binding.tagLocation.isChecked,
        )
    }

    private fun usesFtp() = binding.transferMethod.checkedButtonId == R.id.methodFtp

    private fun showMethod() = with(binding) {
        methodHelp.setText(if (usesFtp()) R.string.method_ftp_help else R.string.method_direct_help)
        ftpTitle.visibility = if (usesFtp()) View.VISIBLE else View.GONE
        this.ftp.root.visibility = ftpTitle.visibility
    }

    private fun selectedBase() =
        if (binding.storageBase.checkedButtonId == R.id.basePictures) Settings.PICTURES else Settings.DCIM

    private fun showStorageResult() = with(binding) {
        val folder = storageFolder.text.toString().trim()
        val problem = Settings.folderProblem(folder)
        storageFolderLayout.error = problem
        if (problem == null) {
            storageFolderLayout.helperText = getString(R.string.storage_result, "${selectedBase()}/$folder")
        }
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun addTile() {
        getSystemService(StatusBarManager::class.java).requestAddTileService(
            ComponentName(this, BridgeTile::class.java),
            getString(R.string.app_name),
            Icon.createWithResource(this, R.drawable.ic_stat_bridge),
            mainExecutor,
        ) { result ->
            if (result == StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED) {
                Toast.makeText(this, R.string.tile_already_added, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun openFolder() {
        val folder = read().photoFolder
        if (!PhotoFolder.open(this, folder)) {
            Toast.makeText(this, getString(R.string.no_file_manager, folder), Toast.LENGTH_LONG).show()
        }
    }

    private fun showLicenses() {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.licenses)
            .setMessage(assets.open("licenses.txt").bufferedReader().use { it.readText() })
            .setPositiveButton(R.string.close, null)
            .show()
    }
}
