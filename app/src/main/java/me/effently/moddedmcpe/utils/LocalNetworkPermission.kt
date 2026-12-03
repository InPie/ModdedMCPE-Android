package me.effently.moddedmcpe.utils

import android.Manifest
import android.app.AlertDialog
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.edit
import me.effently.moddedmcpe.R

// for Android 17+: games reach worlds and servers in the local network only when the player allows it.
// Belongs in a field of the activity, since activity results are registered before it starts.
class LocalNetworkPermission(private val activity: ComponentActivity, private val onAnswered: () -> Unit) {
    private val systemRequest =
        activity.registerForActivityResult(ActivityResultContracts.RequestPermission()) { onAnswered() }

    // Calls onAnswered whatever the answer is, and at once when there is nothing to ask
    fun ask() {
        if (shouldAsk()) explain() else onAnswered()
    }

    // The first time, and once more after a refusal. The system doesn't ask for the third time.
    private fun shouldAsk(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.CINNAMON_BUN) return false
        if (activity.checkSelfPermission(PERMISSION) == PackageManager.PERMISSION_GRANTED) return false
        return !preferences().getBoolean(KEY_ASKED, false) || activity.shouldShowRequestPermissionRationale(PERMISSION)
    }

    // The system asks about nearby devices and doesn't say what the game needs them for
    private fun explain() {
        AlertDialog.Builder(activity)
            .setTitle(R.string.dialog_local_network_title)
            .setMessage(R.string.dialog_local_network_message)
            .setCancelable(false)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                preferences().edit { putBoolean(KEY_ASKED, true) }
                systemRequest.launch(PERMISSION)
            }
            .show()
    }

    private fun preferences() = activity.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)

    companion object {
        private const val PERMISSION = Manifest.permission.ACCESS_LOCAL_NETWORK
        private const val PREFERENCES = "permissions"
        private const val KEY_ASKED = "local_network_asked"
    }
}
