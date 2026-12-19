package app.icam.camera

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import androidx.exifinterface.media.ExifInterface
import java.io.File
import java.io.IOException
import kotlin.math.*

/** A guided, horizontal sweep. Adjacent captures are registered by their actual overlap. */
internal class Panorama(private val verticalFov: Double?) {
    private data class Tile(val frame: Bitmap, val x: Int, val y: Int, val probe: Probe)
    private val tiles = ArrayList<Tile>()
    private var direction = 0
    val count get() = tiles.size

    fun append(jpeg: File): Int {
        if (count >= LIMIT) return count
        val frame = project(readUpright(jpeg), verticalFov)
        try {
            val probe = Probe(frame)
            val previous = tiles.lastOrNull()
            val tile = if (previous == null) Tile(frame, 0, 0, probe) else {
                if (previous.frame.width != frame.width || previous.frame.height != frame.height)
                    throw IOException("Keep your phone upright during the sweep")
                val (dx, dy) = align(previous.probe, probe, direction)
                    ?: throw IOException("Couldn't match the overlap. Hold level and keep about half the last shot visible.")
                val movement = (dx * frame.width.toDouble() / probe.w).roundToInt()
                val rise = (dy * frame.height.toDouble() / probe.h).roundToInt()
                if (abs(previous.y + rise) > frame.height / 4)
                    throw IOException("Keep the camera level and try that frame again")
                direction = movement.sign
                Tile(frame, previous.x + movement, previous.y + rise, probe)
            }
            tiles.add(tile)
            return count
        } catch (e: Exception) { frame.recycle(); throw e }
    }

