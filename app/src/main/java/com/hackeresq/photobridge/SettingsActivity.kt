package com.hackeresq.photobridge

import android.Manifest
import android.app.StatusBarManager
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Bundle
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.doOnLayout
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.hackeresq.photobridge.databinding.ActivitySettingsBinding
import com.hackeresq.photobridge.location.BackgroundAccess
import com.hackeresq.photobridge.location.BluetoothAccess
import com.hackeresq.photobridge.location.CameraWatch
import com.hackeresq.photobridge.location.LocationShareService
import com.hackeresq.photobridge.location.PairingStore
import com.hackeresq.photobridge.location.PhoneLocation
import com.hackeresq.photobridge.location.SharePhase
import com.hackeresq.photobridge.location.ShareState
import kotlinx.coroutines.launch

/** Edits everything the app remembers. Changes are saved when leaving the page. */
class SettingsActivity : AppCompatActivity() {
    private lateinit var binding: ActivitySettingsBinding
    private val wifi = WifiFields(this)
    private lateinit var ftp: FtpFields
    private var sawPairing = false
    private val askLocation =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            if (!PhoneLocation(this).allowed()) {
                binding.tagLocation.isChecked = false
                Toast.makeText(this, R.string.tag_location_denied, Toast.LENGTH_LONG).show()
            }
        }

    private val backgroundAccess = BackgroundAccess(this) { problem ->
        if (problem != null) {
            binding.backgroundSharing.isChecked = false
            toast(problem)
        }
        // This page may already have been left and saved for one of Android's own pages.
        Settings.save(this, read())
        CameraWatch.refresh(this)
    }

    private val askBluetoothAccess =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
            if (BluetoothAccess.NEEDED.all { granted[it] == true }) pair() else toast(R.string.pair_needs_access)
        }
    private val askBluetooth = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (bluetoothOn()) pair()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        showEdgeToEdge()
        super.onCreate(savedInstanceState)
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.root.padForSystemBars()

        binding.toolbar.setNavigationOnClickListener { finish() }
        binding.activeNote.visibility = if (BridgeState.state.value.running) View.VISIBLE else View.GONE
        binding.licenses.setOnClickListener { showLicenses() }
        binding.showLog.setOnClickListener { showLog() }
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
        binding.backgroundSharing.setOnClickListener {
            if (binding.backgroundSharing.isChecked) backgroundAccess.ask()
        }
        binding.runSetup.setOnClickListener {
            startActivity(Intent(this, SetupActivity::class.java))
            finish()
        }

        binding.pair.setOnClickListener {
            val state = LocationShareService.state.value
            if (state.pairOnly && state.phase != SharePhase.OFF) {
                LocationShareService.stop(this)
            } else {
                askBluetoothAccess.launch(BluetoothAccess.ASKED)
            }
        }
        binding.pairSteps.text = Guide.format(resources.getStringArray(R.array.pair_steps).toList(), current = -1)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) { LocationShareService.state.collect(::showPairing) }
        }

        wifi.attach(binding.wifi)
        ftp = FtpFields(binding.ftp)
        binding.storageFolder.doAfterTextChanged { showStorageResult() }
        binding.storageBase.addOnButtonCheckedListener { _, _, checked -> if (checked) showStorageResult() }

        binding.transferMethod.addOnButtonCheckedListener { _, _, checked -> if (checked) showMethod() }

        // After a rotation the fields restore themselves, including anything not saved yet.
        if (savedInstanceState == null) {
            show(Settings.load(this))
            if (guided) binding.pairTitle.doOnLayout { binding.scroll.scrollTo(0, it.top) }
        }
    }

    override fun onPostCreate(savedInstanceState: Bundle?) {
        super.onPostCreate(savedInstanceState)
        wifi.updateAvailability()
        showMethod()
    }

    override fun onPause() {
        super.onPause()
        Settings.save(this, read())
        CameraWatch.refresh(this)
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
        binding.setClock.isChecked = s.setClock
        // Android's settings can take away what it needs at any time.
        binding.backgroundSharing.isChecked = s.backgroundSharing && CameraWatch.ready(this)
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
            setClock = binding.setClock.isChecked,
            backgroundSharing = binding.backgroundSharing.isChecked,
        )
    }

    private fun bluetoothOn() = getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled == true

    private fun pair() {
        when {
            !PhoneLocation(this).switchedOn -> toast(R.string.share_location_off)
            !bluetoothOn() -> askBluetooth.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
            else -> LocationShareService.pair(this)
        }
    }

    /** Opened only to pair, so go back once that is done. */
    private val guided get() = intent.getBooleanExtra(EXTRA_PAIRING, false)

    private fun showPairing(state: ShareState): Unit = with(binding) {
        val pairings = PairingStore(this@SettingsActivity)
        val pairing = state.pairOnly && state.phase != SharePhase.OFF
        if (pairing) sawPairing = true else if (guided && sawPairing && pairings.paired) finish()
        val problem = state.problem.takeIf { state.pairOnly }
        pair.setText(
            when {
                pairing -> R.string.cancel
                pairings.paired -> R.string.share_pair_again
                else -> R.string.share_pair
            },
        )
        pairStatus.text = when {
            pairing -> getString(if (state.phase == SharePhase.PAIRING) R.string.share_pairing else R.string.share_looking)
            problem != null -> problem
            !pairings.paired -> getString(R.string.share_not_paired)
            else -> pairings.cameraName?.let { getString(R.string.paired_with, it) } ?: getString(R.string.paired)
        }
        pairSteps.visibility = if (pairing || problem != null || !pairings.paired) View.VISIBLE else View.GONE
    }

    private fun toast(text: Int) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()

    private fun usesFtp() = binding.transferMethod.checkedButtonId == R.id.methodFtp

    private fun showMethod() = with(binding) {
        methodHelp.setText(if (usesFtp()) R.string.method_ftp_help else R.string.method_direct_help)
        ftpTitle.visibility = if (usesFtp()) View.VISIBLE else View.GONE
        ftpCard.visibility = ftpTitle.visibility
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

    /** For finding out why something did not work. Leaves out the Wi-Fi name and key, and the location. */
    private fun showLog() {
        fun part(title: Int, lines: List<String>) =
            getString(title) + "\n" + lines.asReversed().joinToString("\n").ifEmpty { getString(R.string.log_empty) }
        val crashes = CrashLog.load(this)
        val background = CameraWatch.loadLog(this)
        val log = part(R.string.receive_photos, BridgeState.state.value.log) + "\n\n" +
            part(R.string.section_bluetooth, LocationShareService.state.value.log) +
            (if (background.isEmpty()) "" else "\n\n" + part(R.string.section_background, background)) +
            if (crashes.isEmpty()) "" else "\n\n" + part(R.string.section_crashes, crashes)
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.section_log)
            .setMessage(log)
            .setPositiveButton(R.string.close, null)
            .setNeutralButton(R.string.copy) { _, _ ->
                getSystemService(ClipboardManager::class.java)
                    .setPrimaryClip(ClipData.newPlainText(getString(R.string.section_log), log))
                toast(R.string.log_copied)
            }
            .show()
    }

    private fun showLicenses() {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.licenses)
            .setMessage(listOf("licenses.txt", "barlow-license.txt")
                .joinToString("\n\n") { file -> assets.open(file).bufferedReader().use { it.readText() } })
            .setPositiveButton(R.string.close, null)
            .show()
    }

    companion object {
        private const val EXTRA_PAIRING = "pairing"

        /** Opens the page at the pairing section. */
        fun pairing(context: Context): Intent =
            Intent(context, SettingsActivity::class.java).putExtra(EXTRA_PAIRING, true)
    }
}
