package app.rangemo

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.core.content.FileProvider
import app.rangemo.core.RangemoLog
import java.io.File
import java.io.IOException

/**
 * Exports Rangemo's chronological readings + events CSV locally via Android's
 * save picker or share sheet (`SPEC.md` §4.21). Nothing leaves the device unless
 * the user explicitly picks a destination.
 */
object HistoryExporter {
    const val MIME_TYPE = "text/csv"
    private const val EXPORT_DIR = "exports"

    /** Writes [csv] as UTF-8 to a Storage Access Framework document [uri]. */
    fun writeToUri(context: Context, uri: Uri, csv: String): Boolean {
        return try {
            val stream = context.contentResolver.openOutputStream(uri)
            if (stream == null) {
                RangemoLog.error("history: couldn't open output stream for export")
                return false
            }
            stream.use { it.write(csv.toByteArray(Charsets.UTF_8)) }
            RangemoLog.event("history: exported CSV (%s bytes)", csv.length)
            true
        } catch (e: IOException) {
            RangemoLog.failure(e, "history: failed writing CSV export")
            false
        } catch (e: SecurityException) {
            RangemoLog.failure(e, "history: permission denied writing CSV export")
            false
        }
    }

    /** Writes [csv] to an app-private cache file and opens Android's share sheet for it. */
    fun shareCsv(
        context: Context,
        csv: String,
        fileName: String,
        uriForFile: (Context, File) -> Uri = { ctx, f ->
            FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", f)
        },
    ): Boolean {
        val dir = File(context.cacheDir, EXPORT_DIR)
        if (!dir.exists() && !dir.mkdirs()) {
            RangemoLog.error("history: couldn't create export cache directory")
            Toast.makeText(context, R.string.history_export_failed, Toast.LENGTH_LONG).show()
            return false
        }
        // Keep only the latest export file in cache.
        dir.listFiles()?.forEach { old ->
            if (!old.delete()) {
                RangemoLog.warning("history: couldn't remove previous cached export")
            }
        }
        val file = File(dir, fileName)
        val uri = try {
            file.writeText(csv, Charsets.UTF_8)
            uriForFile(context, file)
        } catch (e: IOException) {
            RangemoLog.failure(e, "history: couldn't write cached CSV for sharing")
            Toast.makeText(context, R.string.history_export_failed, Toast.LENGTH_LONG).show()
            return false
        } catch (e: IllegalArgumentException) {
            RangemoLog.failure(e, "history: couldn't mint FileProvider URI for CSV")
            file.delete()
            Toast.makeText(context, R.string.history_export_failed, Toast.LENGTH_LONG).show()
            return false
        }
        val send = Intent(Intent.ACTION_SEND)
            .setType(MIME_TYPE)
            .putExtra(Intent.EXTRA_SUBJECT, context.getString(R.string.history_export_subject))
            .putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val chooser = Intent.createChooser(send, context.getString(R.string.history_export_chooser_title))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            context.startActivity(chooser)
            RangemoLog.event("history: share sheet opened (%s bytes)", csv.length)
            true
        } catch (e: ActivityNotFoundException) {
            RangemoLog.failure(e, "history: no app available to share CSV")
            Toast.makeText(context, R.string.history_export_failed, Toast.LENGTH_LONG).show()
            false
        }
    }
}
