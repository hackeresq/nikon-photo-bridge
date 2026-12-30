package com.hackeresq.photobridge.location

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.ParcelUuid
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import com.hackeresq.photobridge.CameraBattery
import com.hackeresq.photobridge.CameraNetwork
import java.io.IOException
import java.time.ZoneId
import java.util.UUID
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** The camera turned something down, or pairing did not work out. Trying again needs the user. */
class CameraRefused(message: String) : Exception(message)

private fun uuid(short: String) = UUID.fromString("0000$short-3dd4-4255-8d62-6dc7b9bd5561")
private val SERVICE = uuid("de00")
private val PAIR = uuid("2000")
private val NAME = uuid("2002")
private val WIFI_DETAILS = uuid("2004")
private val CONNECTION = uuid("2005")
private val CLOCK = uuid("2006")
private val LOCATION = uuid("2007")
private val STATUS = uuid("2008")
private val FEATURES = uuid("2009")
private val BATTERY = uuid("2a19")

/** Channels on which the camera reports back, and whether it wants each report confirmed. */
private val REPORTS = mapOf(uuid("200a") to false, uuid("2020") to true, uuid("2021") to true)
private val SUBSCRIPTION = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
/** Marks broadcasts by Nikon devices. */
internal const val NIKON = 0x0399

class FoundCamera(val device: BluetoothDevice, val name: String?)

/** Finds and pairs the camera. Callers hold the Bluetooth and location permissions. */
@SuppressLint("MissingPermission")
class CameraFinder(context: Context, private val log: (String) -> Unit) {
    // Outlives the service this is used from. Android removes a service's own receivers when it ends, and
    // removing them again would crash the app.
    private val context = context.applicationContext
    private val adapter: BluetoothAdapter? = context.getSystemService(BluetoothManager::class.java)?.adapter

    val switchedOn: Boolean get() = adapter?.isEnabled == true

    /** Waits for the camera this phone is paired with, using little power after the first minute. */
    suspend fun findPaired(identity: PhoneIdentity, name: String?): FoundCamera {
        // Android only keeps scanning with the screen off if it can do the filtering, so ask it for
        // anything from Nikon and pick the right camera here.
        val filters = listOf(
            ScanFilter.Builder().setManufacturerData(NIKON, byteArrayOf()).build(),
            ScanFilter.Builder().setServiceUuid(ParcelUuid(SERVICE)).build(),
        )
        val started = SystemClock.elapsedRealtime()
        val seen = mutableSetOf<String>()
        val accept = { result: ScanResult ->
            val wanted = result.scanRecord?.getManufacturerSpecificData(NIKON)
            val itsName = nameOf(result)
            val match = match(wanted, itsName, identity, name) { isBonded(itsName) }
            val summary = "Saw a Nikon camera: phone ID " +
                (if (wanted == null) "missing" else if (match == Match.ID) "matches" else "differs") +
                ", name " + (if (itsName == null) "missing" else if (match == Match.NAME) "matches" else "not compared or different")
            if (seen.add(summary)) log(summary)
            match == Match.ID || match == Match.NAME ||
                (match == Match.UNSURE && SystemClock.elapsedRealtime() - started > 10_000)
        }
        scan(filters, ScanSettings.SCAN_MODE_LOW_LATENCY, 60_000, accept)?.let { return it }
        log("Camera not seen yet, still looking with less power")
        while (true) {
            // Android quietly demotes scans that run for half an hour, so start a new one before that.
            scan(filters, ScanSettings.SCAN_MODE_LOW_POWER, 20 * 60_000, accept)?.let { return it }
        }
    }

    /** Looks for a camera that is ready to pair. */
    suspend fun findNew(): FoundCamera? {
        val filters = listOf(ScanFilter.Builder().setServiceUuid(ParcelUuid(SERVICE)).build())
        val started = SystemClock.elapsedRealtime()
        return scan(filters, ScanSettings.SCAN_MODE_LOW_LATENCY, 60_000) { result ->
            // A camera asking for another phone may still accept this one, but prefer one that is not.
            val wantsAnother = result.scanRecord?.getManufacturerSpecificData(NIKON) != null
            !wantsAnother || SystemClock.elapsedRealtime() - started > 15_000
        }
    }