    fun finish(out: File) {
        require(count >= 2)
        val sorted = tiles.sortedBy { it.x }
        val width = sorted.last().x - sorted.first().x + sorted.first().frame.width
        val projTrim = if (verticalFov == null) 0 else sorted.first().frame.height / 8
        val top = sorted.maxOf { it.y } + projTrim
        val bottom = sorted.minOf { it.y + it.frame.height } - projTrim
        val bitmap = Bitmap.createBitmap(width, bottom - top, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bitmap)
            val origin = sorted.first().x
            val paint = Paint(Paint.FILTER_BITMAP_FLAG)
            var right = 0
            for (tile in sorted) {
                val x = tile.x - origin
                val y = tile.y - top
                val overlap = (right - x).coerceIn(0, tile.frame.width)
                if (overlap > 0) {
                    val seam = (overlap / 2).coerceAtMost(160)
                    val start = (overlap - seam) / 2
                    val frontier = start + seam
                    if (seam > 0) {
                        // Composite the transition a row at a time to keep the working memory small.
                        val under = IntArray(seam)
                        val over = IntArray(seam)
                        for (row in 0 until bitmap.height) {
                            bitmap.getPixels(under, 0, seam, x + start, row, seam, 1)
                            tile.frame.getPixels(over, 0, seam, start, row - y, seam, 1)
                            for (i in 0 until seam) under[i] = blend(under[i], over[i], i * 256 / seam)
                            bitmap.setPixels(under, 0, seam, x + start, row, seam, 1)
                        }
                    }
                    canvas.save()
                    canvas.clipRect(x + frontier, 0, width, bitmap.height)
                    canvas.drawBitmap(tile.frame, x.toFloat(), y.toFloat(), paint)
                    canvas.restore()
                } else canvas.drawBitmap(tile.frame, x.toFloat(), y.toFloat(), paint)
                right = x + tile.frame.width
            }
            out.outputStream().use { if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 97, it)) throw IOException("Could not encode panorama") }
        } finally { bitmap.recycle() }
    }

    fun clear() { tiles.forEach { it.frame.recycle() }; tiles.clear(); direction = 0 }

    private class Probe(frame: Bitmap) {
        val w = 144
        val h = (w * frame.height.toDouble() / frame.width).roundToInt().coerceAtLeast(64)
        private val gray = IntArray(w * h)
        val detail = IntArray(w * h)
        init {
            val copy = Bitmap.createScaledBitmap(frame, w, h, true)
            try {
                copy.getPixels(gray, 0, w, 0, 0, w, h)
            } finally { if (copy !== frame) copy.recycle() }
            for (i in gray.indices) {
                val p = gray[i]
                gray[i] = ((p shr 16 and 255) * 77 + (p shr 8 and 255) * 150 + (p and 255) * 29) shr 8
            }
            for (y in 1 until h - 1) for (x in 1 until w - 1) {
                val i = y * w + x
                detail[i] = 4 * gray[i] - gray[i - 1] - gray[i + 1] - gray[i - w] - gray[i + w]
            }
        }
    }

    private fun align(a: Probe, b: Probe, direction: Int): Pair<Int, Int>? {
        val w = a.w
        val h = a.h
        if (h != b.h) return null
        val maxY = h / 9
        val minX = w / 5
        val maxX = w * 3 / 5
        fun legal(x: Int, y: Int) = abs(y) <= maxY && abs(x) in minX..maxX &&
            (direction == 0 || x.sign == direction)
        fun score(dx: Int, dy: Int, stride: Int): Double {
            if (!legal(dx, dy)) return -1.0
            val x0 = max(3, dx + 3); val x1 = min(w - 3, w + dx - 3)
            val y0 = max(h / 6, dy + h / 6); val y1 = min(h * 5 / 6, dy + h * 5 / 6)
            var sum = 0L; var aa = 0L; var bb = 0L; var n = 0
            for (y in y0 until y1 step stride) for (x in x0 until x1 step stride) {
                val f = a.detail[y * w + x].coerceIn(-95, 95)
                val g = b.detail[(y - dy) * w + x - dx].coerceIn(-95, 95)
                sum += f * g; aa += f * f; bb += g * g; n++
            }
            if (aa < 12 * n || bb < 12 * n || n < 30) return -1.0
            return sum / sqrt(aa.toDouble() * bb)
        }
        data class Candidate(val x: Int, val y: Int, val rho: Double)
        val shortlist = ArrayList<Candidate>()
        // Search every offset at a sparse pixel stride so sharp overlaps aren't skipped.
        for (dx in -maxX..maxX) for (dy in -maxY..maxY) {
            if (!legal(dx, dy)) continue
            val r = score(dx, dy, 5)
            if (r > .20) shortlist.add(Candidate(dx, dy, r))
        }
        val ranked = shortlist.sortedByDescending { it.rho }.take(24).map { p ->
            p.copy(rho = score(p.x, p.y, 2))
        }.sortedByDescending { it.rho }
        val best = ranked.firstOrNull()?.takeIf { it.rho >= .36 } ?: return null
        val other = ranked.firstOrNull { abs(it.x - best.x) >= 8 || abs(it.y - best.y) >= 6 }
        if (other != null && other.rho > best.rho - .055) return null
        return best.x to best.y
    }

    companion object {
        const val LIMIT = 6
        private fun blend(a: Int, b: Int, weight: Int): Int {
            fun c(shift: Int): Int = (((a shr shift and 255) * (256 - weight) + (b shr shift and 255) * weight) shr 8) shl shift
            return 0xff000000.toInt() or c(16) or c(8) or c(0)
        }
        private fun readUpright(jpeg: File): Bitmap {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(jpeg.path, bounds)
            if (min(bounds.outWidth, bounds.outHeight) < 1) throw IOException("Image couldn't be read")
            var sample = 1
            while (max(bounds.outWidth, bounds.outHeight) / sample > 2560) sample *= 2
            val source = BitmapFactory.decodeFile(jpeg.path, BitmapFactory.Options().apply { inSampleSize = sample })
                ?: throw IOException("Image couldn't be read")
            val exif = ExifInterface(jpeg)
            val matrix = Matrix().apply {
                if (exif.isFlipped) setScale(-1f, 1f)
                postRotate(exif.rotationDegrees.toFloat())
                val s = min(1f, 1440f / max(source.width, source.height))
                postScale(s, s)
            }
            return Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true).also {
                if (it !== source) source.recycle()
            }
        }
        private fun project(source: Bitmap, verticalFov: Double?): Bitmap {
            val fov = verticalFov?.takeIf { it in .45..1.75 } ?: return source
            val sw = source.width; val h = source.height
            val focal = h / (2 * tan(fov / 2))
            val w = (2 * focal * atan((sw - 2) / (2 * focal))).roundToInt().coerceAtLeast(1)
            val pixels = IntArray(sw * h)
            source.getPixels(pixels, 0, sw, 0, 0, sw, h)
            val warped = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val row = IntArray(w)
            val srcX = DoubleArray(w) { x -> (sw - 1) / 2.0 + focal * tan((x - (w - 1) / 2.0) / focal) }
            val scales = DoubleArray(w) { x -> 1 / cos((x - (w - 1) / 2.0) / focal) }
            val midY = (h - 1) / 2.0
            for (y in 0 until h) {
                for (x in 0 until w) {
                    val sy = (midY + (y - midY) * scales[x]).coerceIn(0.0, h - 1.0)
                    val sx = srcX[x].coerceIn(0.0, sw - 1.0)
                    val iy = sy.toInt(); val ix = sx.toInt(); val jx = min(ix + 1, sw - 1); val jy = min(iy + 1, h - 1)
                    val a = blend(pixels[iy * sw + ix], pixels[iy * sw + jx], ((sx - ix) * 256).toInt())
                    val b = blend(pixels[jy * sw + ix], pixels[jy * sw + jx], ((sx - ix) * 256).toInt())
                    row[x] = blend(a, b, ((sy - iy) * 256).toInt())
                }
                warped.setPixels(row, 0, w, 0, y, w, 1)
            }
            source.recycle()
            return warped
        }
    }
}
