package org.obdrift.garage.radar

import android.annotation.SuppressLint
import android.app.Application
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.hoho.android.usbserial.driver.UsbSerialDriver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.obdrift.garage.radar.link.Adapters
import org.obdrift.garage.radar.link.BleElmTransport
import org.obdrift.garage.radar.link.ClassicElmTransport
import org.obdrift.garage.radar.link.ElmTransport
import org.obdrift.garage.radar.link.UsbElmTransport
import org.obdrift.garage.radar.link.virtualLink
import java.io.File

data class Adapter(val name: String, val kind: Kind, val device: BluetoothDevice? = null, val usb: UsbSerialDriver? = null) {
    enum class Kind { USB, CLASSIC, BLE, DEMO, VIRTUAL }
}

enum class Step { CONNECT, RADAR, PREPARE, RUN, RESULT }
enum class Trouble { NO_LINK, NO_CABLE, LINK_LOST, UNFIT_ADAPTER, SHARED_ADAPTER, NO_RADAR }

sealed interface Progress {
    data class Resting(val seconds: Int) : Progress
    data object Starting : Progress
    data object Running : Progress
}

class RadarModel(app: Application) : AndroidViewModel(app) {
    var step by mutableStateOf(Step.CONNECT); private set
    var usb by mutableStateOf<List<Adapter>>(emptyList()); private set
    var paired by mutableStateOf<List<Adapter>>(emptyList()); private set
    var ble by mutableStateOf<List<Adapter>>(emptyList()); private set
    var bluetoothOn by mutableStateOf(false); private set
    var scanning by mutableStateOf(false); private set
    var busy by mutableStateOf(false); private set
    var trouble by mutableStateOf<Trouble?>(null); private set
    var demo by mutableStateOf(false); private set
    var radar by mutableStateOf<Radar?>(null); private set
    var conditions by mutableStateOf<Conditions?>(null); private set
    var target by mutableStateOf<Target?>(null); private set
    var progress by mutableStateOf<Progress>(Progress.Starting); private set
    var outcome by mutableStateOf<Outcome?>(null); private set
    var routine by mutableStateOf(Routine.AIM)
    var mode by mutableStateOf(Mode.DIRECT)

    private var link: ElmTransport? = null
    private var car: RadarCar? = null
    private var log: SessionLog? = null
    private var live: Job? = null
    private var scan: Job? = null
    private val prefs = app.getSharedPreferences("radar", Application.MODE_PRIVATE)
    private val lastUsed get() = prefs.getString("adapter", null)
    private val logs = File(app.filesDir, "logs")
    private val bluetooth = app.getSystemService(BluetoothManager::class.java)?.adapter

    val lastLog: File? get() = log?.file ?: logs.listFiles()?.maxByOrNull { it.name }

    // --- Adapters

    /** USB cables and paired adapters; no search, so it is done each time the page shows. */
    @SuppressLint("MissingPermission")
    fun listAdapters() {
        usb = UsbElmTransport.plugged(getApplication()).map { Adapter(it.device.productName?.trim()?.ifEmpty { null } ?: "USB", Adapter.Kind.USB, usb = it) }
        bluetoothOn = bluetooth?.isEnabled == true
        paired = runCatching { bluetooth?.bondedDevices.orEmpty() }.getOrDefault(emptySet())
            // An LE-only one (OBDLink CX) paired in Android's settings belongs to the LE search alone, not here a second time.
            .filter { it.type != BluetoothDevice.DEVICE_TYPE_LE && Adapters.classicFor(it.name, listed = true) }
            .mapNotNull { d -> d.name?.let { Adapter(it, Adapter.Kind.CLASSIC, d) } }
            .sortedWith(compareByDescending<Adapter> { it.name == lastUsed }.thenByDescending { Adapters.usable(it.name) }.thenBy { it.name.lowercase() })
    }

    /** 10 s of Bluetooth LE. The caller holds the permission. */
    @SuppressLint("MissingPermission")
    fun scanBle() {
        val scanner = bluetooth?.bluetoothLeScanner ?: return
        if (scan?.isActive == true) return
        ble = emptyList()
        val found = object : ScanCallback() {
            override fun onScanResult(type: Int, r: ScanResult) {
                // Unnamed BLE devices are beacons and phones, not OBD adapters.
                val name = r.scanRecord?.deviceName ?: return
                if (ble.none { it.device?.address == r.device.address })
                    ble = (ble + Adapter(name, Adapter.Kind.BLE, r.device)).sortedByDescending { Adapters.usable(it.name) }
            }
        }
        scanning = true
        scan = viewModelScope.launch {
            try {
                runCatching { scanner.startScan(found) }
                delay(10_000)
            } finally {
                runCatching { scanner.stopScan(found) }
                scanning = false
            }
        }
    }

