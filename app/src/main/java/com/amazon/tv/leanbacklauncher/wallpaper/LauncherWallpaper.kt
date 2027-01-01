package com.amazon.tv.leanbacklauncher.wallpaper

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.util.AttributeSet
import android.widget.FrameLayout
import android.widget.ImageView
import com.amazon.tv.leanbacklauncher.HomeScrollManager.HomeScrollFractionListener
import com.amazon.tv.leanbacklauncher.MainActivity
import com.amazon.tv.leanbacklauncher.R
import com.amazon.tv.leanbacklauncher.animation.AnimatorLifecycle.OnAnimationFinishedListener
import com.amazon.tv.leanbacklauncher.wallpaper.WallpaperDownloader.OnDownloadFinishedListener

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
        setBackgroundColor(Color.BLACK)
    }

    fun resetBackground() {
        setBackgroundColor(Color.BLACK)
    }

    var shynessMode: Boolean
        get() = mInShyMode
        set(shyMode) {
            mInShyMode = shyMode
        }

    override fun onFinishInflate() {
        super.onFinishInflate()
        setBackgroundColor(Color.BLACK)
        findViewById<WallpaperImage>(R.id.wallpaper)?.visibility = GONE
        findViewById<WallpaperImage>(R.id.launcher_background)?.visibility = GONE
        findViewById<AnimatedLayer>(R.id.animation_layer)?.visibility = GONE
        findViewById<AnimatedLayer>(R.id.fade_mask_extension)?.visibility = GONE
        findViewById<FadeMaskView>(R.id.video_fade_mask)?.visibility = GONE
        findViewById<ImageView>(R.id.video_fade_mask_extension)?.visibility = GONE
        (context as? MainActivity)?.setOnLaunchAnimationFinishedListener(this)
    }

    override fun onAnimationFinished() {
        // No-op: pure black background
    }

    fun onBackgroundImageChanged(imageUri: String?, signature: String?) {
        // Disabled to keep pure #000000 background and save RAM
    }

    override fun onDownloadComplete(drawable: Drawable?) {
        // No-op
    }

    override fun animationDone(visible: Boolean) {
        // No-op
    }

    override fun onScrollPositionChanged(position: Int, fractionFromTop: Float) {
        // No-op
    }
}
