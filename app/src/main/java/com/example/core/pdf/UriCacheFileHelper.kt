package com.example.core.pdf

import android.content.Context
import android.net.Uri
import com.example.core.common.DiagnosticLogger
import java.io.File
import java.io.FileOutputStream

private const val TAG = "UriCacheFileHelper"

/**
 * Copies a picked content:// Uri into the app's cache dir so PDF/text readers get a stable local
 * file path instead of repeatedly opening streams off a Uri (which can be fragile across
 * permission/lifecycle edge cases). Callers own cleanup of the returned file.
 */
object UriCacheFileHelper {

    fun copyUriToCacheFile(context: Context, uri: Uri): File? {
        return try {
            if (uri.scheme == "file") {
                val path = uri.path
                if (path != null) {
                    val file = File(path)
                    if (file.exists() && file.isFile) {
                        DiagnosticLogger.d(TAG, "URI is already a local file: ${file.absolutePath} (${file.length()} bytes)")
                        return file
                    }
                }
            }
            val contentResolver = context.contentResolver
            val extension = getFileExtension(context, uri)
            val name = "temp_import_" + System.currentTimeMillis() + extension
            val tempFile = File(context.cacheDir, name)
            contentResolver.openInputStream(uri)?.use { inputStream ->
                FileOutputStream(tempFile).use { outputStream ->
                    inputStream.copyTo(outputStream)
                }
            }
            DiagnosticLogger.d(TAG, "Successfully copied URI to cache file: ${tempFile.absolutePath} (Size: ${tempFile.length()} bytes)")
            tempFile
        } catch (e: Exception) {
            DiagnosticLogger.e(TAG, "Failed to copy URI to cache file: ", e)
            null
        }
    }

    fun getFileExtension(context: Context, uri: Uri): String {
        val mimeType = context.contentResolver.getType(uri)
        return if (mimeType != null) {
            when {
                mimeType.contains("pdf", ignoreCase = true) -> ".pdf"
                mimeType.contains("csv", ignoreCase = true) -> ".csv"
                mimeType.contains("text", ignoreCase = true) || mimeType.contains("plain", ignoreCase = true) -> ".txt"
                else -> ""
            }
        } else {
            val path = uri.path ?: ""
            val lastDot = path.lastIndexOf('.')
            if (lastDot != -1) path.substring(lastDot) else ""
        }
    }
}