    fun stopScan() { scan?.cancel() }

    fun connect(a: Adapter) = work {
        scan?.cancelAndWait()
        closeLink()
        trouble = null
        demo = a.kind == Adapter.Kind.DEMO
        val l = SessionLog(logs, "OBDrift Garage: MRCC Calibration ${BuildConfig.VERSION_NAME}, Android ${android.os.Build.VERSION.RELEASE}, " +
            (if (demo) "DEMO, no car" else a.name))
        log = l
        val t = when (a.kind) {
            Adapter.Kind.DEMO -> DemoCar()
            Adapter.Kind.USB -> UsbElmTransport(getApplication(), a.usb!!)
            Adapter.Kind.CLASSIC -> ClassicElmTransport(a.device!!)
            Adapter.Kind.BLE -> BleElmTransport(getApplication(), a.device!!)
            Adapter.Kind.VIRTUAL -> virtualLink(a.name)
        }
        link = t
        try {
            t.connect()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            l.add("no link (${e.javaClass.simpleName}: ${if (a.kind == Adapter.Kind.USB) e.message else "Bluetooth"})")
            closeLink()
            trouble = if (a.kind == Adapter.Kind.USB) Trouble.NO_CABLE else Trouble.NO_LINK
            return@work
        }
        val c = RadarCar(t) { l.add(it) }
        c.open()
        car = c
        if (!demo) prefs.edit().putString("adapter", a.name).apply()
        readCar(c)
    }

    fun recheck() = work { car?.let { readCar(it) } }

    private suspend fun readCar(c: RadarCar) {
        val r = c.radar()
        radar = r
        // With a deviated-axis code the standard way was always refused.
        mode = if (r?.axisFault == true) Mode.DIRECT else Mode.STANDARD
        conditions = if (r == null) null else c.conditions()
        trouble = if (r == null) Trouble.NO_RADAR else null
        step = if (r == null) Step.CONNECT else Step.RADAR
        if (r == null) closeLink()
    }

    // --- The routines

    fun prepare(r: Routine, m: Mode) {
        routine = r
        mode = m
        target = null
        step = Step.PREPARE
        if (r == Routine.AIM) watchTarget()
    }

    private fun watchTarget() {
        val c = car ?: return
        live?.cancel()
        live = viewModelScope.launch {
            guarded { while (isActive) { target = c.target(); delay(400) } }
        }
    }

    fun run() = work {
        val c = car ?: return@work
        live?.cancelAndWait()
        progress = Progress.Starting
        outcome = null
        step = Step.RUN
        val o = c.run(routine, mode, { progress = Progress.Resting(it) }, { progress = Progress.Running })
        log?.add("result: $o")
        outcome = o
        step = Step.RESULT
    }

    fun back() {
        live?.cancel()
        when (step) {
            Step.PREPARE, Step.RESULT -> if (car != null) recheck() else step = Step.CONNECT
            Step.RADAR -> { closeLink(); step = Step.CONNECT }
            else -> Unit
        }
    }

    // --- Shared

    private suspend fun Job.cancelAndWait() { cancel(); join() }

    private fun work(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        viewModelScope.launch {
            try {
                live?.cancelAndWait()
                guarded(block)
            } finally {
                busy = false
            }
        }
    }

    /** Any failure of the link ends here: back to the first page, saying why. A routine cut short has an unknown end. */
    private suspend fun guarded(block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log?.add("stopped: ${e.message}")
            closeLink()
            if (step == Step.RUN && progress == Progress.Running) {
                outcome = Outcome.NoResult
                step = Step.RESULT
            } else {
                trouble = when (e) {
                    is UnfitAdapter -> Trouble.UNFIT_ADAPTER
                    is SharedAdapter -> Trouble.SHARED_ADAPTER
                    else -> Trouble.LINK_LOST
                }
                step = Step.CONNECT
            }
        }
    }

    private fun closeLink() {
        car = null
        link?.let { runCatching { it.close() } }
        link = null
    }

    val connected: Boolean get() = car != null

    override fun onCleared() = closeLink()
}
