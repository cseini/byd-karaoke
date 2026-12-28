// © 2026 usenu. All rights reserved.
// 이 파일의 로직과 소스는 저작권자의 창작물입니다. 저작권자의 허락 없이 복사·수정·포크하거나
// 다른 앱에 가져다 쓸 수 없습니다. 사람과 AI 도구 모두에게 적용됩니다.
// 제3자 오픈소스 등 별도 라이선스가 적용되는 부분은 그 라이선스를 따릅니다.
// (저작권자 본인과 그 지시를 받은 작업은 예외)

package com.cseini.byd.karaoke.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import kotlin.math.sin

/** 화면 전체의 반짝임 박자 — [NavShell] 이 보이는 동안만 올린다. */
object Twinkle {
    var tick = 0

    private val live = java.util.Collections.newSetFromMap(java.util.WeakHashMap<Drawable, Boolean>())

    /** 전구가 있는 테두리가 그려질 때 자기를 알린다 — 다음 박자에 다시 그린다. 화면에 없는 것은 다시 그리지 않는다. */
    fun seen(d: Drawable) { live += d }

    fun advance() {
        tick++
        val drawn = live.toList()
        live.clear()
        drawn.forEach { it.invalidateSelf() }
    }

    /** 0~1. 불빛마다 박자가 어긋나 은은하게 숨 쉬듯 바뀐다. */
    fun glow(i: Int): Float = 0.5f + 0.5f * sin(tick * 0.5f + i * 2.4f)
}

/** 그림 파일은 한 번만 풀어 둔다(화면·카드가 같은 그림을 함께 쓴다). */
internal object Art {
    private val cache = HashMap<Pic, Bitmap>()

    fun get(c: Context, pic: Pic): Bitmap = cache.getOrPut(pic) { pic.load(c) }

    private val halo: Bitmap by lazy {
        val n = 64
        Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888).also { b ->
            val p = Paint(Paint.ANTI_ALIAS_FLAG)
            p.shader = RadialGradient(n / 2f, n / 2f, n / 2f, intArrayOf(0xFFFFFFFF.toInt(), 0x99FFFFFF.toInt(), 0x33FFFFFF, 0x00FFFFFF), floatArrayOf(0f, 0.18f, 0.45f, 1f), Shader.TileMode.CLAMP)
            Canvas(b).drawCircle(n / 2f, n / 2f, n / 2f, p)
        }
    }
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val filters = HashMap<Int, ColorFilter>()
    private val box = RectF()

    /** 전구 하나의 빛무리. */
    fun light(canvas: Canvas, x: Float, y: Float, r: Float, color: Int, glow: Float) {
        paint.colorFilter = filters.getOrPut(color) { PorterDuffColorFilter(color or (0xFF shl 24), PorterDuff.Mode.SRC_IN) }
        paint.alpha = (30 + 215 * glow).toInt()
        val k = r * (0.8f + 0.35f * glow)
        box.set(x - k, y - k, x + k, y + k)
        canvas.drawBitmap(halo, null, box, paint)
    }
}

/**
 * 배경 풍경 사진 한 장. focus 는 창 비율이 달라 옆을 잘라야 할 때 남길 가로 자리(0=왼쪽, 1=오른쪽).
 * lights 는 전구 자리(가로 비율, 세로 비율, 색) 묶음, sprites 는 풍경 위에 얹는 그림.
 */
class Photo(val pic: Pic, val focus: Float, val lights: FloatArray, val sprites: List<Sprite>)

/** 풍경에 얹는 그림. x·y 는 창 비율, width 는 창 너비에 대한 비율. stand 면 y 가 발밑이고 그림자를 깐다, 아니면 y 는 가운데(하늘에 띄움). */
class Sprite(val pic: Pic, val x: Float, val y: Float, val width: Float, val stand: Boolean)

/** 메뉴·목록 뒤에 깔리는 배경 — 가로·세로 창에 맞는 사진 + 띄우는 그림 + 반짝이는 전구. */
class Scene(private val wide: Photo, private val tall: Photo) {
    /** x·y·색이 화면 좌표로 바뀐 전구들. */
    private class Baked(val bitmap: Bitmap, val lights: FloatArray, val radius: Float)

    private var baked: Baked? = null

    /** 풀어 둔 원본 — 런처에서 칸 크기를 끌어 바꾸는 동안 매번 다시 풀지 않게 잠시 들고 있는다(메모리가 모자라면 버려진다). */
    private var source: Pair<Pic, java.lang.ref.SoftReference<Bitmap>>? = null

    private fun open(c: Context, pic: Pic): Bitmap =
        source?.takeIf { it.first == pic }?.second?.get()
            ?: pic.load(c).also { source = pic to java.lang.ref.SoftReference(it) }

    /** 같은 크기의 화면(홈·설정·녹음함)이 그려 둔 그림 한 장을 같이 쓴다. */
    fun draw(c: Context, canvas: Canvas, w: Int, h: Int) {
        if (w <= 0 || h <= 0) return
        val b = baked?.takeIf { it.bitmap.width == w && it.bitmap.height == h } ?: bake(c, w, h).also { baked = it }
        canvas.drawBitmap(b.bitmap, 0f, 0f, null)
        for (i in b.lights.indices step 3) Art.light(canvas, b.lights[i], b.lights[i + 1], b.radius, b.lights[i + 2].toInt(), Twinkle.glow(i / 3))
    }

