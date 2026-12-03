package me.effently.moddedmcpe.utils

import android.content.Context
import android.text.format.Formatter
import me.effently.moddedmcpe.R
import org.endercore.android.utils.Shortage

// What the player reads about a shortage before any technical details

fun Shortage.title(context: Context): String = context.getString(
    when (this) {
        Shortage.STORAGE -> R.string.app_low_storage_title
        Shortage.MEMORY -> R.string.app_low_memory_title
    }
)

fun Shortage.advice(context: Context): String = when (this) {
    Shortage.STORAGE -> context.getString(R.string.app_low_storage_message, freeStorageText(context))
    Shortage.MEMORY -> context.getString(R.string.app_low_memory_message)
}

fun freeStorageText(context: Context): String = Formatter.formatFileSize(context, context.filesDir.usableSpace)
