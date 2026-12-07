package app.catdisk

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.min

internal const val SIBLING_LIMIT = 24
private const val RINGS = 3
private const val CENTER = .24f

internal sealed interface MapTarget {
    data class FileOrFolder(val entry: Entry) : MapTarget
    data class Status(val status: FileStatus) : MapTarget
    data class Other(val folder: String? = null, val status: FileStatus? = null) : MapTarget
}

internal data class MapSlice(val target: MapTarget, val totals: Totals, val color: Color)

private data class Arc(val slice: MapSlice, val ring: Int, val start: Float, val angle: Float) {
    val color get() = slice.color.copy(alpha = 1f - .17f * ring)
}

internal val diskColors = listOf(
    Color(0xFF1F7564), Color(0xFF427FA4), Color(0xFFD58D3C), Color(0xFF8A6799),
    Color(0xFF4A9087), Color(0xFF738246), Color(0xFFAD5D53), Color(0xFF5C68B3),
)
internal val otherColor = Color(0xFF758589)

internal fun statusColor(status: FileStatus): Color = when (status) {
    FileStatus.PROTECTED -> Color(0xFF5C68B3)
    FileStatus.CLEANUP -> Color(0xFFAD5D53)
    FileStatus.ORGANIZED -> Color(0xFF1F7564)
    FileStatus.REVIEW -> Color(0xFFD58D3C)
}

internal fun fileSlices(
    entries: List<MapEntry>,
    overflow: MapTarget.Other,
    color: Color? = null,
    limit: Int = SIBLING_LIMIT,
): List<MapSlice> {
    val largest = entries.take(limit).mapIndexed { index, item ->
        MapSlice(MapTarget.FileOrFolder(item.entry), item.totals, color ?: diskColors[index % diskColors.size])
    }
    val omitted = entries.drop(limit)
    if (omitted.isEmpty()) return largest
    val total = omitted.fold(Totals()) { sum, item -> sum + item.totals }
    return largest + MapSlice(overflow, total, otherColor)
}

@Composable
internal fun Sunburst(
    root: List<MapSlice>,
    children: (MapSlice) -> List<MapSlice>,
    onSelect: (MapTarget) -> Unit,
    onUp: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val arcs = buildList { buildArcs(root, 0, 0f, 360f, children, this) }
    val stateArcs by rememberUpdatedState(arcs)
    val choose by rememberUpdatedState(onSelect)
    val up by rememberUpdatedState(onUp)
    val rings = (arcs.maxOfOrNull(Arc::ring) ?: 0) + 1
    val currentRings by rememberUpdatedState(rings)
    val emptyColor = MaterialTheme.colorScheme.surfaceVariant
    Box(modifier.aspectRatio(1f), contentAlignment = Alignment.Center) {
        Canvas(
            Modifier.fillMaxSize().pointerInput(Unit) {
                detectTapGestures { point ->
                    val dx = point.x - size.width / 2f
                    val dy = point.y - size.height / 2f
                    val fraction = hypot(dx, dy) / (min(size.width, size.height) / 2f)
                    if (fraction < CENTER) {
                        up?.invoke()
                        return@detectTapGestures
                    }
                    val ring = ((fraction - CENTER) / (1 - CENTER) * currentRings).toInt()
                    val angle = ((atan2(dy, dx) * 180f / PI.toFloat()) + 450f) % 360f
                    if (fraction <= 1f) stateArcs.firstOrNull {
                        it.ring == ring && angle >= it.start && angle < it.start + it.angle
                    }?.let { choose(it.slice.target) }
                }
            },
        ) {
            val radius = size.minDimension / 2f
            val band = radius * (1 - CENTER) / rings
            if (arcs.isEmpty()) drawCircle(emptyColor, radius * (1 + CENTER) / 2, style = Stroke(band - 2))
            for (arc in arcs) {
                val r = radius * CENTER + band * (arc.ring + .5f)
                val gap = min(arc.angle * .15f, .9f)
                drawArc(arc.color, arc.start - 90 + gap / 2, arc.angle - gap, false,
                    Offset(center.x - r, center.y - r), Size(r * 2, r * 2), 1f, Stroke(band - 2))
            }
        }
        if (onUp == null) Text(if (arcs.isEmpty()) "0 B" else "Size", style = MaterialTheme.typography.labelLarge)
        else TextButton(onClick = onUp) { Text("Up") }
    }
}

private fun buildArcs(
    slices: List<MapSlice>,
    ring: Int,
    start: Float,
    angle: Float,
    children: (MapSlice) -> List<MapSlice>,
    output: MutableList<Arc>,
) {
    val total = slices.sumOf { it.totals.bytes }
    if (total <= 0L) return
    var offset = start.toDouble()
    for (slice in slices) {
        if (slice.totals.bytes <= 0) continue
        val sweep = angle.toDouble() * slice.totals.bytes / total
        output += Arc(slice, ring, offset.toFloat(), sweep.toFloat())
        if (ring + 1 < RINGS) buildArcs(children(slice), ring + 1, offset.toFloat(), sweep.toFloat(), children, output)
        offset += sweep
    }
}
