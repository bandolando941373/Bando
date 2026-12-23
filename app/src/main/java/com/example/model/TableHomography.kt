package com.example.model

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * True 4-corner projective homography mapping between normalized/pixel screen space
 * and isotropic table coordinates `[0..geometry.width] x [0..geometry.height]`.
 *
 * When calibrated corners are degenerate, nearly collinear, or self-intersecting,
 * [isFallback] is true, [isValid] is false, and the transform safely falls back to
 * an axis-aligned rectangle map so rendering and aiming never produce NaN/Inf.
 */
class TableHomography private constructor(
    private val hTableToScreen: DoubleArray, // 3x3 row-major (table -> screen px)
    private val hScreenToTable: DoubleArray, // 3x3 row-major (screen px -> table)
    val corners: TableCorners,
    val displayWidthPx: Int,
    val displayHeightPx: Int,
    val tableWidth: Float,
    val tableHeight: Float,
    val isVertical: Boolean,
    val isValid: Boolean,
    val isFallback: Boolean,
    private val fallbackRect: NormalizedRect,
) {
    /** Projects a table coordinate into screen pixel space. */
    fun tableToScreen(point: Vec2): Vec2 {
        if (isFallback) {
            val left = fallbackRect.left * displayWidthPx
            val top = fallbackRect.top * displayHeightPx
            val tw = (fallbackRect.width * displayWidthPx).coerceAtLeast(1f)
            val th = (fallbackRect.height * displayHeightPx).coerceAtLeast(1f)
            return if (isVertical) {
                Vec2(left + (point.y / tableHeight) * tw, top + (point.x / tableWidth) * th)
            } else {
                Vec2(left + (point.x / tableWidth) * tw, top + (point.y / tableHeight) * th)
            }
        }
        return project(hTableToScreen, point.x.toDouble(), point.y.toDouble())
    }

    /** Projects a screen pixel coordinate into table space. */
    fun screenToTable(screenPx: Vec2): Vec2 {
        if (isFallback) {
            val left = fallbackRect.left * displayWidthPx
            val top = fallbackRect.top * displayHeightPx
            val tw = (fallbackRect.width * displayWidthPx).coerceAtLeast(1f)
            val th = (fallbackRect.height * displayHeightPx).coerceAtLeast(1f)
            val nx = (screenPx.x - left) / tw
            val ny = (screenPx.y - top) / th
            return if (isVertical) {
                Vec2(ny * tableWidth, nx * tableHeight)
            } else {
                Vec2(nx * tableWidth, ny * tableHeight)
            }
        }
        return project(hScreenToTable, screenPx.x.toDouble(), screenPx.y.toDouble())
    }

    /** Projects a table coordinate into normalized screen space `[0..1]`. */
    fun tableToScreenNorm(point: Vec2): Vec2 {
        val px = tableToScreen(point)
        return Vec2(
            px.x / displayWidthPx.coerceAtLeast(1),
            px.y / displayHeightPx.coerceAtLeast(1),
        )
    }

    /** Projects a normalized screen coordinate `[0..1]` into table space. */
    fun screenNormToTable(norm: Vec2): Vec2 {
        return screenToTable(
            Vec2(
                norm.x * displayWidthPx.coerceAtLeast(1),
                norm.y * displayHeightPx.coerceAtLeast(1),
            ),
        )
    }

    /**
     * Converts a table-space angle at [cueTable] into a screen-space direction angle (radians)
     * by projecting a short ray segment through the homography so perspective skew is respected.
     */
    fun tableAngleToScreenAngle(cueTable: Vec2, tableAngleRad: Float, stepUnits: Float = 0.20f): Float {
        val p0 = tableToScreen(cueTable)
        val ahead = cueTable + Vec2(cos(tableAngleRad), sin(tableAngleRad)) * stepUnits
        val p1 = tableToScreen(ahead)
        val d = p1 - p0
        return atan2(d.y, d.x)
    }

    /**
     * Converts a measured ball radius in pixels at [centerScreenPx] into isotropic table units
     * by averaging horizontal and vertical mapped spans through the inverse homography.
     */
    fun pixelRadiusToTableRadius(centerScreenPx: Vec2, radiusPx: Float): Float {
        if (radiusPx <= 0.5f) return TableSpec.BALL_RADIUS
        val c = screenToTable(centerScreenPx)
        val rx = (screenToTable(Vec2(centerScreenPx.x + radiusPx, centerScreenPx.y)) - c).length()
        val ry = (screenToTable(Vec2(centerScreenPx.x, centerScreenPx.y + radiusPx)) - c).length()
        val avg = (rx + ry) * 0.5f
        return if (avg.isFinite() && avg > 0.005f) avg else TableSpec.BALL_RADIUS
    }

    /**
     * Returns true when [point] in screen pixels falls inside the calibrated quadrilateral.
     */
    fun isScreenPointInsideQuad(screenPx: Vec2, marginUnits: Float = 0f): Boolean {
        val t = screenToTable(screenPx)
        return t.x >= -marginUnits &&
            t.x <= tableWidth + marginUnits &&
            t.y >= -marginUnits &&
            t.y <= tableHeight + marginUnits
    }

    companion object {
        private fun project(h: DoubleArray, x: Double, y: Double): Vec2 {
            val w = h[6] * x + h[7] * y + h[8]
            if (abs(w) < 1e-9 || !w.isFinite()) return Vec2(0f, 0f)
            val ox = (h[0] * x + h[1] * y + h[2]) / w
            val oy = (h[3] * x + h[4] * y + h[5]) / w
            return Vec2(ox.toFloat(), oy.toFloat())
        }

        /**
         * Checks whether the 4 corners form a strictly convex, non-self-intersecting quad with
         * adequate area (at least 1.5% of the screen).
         */
        fun isValidQuad(corners: TableCorners, screenWidthPx: Int = 1000, screenHeightPx: Int = 1000): Boolean {
            val w = screenWidthPx.coerceAtLeast(1).toFloat()
            val h = screenHeightPx.coerceAtLeast(1).toFloat()
            val pts = arrayOf(
                Vec2(corners.topLeft.x * w, corners.topLeft.y * h),
                Vec2(corners.topRight.x * w, corners.topRight.y * h),
                Vec2(corners.bottomRight.x * w, corners.bottomRight.y * h),
                Vec2(corners.bottomLeft.x * w, corners.bottomLeft.y * h),
            )
            // Check finite & minimum edge lengths
            for (i in 0 until 4) {
                val a = pts[i]
                val b = pts[(i + 1) % 4]
                if (!a.x.isFinite() || !a.y.isFinite()) return false
                if (hypot(b.x - a.x, b.y - a.y) < minOf(w, h) * 0.08f) return false
            }
            // Check all 4 cross products share the same sign (strictly convex, non-self-intersecting)
            var sign = 0
            for (i in 0 until 4) {
                val p0 = pts[i]
                val p1 = pts[(i + 1) % 4]
                val p2 = pts[(i + 2) % 4]
                val cross = (p1.x - p0.x) * (p2.y - p1.y) - (p1.y - p0.y) * (p2.x - p1.x)
                if (abs(cross) < 1e-2f) return false
                val curSign = if (cross > 0f) 1 else -1
                if (sign == 0) sign = curSign else if (sign != curSign) return false
            }
            // Shoelace area check
            var area2 = 0f
            for (i in 0 until 4) {
                val a = pts[i]
                val b = pts[(i + 1) % 4]
                area2 += (a.x * b.y - b.x * a.y)
            }
            val area = abs(area2) * 0.5f
            return area >= w * h * 0.015f
        }

        /** Computes natural aspect ratio of a calibrated quad using averaged opposite edge lengths. */
        fun estimateQuadAspectRatio(corners: TableCorners, screenWidthPx: Int, screenHeightPx: Int): Float {
            val w = screenWidthPx.coerceAtLeast(1).toFloat()
            val h = screenHeightPx.coerceAtLeast(1).toFloat()
            val tl = Vec2(corners.topLeft.x * w, corners.topLeft.y * h)
            val tr = Vec2(corners.topRight.x * w, corners.topRight.y * h)
            val bl = Vec2(corners.bottomLeft.x * w, corners.bottomLeft.y * h)
            val br = Vec2(corners.bottomRight.x * w, corners.bottomRight.y * h)
            val horizAvg = ((tr - tl).length() + (br - bl).length()) * 0.5f
            val vertAvg = ((bl - tl).length() + (br - tr).length()) * 0.5f
            val shortSide = minOf(horizAvg, vertAvg).coerceAtLeast(1f)
            val longSide = maxOf(horizAvg, vertAvg).coerceAtLeast(1f)
            return longSide / shortSide
        }

        /** True if the calibrated quad is oriented taller than wide (portrait phone pool table). */
        fun isVerticalQuad(corners: TableCorners, screenWidthPx: Int, screenHeightPx: Int): Boolean {
            val w = screenWidthPx.coerceAtLeast(1).toFloat()
            val h = screenHeightPx.coerceAtLeast(1).toFloat()
            val tl = Vec2(corners.topLeft.x * w, corners.topLeft.y * h)
            val tr = Vec2(corners.topRight.x * w, corners.topRight.y * h)
            val bl = Vec2(corners.bottomLeft.x * w, corners.bottomLeft.y * h)
            val br = Vec2(corners.bottomRight.x * w, corners.bottomRight.y * h)
            val horizAvg = ((tr - tl).length() + (br - bl).length()) * 0.5f
            val vertAvg = ((bl - tl).length() + (br - tr).length()) * 0.5f
            return vertAvg > horizAvg * 1.12f
        }

        fun fromCorners(
            corners: TableCorners,
            displayWidthPx: Int,
            displayHeightPx: Int,
            geometry: TableGeometry,
        ): TableHomography {
            val wPx = displayWidthPx.coerceAtLeast(1)
            val hPx = displayHeightPx.coerceAtLeast(1)
            val rect = corners.toNormalizedRect()
            val vertical = isVerticalQuad(corners, wPx, hPx)

            if (!isValidQuad(corners, wPx, hPx)) {
                return TableHomography(
                    hTableToScreen = identity3(),
                    hScreenToTable = identity3(),
                    corners = corners,
                    displayWidthPx = wPx,
                    displayHeightPx = hPx,
                    tableWidth = geometry.width,
                    tableHeight = geometry.height,
                    isVertical = vertical,
                    isValid = false,
                    isFallback = true,
                    fallbackRect = rect,
                )
            }

            // Source points in table coordinates matching corner correspondence
            val src = if (vertical) {
                arrayOf(
                    doubleArrayOf(0.0, 0.0),
                    doubleArrayOf(0.0, geometry.height.toDouble()),
                    doubleArrayOf(geometry.width.toDouble(), geometry.height.toDouble()),
                    doubleArrayOf(geometry.width.toDouble(), 0.0),
                )
            } else {
                arrayOf(
                    doubleArrayOf(0.0, 0.0),
                    doubleArrayOf(geometry.width.toDouble(), 0.0),
                    doubleArrayOf(geometry.width.toDouble(), geometry.height.toDouble()),
                    doubleArrayOf(0.0, geometry.height.toDouble()),
                )
            }
            val dst = arrayOf(
                doubleArrayOf((corners.topLeft.x * wPx).toDouble(), (corners.topLeft.y * hPx).toDouble()),
                doubleArrayOf((corners.topRight.x * wPx).toDouble(), (corners.topRight.y * hPx).toDouble()),
                doubleArrayOf((corners.bottomRight.x * wPx).toDouble(), (corners.bottomRight.y * hPx).toDouble()),
                doubleArrayOf((corners.bottomLeft.x * wPx).toDouble(), (corners.bottomLeft.y * hPx).toDouble()),
            )

            val hFwd = solveHomography(src, dst)
            val hInv = hFwd?.let { invert3x3(it) }
            if (hFwd == null || hInv == null) {
                return TableHomography(
                    hTableToScreen = identity3(),
                    hScreenToTable = identity3(),
                    corners = corners,
                    displayWidthPx = wPx,
                    displayHeightPx = hPx,
                    tableWidth = geometry.width,
                    tableHeight = geometry.height,
                    isVertical = vertical,
                    isValid = false,
                    isFallback = true,
                    fallbackRect = rect,
                )
            }

            return TableHomography(
                hTableToScreen = hFwd,
                hScreenToTable = hInv,
                corners = corners,
                displayWidthPx = wPx,
                displayHeightPx = hPx,
                tableWidth = geometry.width,
                tableHeight = geometry.height,
                isVertical = vertical,
                isValid = true,
                isFallback = false,
                fallbackRect = rect,
            )
        }

        fun fromRect(
            bounds: NormalizedRect,
            displayWidthPx: Int,
            displayHeightPx: Int,
            geometry: TableGeometry,
        ): TableHomography = fromCorners(
            corners = TableCorners.fromRect(bounds),
            displayWidthPx = displayWidthPx,
            displayHeightPx = displayHeightPx,
            geometry = geometry,
        )

        private fun identity3(): DoubleArray = doubleArrayOf(
            1.0, 0.0, 0.0,
            0.0, 1.0, 0.0,
            0.0, 0.0, 1.0,
        )

        /** Solves 8x8 linear system for projective homography mapping `src[i]` -> `dst[i]`. */
        private fun solveHomography(src: Array<DoubleArray>, dst: Array<DoubleArray>): DoubleArray? {
            val a = Array(8) { DoubleArray(9) }
            for (i in 0 until 4) {
                val sx = src[i][0]
                val sy = src[i][1]
                val dx = dst[i][0]
                val dy = dst[i][1]

                val r0 = i * 2
                a[r0][0] = sx; a[r0][1] = sy; a[r0][2] = 1.0
                a[r0][3] = 0.0; a[r0][4] = 0.0; a[r0][5] = 0.0
                a[r0][6] = -dx * sx; a[r0][7] = -dx * sy
                a[r0][8] = dx

                val r1 = r0 + 1
                a[r1][0] = 0.0; a[r1][1] = 0.0; a[r1][2] = 0.0
                a[r1][3] = sx; a[r1][4] = sy; a[r1][5] = 1.0
                a[r1][6] = -dy * sx; a[r1][7] = -dy * sy
                a[r1][8] = dy
            }

            // Gaussian elimination with partial pivoting
            for (col in 0 until 8) {
                var pivotRow = col
                var bestAbs = abs(a[col][col])
                for (r in col + 1 until 8) {
                    val v = abs(a[r][col])
                    if (v > bestAbs) {
                        bestAbs = v
                        pivotRow = r
                    }
                }
                if (bestAbs < 1e-10) return null
                if (pivotRow != col) {
                    val tmp = a[col]
                    a[col] = a[pivotRow]
                    a[pivotRow] = tmp
                }
                val pivot = a[col][col]
                for (c in col..8) a[col][c] /= pivot
                for (r in 0 until 8) {
                    if (r == col) continue
                    val factor = a[r][col]
                    if (abs(factor) < 1e-14) continue
                    for (c in col..8) a[r][c] -= factor * a[col][c]
                }
            }

            val out = DoubleArray(9)
            for (i in 0 until 8) {
                val v = a[i][8]
                if (!v.isFinite()) return null
                out[i] = v
            }
            out[8] = 1.0
            return out
        }

        private fun invert3x3(m: DoubleArray): DoubleArray? {
            val a = m[0]; val b = m[1]; val c = m[2]
            val d = m[3]; val e = m[4]; val f = m[5]
            val g = m[6]; val h = m[7]; val i = m[8]

            val c00 = e * i - f * h
            val c01 = -(d * i - f * g)
            val c02 = d * h - e * g
            val det = a * c00 + b * c01 + c * c02
            if (abs(det) < 1e-12 || !det.isFinite()) return null
            val invDet = 1.0 / det

            val out = doubleArrayOf(
                c00 * invDet,
                -(b * i - c * h) * invDet,
                (b * f - c * e) * invDet,
                c01 * invDet,
                (a * i - c * g) * invDet,
                -(a * f - c * d) * invDet,
                c02 * invDet,
                -(a * h - b * g) * invDet,
                (a * e - b * d) * invDet,
            )
            return if (out.all { it.isFinite() }) out else null
        }
    }
}
