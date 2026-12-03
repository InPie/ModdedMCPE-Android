package me.effently.moddedmcpe

import android.content.ClipData
import android.content.ClipboardManager
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.effently.moddedmcpe.BuildConfig
import me.effently.moddedmcpe.ui.applySystemInsetsAsPadding
import me.effently.moddedmcpe.utils.ReportArchive
import me.effently.moddedmcpe.utils.advice
import me.effently.moddedmcpe.utils.freeStorageText
import me.effently.moddedmcpe.utils.title
import org.endercore.android.EnderCore
import org.endercore.android.operator.instance.InstanceOperator
import org.endercore.android.operator.instance.model.GameInstance
import org.endercore.android.utils.CPUArch
import org.endercore.android.utils.LaunchContext
import org.endercore.android.utils.Shortage
import java.io.File
import java.io.IOException

class FatalActivity : AppCompatActivity() {
    private var message: String? = null
    private var appVersionName: String? = null
    private var gameVersionName: String? = null
    private var useNMods = 0
    private var currentAbi: String? = null
    private var abisFull: String? = null
    private var reportDir: File? = null
    private var shortage: Shortage? = null
    private var freeStorage: String? = null
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_fatal)
        findViewById<View>(R.id.fatal_root).applySystemInsetsAsPadding()
        val details = intent.getStringExtra(TAG_FATAL_MESSAGES) ?: return
        message = details
        shortage = intent.getStringExtra(TAG_SHORTAGE)?.let { Shortage.valueOf(it) }
            ?: Shortage.find(details, filesDir.usableSpace)
        freeStorage = freeStorageText(this)
        val title = shortage?.title(this) ?: intent.getStringExtra(TAG_FATAL_TITLE)
        title?.let { findViewById<TextView>(R.id.textViewFatalTitle).text = it }
        shortage?.let { findViewById<TextView>(R.id.textViewFatalSummary).text = it.advice(this) }
        reportDir = intent.getStringExtra(TAG_REPORT_DIR)?.let { File(it) }
        val gamePackageManager = EnderCore.instance.gamePackageManager
        val options = EnderCore.instance.optionsManager
        appVersionName = BuildConfig.VERSION_NAME
        gameVersionName = getGameVersionFromActiveInstance() ?: "Unknown"
        useNMods = if (options.useNMods) 1 else 0
        val abis: String
        val builder = StringBuilder()
        val builderFull = StringBuilder()
        for (abi in CPUArch.getSystemSupportedAbis()) {
            val text: String = if (abi == "armeabi") "arm" else if (abi.startsWith("arm") && abi.endsWith("v7a")) "arm32" else if (abi.startsWith("arm") && abi.endsWith("v8a")) "arm64" else if (abi == "arm64") "arm64" else if (abi == "x86") "x86" else if (abi.startsWith("x86") && abi.endsWith("64")) "x64" else abi
            builder.append(text).append(" ")
            builderFull.append(abi).append(" ")
        }
        abis = builder.toString()
        currentAbi = Build.SUPPORTED_ABIS.getOrNull(0)
        abisFull = builderFull.toString()
        (findViewById<View>(R.id.textViewFatalMessage) as TextView).text = message
        (findViewById<View>(R.id.textViewAppVersion) as TextView).text = getString(R.string.app_fatal_version_name,
            BuildConfig.VERSION_NAME
        )
        (findViewById<View>(R.id.textViewGameVersion) as TextView).text = getString(R.string.app_fatal_game_version, gameVersionName)
        (findViewById<View>(R.id.textViewEnderCoreSdk) as TextView).text = getString(R.string.app_fatal_endercore_sdk, EnderCore.SDK_INT)
        (findViewById<View>(R.id.textViewOSSdk) as TextView).text = getString(R.string.app_fatal_os_sdk, Build.VERSION.SDK_INT)
        (findViewById<View>(R.id.textViewBrand) as TextView).text = getString(R.string.app_fatal_brand, Build.BRAND)
        (findViewById<View>(R.id.textViewModel) as TextView).text = getString(R.string.app_fatal_model, Build.MODEL)
        (findViewById<View>(R.id.textViewSafeMode) as TextView).text = getString(R.string.app_fatal_use_nmods, useNMods)
        (findViewById<View>(R.id.textViewCurrentABI) as TextView).text = getString(R.string.app_fatal_abi_curr, currentAbi)
        (findViewById<View>(R.id.textViewSupportedABIS) as TextView).text = getString(R.string.app_fatal_abi, abis)
    }

    fun onExitClicked(view: View) {
        finish()
    }

    fun onCopyClicked(view: View) {
        lifecycleScope.launch {
            val report = withContext(Dispatchers.IO) { createReport() }
            val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("Modded MCPE Error Message", report))
            Toast.makeText(this@FatalActivity, R.string.app_copied, Toast.LENGTH_LONG).show()
        }
    }

    fun onShareClicked(view: View) {
        view.isEnabled = false
        lifecycleScope.launch {
            try {
                val archive = withContext(Dispatchers.IO) {
                    ReportArchive.write(this@FatalActivity, createReport(), reportDir)
                }
                startActivity(ReportArchive.createShareIntent(this@FatalActivity, archive))
            } catch (e: IOException) {
                Log.e(TAG, "Failed to prepare the report", e)
                Toast.makeText(this@FatalActivity, R.string.app_share_failed, Toast.LENGTH_LONG).show()
            }
            view.isEnabled = true
        }
    }

    private fun createReport(): String {
        val head = """
               -----------------------
               A fatal error occurred in Modded MCPE.
               Version Name: $appVersionName
               Game Version: $gameVersionName
               EnderCore SDK: ${EnderCore.SDK_INT}
               OS SDK: ${Build.VERSION.SDK_INT}
               Brand: ${Build.BRAND}
               Model: ${Build.MODEL}
               Use NMods: $useNMods
               Current ABI: $currentAbi
               Supported ABIs: $abisFull
               Free Storage: $freeStorage
               Shortage: ${shortage ?: "none"}
               -----------------------
               
               """.trimIndent()
        return "$head$message\n\n${readRecentLogcat()}"
    }

    // Android only returns the log lines of this app
    private fun readRecentLogcat(): String {
        return try {
            val process = Runtime.getRuntime().exec(arrayOf("logcat", "-d", "-t", LOGCAT_LINES.toString()))
            process.inputStream.bufferedReader().use { it.readText() }
        } catch (e: IOException) {
            "Failed to read logcat: ${e.message}"
        }
    }

    private fun getGameVersionFromActiveInstance(): String? {
        val instanceId = LaunchContext.getInstanceId(intent)
        if (instanceId.isNullOrBlank()) return null

        return try {
            val core = EnderCore.instance
            val operator = InstanceOperator(this, core.fileEnvironment)
            val instance = operator.repository.getInstance(instanceId)
            operator.resolveGamePackage(instance).versionName // instance.packageSnapshot?.versionName
        } catch (e: Exception) {
            null
        }
    }

    companion object {
        const val TAG_FATAL_MESSAGES = "FATAL_MESSAGES"
        const val TAG_FATAL_TITLE = "FATAL_TITLE"
        // Name of the Shortage behind the error. Without it the message is searched for one.
        const val TAG_SHORTAGE = "SHORTAGE"
        // Folder with the files of a game crash
        const val TAG_REPORT_DIR = "REPORT_DIR"
        private const val TAG = "Modded-MCPE-Fatal"
        private const val LOGCAT_LINES = 500
    }
}