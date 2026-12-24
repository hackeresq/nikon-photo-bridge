package com.hackeresq.photobridge

import android.content.Context
import android.os.Environment
import android.os.Looper
import android.provider.DocumentsContract
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.textfield.TextInputLayout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ScreensTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val main = Robolectric.buildActivity(MainActivity::class.java)

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
    private fun <T : View> on(id: Int): T = main.get().findViewById(id)
    private fun find(id: Int): View? = main.get().findViewById(id)
    private fun dialog() = ShadowDialog.getLatestDialog()?.takeIf { it.isShowing } as AlertDialog?

    private fun open() {
        main.setup()
        idle()
    }

    private fun choose(mode: Int) {
        on<MaterialButtonToggleGroup>(R.id.modes).check(mode)
        idle()
    }

    private fun tap(button: Button) {
        button.performClick()
        idle()
    }

    @After
    fun reset() = ShadowDialog.reset()

    @Test
    fun switchesBetweenModes() {
        open()
        assertNotNull(find(R.id.startStop))
        choose(R.id.modeRemote)
        assertNotNull(find(R.id.liveView))
        assertNull(find(R.id.startStop))
        choose(R.id.modeTransfer)
        assertNotNull(find(R.id.startStop))
        assertNull(find(R.id.liveView))
    }

    @Test
    fun keepsTheModeAfterRotation() {
        open()
        choose(R.id.modeRemote)
        main.recreate()
        idle()
        assertNotNull(find(R.id.liveView))
        assertEquals(R.id.modeRemote, on<MaterialButtonToggleGroup>(R.id.modes).checkedButtonId)
    }

    @Test
    fun showsInstructionsBeforeConnecting() {
        open()
        tap(on(R.id.startStop))
        val steps = dialog()!!.findViewById<TextView>(R.id.steps)!!.text
        assertTrue(steps.startsWith("1. Wake the camera"))
        tap(dialog()!!.getButton(AlertDialog.BUTTON_NEGATIVE))
        assertNull(dialog())
        assertFalse(Settings.load(context).skipInstructions)
    }

    @Test
    fun remembersNotToShowInstructionsAgain() {
        open()
        choose(R.id.modeRemote)
        tap(on(R.id.connect))
        dialog()!!.findViewById<CheckBox>(R.id.dontShowAgain)!!.isChecked = true
        tap(dialog()!!.getButton(AlertDialog.BUTTON_POSITIVE))
        assertTrue(Settings.load(context).skipInstructions)
        assertNull(dialog())

        // Nothing is set up yet, so it stops at the missing settings instead of connecting.
        tap(on(R.id.connect))
        assertNull(dialog())
        assertEquals(context.getString(R.string.connect), on<Button>(R.id.connect).text)
    }

    @Test
    fun savesSettingsOnLeavingThePage() {
        Settings.save(context, Settings(ftpPassword = "old", bssid = "aa:bb:cc:dd:ee:ff"))
        val page = Robolectric.buildActivity(SettingsActivity::class.java).setup()
        fun type(id: Int, text: String) = page.get().findViewById<EditText>(id).setText(text)
        type(R.id.ssid, "Z5_2_1234")
        type(R.id.wifiKey, "12345678")
        type(R.id.ftpPassword, "secret")
        type(R.id.ftpPort, "2121")
        type(R.id.storageFolder, "Trip")
        page.get().findViewById<MaterialButtonToggleGroup>(R.id.storageBase).check(R.id.basePictures)
        page.get().findViewById<CheckBox?>(R.id.wpa3).isChecked = true
        page.pause()

        val saved = Settings.load(context)
        assertEquals("Z5_2_1234", saved.ssid)
        assertEquals("12345678", saved.wifiKey)
        assertEquals("secret", saved.ftpPassword)
        assertEquals(2121, saved.ftpPort)
        assertEquals("Pictures/Trip", saved.photoFolder)
        assertTrue(saved.wpa3)
        assertNull("belongs to another network", saved.bssid)
        assertNull(saved.transferProblem())
    }

    @Test
    fun startsSetupOnlyOnAFreshInstall() {
        open()
        val started = shadowOf(main.get()).nextStartedActivity
        assertEquals(SetupActivity::class.java.name, started.component!!.className)

        Settings.save(context, Settings(ssid = "Z5_2_1234", ftpPassword = "secret"))
        val again = Robolectric.buildActivity(MainActivity::class.java).setup()
        assertNull(shadowOf(again.get()).nextStartedActivity)
    }

    @Test
    fun setupCollectsWhatIsNeededToConnect() {
        val setup = Robolectric.buildActivity(SetupActivity::class.java).setup()
        fun type(id: Int, text: String) = setup.get().findViewById<EditText>(id).setText(text)
        fun title() = setup.get().findViewById<TextView>(R.id.title).text.toString()
        fun next() = tap(setup.get().findViewById(R.id.next))

        next()
        next()
        assertEquals("Camera Wi-Fi", title())
        next()
        assertEquals("missing name keeps it on this step", "Camera Wi-Fi", title())
        type(R.id.ssid, "Z5_2_1234")
        type(R.id.wifiKey, "12345678")
        next()
        assertEquals("FTP details", title())
        type(R.id.ftpPassword, "secret")
        next()
        next()

        assertTrue(setup.get().isFinishing)
        val saved = Settings.load(context)
        assertNull(saved.transferProblem())
        assertEquals("NIKON", saved.ftpUser)
        assertFalse(saved.needsSetup)
        assertTrue(saved.awaitingFirstPhoto)
    }

    @Test
    fun skippedSetupDoesNotComeBack() {
        val setup = Robolectric.buildActivity(SetupActivity::class.java).setup()
        tap(setup.get().findViewById(R.id.back))
        assertTrue(setup.get().isFinishing)
        assertFalse(Settings.load(context).needsSetup)
    }

    @Test
    fun showsTheLogTitleOnlyWithALog() {
        open()
        try {
            BridgeState.update { UiState() }
            idle()
            assertEquals(View.GONE, on<View>(R.id.logTitle).visibility)
            BridgeState.log("Bridge started")
            idle()
            assertEquals(View.VISIBLE, on<View>(R.id.logTitle).visibility)
        } finally {
            BridgeState.update { UiState() }
        }
    }

    @Test
    fun showsTheVersionInSettings() {
        val page = Robolectric.buildActivity(SettingsActivity::class.java).setup()
        val version = context.packageManager.getPackageInfo(context.packageName, 0).versionName
        assertEquals("Photo Bridge $version", page.get().findViewById<TextView>(R.id.version).text.toString())
    }

    @Test
    fun keepsTheLastSetupStepsOnScreenUntilAPhotoArrives() {
        val ready = Settings(ssid = "Z5_2_1234", wifiKey = "12345678", ftpPassword = "secret", setupDone = true)
        Settings.save(context, ready.copy(awaitingFirstPhoto = true))
        BridgeState.update { UiState() }
        open()
        try {
            assertEquals(View.VISIBLE, on<View>(R.id.guide).visibility)
            assertTrue(on<TextView>(R.id.guide).text.contains("Auto upload"))

            BridgeState.update { it.copy(running = true, wifi = WifiStatus.CONNECTED) }
            idle()
            assertEquals("Password: secret", on<TextView>(R.id.cameraPassword).text.toString())
            assertEquals(View.VISIBLE, on<View>(R.id.cameraPassword).visibility)

            Settings.save(context, ready)
            BridgeState.update { it.copy(cameraConnected = true, received = 1) }
            idle()
            assertEquals(View.GONE, on<View>(R.id.guide).visibility)
        } finally {
            BridgeState.update { UiState() }
        }
    }

    @Test
    fun hidesTheCameraDetailsOncePhotosArrive() {
        open()
        fun shown(state: UiState): Boolean {
            BridgeState.update { state }
            idle()
            return on<View>(R.id.cameraCard).visibility == View.VISIBLE
        }
        try {
            assertFalse(shown(UiState()))
            assertTrue(shown(UiState(running = true)))
            assertFalse(shown(UiState(running = true, uploading = File("DSC_0001.JPG"))))
            assertFalse(shown(UiState(running = true, received = 1)))
        } finally {
            BridgeState.update { UiState() }
        }
    }

    @Test
    fun opensThePhotoFolder() {
        File(Environment.getExternalStorageDirectory(), "Pictures/Trip").mkdirs()
        Settings.save(context, Settings(storageBase = Settings.PICTURES, storageFolder = "Trip"))
        val page = Robolectric.buildActivity(SettingsActivity::class.java).setup()

        tap(page.get().findViewById(R.id.openFolder))
        val opened = shadowOf(page.get()).nextStartedActivity
        assertEquals("primary:Pictures/Trip", DocumentsContract.getDocumentId(opened.data))

        // Not there until the first photo is saved, so its parent opens instead.
        page.get().findViewById<EditText>(R.id.storageFolder).setText("Later")
        tap(page.get().findViewById(R.id.openFolder))
        assertEquals("primary:Pictures", DocumentsContract.getDocumentId(shadowOf(page.get()).nextStartedActivity.data))
    }

    @Test
    fun keepsTheSavedValueOfAnInvalidField() {
        val page = Robolectric.buildActivity(SettingsActivity::class.java).setup()
        page.get().findViewById<EditText>(R.id.storageFolder).setText("a/b")
        page.get().findViewById<EditText>(R.id.ftpPort).setText("21")
        assertNotNull(page.get().findViewById<TextInputLayout>(R.id.storageFolderLayout).error)
        assertNotNull(page.get().findViewById<TextInputLayout>(R.id.ftpPortLayout).error)
        page.pause()
        assertEquals("DCIM/Nikon", Settings.load(context).photoFolder)
        assertEquals(12345, Settings.load(context).ftpPort)
    }
}
