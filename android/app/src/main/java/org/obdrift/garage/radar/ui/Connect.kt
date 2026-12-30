package org.obdrift.garage.radar.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import org.obdrift.garage.radar.Adapter
import org.obdrift.garage.radar.R
import org.obdrift.garage.radar.link.virtualCars
import org.obdrift.garage.radar.RadarModel
import org.obdrift.garage.radar.Trouble
import org.obdrift.garage.radar.link.Adapters

/** What the page asks of Android. */
interface Host {
    val bluetoothAllowed: Boolean
    fun allowBluetooth()
    fun openBluetoothSettings()
    fun shareLog()
    fun openObdrift()
    fun openPrivacy()
}

/** The first page. The adapters are in a drawer. */
@Composable
internal fun ColumnScope.Connect(m: RadarModel, host: Host) {
    val ink = LocalInk.current
    Header(stringResource(R.string.app_name), stringResource(R.string.intro))
    m.trouble?.let {
        Note(stringResource(when (it) {
            Trouble.NO_LINK -> R.string.trouble_no_link
            Trouble.NO_CABLE -> R.string.trouble_no_cable
            Trouble.LINK_LOST -> R.string.trouble_lost
            Trouble.UNFIT_ADAPTER -> R.string.trouble_unfit
            Trouble.SHARED_ADAPTER -> R.string.trouble_shared
            Trouble.NO_RADAR -> R.string.trouble_no_radar
        }), ink.danger, Modifier.padding(top = 14.dp))
    }
    if (m.busy) {
        LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 18.dp))
        Note(stringResource(R.string.connecting))
        return
    }
    Text(stringResource(R.string.safety), Modifier.padding(top = 18.dp).semantics { heading() }, ink.text, style = Type.Section)
    Points(stringArrayResource(R.array.before))
    Note(stringResource(R.string.safety_note), ink.late, Modifier.padding(top = 10.dp))

    var choosing by rememberSaveable { mutableStateOf(false) }
    // A plugged cable is the choice made; it still waits for a tap here, so that the lines above get read.
    val cable = m.usb.firstOrNull()
    if (cable == null) MainButton(stringResource(R.string.choose)) { choosing = true }
    else {
        MainButton(stringResource(R.string.start_usb)) { m.connect(cable) }
        Text(stringResource(R.string.other_adapter),
            Modifier.fillMaxWidth().clickable(role = Role.Button) { choosing = true }.padding(vertical = 12.dp),
            ink.accent, style = Type.Note, textAlign = TextAlign.Center)
    }
    if (choosing) AdapterSheet(m, host) { choosing = false }
    var guide by rememberSaveable { mutableStateOf(false) }
    PlainButton(stringResource(R.string.see_guide)) { guide = true }
    if (guide) GuideSheet { guide = false }
    val demoName = stringResource(R.string.demo_name)
    PlainButton(stringResource(R.string.demo)) { m.connect(Adapter(demoName, Adapter.Kind.DEMO)) }
    for ((label, car) in virtualCars) PlainButton(label) { m.connect(car) }
    if (m.lastLog != null) Text(stringResource(R.string.share_log),
        Modifier.fillMaxWidth().padding(top = 6.dp).clickable(role = Role.Button, onClick = host::shareLog).padding(vertical = 12.dp),
        ink.accent, style = Type.Note, textAlign = TextAlign.Center)
    Note(stringResource(R.string.not_mazda), modifier = Modifier.padding(top = 10.dp))
    Text(stringResource(R.string.privacy),
        Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = host::openPrivacy).padding(vertical = 12.dp),
        ink.accent, style = Type.Note, textAlign = TextAlign.Center)
}

