package org.obdrift.garage.radar.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import org.obdrift.garage.radar.AimingCode
import org.obdrift.garage.radar.Conditions
import org.obdrift.garage.radar.Mode
import org.obdrift.garage.radar.Outcome
import org.obdrift.garage.radar.Progress
import org.obdrift.garage.radar.R
import org.obdrift.garage.radar.RadarModel
import org.obdrift.garage.radar.Routine
import org.obdrift.garage.radar.Step
import org.obdrift.garage.radar.Units
import java.util.Locale

@Composable
fun RadarApp(m: RadarModel, host: Host) {
    val ink = LocalInk.current
    BackHandler(m.step != Step.CONNECT) { if (!m.busy) m.back() }
    if (m.step == Step.PREPARE || m.step == Step.RUN) KeepScreenOn()
    Column(Modifier.fillMaxSize().background(ink.background).safeDrawingPadding()) {
        key(m.step) {
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 18.dp)) {
                if (m.demo && m.step != Step.CONNECT) Note(stringResource(R.string.demo_banner), ink.late, Modifier.padding(bottom = 10.dp))
                when (m.step) {
                    Step.CONNECT -> Connect(m, host)
                    Step.RADAR -> RadarPage(m)
                    Step.PREPARE -> Prepare(m)
                    Step.RUN -> Running(m)
                    Step.RESULT -> Result(m, host::shareLog)
                }
            }
        }
        if (m.step == Step.CONNECT) ObdriftCard(host::openObdrift) else Rule()
        if (m.step != Step.CONNECT) Row(
            Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = host::openObdrift).padding(horizontal = 24.dp, vertical = 13.dp),
            Arrangement.Center, Alignment.CenterVertically,
        ) {
            Dot(ink.accent)
            Note(stringResource(R.string.powered_by))
            Text(stringResource(R.string.get_obdrift), Modifier.padding(start = 10.dp), ink.accent, style = Type.Note)
        }
    }
}

@Composable
private fun KeepScreenOn() {
    val view = LocalView.current
    DisposableEffect(view) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }
}

@Composable
internal fun ColumnScope.Header(title: String, note: String? = null) {
    Text(title, Modifier.semantics { heading() }, LocalInk.current.text, style = Type.Verdict)
    note?.let { Note(it, modifier = Modifier.padding(top = 6.dp)) }
}

