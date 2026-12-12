package t.mma.ui.miuix

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import java.util.Random

/**
 * Pixel-only geometry. No Android, Compose, clock, mutable global random or UI state.
 * Keep [seed] for the lifetime of a wall; animate the parent, not these coordinates.
 */
internal object BranchAuthorLayout {
    data class AvatarSlot(val memberIndex: Int, val x: Float, val y: Float, val radius: Float)
    data class HeartPoint(val x: Float, val y: Float)

    private data class Point(val x: Double, val y: Double)
    private data class Frame(val scale: Double, val left: Double, val top: Double)

    // The classic parametric heart, y inverted for screen coordinates. The exact same
    // polygon powers outlinePoints, circle containment and packing (including the cleft).
    private val outline = List(240) { index ->
        val t = 2.0 * PI * index / 240.0
        val s = sin(t)
        Point(16.0 * s * s * s, -(13.0 * cos(t) - 5.0 * cos(2.0 * t) -
            2.0 * cos(3.0 * t) - cos(4.0 * t)))
    }
    private val minX = outline.minOf { it.x }
    private val maxX = outline.maxOf { it.x }
    private val minY = outline.minOf { it.y }
    private val maxY = outline.maxOf { it.y }
    private val area = abs(outline.indices.sumOf { index ->
        val a = outline[index]
        val b = outline[(index + 1) % outline.size]
        a.x * b.y - b.x * a.y
    }) / 2.0

    private fun frame(width: Float, height: Float): Frame? {
        if (!width.isFinite() || !height.isFinite() || width <= 0f || height <= 0f) return null
        val scale = min(width.toDouble() / (maxX - minX), height.toDouble() / (maxY - minY)) * 0.93
        return Frame(scale, (width.toDouble() - (maxX - minX) * scale) / 2.0,
            (height.toDouble() - (maxY - minY) * scale) / 2.0)
    }

    /** Closed by the caller; coordinates are px, uniformly fitted and centered with 3.5% margin. */
    fun outlinePoints(width: Float, height: Float): List<HeartPoint> {
        val f = frame(width, height) ?: return emptyList()
        return outline.map { HeartPoint((f.left + (it.x - minX) * f.scale).toFloat(),
            (f.top + (it.y - minY) * f.scale).toFloat()) }
    }

    /** True only when the whole disk is inside the same polygon as [outlinePoints]. */
    fun contains(x: Float, y: Float, width: Float, height: Float, radius: Float = 0f): Boolean {
        if (!x.isFinite() || !y.isFinite() || !radius.isFinite() || radius < 0f) return false
        val f = frame(width, height) ?: return false
        val point = Point((x.toDouble() - f.left) / f.scale + minX,
            (y.toDouble() - f.top) / f.scale + minY)
        return clearance(point) + 1e-8 >= radius.toDouble() / f.scale
    }

    /**
     * Each member index occurs exactly once, including degenerate canvases (zero-radius slots).
     * Count <= 0 gives an empty list. Invalid dimensions give finite, zero-radius slots.
     * Positive representable canvases use identical disk radii and have a real packing gap.
     */
    fun arrange(count: Int, width: Float, height: Float, seed: Long): List<AvatarSlot> {
        if (count <= 0) return emptyList()
        val f = frame(width, height)
        val fallbackX = if (width.isFinite() && width > 0f) width / 2f else 0f
        val fallbackY = if (height.isFinite() && height > 0f) height / 2f else 0f
        if (f == null) return List(count) { AvatarSlot(it, fallbackX, fallbackY, 0f) }
        // java.util.Random stores 48 bits. Mix all 64 seed bits first so, in particular,
        // Long.MIN_VALUE and zero (or Long.MAX_VALUE and -1) do not alias by truncation.
        val random = Random(mixSeed(seed))
        val centers: List<Point>
        val radius: Double
        when (count) {
            1 -> {
                val point = Point(singleCenter.x + (random.nextDouble() - 0.5) * 0.16,
                    singleCenter.y + (random.nextDouble() - 0.5) * 0.16)
                centers = listOf(point)
                radius = clearance(point) * 0.995
            }
            2 -> {
                // Large, separate disks in the upper left/right lobes; never a tiny generic grid.
                val dx = (random.nextDouble() - 0.5) * 0.24
                val dy = (random.nextDouble() - 0.5) * 0.24
                val left = Point(pairCenter.x + dx, pairCenter.y + dy)
                val right = Point(-pairCenter.x + dx, pairCenter.y - dy)
                centers = listOf(left, right)
                radius = min(min(clearance(left), clearance(right)), distance(left, right) / 2.0) * 0.99
            }
            else -> {
                // A seeded hexagonal packing plus tiny bounded jitter, not a top-left prefix.
                // Search for the largest feasible radius. Candidate count need not be strictly
                // monotone as lattice rows move: only retain explicitly feasible snapshots.
                val phaseX = random.nextDouble()
                val phaseY = random.nextDouble()
                var low = sqrt(area / (count * PI)) * 0.38
                var best = lattice(low, phaseX, phaseY)
                while (best.size < count) {
                    low *= 0.75
                    best = lattice(low, phaseX, phaseY)
                }
                var high = min(maxX - minX, maxY - minY) / 2.0
                repeat(18) {
                    val middle = (low + high) / 2.0
                    val candidate = lattice(middle, phaseX, phaseY)
                    if (candidate.size >= count) {
                        low = middle
                        best = candidate
                    } else high = middle
                }
                // FPS covers both lobes and the lower tip if a radius leaves surplus nodes.
                val selected = spread(best, count, random)
                centers = selected.map {
                    val angle = random.nextDouble() * 2.0 * PI
                    val jitter = sqrt(random.nextDouble()) * low * 0.035
                    Point(it.x + cos(angle) * jitter, it.y + sin(angle) * jitter)
                }
                radius = low * 0.995
            }
        }
        val indices = (0 until count).toMutableList()
        for (index in indices.lastIndex downTo 1) {
            val other = random.nextInt(index + 1)
            val swap = indices[index]
            indices[index] = indices[other]
            indices[other] = swap
        }
        val pxRadius = (radius * f.scale).toFloat()
        // Float cannot distinguish nearby centers on extremely anisotropic/subnormal canvases.
        // Collapse to radius zero rather than emitting infinities or overlapping visible disks.
        val precision = max(Math.ulp(fallbackX).toDouble(), Math.ulp(fallbackY).toDouble())
        if (pxRadius <= 0f || pxRadius.toDouble() < precision * 8.0) {
            return List(count) { AvatarSlot(indices[it], fallbackX, fallbackY, 0f) }
        }
        return centers.mapIndexed { index, point ->
            AvatarSlot(indices[index], (f.left + (point.x - minX) * f.scale).toFloat(),
                (f.top + (point.y - minY) * f.scale).toFloat(), pxRadius)
        }
    }

