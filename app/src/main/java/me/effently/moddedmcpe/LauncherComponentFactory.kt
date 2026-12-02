package me.effently.moddedmcpe

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.core.app.AppComponentFactory
import me.effently.moddedmcpe.utils.InstrumentationPatch
import org.endercore.android.operator.instance.GameStorage

private const val TAG = "Modded-MCPE-Activities"

// The classes of the game activities come with a launch. When the system closes a game in the background, it
// later brings its activity back in a new process, which doesn't have the class.
private inline fun createActivity(className: String, create: () -> Activity): Activity {
    return try {
        create()
    } catch (e: ClassNotFoundException) {
        val launched = GameStorage.getInstalled() != null
        if (launched) throw e
        Log.w(TAG, "No game is running, $className is closed")
        ClosedGameActivity()
    }
}

@RequiresApi(Build.VERSION_CODES.P)
class LauncherComponentFactory : AppComponentFactory() {
    override fun instantiateActivityCompat(cl: ClassLoader, className: String, intent: Intent?): Activity =
        createActivity(className) { super.instantiateActivityCompat(cl, className, intent) }
}

// Does the same on Android 7 - 8.1, where apps have no component factory
class LauncherInstrumentation : Instrumentation() {
    override fun newActivity(cl: ClassLoader, className: String, intent: Intent?): Activity =
        createActivity(className) { super.newActivity(cl, className, intent) }

    companion object {
        fun install() {
            try {
                InstrumentationPatch.replace { LauncherInstrumentation() }
            } catch (e: ReflectiveOperationException) {
                Log.e(TAG, "Failed to install", e)
            }
        }
    }
}

// Gives way to the launcher screen that was behind the game. There is none when a link has opened the game.
private class ClosedGameActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        // The saved state is that of the game
        super.onCreate(null)
        if (isTaskRoot) startActivity(packageManager.getLaunchIntentForPackage(packageName))
        finish()
    }
}
