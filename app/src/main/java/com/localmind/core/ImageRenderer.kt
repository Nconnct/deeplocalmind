package com.localmind.core

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import java.io.ByteArrayOutputStream

/**
 * Draws pictures from simple text commands and encodes them as PNG or an animated GIF.
 * This is programmatic art (shapes, text, charts, sprites), not photo-realistic AI images.
 */
object ImageRenderer {

    class Result(val bytes: ByteArray, val frames: Int, val width: Int, val height: Int)

    private const val MAX_FRAMES = 60
    private val WS = Regex("\\s+")

    fun render(drawing: String, asGif: Boolean, fps: Int): Result {
        var w = 512
        var h = 512
        var bg = Color.WHITE
        val frames = ArrayList<ArrayList<String>>()
        var cur = ArrayList<String>()
        for (raw in drawing.lines()) {
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#")) continue
            val t = line.split(WS)
            try {
                when (t[0].lowercase()) {
                    "size" -> {
                        w = t[1].toInt().coerceIn(1, 1024)
                        h = t[2].toInt().coerceIn(1, 1024)
                    }
                    "bg" -> bg = Color.parseColor(t[1])
                    "frame" -> {
                        frames.add(cur)
                        cur = ArrayList()
                    }
                    else -> cur.add(line)
                }
            } catch (e: Exception) {
                throw IllegalArgumentException("Bad drawing line: $line")
            }
        }
        frames.add(cur)
        if (frames.size > 1 && frames.last().isEmpty()) frames.removeAt(frames.size - 1)
        if (frames.size > MAX_FRAMES) throw IllegalArgumentException("Too many frames (max $MAX_FRAMES)")

        if (!asGif) {
            val bmp = drawFrame(w, h, bg, frames[0])
            val out = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
            bmp.recycle()
            return Result(out.toByteArray(), 1, w, h)
        }
        val delay = (100 / fps.coerceIn(1, 30)).coerceAtLeast(2)
        val gif = GifWriter(w, h, delay)
        for (cmds in frames) {
            val bmp = drawFrame(w, h, bg, cmds)
            gif.addFrame(bmp)
            bmp.recycle()
        }
        return Result(gif.finish(), frames.size, w, h)
    }

    private fun drawFrame(w: Int, h: Int, bg: Int, cmds: List<String>): Bitmap {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(bg)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        for (line in cmds) {
            val t = line.split(WS)
            try {
                when (t[0].lowercase()) {
                    "rect" -> {
                        p.style = Paint.Style.FILL
                        p.color = Color.parseColor(t[5])
                        val r = t.getOrNull(6)?.toFloat() ?: 0f
                        val x = t[1].toFloat()
                        val y = t[2].toFloat()
                        c.drawRoundRect(RectF(x, y, x + t[3].toFloat(), y + t[4].toFloat()), r, r, p)
                    }
                    "oval" -> {
                        p.style = Paint.Style.FILL
                        p.color = Color.parseColor(t[5])
                        val x = t[1].toFloat()
                        val y = t[2].toFloat()
                        c.drawOval(RectF(x, y, x + t[3].toFloat(), y + t[4].toFloat()), p)
                    }
                    "circle" -> {
                        p.style = Paint.Style.FILL
                        p.color = Color.parseColor(t[4])
                        c.drawCircle(t[1].toFloat(), t[2].toFloat(), t[3].toFloat(), p)
                    }
                    "line" -> {
                        p.style = Paint.Style.STROKE
                        p.strokeCap = Paint.Cap.ROUND
                        p.color = Color.parseColor(t[5])
                        p.strokeWidth = t[6].toFloat()
                        c.drawLine(t[1].toFloat(), t[2].toFloat(), t[3].toFloat(), t[4].toFloat(), p)
                    }
                    "poly" -> {
                        p.style = Paint.Style.FILL
                        p.color = Color.parseColor(t[1])
                        val path = Path()
                        var i = 2
                        while (i + 1 < t.size) {
                            val x = t[i].toFloat()
                            val y = t[i + 1].toFloat()
                            if (i == 2) path.moveTo(x, y) else path.lineTo(x, y)
                            i += 2
                        }
                        path.close()
                        c.drawPath(path, p)
                    }
                    "text" -> {
                        p.style = Paint.Style.FILL
                        p.textSize = t[3].toFloat()
                        p.color = Color.parseColor(t[4])
                        c.drawText(t.drop(5).joinToString(" "), t[1].toFloat(), t[2].toFloat(), p)
                    }
                    else -> throw IllegalArgumentException("unknown command")
                }
            } catch (e: Exception) {
                throw IllegalArgumentException("Bad drawing line: $line")
            }
        }
        return bmp
    }

