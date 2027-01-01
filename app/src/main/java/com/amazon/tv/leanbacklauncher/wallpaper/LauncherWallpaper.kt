package com.amazon.tv.leanbacklauncher.wallpaper

import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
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
                    if (bmp != null) {
                        background = BitmapDrawable(resources, bmp)
                    } else {
                        background = createGeminiAmbientBackground()
                    }
                } catch (_: Throwable) {
                    background = createGeminiAmbientBackground()
                }
            }
            else -> {
                background = createGeminiAmbientBackground()
            }
        }
    }

    private fun createGeminiAmbientBackground(): Drawable {
        val base = GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            intArrayOf(
                Color.parseColor("#0A1224"),
                Color.parseColor("#0E0A1A"),
                Color.parseColor("#140B14"),
                Color.parseColor("#06070B")
            )
        )
        val softGlow = GradientDrawable(
            GradientDrawable.Orientation.BL_TR,
            intArrayOf(
                Color.parseColor("#264285F4"),
                Color.parseColor("#1E9B72CB"),
                Color.parseColor("#1AD96570"),
                Color.TRANSPARENT
            )
        )
        return LayerDrawable(arrayOf(base, softGlow))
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
