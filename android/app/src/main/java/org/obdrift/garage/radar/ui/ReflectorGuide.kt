package org.obdrift.garage.radar.ui

import androidx.annotation.ArrayRes
import androidx.annotation.StringRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import org.obdrift.garage.radar.AimingCode
import org.obdrift.garage.radar.R
import org.obdrift.garage.radar.Units

/**
 * The procedure of the "Radar sensor aiming" page of a Mazda 3 workshop manual, in our words and our drawings.
 * In every picture the car looks to the right. The plans from above are to scale.
 */
@Composable
fun ReflectorGuide() {
    UnitSwitch()
    Note(stringResource(R.string.guide_source), modifier = Modifier.padding(top = 10.dp))
    GuideStep(1, R.string.guide_place, R.array.guide_place_steps) { PlacePicture() }
    GuideStep(2, R.string.guide_ground, R.array.guide_ground_steps) { GroundPicture() }
    GuideStep(3, R.string.guide_car, R.array.guide_car_steps)
    GuideStep(4, R.string.guide_marks, R.array.guide_marks_steps) { MarksPicture() }
    GuideStep(5, R.string.guide_line, R.array.guide_line_steps) { LinePicture() }
    GuideStep(6, R.string.guide_stand, R.array.guide_stand_steps) { StandPicture() }
    GuideStep(7, R.string.guide_last, R.array.guide_last_steps)
    Section(stringResource(R.string.codes_title))
    Note(stringResource(R.string.codes_note))
    var open by rememberSaveable { mutableIntStateOf(0) }
    AimingCode.entries.forEach { c ->
        ListRow(stringResource(R.string.code_row, c.number, stringResource(c.title)), null, true) { open = if (open == c.number) 0 else c.number }
        if (open == c.number) CodeHelp(c)
    }
}

@Composable
private fun UnitSwitch() {
    val ink = LocalInk.current
    val context = LocalContext.current
    Row(Modifier.fillMaxWidth().padding(top = 12.dp).clip(RoundedCornerShape(6.dp)).border(1.dp, ink.outline, RoundedCornerShape(6.dp)).selectableGroup()) {
        for ((name, inFeet) in listOf(R.string.unit_metres to false, R.string.unit_feet to true)) {
            val on = Units.feet == inFeet
            Text(stringResource(name), Modifier.weight(1f).background(if (on) ink.selected else Color.Transparent)
                .selectable(on, role = Role.RadioButton) { Units.choose(context, inFeet) }.padding(vertical = 13.dp),
                if (on) ink.accent else ink.muted, style = Type.Section, textAlign = TextAlign.Center)
        }
    }
}

@Composable
private fun GuideStep(number: Int, @StringRes title: Int, @ArrayRes steps: Int, picture: (@Composable () -> Unit)? = null) {
    val ink = LocalInk.current
    Row(Modifier.padding(top = 26.dp)) {
        Text("$number.", Modifier.width(26.dp), ink.accent, style = Type.Section)
        Text(stringResource(title), Modifier.semantics { heading() }, ink.text, style = Type.Section)
    }
    picture?.invoke()
    Points(stringArrayResource(steps))
}

@Composable
internal fun Points(lines: Array<String>) = lines.forEach {
    Row(Modifier.padding(top = 8.dp)) {
        Text("•", Modifier.width(26.dp).padding(start = 8.dp), LocalInk.current.accent, style = Type.Name)
        Text(Units.fill(it), color = LocalInk.current.text, style = Type.Name)
    }
}

/** What the manual's table says of a failure: where it may come from, then what to check. */
@Composable
fun CodeHelp(code: AimingCode) {
    Text(stringResource(R.string.causes), Modifier.padding(top = 14.dp), LocalInk.current.accent, style = Type.Section)
    Points(stringArrayResource(code.causes))
    Text(stringResource(R.string.checks), Modifier.padding(top = 14.dp), LocalInk.current.accent, style = Type.Section)
    Points(stringArrayResource(code.checks))
    Note(stringResource(R.string.code_again), modifier = Modifier.padding(top = 10.dp, bottom = 14.dp))
}

// --- The pictures

private class Pen(val d: DrawScope, val ink: Palette, val text: TextMeasurer) {

    val thin = with(d) { 1.dp.toPx() }
    val dash = PathEffect.dashPathEffect(floatArrayOf(5 * thin, 5 * thin))

    fun label(s: String, center: Offset, color: Color = ink.text, small: Boolean = false) {
        val t = text.measure(s, (if (small) Type.Note else Type.Value).copy(color = color))
        d.drawText(t, topLeft = Offset(center.x - t.size.width / 2, center.y - t.size.height / 2))
    }

