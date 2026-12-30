package org.obdrift.garage.radar.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import org.obdrift.garage.radar.R
import kotlin.math.cos
import kotlin.math.sin

private val Corner = RoundedCornerShape(6.dp)

@Composable
fun Rule() = Box(Modifier.fillMaxWidth().height(1.dp).background(LocalInk.current.outline.copy(alpha = 0.6f)))

@Composable
fun Note(text: String, color: Color = LocalInk.current.muted, modifier: Modifier = Modifier) = Text(text, modifier, color, style = Type.Note)

@Composable
fun Section(text: String) {
    Spacer(Modifier.height(22.dp))
    Rule()
    Text(text, Modifier.padding(top = 14.dp, bottom = 4.dp), LocalInk.current.text, style = Type.Section)
}

/** A name at the left, what it is at the right. */
@Composable
fun InfoRow(name: String, value: String, note: String? = null, color: Color = LocalInk.current.text, style: TextStyle = Type.Value) =
    Row(Modifier.fillMaxWidth().padding(vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(name, color = LocalInk.current.text, style = Type.Name)
            note?.let { Note(it) }
        }
        Text(value, Modifier.padding(start = 12.dp), color, style = style, textAlign = TextAlign.End)
    }

@Composable
fun MainButton(text: String, enabled: Boolean = true, onClick: () -> Unit) = Button(
    onClick, Modifier.fillMaxWidth().padding(top = 12.dp).heightIn(min = 52.dp), enabled, Corner,
    ButtonDefaults.buttonColors(LocalInk.current.accent, LocalInk.current.background),
) { Text(text, style = Type.Section, textAlign = TextAlign.Center) }

@Composable
fun PlainButton(text: String, enabled: Boolean = true, onClick: () -> Unit) = OutlinedButton(
    onClick, Modifier.fillMaxWidth().padding(top = 12.dp).heightIn(min = 48.dp), enabled, Corner,
    ButtonDefaults.outlinedButtonColors(contentColor = LocalInk.current.text), border = BorderStroke(1.dp, LocalInk.current.outline),
) { Text(text, style = Type.Section, textAlign = TextAlign.Center) }

/** OBDrift itself, at the foot of the first page: its logo as on the phone's home screen, always on its dark ground. */
@Composable
fun ObdriftCard(onClick: () -> Unit) {
    val ink = LocalInk.current
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp).clip(RoundedCornerShape(16.dp)).background(ink.selected)
            .border(1.dp, ink.accent, RoundedCornerShape(16.dp)).clickable(role = Role.Button, onClick = onClick).padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // The launcher picture keeps a third of its size as margin: cropped, as a launcher does.
        Box(Modifier.size(60.dp).clip(RoundedCornerShape(14.dp)).background(Color(0xFF0B0E11)), Alignment.Center) {
            Image(painterResource(R.drawable.obdrift_logo), null, Modifier.requiredSize(90.dp))
        }
        Column(Modifier.weight(1f).padding(start = 14.dp)) {
            Note(stringResource(R.string.powered_by))
            Text(stringResource(R.string.obdrift_pitch), Modifier.padding(top = 2.dp), ink.text, style = Type.Name)
            Text(stringResource(R.string.get_obdrift), Modifier.padding(top = 4.dp), ink.accent, style = Type.Section)
        }
    }
}

@Composable
fun Tick(text: String, on: Boolean, onChange: (Boolean) -> Unit) = Row(
    Modifier.fillMaxWidth().toggleable(on, role = Role.Checkbox, onValueChange = onChange).padding(vertical = 8.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    Checkbox(on, null)
    Text(text, Modifier.padding(start = 14.dp), LocalInk.current.text, style = Type.Name)
}

@Composable
fun Choice(title: String, note: String, on: Boolean, warning: String? = null, onClick: () -> Unit) {
    val ink = LocalInk.current
    Row(
        Modifier.fillMaxWidth().padding(top = 8.dp).clip(Corner).background(if (on) ink.selected else Color.Transparent)
            .border(1.dp, if (on) ink.accent else ink.outline, Corner)
            .selectable(on, role = Role.RadioButton, onClick = onClick).padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(on, null)
        Column(Modifier.padding(start = 14.dp)) {
            Text(title, color = ink.text, style = Type.Section)
            Note(note)
            warning?.let { Note(it, ink.late, Modifier.padding(top = 4.dp)) }
        }
    }
}

@Composable
fun ListRow(name: String, note: String?, enabled: Boolean, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().clickable(enabled, role = Role.Button, onClick = onClick).padding(vertical = 13.dp)) {
        Text(name, color = LocalInk.current.text, style = Type.Name)
        note?.let { Note(it) }
    }
    Rule()
}

/**
 * OBDrift's ring, here for the target: straight ahead at the top, the bead leaning to the side the radar
 * sees it. One degree at the target is six on the ring. [angle] null: no bead.
 */
@Composable
fun TargetGauge(angle: Double?, big: String, unit: String, label: String) {
    val ink = LocalInk.current
    Box(Modifier.fillMaxWidth().padding(top = 18.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(230.dp)) {
            val w = 11.dp.toPx()
            val r = size.minDimension / 2 - w
            val at = Offset(center.x - r, center.y - r)
            fun on(deg: Float, radius: Float) = Math.toRadians(deg - 90.0).let { Offset(center.x + radius * cos(it).toFloat(), center.y + radius * sin(it).toFloat()) }
            drawArc(ink.text.copy(alpha = 0.16f), 135f, 270f, false, at, Size(r * 2, r * 2), style = Stroke(w, cap = StrokeCap.Round))
            drawLine(ink.text, on(0f, r - w), on(0f, r + w), 3.dp.toPx(), StrokeCap.Round)
            if (angle != null) {
                val d = (angle * 6).toFloat().coerceIn(-130f, 130f)
                drawArc(ink.accent, -90f, d, false, at, Size(r * 2, r * 2), style = Stroke(w * 0.45f))
                drawCircle(ink.background, w * 1.25f, on(d, r))
                drawCircle(ink.text, w * 0.9f, on(d, r))
            }
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(label, color = ink.muted, style = Type.Name)
            Text(big, color = ink.text, style = Type.Big)
            Text(unit, color = ink.muted, style = Type.Value)
        }
    }
}

@Composable
fun Dot(color: Color) {
    Box(Modifier.size(8.dp).clip(RoundedCornerShape(4.dp)).background(color))
    Spacer(Modifier.width(8.dp))
}
