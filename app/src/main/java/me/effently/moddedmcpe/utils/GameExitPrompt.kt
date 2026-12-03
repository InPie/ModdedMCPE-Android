package me.effently.moddedmcpe.utils

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.util.Log
import me.effently.moddedmcpe.FatalActivity
import me.effently.moddedmcpe.R
import org.endercore.android.EnderCore
import org.endercore.android.utils.GameExitCheck
import org.endercore.android.utils.LaunchContext
import java.lang.ref.WeakReference
import java.util.concurrent.Executors

// Tells the player why the game closed, once a launcher screen is open again
class GameExitPrompt {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadExecutor()
    private var checking = false
    // A screen was opened during a check, which may have missed a game that closed just before that
    private var checkAgain = false
    // Found while no launcher screen was open
    private var pending: GameExitCheck.Result? = null
    private var resumed: WeakReference<Activity>? = null

    fun onResumed(activity: Activity) {
        resumed = WeakReference(activity)
        val result = pending
        if (result != null) {
            pending = null
            show(activity, result)
        } else if (checking) {
            checkAgain = true
        } else {
            check(activity.applicationContext)
        }
    }

    fun onPaused(activity: Activity) {
        if (resumed?.get() === activity) resumed = null
    }

    private fun check(context: Context) {
        checking = true
        checkAgain = false
        executor.execute {
            val result = try {
                GameExitCheck.check(context, EnderCore.instance.fileEnvironment)
            } catch (e: Exception) {
                Log.e(TAG, "Failed to check how the game closed", e)
                null
            }
            mainHandler.post {
                checking = false
                if (result != null) {
                    val current = resumed?.get()
                    if (current == null) pending = result else show(current, result)
                } else if (checkAgain) {
                    check(context)
                }
            }
        }
    }

    private fun show(activity: Activity, result: GameExitCheck.Result) {
        val shortage = result.shortage
        if (result.kind == GameExitCheck.KIND_CLOSED) {
            AlertDialog.Builder(activity)
                .setTitle(shortage?.title(activity))
                .setMessage(shortage?.advice(activity) ?: activity.getString(R.string.app_game_closed))
                .setPositiveButton(android.R.string.ok, null)
                .show()
            return
        }
        val title = if (result.kind == GameExitCheck.KIND_FREEZE) R.string.app_game_froze else R.string.app_game_crashed
        activity.startActivity(
            Intent(activity, FatalActivity::class.java)
                .putExtra(FatalActivity.TAG_FATAL_TITLE, activity.getString(title))
                .putExtra(FatalActivity.TAG_FATAL_MESSAGES, result.details)
                .putExtra(FatalActivity.TAG_SHORTAGE, shortage?.name)
                .putExtra(FatalActivity.TAG_REPORT_DIR, result.reportDir?.path)
                .putExtra(LaunchContext.EXTRA_INSTANCE_ID, result.instanceId)
        )
    }

    companion object {
        private const val TAG = "Modded-MCPE-GameExit"
    }
}
