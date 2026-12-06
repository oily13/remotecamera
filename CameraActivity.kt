package com.remotecam.app

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothServerSocket
import android.bluetooth.BluetoothSocket
import android.content.ContentValues
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.view.WindowManager
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.CameraSelector
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.FileOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The phone that records. It listens for a Bluetooth connection from the remote
 * and obeys START / PAUSE / STOP / SAVE.
 *
 * Stop finishes the recording into a temporary file. Save copies that file into
 * the gallery (Movies/RemoteCamera). Save while recording = stop, then save.
 */
class CameraActivity : AppCompatActivity() {

    private lateinit var previewView: PreviewView
    private lateinit var statusText: TextView
    private lateinit var linkText: TextView
    private lateinit var timerText: TextView
    private lateinit var btnStart: Button
    private lateinit var btnPause: Button
    private lateinit var btnStop: Button
    private lateinit var btnSave: Button
    private lateinit var btnFlip: Button

    private var videoCapture: VideoCapture<Recorder>? = null
    private var recording: Recording? = null
    private var lensFacing = CameraSelector.LENS_FACING_BACK

    private var state = "idle"
    private var durationMs = 0L
    private var lastClip: File? = null
    private var clipSaved = false
    private var saveAfterStop = false

    private var serverSocket: BluetoothServerSocket? = null
    private var link: BtLink? = null
    @Volatile private var running = true

    private val handler = Handler(Looper.getMainLooper())
    private val ticker = object : Runnable {
        override fun run() {
            timerText.text = formatMs(durationMs)
            push()
            handler.postDelayed(this, 500)
        }
    }