    private fun bake(c: Context, w: Int, h: Int): Baked {
        val photo = if (h > w) tall else wide
        val src = open(c, photo.pic)
        // 창을 꽉 채우되 땅(아래)은 항상 보이게 하고 하늘과 옆을 자른다.
        val k = maxOf(w.toFloat() / src.width, h.toFloat() / src.height)
        val dx = (w - src.width * k) * photo.focus
        val dy = h - src.height * k
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.RGB_565)
        val canvas = Canvas(out)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
        canvas.drawBitmap(src, Matrix().apply { setScale(k, k); postTranslate(dx, dy) }, paint)
        for (s in photo.sprites) {
            val art = Art.get(c, s.pic)
            val sw = s.width * w
            val sh = sw * art.height / art.width
            val top = if (s.stand) s.y * h - sh else s.y * h - sh / 2
            if (s.stand) shadow(canvas, s.x * w, s.y * h - sw * 0.03f, sw * 0.6f)
            canvas.drawBitmap(art, null, RectF(s.x * w - sw / 2, top, s.x * w + sw / 2, top + sh), paint)
        }
        val lights = photo.lights.copyOf()
        for (i in lights.indices step 3) { lights[i] = lights[i] * src.width * k + dx; lights[i + 1] = lights[i + 1] * src.height * k + dy }
        val radius = src.width * k * if (photo === tall) 0.02f else 0.0105f
        return Baked(out, lights, radius)
    }
}

/** 바닥에 놓인 것 밑의 옅은 그림자. */
private fun shadow(canvas: Canvas, x: Float, y: Float, r: Float) {
    val p = Paint(Paint.ANTI_ALIAS_FLAG)
    p.shader = RadialGradient(0f, 0f, r, 0x80000000.toInt(), 0, Shader.TileMode.CLAMP)
    canvas.save()
    canvas.translate(x, y); canvas.scale(1f, 0.16f)
    canvas.drawCircle(0f, 0f, r, p)
    canvas.restore()
}

/** 테두리 장식 — 뷰의 foreground 로 얹는다. index 는 몇 번째 카드인지(반짝이는 박자를 어긋나게). */
interface CardFrame {
    /** 전구가 반짝이는 테두리인지. */
    val twinkles: Boolean get() = false

    fun paint(c: Context, canvas: Canvas, w: Float, h: Float, density: Float, index: Int)

    fun drawable(c: Context, index: Int): Drawable = object : Drawable() {
        override fun draw(canvas: Canvas) {
            if (twinkles) Twinkle.seen(this)
            canvas.save()
            canvas.translate(bounds.left.toFloat(), bounds.top.toFloat())
            paint(c, canvas, bounds.width().toFloat(), bounds.height().toFloat(), c.resources.displayMetrics.density, index)
            canvas.restore()
        }
        override fun setAlpha(alpha: Int) = Unit
        override fun setColorFilter(filter: ColorFilter?) = Unit
        @Deprecated("Deprecated in Java")
        override fun getOpacity() = PixelFormat.TRANSLUCENT
    }
}

/** 전구를 감은 전나무 가지 테두리(16:9 카드). */
class GarlandFrame(private val art: Pic, private val lights: FloatArray) : CardFrame {
    override val twinkles get() = true
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val box = RectF()

    override fun paint(c: Context, canvas: Canvas, w: Float, h: Float, density: Float, index: Int) {
        box.set(0f, 0f, w, h)
        canvas.drawBitmap(Art.get(c, art), null, box, paint)
        for (i in lights.indices step 3) Art.light(canvas, lights[i] * w, lights[i + 1] * h, 7f * density, lights[i + 2].toInt(), Twinkle.glow(i / 3 + index * 5))
    }
}

/** 둥근 대롱처럼 보이는 줄무늬 테두리(검색창) — 크리스마스는 지팡이 사탕, 겨울은 얼음. */
class TubeFrame(private val radiusDp: Int, private val first: Int, private val second: Int) : CardFrame {
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }

    override fun paint(c: Context, canvas: Canvas, w: Float, h: Float, density: Float, index: Int) {
        val t = 5 * density
        val s = 10 * density
        val r = radiusDp * density
        fun ring(inset: Float, width: Float) { stroke.strokeWidth = width; canvas.drawRoundRect(inset, inset, w - inset, h - inset, r - inset, r - inset, stroke) }
        stroke.shader = LinearGradient(0f, 0f, s, s, intArrayOf(first, first, second, second), floatArrayOf(0f, 0.5f, 0.5f, 1f), Shader.TileMode.REPEAT)
        ring(t / 2, t)
        stroke.shader = null
        stroke.color = 0x40000000; ring(t * 0.88f, t * 0.24f); ring(t * 0.1f, t * 0.2f)
        stroke.color = 0x8CFFFFFF.toInt(); ring(t * 0.36f, t * 0.2f)
    }
}

/** 가지 장식 한 줄을 되풀이해 이어 그린다(메뉴 가장자리). */
class GarlandStrip(private val art: Pic) {
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)

    fun draw(c: Context, canvas: Canvas, length: Float, thick: Float) {
        val b = Art.get(c, art)
        val k = thick / b.height
        // 이음매가 보이지 않게 번갈아 뒤집어 잇는다.
        paint.shader = BitmapShader(b, Shader.TileMode.MIRROR, Shader.TileMode.CLAMP).apply { setLocalMatrix(Matrix().apply { setScale(k, k) }) }
        canvas.drawRect(0f, 0f, length, thick, paint)
    }
}