    private fun mixSeed(seed: Long): Long {
        var value = seed
        value = (value xor (value ushr 30)) * -4658895280553007687L
        value = (value xor (value ushr 27)) * -7723592293110705685L
        return value xor (value ushr 31)
    }

    private fun lattice(radius: Double, phaseX: Double, phaseY: Double): List<Point> {
        val stepX = radius * 2.16
        val stepY = stepX * sqrt(3.0) / 2.0
        val result = ArrayList<Point>()
        val rows = floor((maxY - minY) / stepY).toInt() + 1
        for (row in 0..rows) {
            val y = minY + (row + phaseY) * stepY
            if (y > maxY) break
            val startX = minX + (phaseX + (row and 1) * 0.5) * stepX
            var x = startX
            while (x <= maxX) {
                val point = Point(x, y)
                // Reserve more than jitter's maximum displacement at the contour.
                if (clearance(point) >= radius * 1.04) result.add(point)
                x += stepX
            }
        }
        return result
    }

    private fun spread(points: List<Point>, count: Int, random: Random): List<Point> {
        if (points.size == count) return points
        val selected = ArrayList<Point>(count)
        val nearest = DoubleArray(points.size) { Double.POSITIVE_INFINITY }
        val used = BooleanArray(points.size)
        var next = random.nextInt(points.size)
        repeat(count) {
            val center = points[next]
            selected.add(center)
            used[next] = true
            var greatest = -1.0
            for (index in points.indices) {
                if (used[index]) continue
                val dx = points[index].x - center.x
                val dy = points[index].y - center.y
                nearest[index] = min(nearest[index], dx * dx + dy * dy)
                if (nearest[index] > greatest) {
                    greatest = nearest[index]
                    next = index
                }
            }
        }
        return selected
    }

    private fun distance(a: Point, b: Point): Double =
        sqrt((a.x - b.x) * (a.x - b.x) + (a.y - b.y) * (a.y - b.y))

    /** Signed point-to-polygon clearance, using segments rather than just contour vertices. */
    private fun clearance(point: Point): Double {
        var inside = false
        var squared = Double.POSITIVE_INFINITY
        for (index in outline.indices) {
            val a = outline[index]
            val b = outline[(index + 1) % outline.size]
            if ((a.y > point.y) != (b.y > point.y) &&
                point.x < (b.x - a.x) * (point.y - a.y) / (b.y - a.y) + a.x) inside = !inside
            val dx = b.x - a.x
            val dy = b.y - a.y
            val length = dx * dx + dy * dy
            val t = if (length == 0.0) 0.0 else
                (((point.x - a.x) * dx + (point.y - a.y) * dy) / length).coerceIn(0.0, 1.0)
            val ex = point.x - (a.x + t * dx)
            val ey = point.y - (a.y + t * dy)
            squared = min(squared, ex * ex + ey * ey)
        }
        val result = sqrt(squared)
        return if (inside) result else -result
    }

    private fun largestCenter(pair: Boolean): Point {
        var best = if (pair) Point(-7.5, -3.0) else Point(0.0, 2.0)
        fun score(p: Point): Double = if (pair) min(clearance(p), -p.x) else clearance(p)
        var step = 1.0
        // Search globally first, then refine locally. Once per process via lazy properties.
        var y = minY
        while (y <= maxY) {
            var x = if (pair) minX else 0.0
            val end = if (pair) -1.0 else 0.0
            while (x <= end) {
                val point = Point(x, y)
                if (score(point) > score(best)) best = point
                x += step
            }
            y += step
        }
        repeat(6) {
            step /= 4.0
            val origin = best
            for (ix in -4..4) for (iy in -4..4) {
                val point = Point(if (pair) origin.x + ix * step else 0.0, origin.y + iy * step)
                if (score(point) > score(best)) best = point
            }
        }
        return best
    }

    private val singleCenter by lazy { largestCenter(false) }
    private val pairCenter by lazy { largestCenter(true) }
}