    /** Ends at [right], whatever the phone's text size. */
    fun labelBefore(s: String, right: Offset) {
        val t = text.measure(s, Type.Value.copy(color = ink.text))
        d.drawText(t, topLeft = Offset(right.x - t.size.width, right.y - t.size.height / 2))
    }

    /** A dimension line with an arrow at each end. */
    fun span(a: Offset, b: Offset, color: Color = ink.muted) {
        d.drawLine(color, a, b, 1.5f * thin)
        val u = (b - a) / (b - a).getDistance() * (6 * thin)
        val n = Offset(-u.y, u.x) * 0.6f
        for ((p, s) in listOf(a to 1f, b to -1f)) { d.drawLine(color, p, p + u * s + n, 1.5f * thin); d.drawLine(color, p, p + u * s - n, 1.5f * thin) }
    }

    fun cross(at: Offset, name: String, below: Float = 19 * thin) {
        val r = 5 * thin
        d.drawLine(ink.accent, at + Offset(-r, -r), at + Offset(r, r), 3 * thin, StrokeCap.Round)
        d.drawLine(ink.accent, at + Offset(-r, r), at + Offset(r, -r), 3 * thin, StrokeCap.Round)
        label(name, at + Offset(0f, below), ink.accent)
    }

    /** From above, 4.85 x 1.8 m, its nose at [nose]. */
    fun carAbove(nose: Offset, m: Float) {
        fun box(from: Float, to: Float, half: Float, round: Float, c: Color) =
            d.drawRoundRect(c, Offset(nose.x - from * m, nose.y - half * m), Size((from - to) * m, 2 * half * m), CornerRadius(round * m))
        box(4.85f, 0f, 0.9f, 0.45f, ink.muted)
        box(2.0f, 1.45f, 0.68f, 0.18f, ink.background)
        box(4.25f, 3.85f, 0.62f, 0.15f, ink.background)
    }

    /** From the side, its nose at [nose] (x) and its wheels on the ground (y). */
    fun carSide(nose: Offset, m: Float) {
        fun p(x: Float, up: Float) = Offset(nose.x + (x - 4.85f) * m, nose.y - up * m)
        fun shape(q: List<Offset>) = Path().apply { moveTo(q[0].x, q[0].y); q.drop(1).forEach { lineTo(it.x, it.y) }; close() }
        val body = Path().apply {
            p(0.08f, 0.3f).let { moveTo(it.x, it.y) }
            p(0f, 0.85f).let { lineTo(it.x, it.y) }
            p(0.45f, 1.02f).let { lineTo(it.x, it.y) }
            val a = p(1.3f, 1.5f); val b = p(2.4f, 1.6f); val c = p(3.4f, 0.98f)
            cubicTo(a.x, a.y, b.x, b.y, c.x, c.y)
            val e = p(4.6f, 0.92f); val f = p(4.85f, 0.65f)
            quadraticTo(e.x, e.y, f.x, f.y)
            p(4.8f, 0.3f).let { lineTo(it.x, it.y) }
            close()
        }
        d.drawPath(body, ink.muted)
        d.drawPath(shape(listOf(p(1.05f, 1.03f), p(1.5f, 1.27f), p(1.95f, 1.33f), p(1.95f, 1.03f))), ink.background)
        d.drawPath(shape(listOf(p(2.07f, 1.03f), p(2.07f, 1.33f), p(2.5f, 1.27f), p(3.0f, 1.03f))), ink.background)
        for (x in listOf(0.95f, 3.9f)) {
            d.drawCircle(ink.background, 0.4f * m, p(x, 0.33f)); d.drawCircle(ink.text, 0.33f * m, p(x, 0.33f)); d.drawCircle(ink.background, 0.17f * m, p(x, 0.33f))
        }
    }

    /** The reflector on its tripod, 710 mm high, its open side to the car at the left. */
    fun stand(foot: Offset, m: Float, width: Float = 2f) {
        val top = foot - Offset(0f, 0.71f * m)
        for (x in listOf(-0.3f, 0.06f, 0.3f)) d.drawLine(ink.muted, top + Offset(0.12f * m, 0.1f * m), foot + Offset((x + 0.12f) * m, 0f), width * thin, StrokeCap.Round)
        d.drawPath(Path().apply { moveTo(top.x, top.y - 0.14f * m); lineTo(top.x + 0.17f * m, top.y); lineTo(top.x, top.y + 0.14f * m); close() }, ink.text)
    }

