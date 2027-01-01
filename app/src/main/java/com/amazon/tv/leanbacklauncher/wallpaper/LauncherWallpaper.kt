package com.amazon.tv.leanbacklauncher.wallpaper

import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.util.AttributeSet
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.preference.PreferenceManager
import com.amazon.tv.leanbacklauncher.HomeScrollManager.HomeScrollFractionListener
import com.amazon.tv.leanbacklauncher.MainActivity
import com.amazon.tv.leanbacklauncher.R
import com.amazon.tv.leanbacklauncher.animation.AnimatorLifecycle.OnAnimationFinishedListener
import com.amazon.tv.leanbacklauncher.wallpaper.WallpaperDownloader.OnDownloadFinishedListener
import java.io.File

class LauncherWallpaper @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyle: Int = 0
) : FrameLayout(
    context, attrs, defStyle
), HomeScrollFractionListener, OnAnimationFinishedListener, AnimatedLayer.AnimationListener,
    OnDownloadFinishedListener {

    private var mInShyMode = true

    init {
        applySelectedWallpaper()
    }

    fun resetBackground() {
        applySelectedWallpaper()
    }

    private fun applySelectedWallpaper() {
        val pref = PreferenceManager.getDefaultSharedPreferences(context)
        val saved = pref.getString("wallpaper_image", "") ?: ""
        when {
            saved == "pure_black" -> {
                setBackgroundColor(Color.BLACK)
            }
            saved.isNotEmpty() && File(saved).canRead() -> {
                try {
                    val bmp = BitmapFactory.decodeFile(saved)
                    background = if (bmp != null) BitmapDrawable(resources, bmp) else GeminiMeshDrawable()
                } catch (_: Throwable) {
                    background = GeminiMeshDrawable()
                }
            }
            else -> {
                background = GeminiMeshDrawable()
            }
        }
    }

    private class GeminiMeshDrawable : Drawable() {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        override fun draw(canvas: Canvas) {
            val w = bounds.width().toFloat()
            val h = bounds.height().toFloat()
            if (w <= 0f || h <= 0f) return

            canvas.drawColor(Color.parseColor("#090D1A"))

            drawBlob(canvas, w * 0.18f, h * 0.22f, w * 0.55f, Color.parseColor("#CC2563EB"))
            drawBlob(canvas, w * 0.82f, h * 0.20f, w * 0.50f, Color.parseColor("#BB9333EA"))
            drawBlob(canvas, w * 0.52f, h * 0.78f, w * 0.58f, Color.parseColor("#B8EC4899"))
            drawBlob(canvas, w * 0.15f, h * 0.85f, w * 0.48f, Color.parseColor("#9906B6D4"))
            drawBlob(canvas, w * 0.88f, h * 0.75f, w * 0.45f, Color.parseColor("#994F46E5"))
        }

        private fun drawBlob(canvas: Canvas, cx: Float, cy: Float, radius: Float, color: Int) {
            paint.shader = RadialGradient(
                cx, cy, radius,
                intArrayOf(color, Color.TRANSPARENT),
                floatArrayOf(0f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawCircle(cx, cy, radius, paint)
        }

        override fun setAlpha(alpha: Int) {
            paint.alpha = alpha
        }

        override fun setColorFilter(colorFilter: ColorFilter?) {
            paint.colorFilter = colorFilter
        }

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.OPAQUE
    }

    var shynessMode: Boolean
        get() = mInShyMode
        set(shyMode) {
            mInShyMode = shyMode
        }

    override fun onFinishInflate() {
        super.onFinishInflate()
        applySelectedWallpaper()
        findViewById<WallpaperImage>(R.id.wallpaper)?.visibility = GONE
        findViewById<WallpaperImage>(R.id.launcher_background)?.visibility = GONE
        findViewById<AnimatedLayer>(R.id.animation_layer)?.visibility = GONE
        findViewById<AnimatedLayer>(R.id.fade_mask_extension)?.visibility = GONE
        findViewById<FadeMaskView>(R.id.video_fade_mask)?.visibility = GONE
        findViewById<ImageView>(R.id.video_fade_mask_extension)?.visibility = GONE
        (context as? MainActivity)?.setOnLaunchAnimationFinishedListener(this)
    }

    override fun onAnimationFinished() {
    }

    fun onBackgroundImageChanged(imageUri: String?, signature: String?) {
    }

    override fun onDownloadComplete(drawable: Drawable?) {
    }

    override fun animationDone(visible: Boolean) {
    }

    override fun onScrollPositionChanged(position: Int, fractionFromTop: Float) {
    }
}
