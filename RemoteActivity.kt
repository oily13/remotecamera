package com.remotecam.app

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.HapticFeedbackConstants
import android.view.View
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat

/** The phone you hold. It connects to the camera phone over Bluetooth and sends commands. */
class RemoteActivity : AppCompatActivity() {

    private lateinit var pickSection: View
    private lateinit var controlSection: View
    private lateinit var infoText: TextView
    private lateinit var deviceList: ListView
    private lateinit var connText: TextView
    private lateinit var statusText: TextView
    private lateinit var timerText: TextView
    private lateinit var btnStart: Button
    private lateinit var btnPause: Button
    private lateinit var btnStop: Button
    private lateinit var btnSave: Button

    private val devices = mutableListOf<BluetoothDevice>()
    private lateinit var names: ArrayAdapter<String>

    private var link: BtLink? = null
    private var connecting = false
    private var state = "idle"
    private var elapsed = 0L
    private var receivedAt = 0L
    private var canSave = false

    private val handler = Handler(Looper.getMainLooper())
    private val ticker = object : Runnable {
        override fun run() {
            val ms = elapsed + if (state == "recording") SystemClock.elapsedRealtime() - receivedAt else 0
            timerText.text = formatMs(ms)
            handler.postDelayed(this, 250)
        }
    }

    private val permLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            if (hasPermission()) loadDevices()
            else infoText.text = "Bluetooth permission is needed. Allow \"Nearby devices\" in Settings > Apps > Remote Camera."
        }

    private fun hasPermission() = Build.VERSION.SDK_INT < 31 ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) ==
            PackageManager.PERMISSION_GRANTED

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_remote)

        pickSection = findViewById(R.id.pickSection)
        controlSection = findViewById(R.id.controlSection)
        infoText = findViewById(R.id.info)
        deviceList = findViewById(R.id.deviceList)
        connText = findViewById(R.id.connText)
        statusText = findViewById(R.id.remStatus)
        timerText = findViewById(R.id.remTimer)
        btnStart = findViewById(R.id.rStart)
        btnPause = findViewById(R.id.rPause)
        btnStop = findViewById(R.id.rStop)
        btnSave = findViewById(R.id.rSave)

        names = object : ArrayAdapter<String>(this, android.R.layout.simple_list_item_1, mutableListOf()) {
            override fun getView(position: Int, convertView: View?, parent: android.view.ViewGroup): View {
                val v = super.getView(position, convertView, parent) as TextView
                v.setTextColor(0xFFFFFFFF.toInt())
                v.textSize = 18f
                v.setPadding(40, 36, 40, 36)
                return v
            }
        }
        deviceList.adapter = names
        deviceList.setOnItemClickListener { _, _, pos, _ -> connect(devices[pos]) }

        findViewById<Button>(R.id.btnPair).setOnClickListener {
            startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
        }
        findViewById<Button>(R.id.btnDisconnect).setOnClickListener { link?.close() }

        btnStart.setOnClickListener { send("START", it) }
        btnPause.setOnClickListener { send("PAUSE", it) }
        btnStop.setOnClickListener { send("STOP", it) }
        btnSave.setOnClickListener { send("SAVE", it) }

        showControls(false)
        render()
        handler.post(ticker)
        if (!hasPermission()) permLauncher.launch(arrayOf(Manifest.permission.BLUETOOTH_CONNECT))
    }

    override fun onResume() {
        super.onResume()
        // Refresh the list when coming back from Bluetooth settings.
        if (hasPermission() && link == null) loadDevices()
    }

    @SuppressLint("MissingPermission")
    private fun loadDevices() {
        val adapter = (getSystemService(BLUETOOTH_SERVICE) as BluetoothManager).adapter
        if (adapter == null) { infoText.text = "This phone has no Bluetooth."; return }
        if (!adapter.isEnabled) {
            infoText.text = "Bluetooth is off. Turn it on, then come back here."
            devices.clear(); names.clear(); return
        }
        devices.clear()
        devices.addAll(adapter.bondedDevices.sortedBy { it.name ?: "" })
        names.clear()
        names.addAll(devices.map { it.name ?: it.address })
        infoText.text = if (devices.isEmpty())
            "No paired phones yet. Tap the button below and pair with the camera phone."
        else "Open camera mode on the other phone, then tap its name below."
    }

    @SuppressLint("MissingPermission")
    private fun connect(device: BluetoothDevice) {
        if (connecting) return
        connecting = true
        val name = device.name ?: device.address
        infoText.text = "Connecting to $name…"
        Thread {
            var socket: BluetoothSocket? = null
            try {
                val s: BluetoothSocket = device.createInsecureRfcommSocketToServiceRecord(APP_UUID)
                socket = s
                s.connect()
                runOnUiThread { connecting = false; attach(s, name) }
            } catch (_: Exception) {
                try { socket?.close() } catch (_: Exception) {}
                runOnUiThread {
                    connecting = false
                    infoText.text = "Couldn't connect to $name. Make sure Remote Camera is open in camera mode on that phone, then tap again."
                }
            }
        }.start()
    }

    private fun attach(socket: BluetoothSocket, name: String) {
        lateinit var l: BtLink
        l = BtLink(
            socket,
            onLine = { line -> onLine(line) },
            onClosed = {
                if (link === l) {
                    link = null
                    state = "idle"
                    showControls(false)
                    loadDevices()
                    infoText.text = "Disconnected from $name. Tap it to reconnect."
                }
            }
        )
        link = l
        l.start()
        connText.text = "Connected to $name"
        showControls(true)
        render()
    }

    private fun onLine(line: String) {
        val parts = line.trim().split(" ", limit = 2)
        when (parts[0]) {
            "STATE" -> {
                val p = parts.getOrNull(1)?.split(" ") ?: return
                state = p.getOrNull(0) ?: "idle"
                elapsed = p.getOrNull(1)?.toLongOrNull() ?: 0L
                canSave = p.getOrNull(2) == "1"
                receivedAt = SystemClock.elapsedRealtime()
                render()
            }
            "MSG" -> Toast.makeText(this, parts.getOrNull(1) ?: "", Toast.LENGTH_SHORT).show()
        }
    }

    private fun send(cmd: String, v: View) {
        val l = link ?: return Toast.makeText(this, "Not connected", Toast.LENGTH_SHORT).show()
        v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        l.send(cmd)
    }

    private fun showControls(on: Boolean) {
        controlSection.visibility = if (on) View.VISIBLE else View.GONE
        pickSection.visibility = if (on) View.GONE else View.VISIBLE
    }

    private fun render() {
        statusText.text = stateLabel(state)
        statusText.setTextColor(stateColor(state))
        val live = state == "recording" || state == "paused"
        setEnabled(btnStart, !live && state != "finishing")
        setEnabled(btnPause, live)
        btnPause.text = if (state == "paused") "▶ Resume" else "❚❚ Pause"
        setEnabled(btnStop, live)
        setEnabled(btnSave, canSave)
    }

    private fun setEnabled(b: Button, on: Boolean) {
        b.isEnabled = on
        b.alpha = if (on) 1f else 0.35f
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        link?.close()
        super.onDestroy()
    }
}