    private val permLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            if (hasAllPermissions()) begin()
            else statusText.text = "Camera, microphone and Bluetooth permissions are needed. Allow them in Settings > Apps > Remote Camera."
        }

    private fun neededPermissions(): Array<String> {
        val list = mutableListOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 31) list += Manifest.permission.BLUETOOTH_CONNECT
        return list.toTypedArray()
    }

    private fun hasAllPermissions() = neededPermissions().all {
        ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_camera)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        previewView = findViewById(R.id.preview)
        statusText = findViewById(R.id.status)
        linkText = findViewById(R.id.link)
        timerText = findViewById(R.id.timer)
        btnStart = findViewById(R.id.btnStart)
        btnPause = findViewById(R.id.btnPause)
        btnStop = findViewById(R.id.btnStop)
        btnSave = findViewById(R.id.btnSave)
        btnFlip = findViewById(R.id.btnFlip)

        btnStart.setOnClickListener { onCommand("START") }
        btnPause.setOnClickListener { onCommand("PAUSE") }
        btnStop.setOnClickListener { onCommand("STOP") }
        btnSave.setOnClickListener { onCommand("SAVE") }
        btnFlip.setOnClickListener {
            lensFacing = if (lensFacing == CameraSelector.LENS_FACING_BACK)
                CameraSelector.LENS_FACING_FRONT else CameraSelector.LENS_FACING_BACK
            startCamera()
        }

        render()
        if (hasAllPermissions()) begin() else permLauncher.launch(neededPermissions())
    }

    private fun begin() {
        startCamera()
        startBluetoothServer()
        handler.removeCallbacks(ticker)
        handler.post(ticker)
    }

    // ---------------- Camera ----------------

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            try {
                val provider = future.get()
                val preview = Preview.Builder().build().also {
                    it.setSurfaceProvider(previewView.surfaceProvider)
                }
                val recorder = Recorder.Builder()
                    .setQualitySelector(
                        QualitySelector.from(
                            Quality.FHD,
                            FallbackStrategy.lowerQualityOrHigherThan(Quality.SD)
                        )
                    )
                    .build()
                val vc = VideoCapture.withOutput(recorder)
                val selector = CameraSelector.Builder().requireLensFacing(lensFacing).build()
                provider.unbindAll()
                provider.bindToLifecycle(this, selector, preview, vc)
                videoCapture = vc
            } catch (e: Exception) {
                note("Camera error: ${e.message}")
            }
        }, ContextCompat.getMainExecutor(this))
    }

    @SuppressLint("MissingPermission")
    private fun startRecording() {
        if (state == "recording" || state == "paused" || state == "finishing") return
        val vc = videoCapture ?: return note("Camera not ready yet")

        if (lastClip != null && !clipSaved) note("Previous unsaved video discarded")
        lastClip?.delete()
        lastClip = null
        clipSaved = false

        val file = File(cacheDir, "clip-${System.currentTimeMillis()}.mp4")
        var pending = vc.output.prepareRecording(this, FileOutputOptions.Builder(file).build())
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            == PackageManager.PERMISSION_GRANTED
        ) pending = pending.withAudioEnabled()

        durationMs = 0
        recording = pending.start(ContextCompat.getMainExecutor(this)) { event ->
            when (event) {
                is VideoRecordEvent.Start -> { state = "recording"; note("Recording started") }
                is VideoRecordEvent.Pause -> { state = "paused"; note("Paused") }
                is VideoRecordEvent.Resume -> { state = "recording"; note("Resumed") }
                is VideoRecordEvent.Status -> {
                    durationMs = event.recordingStats.recordedDurationNanos / 1_000_000
                }
                is VideoRecordEvent.Finalize -> {
                    recording = null
                    durationMs = event.recordingStats.recordedDurationNanos / 1_000_000
                    if (file.exists() && file.length() > 0) {
                        lastClip = file
                        clipSaved = false
                        state = "stopped"
                        if (!saveAfterStop) note("Stopped — ${formatMs(durationMs)} (not saved yet)")
                    } else {
                        state = "idle"
                        saveAfterStop = false
                        note("Recording failed (error ${event.error})")
                    }
                    if (saveAfterStop) {
                        saveAfterStop = false
                        saveClip()
                    }
                }
            }
            render()
            push()
        }
    }

    private fun togglePause() {
        when (state) {
            "recording" -> recording?.pause()
            "paused" -> recording?.resume()
        }
    }

    private fun stopRecording() {
        if (state != "recording" && state != "paused") return
        state = "finishing"
        render(); push()
        recording?.stop()
    }

    private fun saveClip() {
        when (state) {
            "recording", "paused" -> { saveAfterStop = true; stopRecording(); return }
            "finishing" -> { saveAfterStop = true; return }
        }
        val clip = lastClip ?: return note("Nothing recorded yet")
        if (clipSaved) return note("Already saved")

        Thread {
            val name = try { copyToGallery(clip) } catch (e: Exception) { null }
            runOnUiThread {
                if (name != null) {
                    clipSaved = true
                    note("Saved $name to Movies/RemoteCamera")
                } else note("Save failed")
                render(); push()
            }
        }.start()
    }

    /** Copies the finished clip into the phone's gallery. Returns the file name, or null. */
    private fun copyToGallery(src: File): String? {
        val name = "VID_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".mp4"
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, name)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/RemoteCamera")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val uri = contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values) ?: return null
        val out = contentResolver.openOutputStream(uri) ?: return null
        out.use { o -> src.inputStream().use { it.copyTo(o) } }
        values.clear()
        values.put(MediaStore.Video.Media.IS_PENDING, 0)
        contentResolver.update(uri, values, null, null)
        return name
    }

    // ---------------- Commands & UI ----------------

    private fun onCommand(cmd: String) {
        when (cmd) {
            "START" -> startRecording()
            "PAUSE" -> togglePause()
            "STOP" -> stopRecording()
            "SAVE" -> saveClip()
        }
        render()
    }

    private fun canSave() = state == "recording" || state == "paused" ||
            (state == "stopped" && lastClip != null && !clipSaved)

    private fun render() {
        statusText.text = stateLabel(state)
        statusText.setTextColor(stateColor(state))
        val live = state == "recording" || state == "paused"
        setEnabled(btnStart, !live && state != "finishing")
        setEnabled(btnPause, live)
        btnPause.text = if (state == "paused") "Resume" else "Pause"
        setEnabled(btnStop, live)
        setEnabled(btnSave, canSave())
        setEnabled(btnFlip, !live && state != "finishing")
    }

    private fun setEnabled(b: Button, on: Boolean) {
        b.isEnabled = on
        b.alpha = if (on) 1f else 0.35f
    }

    private fun push() {
        link?.send("STATE $state $durationMs ${if (canSave()) 1 else 0}")
    }

    private fun note(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
        link?.send("MSG $msg")
    }

    // ---------------- Bluetooth ----------------

    @SuppressLint("MissingPermission")
    private fun startBluetoothServer() {
        val adapter = (getSystemService(BLUETOOTH_SERVICE) as BluetoothManager).adapter
        if (adapter == null) { linkText.text = "This phone has no Bluetooth"; return }
        if (!adapter.isEnabled) {
            linkText.text = "Bluetooth is off. Turn it on, then reopen camera mode."
            return
        }
        linkText.text = "Waiting for remote… (this phone is \"${adapter.name}\")"

        Thread {
            while (running) {
                try {
                    val ss = adapter.listenUsingInsecureRfcommWithServiceRecord(SERVICE_NAME, APP_UUID)
                    serverSocket = ss
                    val socket = ss.accept()
                    try { ss.close() } catch (_: Exception) {}
                    runOnUiThread { attach(socket) }
                } catch (_: Exception) {
                    if (running) Thread.sleep(1000)
                }
            }
        }.start()
    }

    @SuppressLint("MissingPermission")
    private fun attach(socket: BluetoothSocket) {
        if (!running) { try { socket.close() } catch (_: Exception) {}; return }
        link?.close()
        lateinit var l: BtLink
        l = BtLink(
            socket,
            onLine = { line -> onCommand(line.trim()) },
            onClosed = {
                if (link === l) {
                    link = null
                    linkText.text = "Remote disconnected. Waiting for it to reconnect…"
                }
            }
        )
        link = l
        l.start()
        val who = try { socket.remoteDevice.name } catch (_: Exception) { null } ?: "remote"
        linkText.text = "Remote connected: $who"
        Toast.makeText(this, "Remote connected", Toast.LENGTH_SHORT).show()
        push()
    }

    override fun onDestroy() {
        running = false
        handler.removeCallbacksAndMessages(null)
        try { serverSocket?.close() } catch (_: Exception) {}
        link?.close()
        recording?.stop()
        super.onDestroy()
    }
}