@Composable
private fun ColumnScope.RadarPage(m: RadarModel) {
    val ink = LocalInk.current
    val r = m.radar ?: return
    val c = m.conditions ?: return
    Header(stringResource(if (!r.isMazda) R.string.radar_other else if (r.codes == null) R.string.radar_unread else if (r.axisFault) R.string.radar_fault else R.string.radar_ok),
        stringResource(if (!r.isMazda) R.string.radar_other_note else if (r.codes == null) R.string.radar_unread_note else if (r.axisFault) R.string.radar_fault_note else R.string.radar_ok_note))
    Section(stringResource(R.string.radar))
    InfoRow(stringResource(R.string.part), r.hardware ?: "–",
        stringResource(if (r.isProven) R.string.part_proven else R.string.part_unproven), style = Type.Note)
    InfoRow(stringResource(R.string.software), r.software ?: "–", style = Type.Note)
    InfoRow(stringResource(R.string.codes), r.codes?.map { if (it in r.stored) stringResource(R.string.code_stored, it) else it }?.joinToString("\n")?.ifEmpty { stringResource(R.string.none) } ?: stringResource(R.string.not_read),
        color = if (r.codes?.isEmpty() == true) ink.text else ink.late, style = Type.Note)
    if (r.isMazda && r.axisFault && !r.hasUpdate) Note(stringResource(R.string.module_update), modifier = Modifier.padding(top = 6.dp))
    Section(stringResource(R.string.car))
    InfoRow(stringResource(R.string.engine), c.rpm?.toString() ?: "–", stringResource(R.string.engine_note), if (c.rpm == 0) ink.text else ink.danger)
    InfoRow(stringResource(R.string.speed), c.speedKmh?.toString() ?: "–", "km/h", if (c.speedKmh == 0) ink.text else ink.danger)
    InfoRow(stringResource(R.string.battery), c.volts?.let { "%.1f V".format(Locale.getDefault(), it) } ?: "–",
        if (c.weakBattery) stringResource(R.string.battery_weak) else null, if (c.weakBattery || c.volts == null) ink.danger else ink.text)
    c.block?.let { Note(stringResource(blockText(it)), ink.danger, Modifier.padding(top = 6.dp)) }
    if (r.isMazda) {
        Section(stringResource(R.string.mode))
        Choice(stringResource(R.string.mode_direct), stringResource(R.string.mode_direct_note), m.mode == Mode.DIRECT,
            stringResource(R.string.mode_direct_warning)) { m.mode = Mode.DIRECT }
        Choice(stringResource(R.string.mode_standard), stringResource(R.string.mode_standard_note), m.mode == Mode.STANDARD) { m.mode = Mode.STANDARD }
        Section(stringResource(R.string.what))
        val ready = !m.busy && c.block == null
        MainButton(stringResource(R.string.aim), ready) { m.prepare(Routine.AIM, m.mode) }
        Note(stringResource(R.string.aim_note), modifier = Modifier.padding(top = 6.dp))
        PlainButton(stringResource(R.string.init), ready) { m.prepare(Routine.INITIALISE, m.mode) }
        Note(stringResource(R.string.init_note), modifier = Modifier.padding(top = 6.dp))
    }
    Spacer(Modifier.height(10.dp))
    PlainButton(stringResource(if (m.busy) R.string.reading else R.string.recheck), !m.busy) { m.recheck() }
}

private fun blockText(b: Conditions.Block) = when (b) {
    Conditions.Block.MOVING -> R.string.block_moving
    Conditions.Block.ENGINE_ON -> R.string.block_engine
    Conditions.Block.UNKNOWN -> R.string.block_unknown
    Conditions.Block.LOW_BATTERY -> R.string.block_battery
}

@Composable
private fun ColumnScope.Prepare(m: RadarModel) {
    val aim = m.routine == Routine.AIM
    Header(stringResource(if (aim) R.string.prepare_aim else R.string.prepare_init),
        stringResource(if (aim) R.string.prepare_aim_note else R.string.init_note))
    val t = m.target
    if (aim) {
        LinePicture()
        Note(stringResource(R.string.guide_source), modifier = Modifier.padding(top = 10.dp))
        var guide by rememberSaveable { mutableStateOf(false) }
        PlainButton(stringResource(R.string.see_all_steps)) { guide = true }
        if (guide) GuideSheet { guide = false }
        Section(stringResource(R.string.live))
        Note(stringResource(R.string.live_note))
        TargetGauge(
            t?.correctedAngle?.takeIf { t.metres != null },
            t?.metres?.let { "%.1f".format(Locale.getDefault(), if (Units.feet) it / 0.3048 else it) } ?: "–", if (Units.feet) "ft" else stringResource(R.string.metres),
            stringResource(if (t == null) R.string.reading else if (t.metres == null) R.string.target_none else R.string.target_seen),
        )
        t?.correctedAngle?.takeIf { t.metres != null }?.let {
            Text(stringResource(R.string.target_angle, "%+.1f".format(Locale.getDefault(), it)), Modifier.fillMaxWidth(), LocalInk.current.muted,
                style = Type.Note, textAlign = TextAlign.Center)
        }
        if (t != null && t.metres == null) Note(stringResource(R.string.target_none_note), LocalInk.current.late, Modifier.padding(top = 10.dp))
    }
    Section(stringResource(R.string.checklist))
    val items = buildList {
        add(R.string.check_engine)
        add(R.string.check_brake)
        add(R.string.check_doors)
        if (aim) { add(R.string.check_target); add(R.string.check_clear) }
        if (m.mode == Mode.DIRECT) add(R.string.check_erase)
        if (m.radar?.isProven != true) add(R.string.check_unproven)
    }
    var ticked by rememberSaveable { mutableStateOf(emptyList<Int>()) }
    items.forEach { id -> Tick(stringResource(id), id in ticked) { on -> ticked = if (on) ticked + id else ticked - id } }
    MainButton(stringResource(if (aim) R.string.start_aim else R.string.start_init), !m.busy && ticked.containsAll(items)) { m.run() }
    PlainButton(stringResource(R.string.back), !m.busy) { m.back() }
}