/** The reflector guide before any connection: without a reflector there is no point in going further. */
@Composable
internal fun GuideSheet(onDismiss: () -> Unit) = Drawer(onDismiss) {
    Text(stringResource(R.string.prepare_aim), Modifier.semantics { heading() }, LocalInk.current.text, style = Type.Verdict)
    ReflectorGuide()
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Drawer(onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val ink = LocalInk.current
    ModalBottomSheet(
        onDismiss, Modifier.statusBarsPadding(), rememberModalBottomSheetState(skipPartiallyExpanded = true),
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp), containerColor = ink.background, contentColor = ink.text, tonalElevation = 0.dp,
        dragHandle = { BottomSheetDefaults.DragHandle(width = 36.dp, height = 4.dp, color = ink.outline) },
    ) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 21.dp).padding(bottom = 24.dp), content = content)
    }
}

/** OBDrift's adapter drawer, with the USB cables. The Bluetooth LE search runs as soon as it opens. */
@Composable
private fun AdapterSheet(m: RadarModel, host: Host, onDismiss: () -> Unit) {
    val ink = LocalInk.current
    val ready = host.bluetoothAllowed && m.bluetoothOn
    LaunchedEffect(ready) { if (ready) m.scanBle() }
    DisposableEffect(Unit) { onDispose { m.stopScan() } }
    val pick = { a: Adapter -> onDismiss(); m.connect(a) }
    Drawer(onDismiss) {
        Text(stringResource(R.string.choose), Modifier.semantics { heading() }, ink.text, style = Type.Verdict)
        when {
            !host.bluetoothAllowed -> {
                Note(stringResource(R.string.bluetooth_why), modifier = Modifier.padding(top = 10.dp))
                PlainButton(stringResource(R.string.bluetooth_allow)) { host.allowBluetooth() }
            }
            !m.bluetoothOn -> {
                Note(stringResource(R.string.bluetooth_off), modifier = Modifier.padding(top = 10.dp))
                PlainButton(stringResource(R.string.bluetooth_settings)) { host.openBluetoothSettings() }
            }
            else -> {
                Section(stringResource(R.string.ble))
                Note(stringResource(R.string.ble_note))
                Devices(m.ble, pick)
                PlainButton(stringResource(if (m.scanning) R.string.searching else R.string.scan_again), !m.scanning) { m.scanBle() }
                Section(stringResource(R.string.paired))
                if (m.paired.none { Adapters.of(it.name) != null }) Note(stringResource(R.string.paired_none))
                Devices(m.paired, pick)
                ListRow(stringResource(R.string.pair_new), null, true) { host.openBluetoothSettings() }
            }
        }
        Section(stringResource(R.string.usb))
        if (m.usb.isEmpty()) Note(stringResource(R.string.usb_none))
        m.usb.forEach { AdapterRow(it, pick) }

        Section(stringResource(R.string.which))
        var open by rememberSaveable { mutableStateOf(false) }
        if (open) Adapters.FAMILIES.forEach {
            InfoRow(it.title, stringResource(it.status.label), stringResource(it.link.label), if (it.status == Adapters.Status.TESTED) ink.accent else ink.muted, Type.Note)
        }
        PlainButton(stringResource(if (open) R.string.which_hide else R.string.which_show)) { open = !open }
    }
}

/** The known adapters; the headphones, watches and unknown names stay folded, as a clone can be called anything. */
@Composable
private fun Devices(list: List<Adapter>, pick: (Adapter) -> Unit) {
    val (known, others) = list.partition { Adapters.of(it.name) != null }
    known.forEach { AdapterRow(it, pick) }
    if (others.isEmpty()) return
    var open by rememberSaveable { mutableStateOf(false) }
    if (open) others.forEach { AdapterRow(it, pick) }
    else ListRow(pluralStringResource(R.plurals.others, others.size, others.size), null, true) { open = true }
}

/** One that cannot work says so and does nothing. A cable is named by its chip, so an unknown one is still offered. */
@Composable
private fun AdapterRow(a: Adapter, pick: (Adapter) -> Unit) {
    val family = Adapters.of(a.name)
    val no = family?.status == Adapters.Status.UNSUPPORTED
    ListRow(a.name, family?.let { stringResource(it.status.label) }, !no) { pick(a) }
}
