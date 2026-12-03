package me.effently.moddedmcpe.ui

import android.animation.ValueAnimator
import android.content.Context
import android.os.Build
import android.provider.Settings
import android.util.AttributeSet
import android.util.Log
import android.widget.ProgressBar
import me.effently.moddedmcpe.R

// Blocks on the game loading screen. The render thread animates them by time, so they keep their pace while the
// game loads and the UI thread is busy. ProgressBar runs the animation only while it is visible.
class LoadingView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = android.R.attr.progressBarStyle,
) : ProgressBar(context, attrs, defStyleAttr) {
    init {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) restoreDurationScale()
        indeterminateDrawable = context.getDrawable(R.drawable.loading_blocks)
        // A tint from the theme would repaint the blocks
        indeterminateTintList = null
        isIndeterminate = true
    }

    // In battery saver Android 7 - 8.1 sets the duration scale of all animations to 0, and they stand still. This sets
    // the scale from the settings again, for the whole game process. With animations turned off it is 0 there too.
    private fun restoreDurationScale() {
        try {
            val scale = Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
            ValueAnimator::class.java.getMethod("setDurationScale", Float::class.java).invoke(null, scale)
        } catch (e: ReflectiveOperationException) {
            Log.w(TAG, "The blocks don't move in battery saver", e)
        }
    }

    private companion object {
        const val TAG = "Modded-MCPE-Loading"
    }
}