@Composable
private fun ColumnScope.Running(m: RadarModel) {
    val p = m.progress
    Header(when (p) {
        is Progress.Resting -> stringResource(R.string.resting, p.seconds)
        Progress.Starting -> stringResource(R.string.starting)
        Progress.Running -> stringResource(if (m.routine == Routine.AIM) R.string.running_aim else R.string.running_init)
    }, stringResource(R.string.running_note))
    LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 26.dp))
}

@Composable
private fun ColumnScope.Result(m: RadarModel, onShare: () -> Unit) {
    val ink = LocalInk.current
    val o = m.outcome ?: return
    val aim = m.routine == Routine.AIM
    val help = if (aim && o is Outcome.Failed) AimingCode.of(o.code) else null
    val (title, note) = when (o) {
        Outcome.Passed -> if (aim) stringResource(R.string.passed_aim) to stringResource(R.string.passed_aim_note)
            else stringResource(R.string.passed_init) to stringResource(R.string.passed_init_note)
        is Outcome.Failed -> stringResource(R.string.failed, o.code) to
            if (!aim) stringResource(R.string.failed_init_note)
            else help?.let { stringResource(it.title).replaceFirstChar(Char::uppercase) + "." } ?: stringResource(R.string.failed_note)
        is Outcome.Refused -> stringResource(R.string.refused) to
            stringResource(if (m.mode == Mode.STANDARD) R.string.refused_standard_note else R.string.refused_direct_note, "%02X".format(o.nrc))
        is Outcome.Blocked -> stringResource(R.string.blocked) to stringResource(blockText(o.why))
        Outcome.WrongRadar -> stringResource(R.string.radar_other) to stringResource(R.string.radar_other_note)
        Outcome.NoResult -> stringResource(R.string.no_result) to stringResource(R.string.no_result_note)
        Outcome.NoAnswer -> stringResource(R.string.no_answer) to stringResource(R.string.no_answer_note)
    }
    Text(title, Modifier.semantics { heading() }, if (o == Outcome.Passed) ink.accent else ink.danger, style = Type.Verdict)
    Text(note, Modifier.padding(top = 10.dp), ink.text, style = Type.Name)
    help?.let { CodeHelp(it) }
    if (o == Outcome.Passed && aim) {
        Section(stringResource(R.string.next))
        Text(stringResource(R.string.next_steps), color = ink.text, style = Type.Name)
        Note(stringResource(R.string.drive_carefully), ink.late, Modifier.padding(top = 10.dp))
        if (m.radar?.hasUpdate == false) Note(stringResource(R.string.module_update), modifier = Modifier.padding(top = 10.dp))
    }
    Spacer(Modifier.height(10.dp))
    if (o is Outcome.Refused && m.mode == Mode.STANDARD && m.connected)
        MainButton(stringResource(R.string.try_direct), !m.busy) { m.prepare(m.routine, Mode.DIRECT) }
    else if (o != Outcome.Passed && o != Outcome.WrongRadar && m.connected)
        MainButton(stringResource(R.string.again), !m.busy) { m.prepare(m.routine, m.mode) }
    PlainButton(stringResource(R.string.back_to_radar), !m.busy) { m.back() }
    PlainButton(stringResource(R.string.share_log), !m.busy, onShare)
}
