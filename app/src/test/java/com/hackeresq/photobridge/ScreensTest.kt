package com.hackeresq.photobridge

import android.app.Notification
import android.app.NotificationManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.os.Environment
import android.os.Looper
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.CompoundButton
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.ViewModelProvider
import com.hackeresq.photobridge.location.LocationShareService
import com.hackeresq.photobridge.location.PairingStore
import com.hackeresq.photobridge.location.SharePhase
import com.hackeresq.photobridge.location.ShareState
import com.hackeresq.photobridge.remote.CameraControl
import com.hackeresq.photobridge.remote.RemoteViewModel
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.textfield.TextInputLayout
import org.junit.After
import com.hackeresq.photobridge.remote.ExposureSetting
import com.hackeresq.photobridge.remote.ExposureValue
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

    private fun open(paired: Boolean = true) {
        if (paired) PairingStore(context).pairedWith("Z5_2_1234567")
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
    fun reset() {
        ShadowDialog.reset()
        CameraControl.screenOpen = false
        LocationShareService.update { ShareState() }
    }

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
    fun leavesPairingOutOfLocationMode() {
        open()
        choose(R.id.modeLocation)
        assertEquals(context.getString(R.string.share_start), on<Button>(R.id.share).text)
        assertFalse("only in settings", on<TextView>(R.id.guide).text.contains("Start pairing"))
        choose(R.id.modeTransfer)
        assertNull(find(R.id.share)?.takeIf { it is Button && it.text == context.getString(R.string.share_start) })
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
        Settings.save(context, Settings(useFtp = true))
        open()
        tap(on(R.id.startStop))
        val steps = dialog()!!.findViewById<TextView>(R.id.steps)!!.text
        assertTrue(steps.startsWith("1. Wake the camera"))
        tap(dialog()!!.getButton(AlertDialog.BUTTON_NEGATIVE))
        assertNull(dialog())
        assertFalse(Settings.load(context).skipInstructions)

        Settings.save(context, Settings())
        tap(on(R.id.startStop))
        assertTrue(dialog()!!.findViewById<TextView>(R.id.steps)!!.text.contains("Connect to smart device"))
    }

    @Test
    fun asksForFtpDetailsOnlyWhenTheyAreUsed() {
        val page = Robolectric.buildActivity(SettingsActivity::class.java).setup()
        fun ftpShown() = page.get().findViewById<View>(R.id.ftpTitle).visibility == View.VISIBLE &&
            page.get().findViewById<View>(R.id.ftpUser).isShown
        assertFalse(ftpShown())
        page.get().findViewById<MaterialButtonToggleGroup>(R.id.transferMethod).check(R.id.methodFtp)
        idle()
        assertTrue(ftpShown())
        page.pause()
        assertTrue(Settings.load(context).useFtp)

        val ready = Settings(ssid = "Z5_2_1234", wifiKey = "12345678")
        assertNull(ready.transferProblem())
        assertNotNull(ready.copy(useFtp = true).transferProblem())
    }

    @Test
    fun setsUpFtpWhenThatIsChosen() {
        Settings.save(context, Settings(useFtp = true, ssid = "Z5_2_1234", wifiKey = "12345678"))
        val setup = Robolectric.buildActivity(SetupActivity::class.java).setup()
        repeat(3) { tap(setup.get().findViewById(R.id.next)) }
        assertEquals("FTP details", setup.get().findViewById<TextView>(R.id.title).text.toString())
        setup.get().findViewById<EditText>(R.id.ftpPassword).setText("secret")
        repeat(2) { tap(setup.get().findViewById(R.id.next)) }
        assertTrue(setup.get().isFinishing)
        assertNull(Settings.load(context).transferProblem())
    }

    @Test
    fun showsLiveViewOnlyWhileRemoteIsOpen() {
        open()
        assertFalse(CameraControl.wantsLiveView)
        choose(R.id.modeRemote)
        assertTrue(CameraControl.wantsLiveView)
        choose(R.id.modeTransfer)
        assertFalse(CameraControl.wantsLiveView)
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
        page.get().findViewById<CompoundButton>(R.id.tagLocation).isChecked = true
        page.pause()

        val saved = Settings.load(context)
        assertEquals("Z5_2_1234", saved.ssid)
        assertEquals("12345678", saved.wifiKey)
        assertEquals("secret", saved.ftpPassword)
        assertEquals(2121, saved.ftpPort)
        assertEquals("Pictures/Trip", saved.photoFolder)
        assertTrue(saved.wpa3)
        assertTrue(saved.tagLocation)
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
        assertEquals("Almost done", title())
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
    fun suggestsPairingBeforeConnecting() {
        open(paired = false)
        choose(R.id.modeLocation)
        tap(on(R.id.share))
        assertNotNull(dialog())
        assertEquals("not optional", View.GONE, dialog()!!.getButton(AlertDialog.BUTTON_NEUTRAL).visibility)
        tap(dialog()!!.getButton(AlertDialog.BUTTON_POSITIVE))
        assertEquals(SettingsActivity::class.java.name, shadowOf(main.get()).nextStartedActivity.component!!.className)

        choose(R.id.modeRemote)
        tap(on(R.id.connect))
        tap(dialog()!!.getButton(AlertDialog.BUTTON_NEUTRAL))
        assertTrue(Settings.load(context).skipPairing)
        assertNotNull("goes on to the instructions", dialog()!!.findViewById<View>(R.id.dontShowAgain))
    }

    @Test
    fun closesSettingsOnceGuidedPairingIsDone() {
        val page = Robolectric.buildActivity(SettingsActivity::class.java, SettingsActivity.pairing(context)).setup()
        idle()
        LocationShareService.update { ShareState(phase = SharePhase.PAIRING, pairOnly = true) }
        idle()
        assertFalse(page.get().isFinishing)
        PairingStore(context).pairedWith("Z5_2_1234567")
        LocationShareService.update { ShareState(pairOnly = true) }
        idle()
        assertTrue(page.get().isFinishing)
    }

    @Test
    fun showsTheBridgeStatusInRemote() {
        open()
        choose(R.id.modeRemote)
        fun text(id: Int) = on<TextView>(id).text.toString()
        assertEquals("Wi-Fi: bridge is off", text(R.id.statusWifi))
        assertEquals(View.GONE, on<View>(R.id.statusLocation).visibility)
        BridgeState.update {
            UiState(
                running = true, direct = true, wifi = WifiStatus.CONNECTED, cameraConnected = true, received = 2,
            )
        }
        LocationShareService.update { ShareState(phase = SharePhase.SHARING, lastSent = 1_766_600_000_000, automatic = true) }
        idle()
        assertEquals("Wi-Fi: joined the camera's network", text(R.id.statusWifi))
        assertEquals("Camera: connected", text(R.id.statusCamera))
        assertEquals("Received this session: 2", text(R.id.statusCount))
        assertTrue(text(R.id.statusLocation).startsWith("Location: sharing"))
        BridgeState.update { UiState() }
    }

    @Test
    fun sharesLocationUnlessTurnedOff() {
        assertTrue(Settings.load(context).shareLocation)
        val page = Robolectric.buildActivity(SettingsActivity::class.java).setup()
        page.get().findViewById<CompoundButton>(R.id.shareLocation).isChecked = false
        page.pause()
        assertFalse(Settings.load(context).shareLocation)
    }

    @Test
    fun startsSharingByItselfOnlyWhenTheCameraIsFree() {
        fun starts(settings: Settings = Settings(), bridge: UiState = UiState()) =
            LocationShareService.shouldStartAutomatically(settings, bridge)
        assertTrue(starts())
        assertFalse(starts(Settings(shareLocation = false)))
        assertFalse(starts(Settings(useFtp = true)))
        assertFalse(starts(bridge = UiState(running = true)))
    }

    @Test
    fun automaticSharingGoesOnInOtherModes() {
        LocationShareService.update { ShareState(phase = SharePhase.SHARING, automatic = true) }
        open()
        assertNotNull("opens in Transfer as usual", find(R.id.startStop))
        choose(R.id.modeRemote)
        assertNull("not stopped", shadowOf(context as android.app.Application).nextStartedService)
    }

    @Test
    fun showsTheConnectionNextToSettings() {
        val sharing = ShareState(phase = SharePhase.SHARING, connected = true)
        val off = ShareState()
        fun status(bridge: UiState = UiState(), share: ShareState = off) = CameraLinkStatus.of(bridge, share, 80)
        val none = CameraLinkStatus.Kind.NONE
        val bluetooth = CameraLinkStatus.Kind.BLUETOOTH
        val wifi = CameraLinkStatus.Kind.WIFI
        assertEquals(CameraLinkStatus(none, false, null), status())
        assertEquals(CameraLinkStatus(bluetooth, true, 80), status(share = sharing))
        assertEquals(CameraLinkStatus(bluetooth, false, null), status(share = ShareState(phase = SharePhase.LOOKING)))
        val direct = UiState(running = true, direct = true, wifi = WifiStatus.CONNECTED)
        assertEquals("joined, but no answer yet", CameraLinkStatus(wifi, false, null), status(direct))
        assertEquals(CameraLinkStatus(wifi, true, 80), status(direct.copy(cameraConnected = true)))
        val ftp = UiState(running = true, wifi = WifiStatus.CONNECTED)
        assertEquals("FTP does not tell the battery", CameraLinkStatus(wifi, true, null), status(ftp))

        LocationShareService.update { sharing }
        CameraBattery.percent.value = 80
        open()
        assertEquals("80%", on<TextView>(R.id.connection).text.toString())
        LocationShareService.update { off }
        idle()
        assertEquals("", on<TextView>(R.id.connection).text.toString())
        assertEquals("Not connected to the camera", on<TextView>(R.id.connection).contentDescription)
        CameraBattery.percent.value = null
    }

    @Test
    fun changesTheExposureDuringLiveView() {
        open()
        choose(R.id.modeRemote)
        assertEquals(View.GONE, on<View>(R.id.exposure).visibility)
        val iso = ExposureValue("iso", "200", listOf("100", "200", "400"))
        CameraControl.exposure.value = mapOf(
            ExposureSetting.ISO to iso,
            ExposureSetting.APERTURE to ExposureValue("f-number", "f/4", emptyList()),
        )
        idle()
        assertEquals("ISO\n200", on<TextView>(R.id.iso).text.toString())
        assertFalse("the camera decides", on<View>(R.id.aperture).isEnabled)
        assertEquals(View.GONE, on<View>(R.id.exposureAdjust).visibility)
        on<View>(R.id.iso).performClick()
        assertEquals(View.VISIBLE, on<View>(R.id.exposureAdjust).visibility)
        on<View>(R.id.exposureHigher).performClick()
        idle()
        assertEquals(ExposureSetting.ISO to "400", CameraControl.pendingExposure.get())
        assertEquals("ISO\n400", on<TextView>(R.id.iso).text.toString())
        CameraControl.clearPicture()
        idle()
        assertEquals(View.GONE, on<View>(R.id.exposure).visibility)
        assertEquals(View.GONE, on<View>(R.id.exposureAdjust).visibility)
    }

    @Test
    fun warnsOnceAboutALowCameraBattery() {
        val shown = shadowOf(context.getSystemService(android.app.NotificationManager::class.java))
        listOf(16, 15, 12).forEach { CameraBattery.report(context, it) }
        assertEquals(1, shown.size())
        context.getSystemService(android.app.NotificationManager::class.java).cancelAll()
        CameraBattery.report(context, 10)
        assertEquals("not again", 0, shown.size())
        listOf(90, 14).forEach { CameraBattery.report(context, it) }
        assertEquals("a new battery", 1, shown.size())
        CameraBattery.percent.value = null
    }

    @Test
    fun offersPairingInSettings() {
        val store = PairingStore(context)
        val page = Robolectric.buildActivity(SettingsActivity::class.java).setup()
        idle()
        fun text(id: Int) = page.get().findViewById<TextView>(id).text.toString()
        fun steps() = page.get().findViewById<View>(R.id.pairSteps).visibility
        assertEquals("Pair with camera", text(R.id.pair))
        assertEquals(View.VISIBLE, steps())

        LocationShareService.update { ShareState(phase = SharePhase.PAIRING, pairOnly = true) }
        idle()
        assertEquals("Cancel", text(R.id.pair))

        store.pairedWith("Z5_2_1234567")
        LocationShareService.update { ShareState() }
        idle()
        assertEquals("Paired with Z5_2_1234567", text(R.id.pairStatus))
        assertEquals("Pair again", text(R.id.pair))
        assertEquals(View.GONE, steps())
    }

    @Test
    fun showsTheVersionInSettings() {
        val page = Robolectric.buildActivity(SettingsActivity::class.java).setup()
        val version = context.packageManager.getPackageInfo(context.packageName, 0).versionName
        assertEquals("Photo Bridge $version", page.get().findViewById<TextView>(R.id.version).text.toString())
    }

    @Test
    fun keepsTheLastSetupStepsOnScreenUntilAPhotoArrives() {
        val ready = Settings(ssid = "Z5_2_1234", wifiKey = "12345678", ftpPassword = "secret", setupDone = true, useFtp = true)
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
    fun opensAndSharesTheLastPhoto() {
        open()
        shadowOf(main.get()).nextStartedActivity // setup
        try {
            val details = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, "DSC_1.JPG")
                put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
            }
            val photo = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, details)!!
            BridgeState.update { UiState(running = true, received = 1, lastName = "DSC_1.JPG", lastUri = photo) }
            idle()
            on<View>(R.id.lastImage).performClick()
            val view = shadowOf(main.get()).nextStartedActivity
            assertEquals(Intent.ACTION_VIEW, view.action)
            assertEquals(photo, view.data)
            assertEquals(View.VISIBLE, on<View>(R.id.share).visibility)
            tap(on(R.id.share))
            assertEquals(Intent.ACTION_CHOOSER, shadowOf(main.get()).nextStartedActivity.action)
        } finally {
            BridgeState.update { UiState() }
        }
    }

    @Test
    fun tellsAboutPhotosUntilTheyArrive() {
        val shown = shadowOf(context.getSystemService(NotificationManager::class.java))
        val problems = ProblemNotifier(context)
        problems.photoFailed("DSC_1.JPG")
        problems.photoFailed("DSC_2.JPG")
        val text = shown.allNotifications.single().extras.getCharSequence(Notification.EXTRA_TEXT).toString()
        assertTrue(text.contains("DSC_1.JPG, DSC_2.JPG"))
        problems.photoArrived("DSC_1.JPG")
        problems.photoArrived("DSC_2.JPG")
        assertEquals(0, shown.size())
    }

    @Test
    fun keepsTheTimerChoiceAfterRotation() {
        open()
        choose(R.id.modeRemote)
        on<MaterialButtonToggleGroup>(R.id.timer).check(R.id.timer5)
        main.recreate()
        idle()
        assertEquals(R.id.timer5, on<MaterialButtonToggleGroup>(R.id.timer).checkedButtonId)
    }

    @Test
    fun leavesTheVolumeButtonsAloneWhenNotConnected() {
        open()
        choose(R.id.modeRemote)
        val remote = ViewModelProvider(main.get())[RemoteViewModel::class.java]
        assertFalse(remote.usesShutterButtons)
        remote.takePhoto()
        assertNull(remote.state.value.countdown)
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
