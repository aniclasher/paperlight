package org.paperlight.ereader.data

import android.content.Context
import android.net.Uri
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import java.io.File
import java.io.FileOutputStream

/**
 * Resolves any stored book reference (filesystem path or content:// URI) without copying the
 * user's entire library into app storage.
 *
 * - Direct local paths: opened in place (0 bytes copied).
 * - PDFs on content:// URIs: opened directly via ContentResolver.openFileDescriptor (0 bytes copied, instant!).
 * - ExternalStorage SAF URIs: resolved to real filesystem paths when possible (0 bytes copied).
 * - Opaque content:// URIs (EPUB/CBZ/etc.): streamed into a single reusable cacheDir slot only while reading.
 */
object BookSource {

    fun isContentUri(path: String): Boolean = path.startsWith("content://")

    /**
     * Opens a zero-copy ParcelFileDescriptor directly without ever copying the file to cache.
     * Returns null if the URI is not backed by a readable file descriptor.
     */
    fun openDirectPfdOrNull(context: Context, storedPath: String): ParcelFileDescriptor? {
        if (!isContentUri(storedPath)) {
            val direct = File(storedPath)
            return if (direct.exists() && direct.canRead()) {
                try {
                    ParcelFileDescriptor.open(direct, ParcelFileDescriptor.MODE_READ_ONLY)
                } catch (_: Throwable) {
                    null
                }
            } else null
        }
        val uri = Uri.parse(storedPath)
        tryResolveDirectFile(uri)?.let { f ->
            try {
                return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY)
            } catch (_: Throwable) {
            }
        }
        return try {
            context.contentResolver.openFileDescriptor(uri, "r")
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * Opens a zero-copy ParcelFileDescriptor directly for PdfRenderer (works for both local paths
     * and SAF content:// URIs without copying multi-megabyte PDFs to cache!).
     */
    fun openParcelFileDescriptor(context: Context, storedPath: String): ParcelFileDescriptor? {
        openDirectPfdOrNull(context, storedPath)?.let { return it }
        // Fallback only for exotic providers that don't support seekable FDs
        val fallback = openAsReadableFile(context, storedPath, BookFormat.PDF) ?: return null
        return try {
            ParcelFileDescriptor.open(fallback, ParcelFileDescriptor.MODE_READ_ONLY)
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * Tries to convert a SAF/content URI pointing to primary storage or SD card into a real File path
     * so we can store a zero-copy direct reference when the file is readable.
     */
    fun tryResolveDirectFile(uri: Uri): File? {
        if (uri.scheme == "file") {
            val f = uri.path?.let { File(it) }
            if (f != null && f.exists() && f.canRead()) return f
        }
        if (uri.authority == "com.android.externalstorage.documents") {
            val docId = try {
                when {
                    DocumentsContract.isDocumentUri(org.paperlight.ereader.PaperlightApp.instance, uri) ->
                        DocumentsContract.getDocumentId(uri)
                    uri.lastPathSegment != null -> uri.lastPathSegment
                    else -> null
                }
            } catch (_: Throwable) {
                null
            } ?: return null
            val parts = docId.split(":", limit = 2)
            if (parts.size == 2) {
                val vol = parts[0]
                val rel = parts[1]
                val candidate = if (vol.equals("primary", ignoreCase = true)) {
                    @Suppress("DEPRECATION")
                    File(Environment.getExternalStorageDirectory(), rel)
                } else {
                    File("/storage/$vol/$rel")
                }
                if (candidate.exists() && candidate.canRead()) return candidate
            }
        }
        return null
    }

    /**
     * Returns a readable File for opening a book in parsers / ZipFile.
     * - For direct paths: returns File(path) immediately (0 copies).
     * - For content:// URIs: resolves directly if possible, otherwise streams into a single reusable
     *   cacheDir temp file (replaced automatically when opening another URI book).
     */
    fun openAsReadableFile(context: Context, storedPath: String, format: BookFormat): File? {
        if (!isContentUri(storedPath)) {
            val direct = File(storedPath)
            return if (direct.exists() && direct.canRead()) direct else null
        }
        val uri = Uri.parse(storedPath)
        tryResolveDirectFile(uri)?.let { return it }

        val tempDir = File(context.cacheDir, "active_book").apply { mkdirs() }
        val tempFile = File(tempDir, "current.${format.name.lowercase()}")
        val markerFile = File(tempDir, "current.src")
        // Reuse cached copy if it already matches this exact storedPath (e.g. just imported!)
        if (tempFile.exists() && tempFile.length() > 0L && markerFile.exists()) {
            val cachedSrc = runCatching { markerFile.readText(Charsets.UTF_8) }.getOrNull()
            if (cachedSrc == storedPath) {
                return tempFile
            }
        }
        // Clear any previous cached book so at most ONE opaque URI book is ever cached
        tempDir.listFiles()?.forEach { runCatching { it.delete() } }
        return try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(tempFile).use { output ->
                    val buf = ByteArray(128 * 1024)
                    var read: Int
                    while (input.read(buf).also { read = it } != -1) {
                        output.write(buf, 0, read)
                    }
                }
            } ?: return null
            if (tempFile.exists() && tempFile.length() > 0L) {
                runCatching { markerFile.writeText(storedPath, Charsets.UTF_8) }
                tempFile
            } else null
        } catch (_: Throwable) {
            tempFile.delete()
            runCatching { markerFile.delete() }
            null
        }
    }

    /** Safe check before opening a book from Library/History. */
    fun exists(context: Context, storedPath: String): Boolean {
        if (!isContentUri(storedPath)) return File(storedPath).exists()
        val uri = Uri.parse(storedPath)
        if (tryResolveDirectFile(uri) != null) return true
        return try {
            context.contentResolver.openInputStream(uri)?.use { true } ?: false
        } catch (_: Throwable) {
            false
        }
    }

    /** Only delete a file path if it lives inside Paperlight's own app-private filesDir. */
    fun isAppPrivateCopy(context: Context, storedPath: String): Boolean {
        if (isContentUri(storedPath)) return false
        return try {
            val f = File(storedPath).canonicalPath
            val p = File(context.filesDir, "books").canonicalPath
            f.startsWith(p)
        } catch (_: Throwable) {
            false
        }
    }
}