    /** A line hanging from [from] with its weight just over the floor. */
    fun plumb(from: Offset, floor: Float) {
        d.drawLine(ink.text, from, Offset(from.x, floor - 9 * thin), 1.2f * thin)
        d.drawPath(Path().apply { moveTo(from.x - 3.5f * thin, floor - 11 * thin); lineTo(from.x + 3.5f * thin, floor - 11 * thin); lineTo(from.x, floor - 2 * thin); close() }, ink.accent)
    }

    fun floor(y: Float, from: Float = 0f, to: Float = d.size.width) = d.drawLine(ink.outline, Offset(from, y), Offset(to, y), 1.5f * thin)
}

@Composable
private fun Picture(ratio: Float, @StringRes what: Int, modifier: Modifier = Modifier, draw: Pen.() -> Unit) {
    val ink = LocalInk.current
    val measurer = rememberTextMeasurer()
    val said = Units.fill(stringResource(what))
    Canvas(modifier.fillMaxWidth().padding(top = 12.dp).aspectRatio(ratio).semantics { contentDescription = said }) { Pen(this, ink, measurer).draw() }
}

/** The space to clear: from above it opens from the emblem to 4 m wide at 5 m; from the side, to 1.2 m high at 8 m. */
@Composable
private fun PlacePicture() = Picture(10f / 8.2f, R.string.picture_place) {
    val m = d.size.width / 10.4f
    val nose = 1.7f * m
    fun zone(q: List<Offset>) {
        val p = Path().apply { moveTo(q[0].x, q[0].y); q.drop(1).forEach { lineTo(it.x, it.y) }; close() }
        d.drawPath(p, ink.accent.copy(alpha = 0.18f)); d.drawPath(p, ink.accent, style = Stroke(1.2f * thin))
    }
    val mid = 3.1f * m
    zone(listOf(Offset(nose, mid), Offset(nose + 5 * m, mid - 2 * m), Offset(nose + 8 * m, mid - 2 * m), Offset(nose + 8 * m, mid + 2 * m), Offset(nose + 5 * m, mid + 2 * m)))
    carAbove(Offset(nose, mid), m)
    d.drawPath(Path().apply { moveTo(nose + 5.35f * m, mid); lineTo(nose + 5 * m, mid - 0.35f * m); lineTo(nose + 5 * m, mid + 0.35f * m); close() }, ink.text)
    span(Offset(nose, 0.75f * m), Offset(nose + 8 * m, 0.75f * m)); label(Units.fill("{8m}"), Offset(nose + 4 * m, 0.3f * m))
    span(Offset(nose, mid), Offset(nose + 5 * m, mid), ink.text); label(Units.fill("{5m}"), Offset(nose + 3.1f * m, mid - 0.42f * m))
    span(Offset(nose + 7.3f * m, mid - 2 * m), Offset(nose + 7.3f * m, mid + 2 * m)); labelBefore(Units.fill("{4m}"), Offset(nose + 7.15f * m, mid - 1.4f * m))
    val ground = 7.9f * m
    zone(listOf(Offset(nose, ground - 0.65f * m), Offset(nose + 8 * m, ground - 1.2f * m), Offset(nose + 8 * m, ground - 0.08f * m)))
    carSide(Offset(nose, ground), m); stand(Offset(nose + 5 * m, ground), m)
    floor(ground)
    span(Offset(nose + 7.75f * m, ground - 1.2f * m), Offset(nose + 7.75f * m, ground)); labelBefore(Units.fill("{1.2m}"), Offset(nose + 8 * m, ground - 1.65f * m))
}

@Composable
private fun GroundPicture() = Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(10.dp)) {
    val ink = LocalInk.current
    listOf(R.string.ground_level, R.string.ground_step, R.string.ground_slope).forEachIndexed { i, name ->
        Column(Modifier.weight(1f)) {
            Picture(1.5f, name) {
                val m = d.size.width / 8.2f
                val y = d.size.height - 1.5f * m
                val nose = 5.1f * m
                when (i) {
                    0 -> { floor(y); stand(Offset(7.3f * m, y), m * 1.25f, 1.3f) }
                    1 -> {
                        floor(y, to = 5.9f * m); d.drawLine(ink.outline, Offset(5.9f * m, y), Offset(5.9f * m, y - 0.7f * m), 1.5f * thin)
                        floor(y - 0.7f * m, 5.9f * m); stand(Offset(7.2f * m, y - 0.7f * m), m * 1.25f, 1.3f)
                    }
                    else -> {
                        floor(y, to = 5.6f * m)
                        d.rotate(-14f, Offset(5.6f * m, y)) { floor(y, 5.6f * m, 8.4f * m); stand(Offset(7.2f * m, y), m * 1.25f, 1.3f) }
                    }
                }
                carSide(Offset(nose, y), m)
            }
            Text((if (i == 0) "✓ " else "✗ ") + stringResource(name), color = if (i == 0) ink.accent else ink.danger, style = Type.Note)
        }
    }
}