    private suspend fun scan(
        filters: List<ScanFilter>, mode: Int, timeoutMs: Long, accept: (ScanResult) -> Boolean,
    ): FoundCamera? {
        val scanner = adapter?.bluetoothLeScanner ?: throw IOException("Bluetooth is off")
        val results = Channel<Result<ScanResult>>(Channel.UNLIMITED)
        val callback = object : ScanCallback() {
            override fun onScanResult(type: Int, result: ScanResult) {
                results.trySend(Result.success(result))
            }

            override fun onScanFailed(error: Int) {
                results.trySend(Result.failure(IOException("Bluetooth scan failed ($error)")))
            }
        }
        scanner.startScan(filters, ScanSettings.Builder().setScanMode(mode).build(), callback)
        try {
            return withTimeoutOrNull(timeoutMs) {
                var found: ScanResult
                do found = results.receive().getOrThrow() while (!accept(found))
                val wants = found.scanRecord?.getManufacturerSpecificData(NIKON)
                log("Found a camera, looking for ${if (wants == null) "any phone" else "a known phone"}")
                FoundCamera(found.device, nameOf(found))
            }
        } finally {
            if (adapter.isEnabled) runCatching { scanner.stopScan(callback) }
        }
    }

    /** Some cameras fill up the name with zero bytes. */
    private fun nameOf(result: ScanResult): String? =
        (result.scanRecord?.deviceName ?: result.device.name)?.trim('\u0000', ' ')?.ifEmpty { null }

    fun isBonded(name: String?) = adapter?.bondedDevices.orEmpty().any { sameName(it.name, name) }

    /**
     * Removes the camera from Android's paired devices. A camera that is pairing waits for Android to
     * pair as well, which does not happen while Android still has the camera from an earlier time.
     */
    suspend fun forget(name: String?) {
        val old = adapter?.bondedDevices.orEmpty().filter { sameName(it.name, name) }
        // Android has no public way to do this, so it may stop working in a later version.
        for (device in old) runCatching { device.javaClass.getMethod("removeBond").invoke(device) }
        withTimeoutOrNull(5_000) { while (isBonded(name)) delay(200) }
        if (isBonded(name)) {
            throw CameraRefused(
                "Android still has an old pairing with the camera. Open Android's Bluetooth settings, " +
                    "forget the camera there, then start pairing on the camera again.",
            )
        }
        log("Removed the old Android pairing")
    }

    /**
     * Pairs in Android's own Bluetooth settings. The camera does this under a second address that
     * only shows up after the handshake, so it has to be looked for by name.
     */
    suspend fun bond(name: String?) {
        val adapter = adapter ?: throw IOException("Bluetooth is off")
        val events = Channel<Intent>(Channel.UNLIMITED)
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                events.trySend(intent)
            }
        }
        val filter = IntentFilter().apply {
            addAction(BluetoothDevice.ACTION_FOUND)
            addAction(BluetoothDevice.ACTION_NAME_CHANGED)
            addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED)
            addAction(BluetoothAdapter.ACTION_DISCOVERY_FINISHED)
        }
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
        try {
            adapter.startDiscovery()
            var camera: BluetoothDevice? = null
            val done = withTimeoutOrNull(BOND_TIMEOUT_MS) {
                while (true) {
                    val event = events.receive()
                    val device = IntentCompat.getParcelableExtra(
                        event, BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java,
                    )
                    when (event.action) {
                        BluetoothAdapter.ACTION_DISCOVERY_FINISHED -> if (camera == null) {
                            delay(1_000)
                            adapter.startDiscovery()
                        }
                        BluetoothDevice.ACTION_BOND_STATE_CHANGED -> if (device == camera && device != null) {
                            when (event.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.ERROR)) {
                                BluetoothDevice.BOND_BONDED -> return@withTimeoutOrNull
                                BluetoothDevice.BOND_NONE -> throw CameraRefused(
                                    "Pairing was not confirmed. Try again, and accept the code on both the phone and the camera.",
                                )
                            }
                        }
                        else -> {
                            val seen = event.getStringExtra(BluetoothDevice.EXTRA_NAME) ?: device?.name
                            if (camera == null && device != null && sameName(seen, name)) {
                                log("Camera is ready to pair")
                                camera = device
                                adapter.cancelDiscovery()
                                if (device.bondState == BluetoothDevice.BOND_BONDED) return@withTimeoutOrNull
                                if (!device.createBond()) throw IOException("Android could not start pairing")
                            }
                        }
                    }
                }
            }
            if (done == null) throw CameraRefused("Pairing took too long. Start pairing on the camera again.")
            log("Paired")
        } finally {
            adapter.cancelDiscovery()
            context.unregisterReceiver(receiver)
        }
    }

    enum class Match { ID, NAME, UNSURE, OTHER }

    companion object {
        private const val BOND_TIMEOUT_MS = 90_000L

        /**
         * Whether a camera is the paired one. It broadcasts the ID of the phone it [wanted], but
         * that can be an earlier one, so its name counts as well. [savedName] is missing for cameras
         * paired with an older version of the app.
         */
        fun match(
            wanted: ByteArray?, name: String?, identity: PhoneIdentity, savedName: String?, bonded: () -> Boolean,
        ): Match = when {
            wanted != null && wanted.size >= 4 && wanted.copyOf(4).contentEquals(identity.broadcast) -> Match.ID
            name == null -> Match.UNSURE
            sameName(name, savedName) || (savedName == null && bonded()) -> Match.NAME
            else -> Match.OTHER
        }

        /** Bluetooth sometimes cuts a name short. */
        fun sameName(one: String?, other: String?): Boolean {
            if (one.isNullOrBlank() || other.isNullOrBlank()) return false
            val (short, long) = listOf(one.trim().lowercase(), other.trim().lowercase()).sortedBy { it.length }
            return short == long || (short.length >= 4 && long.startsWith(short))
        }
    }
}

