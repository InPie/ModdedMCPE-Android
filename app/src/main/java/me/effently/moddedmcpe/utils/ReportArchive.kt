package me.effently.moddedmcpe.utils

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import org.endercore.android.EnderCore
import org.endercore.android.utils.GameExitCheck
import java.io.File
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

// An error report as a ZIP file that other apps can read
object ReportArchive {
    // The same names are in res/xml/shared_files.xml and in the manifest
    private const val SHARED_DIR = "shared"
    private const val AUTHORITY_SUFFIX = ".shared"

    private const val FILE_NAME = "modded-mcpe-report.zip"
    private const val MIME_TYPE = "application/zip"
    private const val ENTRY_REPORT = "report.txt"
    private const val ENTRY_GAME_DIR = "game/"

    // reportDir has the files of a game crash, other errors have none
    @Throws(IOException::class)
    fun write(context: Context, report: String, reportDir: File?): File {
        val dir = File(context.cacheDir, SHARED_DIR)
        if (!dir.isDirectory && !dir.mkdirs()) {
            throw IOException("Failed to create $dir")
        }
        val archive = File(dir, FILE_NAME)
        ZipOutputStream(archive.outputStream().buffered()).use { zip ->
            zip.putNextEntry(ZipEntry(ENTRY_REPORT))
            zip.write(report.toByteArray())
            if (reportDir != null) {
                reportDir.listFiles()?.forEach { zip.putFile(it.name, it) }
                GameExitCheck.gameDumps(reportDir, EnderCore.instance.fileEnvironment)
                    .forEach { zip.putFile(ENTRY_GAME_DIR + it.name, it) }
            }
        }
        return archive
    }

    fun createShareIntent(context: Context, archive: File): Intent {
        val uri = FileProvider.getUriForFile(context, context.packageName + AUTHORITY_SUFFIX, archive)
        val send = Intent(Intent.ACTION_SEND)
            .setType(MIME_TYPE)
            .putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        return Intent.createChooser(send, null)
    }

    private fun ZipOutputStream.putFile(name: String, file: File) {
        putNextEntry(ZipEntry(name))
        file.inputStream().use { it.copyTo(this) }
    }
}
