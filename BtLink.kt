package com.remotecam.app

import android.bluetooth.BluetoothSocket
import android.os.Handler
import android.os.Looper
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors

/** Both phones must use the same id so the remote finds the camera's Bluetooth service. */
val APP_UUID: UUID = UUID.fromString("7a3c1e52-9b4d-4f1a-8e2c-5d6f7a8b9c01")
const val SERVICE_NAME = "RemoteCamera"

/*
 * Protocol: one line of text per message.
 *   Remote -> Camera:  START | PAUSE | STOP | SAVE      (PAUSE toggles pause/resume)
 *   Camera -> Remote:  STATE <state> <elapsedMs> <canSave 0|1>
 *                      MSG <text to show>
 * state is one of: idle, recording, paused, finishing, stopped
 */

/** A Bluetooth connection that sends and receives text lines. Callbacks run on the main thread. */
class BtLink(
    private val socket: BluetoothSocket,
    private val onLine: (String) -> Unit,
    private val onClosed: () -> Unit
) {
    private val main = Handler(Looper.getMainLooper())
    private val writer = Executors.newSingleThreadExecutor()
    @Volatile private var closed = false

    fun start() {
        Thread {
            try {
                val reader = BufferedReader(InputStreamReader(socket.inputStream, Charsets.UTF_8))
                while (true) {
                    val line = reader.readLine() ?: break
                    main.post { if (!closed) onLine(line) }
                }
            } catch (_: Exception) {
            } finally {
                close()
            }
        }.start()
    }

    fun send(line: String) {
        if (closed) return
        writer.execute {
            try {
                val out = socket.outputStream
                out.write((line + "\n").toByteArray(Charsets.UTF_8))
                out.flush()
            } catch (_: Exception) {
                close()
            }
        }
    }

    fun close() {
        if (closed) return
        closed = true
        try { socket.close() } catch (_: Exception) {}
        writer.shutdown()
        main.post { onClosed() }
    }
}

fun formatMs(ms: Long): String {
    val s = ms / 1000
    val h = s / 3600
    val m = (s / 60) % 60
    val x = s % 60
    return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, x)
    else String.format(Locale.US, "%02d:%02d", m, x)
}

fun stateLabel(state: String): String = when (state) {
    "recording" -> "● Recording"
    "paused" -> "❚❚ Paused"
    "finishing" -> "Finishing…"
    "stopped" -> "■ Stopped"
    else -> "Ready"
}

fun stateColor(state: String): Int = when (state) {
    "recording" -> 0xFFFF453A.toInt()
    "paused" -> 0xFFFFD60A.toInt()
    "stopped" -> 0xFF30D158.toInt()
    else -> 0xFFFFFFFF.toInt()
}
