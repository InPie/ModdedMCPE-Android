package me.effently.moddedmcpe

import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Message
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import me.effently.moddedmcpe.utils.LocalNetworkPermission
import org.endercore.android.EnderCore
import org.endercore.android.exception.LauncherException
import org.endercore.android.interf.implemented.InitializationListener
import org.endercore.android.operator.instance.InstanceOperator
import org.endercore.android.operator.instance.model.GameResolution
import org.endercore.android.utils.CrashHandler
import org.endercore.android.utils.LaunchContext
import java.io.PrintWriter
import java.io.StringWriter

class InitializingActivity : AppCompatActivity() {
    @Volatile
    private var resolutionScale = 1f
    private val localNetworkPermission = LocalNetworkPermission(this, ::loadGame)
    private var loading = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_initializing)
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                Toast.makeText(this@InitializingActivity, R.string.app_loading_summary, Toast.LENGTH_LONG).show()
            }
        })
        localNetworkPermission.ask()
    }

    private fun loadGame() {
        // The answer can come to a recreated activity, which hasn't waited for it
        if (loading) return
        loading = true
        object : Thread() {
            override fun run() {
                super.run()
                EnderCore.instance.launcher.setGameInitializationListener(object : InitializationListener() {
                    override fun onFinish() {
                        val finishMessage = Message()
                        finishMessage.what = LAUNCH_FINISH
                        handler.sendMessage(finishMessage)
                    }
                })
                try {
                    val core = EnderCore.instance
                    val instanceId = LaunchContext.getInstanceId(intent)
                        ?: throw LauncherException("Instance id is missing.")
                    LaunchContext.setActiveInstanceId(instanceId)
                    val operator = InstanceOperator(this@InitializingActivity, core.fileEnvironment)
                    val instance = operator.repository.getInstance(instanceId)
                        ?: throw LauncherException("Instance not found: $instanceId")
                    val launchTarget = operator.prepareInstance(instance)
                    resolutionScale = GameResolution.getScale(instance)

                    core.launcher.initializeGame(this@InitializingActivity, launchTarget)
                } catch (e: LauncherException) {
                    val errorMessage = Message()
                    errorMessage.what = LAUNCH_SUSPEND
                    errorMessage.obj = e
                    handler.sendMessage(errorMessage)
                } catch (e: Exception) {
                    val errorMessage = Message()
                    errorMessage.what = LAUNCH_SUSPEND
                    errorMessage.obj = LauncherException("Failed to prepare game launch.", e)
                    handler.sendMessage(errorMessage)
                }
            }
        }.start()
    }

    fun startGameActivity() {
        try {
            EnderCore.instance.launcher.startGame(this, resolutionScale)
            finish()
        } catch (e: LauncherException) {
            startFatalActivity(e)
        }
    }

    fun startFatalActivity(exception: LauncherException) {
        CrashHandler.getInstance().endGameSession()
        val writer = StringWriter()
        val printWriter = PrintWriter(writer)
        exception.printStackTrace(printWriter)
        val activityIntent = Intent(this, FatalActivity::class.java)
        activityIntent.putExtra(FatalActivity.TAG_FATAL_MESSAGES, writer.toString())
        LaunchContext.addToIntent(activityIntent)
        startActivity(activityIntent)
        exception.printStackTrace()
        finish()
    }

    private val handler = MHandler(this)

    private class MHandler(private val context: InitializingActivity) : Handler() {
        override fun handleMessage(msg: Message) {
            super.handleMessage(msg)
            when (msg.what) {
                LAUNCH_FINISH -> context.startGameActivity()
                LAUNCH_SUSPEND -> context.startFatalActivity(msg.obj as LauncherException)
            }
        }
    }

    companion object {
        private const val LAUNCH_FINISH = 0
        private const val LAUNCH_SUSPEND = 1
    }
}
