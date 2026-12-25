package com.hackeresq.photobridge

import android.app.ActivityManager
import android.app.Application
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import java.io.File
import java.nio.ByteBuffer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Notes where the app was when it crashed, for the activity log. Nothing is sent anywhere. */
class PhotoBridgeApp : Application() {
    override fun onCreate() {
        super.onCreate()
        val android = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, problem ->
            runCatching { CrashLog.save(this, problem) }
            android?.uncaughtException(thread, problem)
        }
    }
}

object CrashLog {
    private const val MAX_CRASHES = 3
    private const val MAX_STACK_LINES = 14

    /** The latest crashes, newest last. */
    fun load(context: Context): List<String> {
        val crashes = runCatching {
            context.getSystemService(ActivityManager::class.java)
                .getHistoricalProcessExitReasons(null, 0, 0)
                .filter { it.reason in REASONS }
                .take(MAX_CRASHES)
                .map(::describe)
        }.getOrDefault(emptyList())
        val stack = file(context).takeIf { it.exists() }?.let { file -> runCatching { file.readText() }.getOrNull() }
        return listOfNotNull(stack) + crashes.asReversed()
    }

    internal fun save(context: Context, problem: Throwable) {
        val lines = generateSequence(problem) { it.cause }.take(3).flatMap { cause ->
            listOf("$cause") + cause.stackTrace.take(MAX_STACK_LINES / 2).map { "  at $it" }
        }
        file(context).writeText(time(System.currentTimeMillis()) + "  " + lines.take(MAX_STACK_LINES).joinToString("\n"))
    }

    private fun file(context: Context) = File(context.filesDir, "last-crash.txt")

    private fun describe(exit: ApplicationExitInfo): String {
        val native = exit.reason == ApplicationExitInfo.REASON_CRASH_NATIVE
        val details = if (native && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching { exit.traceInputStream?.use { nativeCause(it.readBytes()) } }.getOrNull()
        } else {
            null
        }
        return "${time(exit.timestamp)}  ${REASONS[exit.reason]}: ${details ?: exit.description ?: "no details"}"
    }

    private fun time(at: Long) = SimpleDateFormat("MMM d HH:mm:ss", Locale.US).format(Date(at))

    /**
     * Android describes a native crash in a protocol buffer (tombstone.proto). Only the signal and the
     * message are of use here, and the rest is about the phone.
     */
    internal fun nativeCause(tombstone: ByteArray): String? {
        val signal = fields(tombstone)[SIGNAL]?.let { fields(it)[SIGNAL_NAME] }
        val message = fields(tombstone)[ABORT_MESSAGE]
        return listOfNotNull(signal, message).joinToString(": ") { String(it) }.ifEmpty { null }
    }

    /** The parts of a message that have a length, by number. */
    private fun fields(message: ByteArray): Map<Int, ByteArray> {
        val from = ByteBuffer.wrap(message)
        fun number(): Long {
            var value = 0L
            var shift = 0
            do {
                val next = from.get().toInt()
                value = value or ((next and 0x7f).toLong() shl shift)
                shift += 7
            } while (next < 0)
            return value
        }
        val found = mutableMapOf<Int, ByteArray>()
        while (from.hasRemaining()) {
            val key = number().toInt()
            when (key and 7) {
                0 -> number()
                1 -> from.position(from.position() + 8)
                2 -> found[key ushr 3] = ByteArray(number().toInt()).also(from::get)
                5 -> from.position(from.position() + 4)
                else -> return found
            }
        }
        return found
    }

    private const val SIGNAL = 10
    private const val SIGNAL_NAME = 2
    private const val ABORT_MESSAGE = 14
    private val REASONS = mapOf(
        ApplicationExitInfo.REASON_CRASH to "App crash",
        ApplicationExitInfo.REASON_CRASH_NATIVE to "Crash in the camera code",
        ApplicationExitInfo.REASON_ANR to "App stopped responding",
    )
}