@Composable
private fun MarksPicture() = Picture(2.7f, R.string.picture_marks) {
    val m = d.size.width / 6.6f
    val y = 1.75f * m
    val nose = 5.6f * m
    val rear = nose - 4.85f * m
    floor(y)
    carSide(Offset(nose, y), m)
    val front = Offset(nose + 0.05f * m, y - 0.68f * m); val back = Offset(rear - 0.05f * m, y - 0.86f * m)
    plumb(front, y); plumb(back, y)
    for (e in listOf(front, back)) d.drawCircle(ink.accent, 3 * thin, e)
    cross(Offset(front.x, y), "A"); cross(Offset(back.x, y), "B")
}

/** Also shown alone just before a calibration. */
@Composable
fun LinePicture() = Picture(2.9f, R.string.guide_picture) {
    val m = d.size.width / 11.6f
    val mid = 1.75f * m
    val nose = 5.4f * m
    val under = 0.9f * m + 14 * thin
    carAbove(Offset(nose, mid), m)
    d.drawLine(ink.accent, Offset(nose - 4.85f * m, mid), Offset(nose + 5.9f * m, mid), 1.6f * thin, pathEffect = dash)
    d.drawLine(ink.background, Offset(nose - 4.85f * m, mid), Offset(nose, mid), 1.6f * thin, pathEffect = dash)
    for ((x, name) in listOf(-4.85f to "B", 0f to "A", 5f to "C")) cross(Offset(nose + x * m, mid), name, under)
    span(Offset(nose, mid - 0.75f * m), Offset(nose + 5 * m, mid - 0.75f * m)); label(Units.fill("{5m}"), Offset(nose + 2.5f * m, mid - 1.2f * m))
}

@Composable
private fun StandPicture() {
    val car = stringResource(R.string.to_the_car)
    Picture(1.9f, R.string.picture_stand) {
        val m = d.size.height / 1.12f
        val y = 0.93f * m
        val x = d.size.width * 0.52f
        val top = y - 0.71f * m
        floor(y)
        val head = Offset(x + 0.34f * m, top + 0.09f * m)
        for (leg in listOf(0.12f, 0.38f, 0.6f)) d.drawLine(ink.muted, head, Offset(x + leg * m, y), 3.5f * thin, StrokeCap.Round)
        d.drawLine(ink.muted, Offset(x + 0.1f * m, top), Offset(head.x, top), 3.5f * thin, StrokeCap.Round)
        d.drawLine(ink.muted, Offset(head.x, top), head, 3.5f * thin, StrokeCap.Round)
        // The corner reflector: its open side to the left, the fold behind.
        val a = Offset(x - 0.02f * m, top - 0.17f * m); val b = Offset(x - 0.02f * m, top + 0.17f * m); val fold = Offset(x + 0.13f * m, top)
        d.drawPath(Path().apply { moveTo(a.x, a.y); lineTo(fold.x, fold.y); lineTo(b.x, b.y); close() }, ink.text)
        d.drawLine(ink.background, Offset(a.x, top), fold, 1.5f * thin)
        // The bubble level.
        val l = Offset(head.x - 0.1f * m, top - 0.11f * m)
        d.drawRoundRect(ink.accent, l, Size(0.2f * m, 0.08f * m), CornerRadius(0.04f * m), style = Stroke(1.5f * thin))
        d.drawCircle(ink.accent, 0.022f * m, l + Offset(0.1f * m, 0.04f * m))
        plumb(Offset(x, top + 0.02f * m), y)
        cross(Offset(x, y), "C")
        val h = x - 0.25f * m
        d.drawLine(ink.muted, Offset(h - 5 * thin, top), Offset(x - 0.04f * m, top), thin, pathEffect = dash)
        span(Offset(h, top), Offset(h, y)); labelBefore(Units.fill("{710mm}"), Offset(h - 8 * thin, (top + y) / 2))
        label("← $car", Offset(d.size.width * 0.16f, top), ink.muted, small = true)
    }
}
