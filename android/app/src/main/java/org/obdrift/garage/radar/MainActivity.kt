package org.obdrift.garage.radar

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.usb.UsbManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import org.obdrift.garage.radar.link.virtualAdapter
import org.obdrift.garage.radar.ui.Host
import org.obdrift.garage.radar.ui.RadarApp
import org.obdrift.garage.radar.ui.RadarTheme

class MainActivity : ComponentActivity(), Host {
    private val model: RadarModel by viewModels()
    override var bluetoothAllowed by mutableStateOf(false)
        private set

    private val permissions =
        if (Build.VERSION.SDK_INT >= 31) arrayOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN)
        else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
    private val ask = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { refresh() }

    /** A cable plugged in or out while the page shows. */
    private val usbChange = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) = refresh()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Units.load(this)
        enableEdgeToEdge()
        setContent { RadarTheme { RadarApp(model, this) } }
        if (savedInstanceState == null) virtualAdapter(intent)?.let(model::connect)
    }

    override fun onStart() {
        super.onStart()
        ContextCompat.registerReceiver(this, usbChange, IntentFilter(UsbManager.ACTION_USB_DEVICE_ATTACHED).apply {
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }, ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    override fun onStop() {
        unregisterReceiver(usbChange)
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun refresh() {
        bluetoothAllowed = permissions.all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
        model.listAdapters()
    }

    override fun allowBluetooth() = ask.launch(permissions)

    override fun openBluetoothSettings() {
        runCatching { startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) }
    }

    override fun shareLog() {
        val text = runCatching { model.lastLog?.readText() }.getOrNull() ?: return
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain")
            .putExtra(Intent.EXTRA_SUBJECT, getString(R.string.log_subject)).putExtra(Intent.EXTRA_TEXT, text), null))
    }

    /** In the browser: the app itself has no Internet access. */
    override fun openPrivacy() {
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/VeVrX/mrcc-calibration/blob/main/PRIVACY.md"))) }
    }

    /** OBDrift's page on the Play Store, in the Play app when there is one. */
    override fun openObdrift() {
        for (url in listOf("market://details?id=org.obdrift.app", "https://play.google.com/store/apps/details?id=org.obdrift.app"))
            if (runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }.isSuccess) return
    }
}