/** An open Bluetooth connection to the camera. Every call fails with an IOException once it drops. */
@SuppressLint("MissingPermission")
class CameraConnection private constructor(private val log: (String) -> Unit) : BluetoothGattCallback() {
    private class Done(val what: Any, val status: Int, val bytes: ByteArray? = null)

    private val done = Channel<Done>(Channel.UNLIMITED)
    private val pairing = Channel<ByteArray>(Channel.UNLIMITED)
    private val status = Channel<ByteArray>(Channel.UNLIMITED)
    private lateinit var gatt: BluetoothGatt
    @Volatile private var reportsWanted = false
    private var session: Pair<NikonHandshake, HandshakeMessage>? = null
    private var clockHandled = false
    private var batteryRead: Long? = null

    override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
        if (status == BluetoothGatt.GATT_SUCCESS && newState == BluetoothProfile.STATE_CONNECTED) {
            done.trySend(Done(CONNECT, status))
        } else {
            val reason = IOException("The camera disconnected ($status)")
            listOf(done, pairing, this.status).forEach { it.close(reason) }
        }
    }

    override fun onMtuChanged(gatt: BluetoothGatt, mtu: Int, status: Int) {
        done.trySend(Done(MTU, status))
    }

    override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
        done.trySend(Done(SERVICES, status))
    }

    override fun onDescriptorWrite(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
        done.trySend(Done(SUBSCRIPTION, status))
    }

    override fun onCharacteristicWrite(gatt: BluetoothGatt, target: BluetoothGattCharacteristic, status: Int) {
        done.trySend(Done(target.uuid, status))
    }

    override fun onCharacteristicRead(
        gatt: BluetoothGatt, source: BluetoothGattCharacteristic, value: ByteArray, status: Int,
    ) {
        done.trySend(Done(READ to source.uuid, status, value))
    }

    @Deprecated("Only called before Android 13")
    @Suppress("DEPRECATION")
    override fun onCharacteristicRead(gatt: BluetoothGatt, source: BluetoothGattCharacteristic, status: Int) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) done.trySend(Done(READ to source.uuid, status, source.value?.copyOf()))
    }

    override fun onCharacteristicChanged(gatt: BluetoothGatt, source: BluetoothGattCharacteristic, value: ByteArray) {
        when (source.uuid) {
            PAIR -> pairing.trySend(value)
            STATUS -> status.trySend(value)
        }
        if (reportsWanted && source.uuid != PAIR) log("Camera reports on ${source.uuid.short}: ${value.hex()}")
    }

    @Deprecated("Only called before Android 13")
    @Suppress("DEPRECATION")
    override fun onCharacteristicChanged(gatt: BluetoothGatt, source: BluetoothGattCharacteristic) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) onCharacteristicChanged(gatt, source, source.value.copyOf())
    }

    /** Waits for [what] to finish. Late answers to earlier steps are skipped. */
    private suspend fun finished(what: Any, timeoutMs: Long = 10_000): Int? = result(what, timeoutMs)?.status

    private suspend fun result(what: Any, timeoutMs: Long): Done? = withTimeoutOrNull(timeoutMs) {
        var next: Done
        do next = done.receive() while (next.what != what)
        next
    }

    private fun offers(uuid: UUID) = gatt.getService(SERVICE)?.getCharacteristic(uuid) != null

    // Android does one thing at a time per connection, and asking for Wi-Fi goes on after sharing is
    // cancelled. So reads, writes and subscriptions are always finished once they have begun.
    private suspend fun read(uuid: UUID): ByteArray? = withContext(NonCancellable) {
        val source = gatt.getService(SERVICE)?.getCharacteristic(uuid)
        if (source == null || !gatt.readCharacteristic(source)) return@withContext null
        result(READ to uuid, 5_000)?.takeIf { it.status == BluetoothGatt.GATT_SUCCESS }?.bytes
    }

    private fun target(uuid: UUID): BluetoothGattCharacteristic =
        gatt.getService(SERVICE)?.getCharacteristic(uuid)
            ?: throw CameraRefused("This camera does not offer what the app needs over Bluetooth.")

    private suspend fun prepare() {
        // All of this normally takes one or two seconds. A camera that is just starting can leave an attempt
        // hanging, and then a new one is quicker than waiting.
        finished(CONNECT, 4_000) ?: throw IOException("The camera did not answer (connecting)")
        gatt.requestMtu(517)
        if (finished(MTU, 3_000) == null) log("No answer about the message size")
        gatt.discoverServices()
        if (finished(SERVICES, 6_000) != BluetoothGatt.GATT_SUCCESS) {
            throw IOException("The camera did not answer (services)")
        }
        subscribe(PAIR, BluetoothGattDescriptor.ENABLE_INDICATION_VALUE)
        subscribe(STATUS, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
    }

    private suspend fun subscribe(uuid: UUID, kind: ByteArray) = withContext(NonCancellable) {
        val source = target(uuid)
        gatt.setCharacteristicNotification(source, true)
        val descriptor = source.getDescriptor(SUBSCRIPTION) ?: throw IOException("Unexpected answer from the camera")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            gatt.writeDescriptor(descriptor, kind)
        } else {
            @Suppress("DEPRECATION")
            descriptor.value = kind
            @Suppress("DEPRECATION")
            gatt.writeDescriptor(descriptor)
        }
        val result = finished(SUBSCRIPTION)
        if (result != BluetoothGatt.GATT_SUCCESS) throw IOException("The camera did not answer ($result)")
    }

    /** Returns the camera's answer, or null if there was none. */
    private suspend fun write(uuid: UUID, bytes: ByteArray, timeoutMs: Long = 10_000): Int? = withContext(NonCancellable) {
        val target = target(uuid)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            gatt.writeCharacteristic(target, bytes, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT)
        } else {
            @Suppress("DEPRECATION")
            target.value = bytes
            @Suppress("DEPRECATION")
            gatt.writeCharacteristic(target)
        }
        finished(uuid, timeoutMs)
    }

    /** Introduces this phone. Needed on every connection before the camera accepts anything. */
    suspend fun introduce(identity: PhoneIdentity, phoneName: String) {
        val handshake = NikonHandshake(identity)
        val opening = write(PAIR, handshake.opening.encode())
        log("Introduction sent ($opening)")
        if (opening != BluetoothGatt.GATT_SUCCESS) {
            throw CameraRefused("The camera did not recognise this phone. Pair again in settings to fix this.")
        }
        val challenge = nextPairingMessage()
        val answer = handshake.answer(challenge)
            ?: throw CameraRefused("The camera uses a pairing method this app does not know.")
        log("Answer sent (${write(PAIR, answer.encode())})")
        session = handshake to nextPairingMessage()
        // Cameras confirm before or after the name is sent, and some, like the Z5II, not at all.
        withTimeoutOrNull(CONFIRM_MS) { status.receive() }
        log("Name sent (${write(NAME, phoneName.toByteArray(Charsets.US_ASCII).copyOf(32), timeoutMs = 3_000)})")
    }

    private suspend fun nextPairingMessage(): HandshakeMessage =
        withTimeoutOrNull(10_000) { pairing.receive() }?.let(HandshakeMessage::decode)
            ?: throw IOException("The camera stopped answering")

    suspend fun send(fix: Fix) {
        val result = write(LOCATION, LocationMessage.encode(fix)) ?: throw IOException("The camera stopped answering")
        if (result != BluetoothGatt.GATT_SUCCESS) throw LocationRejected(result)
    }

    /** Sets the camera's clock, once per connection. Not every camera needs to accept that. */
    suspend fun setClock() {
        if (clockHandled) return
        clockHandled = true
        if (!offers(CLOCK)) {
            log("This camera's clock cannot be set over Bluetooth")
            return
        }
        val message = ClockMessage.encode(System.currentTimeMillis(), ZoneId.systemDefault())
        log("Camera clock set to: ${message.hex()} (${write(CLOCK, message, timeoutMs = 3_000)})")
    }

    /** Reads how full the camera's battery is, at most every few minutes. */
    suspend fun checkBattery(context: Context) {
        val now = SystemClock.elapsedRealtime()
        if (batteryRead?.let { now - it < BATTERY_INTERVAL_MS } == true) return
        val first = batteryRead == null
        batteryRead = now
        val answer = read(BATTERY)
        if (first) log("Camera battery: ${answer?.hex()}")
        CameraBattery.report(context, answer?.singleOrNull()?.toInt()?.takeIf { it in 0..100 })
    }

    /**
     * Asks the camera to turn on the Wi-Fi that remote control uses. As in tagalong, which does this
     * with a D780, it first listens to the camera's reports and reads the Wi-Fi details, which go to
     * [onNetwork]. The camera seems to start its Wi-Fi only once Bluetooth has ended, so this stays
     * connected for just a moment, or longer if [patient].
     */
    suspend fun turnOnWifi(patient: Boolean = false, onNetwork: (CameraNetwork) -> Unit) {
        reportsWanted = true
        for ((channel, confirmed) in REPORTS) {
            val kind = if (confirmed) {
                BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
            } else {
                BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            }
            val problem = runCatching { subscribe(channel, kind) }.exceptionOrNull()
            log("Listening on ${channel.short}: ${problem?.message ?: "yes"}")
        }
        log("Features: ${read(FEATURES)?.hex()}")
        // The rest of the details are the Wi-Fi name and key, which do not belong in a log.
        val details = read(WIFI_DETAILS)
        val network = session?.let { (handshake, last) -> details?.let { handshake.wifiNetwork(it, last) } }
        log("Wi-Fi details: ${details?.size} bytes, ${if (network == null) "not understood" else "understood"}")
        network?.let(onNetwork)
        log("Camera Wi-Fi requested (${write(CONNECTION, byteArrayOf(1), timeoutMs = 3_000)})")
        // From here on the camera may hang up at any time to start its Wi-Fi.
        try {
            log("Connection state: ${read(CONNECTION)?.hex()}")
            log(if (endsWithin(if (patient) PATIENT_MS else HANG_UP_MS)) "The camera hung up" else "Still connected over Bluetooth")
        } catch (e: IOException) {
            log("The camera hung up")
        }
    }

    /** Waits for [timeoutMs], or until the connection drops, and returns whether it did. */
    suspend fun endsWithin(timeoutMs: Long): Boolean =
        withTimeoutOrNull(timeoutMs) { runCatching { while (true) done.receive() } } != null

    private val UUID.short: String get() = toString().substring(4, 8)

    private fun ByteArray.hex() = take(16).joinToString(" ") { "%02x".format(it) }

    fun close() {
        gatt.disconnect()
        gatt.close()
    }

    companion object {
        private const val CONNECT = "connect"
        private const val MTU = "mtu"
        private const val READ = "read"
        // A little under the time between two automatic locations.
        private const val BATTERY_INTERVAL_MS = 4 * 60_000L
        const val HANG_UP_MS = 2_000L
        private const val PATIENT_MS = 10_000L
        private const val CONFIRM_MS = 300L
        private const val SERVICES = "services"

        /** Connects and introduces this phone. */
        suspend fun openAs(
            context: Context, device: BluetoothDevice, identity: PhoneIdentity, log: (String) -> Unit,
        ): CameraConnection {
            val connection = open(context, device, log)
            try {
                connection.introduce(identity, "PhotoBridge")
                return connection
            } catch (e: Exception) {
                connection.close()
                throw e
            }
        }

        private suspend fun open(context: Context, device: BluetoothDevice, log: (String) -> Unit): CameraConnection {
            val connection = CameraConnection(log)
            connection.gatt = device.connectGatt(context, false, connection, BluetoothDevice.TRANSPORT_LE)
                ?: throw IOException("Bluetooth is off")
            try {
                connection.prepare()
                log("Connected")
                return connection
            } catch (e: Exception) {
                connection.close()
                throw e
            }
        }
    }
}

/** The camera is connected but does not take locations, usually because pairing is incomplete. */
class LocationRejected(val status: Int) : IOException("The camera did not accept the location ($status)")
