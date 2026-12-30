package com.hackeresq.photobridge

import android.app.Notification
import android.app.NotificationManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.RectF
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
import androidx.activity.BackEventCompat
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.ViewModelProvider
import com.hackeresq.photobridge.location.LocationShareService
import com.hackeresq.photobridge.location.BluetoothAccess
import com.hackeresq.photobridge.location.PairingStore
import com.hackeresq.photobridge.location.SharePhase
import com.hackeresq.photobridge.location.ShareState
import com.hackeresq.photobridge.remote.CameraControl
import com.hackeresq.photobridge.remote.ExposureSetting
import com.hackeresq.photobridge.remote.ExposureValue
import com.hackeresq.photobridge.remote.CameraPhoto
import com.hackeresq.photobridge.remote.FoundPhotos
import com.hackeresq.photobridge.remote.PastPhotos
import com.hackeresq.photobridge.remote.PastRange
import com.hackeresq.photobridge.remote.PastState
import com.hackeresq.photobridge.remote.RemotePhase
import com.hackeresq.photobridge.remote.RemoteState
import com.hackeresq.photobridge.remote.RemoteViewModel
import com.hackeresq.photobridge.remote.ValuePicker
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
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
import org.robolectric.annotation.GraphicsMode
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

    private fun openRemote() = tap(on(R.id.remote))

    private fun goBack() {
        main.get().onBackPressedDispatcher.onBackPressed()
        idle()
    }

    private fun connected(liveView: Boolean = true) {
        CameraControl.update { RemoteState(RemotePhase.LIVE, liveView = liveView) }
        idle()
    }

    private fun text(id: Int) = on<TextView>(id).text.toString()

    private fun tap(button: Button) {
        button.performClick()
        idle()
    }

    @After
    fun reset() {
        ShadowDialog.reset()
        PastPhotos.screenOpen = false
        PastPhotos.stop()
        CameraControl.screenOpen = false
        CameraControl.update { RemoteState() }
        LocationShareService.update { ShareState() }
    }

    @Test
    fun opensRemoteFromHomeAndGoesBack() {
        open()
        assertEquals("Photo Bridge", on<MaterialToolbar>(R.id.toolbar).title)
        openRemote()
        assertNotNull(find(R.id.liveView))
        assertNull(find(R.id.receive))
        assertEquals(View.GONE, on<View>(R.id.settings).visibility)
        main.recreate()
        idle()
        assertNotNull("also after rotation", find(R.id.liveView))
        assertEquals("Remote", on<MaterialToolbar>(R.id.toolbar).title)
        goBack()
        assertNotNull(find(R.id.receive))
        assertNull(find(R.id.liveView))
        assertEquals(View.VISIBLE, on<View>(R.id.settings).visibility)
        assertNull("nothing was stopped", shadowOf(context as android.app.Application).nextStartedService)
    }

    /** Unlike the button in the app, Android announces its own back button and gesture before going back. */
    @Test
    fun showsTheRightTitleAfterThePhonesBackButton() {
        open()
        val back = main.get().onBackPressedDispatcher
        fun title() = on<MaterialToolbar>(R.id.toolbar).title
        fun start() = back.dispatchOnBackStarted(BackEventCompat(0f, 0f, 0f, BackEventCompat.EDGE_LEFT))
        openRemote()
        start()
        idle()
        back.dispatchOnBackCancelled()
        idle()
        assertEquals("a gesture that was not finished", "Remote", title())
        assertNotNull(find(R.id.liveView))
        repeat(2) {
            start()
            idle()
            back.onBackPressed()
            idle()
            assertEquals("Photo Bridge", title())
            assertNull(on<MaterialToolbar>(R.id.toolbar).navigationIcon)
            assertEquals(View.VISIBLE, on<View>(R.id.settings).visibility)
            assertNotNull(find(R.id.receive))
            openRemote()
            assertEquals("can be opened again", "Remote", title())
        }
    }

    @Test
    fun movesTheReceiveSwitchOnlyOnceItIsOn() {
        open()
        tap(on(R.id.receive))
        assertNotNull(dialog())
        assertFalse(on<CompoundButton>(R.id.receive).isChecked)
        BridgeState.update { UiState(running = true, direct = true) }
        idle()
        assertTrue(on<CompoundButton>(R.id.receive).isChecked)
        BridgeState.update { UiState() }
    }

    @Test
    fun saysWhatReceivingIsDoing() {
        val on = UiState(running = true, direct = true)
        assertEquals("Off", HomeText.receiving(UiState(received = 3)))
        assertEquals("Looking for the camera's Wi-Fi", HomeText.receiving(on.copy(wifi = WifiStatus.SEARCHING)))
        val ftp = on.copy(direct = false)
        assertEquals("Attempting to connect via Wi-Fi (FTP)", HomeText.receiving(ftp.copy(wifi = WifiStatus.SEARCHING)))
        assertEquals("Connected via Wi-Fi (FTP). 3 this session", HomeText.receiving(ftp.copy(wifi = WifiStatus.CONNECTED, received = 3)))
        assertEquals(
            "Camera away, checking now and then. 3 this session",
            HomeText.receiving(on.copy(wifi = WifiStatus.RESTING, received = 3)),
        )
        val joined = on.copy(wifi = WifiStatus.CONNECTED)
        assertEquals("No answer. Trying again. 3 this session", HomeText.receiving(joined.copy(cameraProblem = "No answer.", received = 3)))
        assertEquals("Ready. Shoot as usual.", HomeText.receiving(joined.copy(cameraConnected = true)))
        assertEquals("3 this session", HomeText.receiving(joined.copy(cameraConnected = true, received = 3)))
    }

    @Test
    fun saysWhatLocationSharingIsDoing() {
        fun line(
            on: Boolean = true, paired: Boolean = true, ftp: Boolean = false,
            bridge: UiState = UiState(), share: ShareState = ShareState(), sentAt: String? = null,
        ) = HomeText.location(on, paired, ftp, bridge, share, sentAt)
        val running = UiState(running = true)
        assertEquals("Pair your camera to use this", line(on = false, paired = false))
        assertEquals("Off", line(on = false))
        assertEquals("Paused on Wi-Fi", line(bridge = running))
        assertEquals("Last sent 11:20, paused on Wi-Fi", line(bridge = running, sentAt = "11:20"))
        assertEquals("Not while receiving over FTP", line(on = false, ftp = true, bridge = running))
        assertEquals("Looking for the camera", line(share = ShareState(phase = SharePhase.LOOKING)))
        assertEquals("Last sent 11:20", line(share = ShareState(phase = SharePhase.SHARING), sentAt = "11:20"))
        assertEquals("Turned off.", line(share = ShareState(problem = "Turned off.")))
        assertTrue(line().startsWith("Not sent yet."))
    }

    @Test
    fun switchesLocationSharingFromHome() {
        open()
        shadowOf(context as android.app.Application).run { while (nextStartedService != null) Unit }
        BridgeState.update { UiState(running = true, direct = true) }
        idle()
        try {
            assertTrue("on by default", on<CompoundButton>(R.id.location).isChecked)
            on<CompoundButton>(R.id.location).performClick()
            idle()
            assertFalse(Settings.load(context).shareLocation)
            assertEquals("Off", text(R.id.locationStatus))
            on<CompoundButton>(R.id.location).performClick()
            idle()
            assertTrue(Settings.load(context).shareLocation)
            assertEquals("Paused on Wi-Fi", text(R.id.locationStatus))
        } finally {
            BridgeState.update { UiState() }
        }
    }

    @Test
    fun suggestsPairingFirst() {
        open(paired = false)
        assertFalse(on<CompoundButton>(R.id.location).isChecked)
        on<View>(R.id.location).performClick()
        idle()
        assertFalse("not before it is paired", on<CompoundButton>(R.id.location).isChecked)
        assertEquals("not optional", View.GONE, dialog()!!.getButton(AlertDialog.BUTTON_NEUTRAL).visibility)
        tap(dialog()!!.getButton(AlertDialog.BUTTON_NEGATIVE))

        tap(on(R.id.receive))
        tap(dialog()!!.getButton(AlertDialog.BUTTON_POSITIVE))
        val opened = shadowOf(main.get()).nextStartedActivity
        assertEquals(SettingsActivity::class.java.name, opened.component!!.className)

        openRemote()
        tap(on(R.id.connect))
        tap(dialog()!!.getButton(AlertDialog.BUTTON_NEUTRAL))
        assertTrue(Settings.load(context).skipPairing)
        assertNotNull("goes on to the instructions", dialog()!!.findViewById<View>(R.id.dontShowAgain))
    }

    @Test
    fun showsTheControlsOnlyWhileConnected() {
        open()
        openRemote()
        fun shown(id: Int) = on<View>(id).visibility == View.VISIBLE
        assertTrue(shown(R.id.connect) && shown(R.id.guideCard))
        assertFalse(shown(R.id.controls) || shown(R.id.picture))
        connected()
        assertTrue(shown(R.id.controls) && shown(R.id.picture))
        assertFalse(shown(R.id.connect) || shown(R.id.guideCard))
        connected(liveView = false)
        assertTrue(shown(R.id.controls) && shown(R.id.guideCard))
        assertFalse(shown(R.id.picture))
        assertEquals("Live view is off", text(R.id.guideTitle))
    }

    @Test
    fun changesTheExposureDuringLiveView() {
        open()
        openRemote()
        connected()
        assertEquals(View.GONE, on<View>(R.id.exposure).visibility)
        CameraControl.exposure.value = mapOf(
            ExposureSetting.ISO to ExposureValue("iso", "200", listOf("100", "200", "400")),
            ExposureSetting.APERTURE to ExposureValue("f-number", "f/4", emptyList()),
            ExposureSetting.COMPENSATION to ExposureValue("exposurecompensation", "0", listOf("-1", "0", "1")),
        )
        idle()
        val group = on<MaterialButtonToggleGroup>(R.id.exposure)
        assertEquals("ISO\n200", text(R.id.iso))
        assertFalse("the camera decides", on<View>(R.id.aperture).isEnabled)
        assertEquals("the first that can be changed", R.id.iso, group.checkedButtonId)
        val values = on<ValuePicker>(R.id.exposureValues)
        assertEquals(3, values.adapter!!.itemCount)
        values.onChoose(2)
        idle()
        assertEquals(ExposureSetting.ISO to "400", CameraControl.pendingExposure.get())
        assertEquals("ISO\n400", text(R.id.iso))
        on<View>(R.id.compensation).performClick()
        values.onChoose(0)
        idle()
        assertEquals(ExposureSetting.COMPENSATION to "-1", CameraControl.pendingExposure.get())
        CameraControl.exposure.value = mapOf(ExposureSetting.ISO to ExposureValue("iso", "200", emptyList()))
        idle()
        assertEquals("nothing left to choose", View.GONE, values.visibility)
        CameraControl.clearPicture()
        idle()
        assertEquals(View.GONE, group.visibility)
    }

    @Test
    fun keepsTheTimerChoiceAfterRotation() {
        open()
        openRemote()
        connected()
        repeat(2) { tap(on(R.id.timer)) }
        assertEquals("5 s", text(R.id.timer))
        main.recreate()
        idle()
        assertEquals("5 s", text(R.id.timer))
        repeat(2) { tap(on(R.id.timer)) }
        assertEquals("Timer", text(R.id.timer))
        assertFalse(on<MaterialButton>(R.id.timer).isChecked)
    }

    @Test
    fun showsInstructionsBeforeConnecting() {
        Settings.save(context, Settings(useFtp = true))
        open()
        tap(on(R.id.receive))
        val steps = dialog()!!.findViewById<TextView>(R.id.steps)!!.text
        assertTrue(steps.startsWith("1. Wake the camera"))
        tap(dialog()!!.getButton(AlertDialog.BUTTON_NEGATIVE))
        assertNull(dialog())
        assertFalse(Settings.load(context).skipInstructions)

        Settings.save(context, Settings())
        tap(on(R.id.receive))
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
        openRemote()
        assertTrue(CameraControl.wantsLiveView)
        goBack()
        assertFalse(CameraControl.wantsLiveView)
    }

    @Test
    fun remembersNotToShowInstructionsAgain() {
        open()
        openRemote()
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
    fun asksForWhatBackgroundSharingNeeds() {
        val page = Robolectric.buildActivity(SettingsActivity::class.java).setup()
        val switch = page.get().findViewById<CompoundButton>(R.id.backgroundSharing)
        assertFalse(switch.isChecked)
        switch.performClick()
        idle()
        assertFalse("needs pairing first", switch.isChecked)
        assertFalse(Settings.load(context).backgroundSharing)

        PairingStore(context).pairedWith("Z5_2_1234567")
        shadowOf(context as android.app.Application).grantPermissions(*BluetoothAccess.NEEDED)
        switch.performClick()
        idle()
        assertTrue(switch.isChecked)
        dialog()!!.getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
        idle()
        assertFalse(switch.isChecked)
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
        val asking = UiState(running = true, direct = true, wifi = WifiStatus.SEARCHING, bluetooth = BluetoothStep.LOOKING)
        assertEquals(CameraLinkStatus(bluetooth, false, null), status(asking))
        assertEquals(CameraLinkStatus(bluetooth, true, 80), status(asking.copy(bluetooth = BluetoothStep.CONNECTED)))
        assertEquals(CameraLinkStatus(wifi, false, null), status(asking.copy(bluetooth = null)))
        assertEquals(CameraLinkStatus(wifi, false, null), status(asking.copy(wifi = WifiStatus.CONNECTED)))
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
        fun shown(id: Int) = page.get().findViewById<TextView>(id).text.toString()
        fun steps() = page.get().findViewById<View>(R.id.pairSteps).visibility
        assertEquals("Pair with camera", shown(R.id.pair))
        assertEquals(View.VISIBLE, steps())

        LocationShareService.update { ShareState(phase = SharePhase.PAIRING, pairOnly = true) }
        idle()
        assertEquals("Cancel", shown(R.id.pair))

        store.pairedWith("Z5_2_1234567")
        LocationShareService.update { ShareState() }
        idle()
        assertEquals("Paired with Z5_2_1234567", shown(R.id.pairStatus))
        assertEquals("Pair again", shown(R.id.pair))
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
            assertEquals("no more steps", "Photos show up here", text(R.id.guideTitle))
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
    fun leavesReceivingOffForPastPhotos() {
        open()
        val app = shadowOf(context as android.app.Application)
        try {
            BridgeState.update { UiState(running = true, direct = true, onlyPast = true, cameraConnected = true) }
            idle()
            assertFalse(on<CompoundButton>(R.id.receive).isChecked)
            assertEquals("Off", text(R.id.receiveStatus))

            on<View>(R.id.pastRow).performClick()
            idle()
            CameraControl.update { RemoteState(RemotePhase.LIVE) }
            while (app.nextStartedService != null) Unit
            goBack()
            assertEquals("com.hackeresq.photobridge.STOP", app.nextStartedService?.action)
        } finally {
            BridgeState.update { UiState() }
        }
    }

    @Test
    fun getsPastPhotos() {
        open()
        on<View>(R.id.pastRow).performClick()
        idle()
        fun shown(id: Int) = on<View>(id).visibility == View.VISIBLE
        try {
            assertEquals("Past photos", on<MaterialToolbar>(R.id.toolbar).title)
            assertEquals("2", text(R.id.amount))
            assertEquals("Not connected", text(R.id.title))
            assertEquals("Connect and find photos", text(R.id.action))

            tap(on(R.id.days))
            tap(on(R.id.more))
            assertEquals(PastRange(3, PastRange.Unit.DAYS), PastPhotos.state.value.range)
            assertEquals("3", text(R.id.amount))
            assertTrue(on<MaterialButton>(R.id.days).isChecked)
            on<EditText>(R.id.amount).setText("12")
            idle()
            assertEquals(PastRange(12, PastRange.Unit.DAYS), PastPhotos.state.value.range)
            tap(on(R.id.last30))
            assertEquals(PastRange(30, PastRange.Unit.MINUTES), PastPhotos.state.value.range)
            assertEquals("30", text(R.id.amount))
            assertTrue(on<MaterialButton>(R.id.last30).isChecked)

            BridgeState.update { UiState(running = true, direct = true, cameraConnected = true) }
            idle()
            assertEquals("Looking for photos", text(R.id.title))
            assertFalse(on<View>(R.id.action).isEnabled)
            val photo = CameraPhoto("", "DSC_0001.JPG", 1)
            PastPhotos.found(PastPhotos.state.value.range, FoundPhotos(listOf(photo), 0))
            idle()
            assertEquals("Get 1 photo", text(R.id.action))
            tap(on(R.id.action))
            assertTrue(shown(R.id.stop))
            assertFalse(shown(R.id.choice))
            main.recreate()
            idle()
            assertEquals("Past photos", on<MaterialToolbar>(R.id.toolbar).title)
            assertEquals("0 of 1 photo", text(R.id.title))
            PastPhotos.finished(photo, saved = true)
            idle()
            assertEquals("1 photo saved", text(R.id.title))
            tap(on(R.id.action))
            assertEquals("Photo Bridge", on<MaterialToolbar>(R.id.toolbar).title)
            assertEquals(PastState.Step.CHOOSING, PastPhotos.state.value.step)
        } finally {
            BridgeState.update { UiState() }
        }
    }

    @Test
    fun leavesTheVolumeButtonsAloneWhenNotConnected() {
        open()
        openRemote()
        val remote = ViewModelProvider(main.get())[RemoteViewModel::class.java]
        assertFalse(remote.usesShutterButtons)
        remote.takePhoto()
        assertNull(remote.state.value.countdown)
    }

    @Test
    fun hidesTheCameraDetailsOncePhotosArrive() {
        Settings.save(context, Settings(useFtp = true, setupDone = true, awaitingFirstPhoto = true))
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
            Settings.save(context, Settings(useFtp = true, setupDone = true))
            assertFalse("only while setting up", shown(UiState(running = true, wifi = WifiStatus.SEARCHING)))
            assertEquals("Attempting to connect via Wi-Fi (FTP)", text(R.id.guide))
        } finally {
            BridgeState.update { UiState() }
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun fillsTheFrameWithThePhoto() {
        fun shown(width: Int, height: Int) = RectF(0f, 0f, width.toFloat(), height.toFloat())
            .also { FilledPhotoView.matrix(width, height, 300, 200).mapRect(it) }
        assertEquals("fits exactly", RectF(0f, 0f, 300f, 200f), shown(600, 400))
        assertEquals("a portrait, from near the top", RectF(0f, -25f, 300f, 425f), shown(400, 600))
        assertEquals("a panorama, from the middle", RectF(-50f, 0f, 350f, 200f), shown(800, 400))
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
