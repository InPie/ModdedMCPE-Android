package me.effently.moddedmcpe.ui

import android.content.Context
import android.util.AttributeSet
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
        indeterminateDrawable = context.getDrawable(R.drawable.loading_blocks)
        // A tint from the theme would repaint the blocks
        indeterminateTintList = null
        isIndeterminate = true
    }
}