    /** Minimal animated-GIF encoder using a fixed 216-colour palette (fine for flat graphics). */
    private class GifWriter(private val w: Int, private val h: Int, private val delay: Int) {
        private val out = ByteArrayOutputStream()

        init {
            out.write("GIF89a".toByteArray(Charsets.US_ASCII))
            word(w)
            word(h)
            out.write(0xF7)
            out.write(0)
            out.write(0)
            for (r in 0..5) for (g in 0..5) for (b in 0..5) {
                out.write(r * 51)
                out.write(g * 51)
                out.write(b * 51)
            }
            for (i in 216 until 256) {
                out.write(0)
                out.write(0)
                out.write(0)
            }
            out.write(0x21)
            out.write(0xFF)
            out.write(0x0B)
            out.write("NETSCAPE2.0".toByteArray(Charsets.US_ASCII))
            out.write(0x03)
            out.write(0x01)
            out.write(0x00)
            out.write(0x00)
            out.write(0x00)
        }

        fun addFrame(bmp: Bitmap) {
            val pixels = IntArray(w * h)
            bmp.getPixels(pixels, 0, w, 0, 0, w, h)
            val idx = ByteArray(pixels.size)
            for (i in pixels.indices) {
                val p = pixels[i]
                val r = (((p shr 16) and 0xFF) * 5 + 127) / 255
                val g = (((p shr 8) and 0xFF) * 5 + 127) / 255
                val b = ((p and 0xFF) * 5 + 127) / 255
                idx[i] = (r * 36 + g * 6 + b).toByte()
            }
            out.write(0x21)
            out.write(0xF9)
            out.write(0x04)
            out.write(0x04)
            word(delay)
            out.write(0)
            out.write(0)
            out.write(0x2C)
            word(0)
            word(0)
            word(w)
            word(h)
            out.write(0)
            out.write(8)
            val data = lzw(idx)
            var i = 0
            while (i < data.size) {
                val n = minOf(255, data.size - i)
                out.write(n)
                out.write(data, i, n)
                i += n
            }
            out.write(0)
        }

        fun finish(): ByteArray {
            out.write(0x3B)
            return out.toByteArray()
        }

        private fun word(v: Int) {
            out.write(v and 0xFF)
            out.write((v shr 8) and 0xFF)
        }

        private class Bits {
            val buf = ByteArrayOutputStream()
            private var cur = 0
            private var n = 0

            fun write(code: Int, size: Int) {
                cur = cur or (code shl n)
                n += size
                while (n >= 8) {
                    buf.write(cur and 0xFF)
                    cur = cur ushr 8
                    n -= 8
                }
            }

            fun flush() {
                if (n > 0) {
                    buf.write(cur and 0xFF)
                    cur = 0
                    n = 0
                }
            }
        }

        private fun lzw(indices: ByteArray): ByteArray {
            val clear = 256
            val eoi = 257
            var codeSize = 9
            var next = 258
            val dict = HashMap<Int, Int>()
            val bits = Bits()
            bits.write(clear, codeSize)
            var prefix = indices[0].toInt() and 0xFF
            for (i in 1 until indices.size) {
                val k = indices[i].toInt() and 0xFF
                val key = (prefix shl 8) or k
                val found = dict[key]
                if (found != null) {
                    prefix = found
                } else {
                    bits.write(prefix, codeSize)
                    if (next < 4096) {
                        dict[key] = next
                        next++
                        if (next - 1 == (1 shl codeSize) && codeSize < 12) codeSize++
                    } else {
                        bits.write(clear, codeSize)
                        dict.clear()
                        codeSize = 9
                        next = 258
                    }
                    prefix = k
                }
            }
            bits.write(prefix, codeSize)
            bits.write(eoi, codeSize)
            bits.flush()
            return bits.buf.toByteArray()
        }
    }
}
