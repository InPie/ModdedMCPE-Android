package me.effently.moddedmcpe.utils

import android.annotation.SuppressLint
import android.app.Instrumentation

// The system creates the activities of a process and calls their lifecycle through its Instrumentation
object InstrumentationPatch {
    @SuppressLint("PrivateApi", "DiscouragedPrivateApi")
    @Throws(ReflectiveOperationException::class)
    fun replace(create: (current: Instrumentation) -> Instrumentation) {
        val activityThreadClass = Class.forName("android.app.ActivityThread")
        val activityThread = activityThreadClass.getMethod("currentActivityThread").invoke(null)
        val field = activityThreadClass.getDeclaredField("mInstrumentation").apply { isAccessible = true }
        field.set(activityThread, create(field.get(activityThread) as Instrumentation))
    }
}
