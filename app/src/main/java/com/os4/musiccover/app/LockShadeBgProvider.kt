package com.os4.musiccover.app

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import java.io.File
import java.io.FileNotFoundException

/**
 * Strictly read-only [ContentProvider] exposing custom LockShade background JPEGs to SystemUI
 * under {@code content://com.github.zyl6932.HyperMusicCover.lockshadebg/image/<slot>}.
 *
 * Only the three fixed slot names ({@code shared}, {@code portrait}, {@code landscape}) are served;
 * all write, query, and traversal attempts are rejected.
 */
class LockShadeBgProvider : ContentProvider() {

    override fun onCreate(): Boolean = true

    override fun getType(uri: Uri): String? {
        return if (extractValidSlot(uri) != null) "image/jpeg" else null
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val ctx = context ?: throw FileNotFoundException("Provider context unavailable")
        val target = validateOpenRequest(ctx.filesDir, uri.authority, uri.pathSegments, mode)
        return ParcelFileDescriptor.open(target, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0

    companion object {
        const val AUTHORITY = "com.github.zyl6932.HyperMusicCover.lockshadebg"

        fun extractValidSlot(uri: Uri?): String? {
            if (uri == null) return null
            return extractValidSlot(uri.authority, uri.pathSegments)
        }

        fun extractValidSlot(authority: String?, pathSegments: List<String>?): String? {
            if (authority != AUTHORITY) return null
            if (pathSegments == null || pathSegments.size != 2 || pathSegments[0] != "image") return null
            return LockShadeBgStorage.resolveSlot(pathSegments[1])
        }

        internal fun validateOpenRequest(
            filesDir: File,
            authority: String?,
            pathSegments: List<String>?,
            mode: String,
        ): File {
            if (mode != "r") {
                throw SecurityException("Read-only provider")
            }
            val slot = extractValidSlot(authority, pathSegments)
                ?: throw FileNotFoundException("Invalid slot URI")
            val baseDir = File(filesDir, "lockshade_bg").canonicalFile
            val target = File(baseDir, "$slot.jpg").canonicalFile
            val basePrefix = baseDir.path + File.separator
            if (!target.path.startsWith(basePrefix) || !target.isFile) {
                throw FileNotFoundException("Image not configured")
            }
            return target
        }
    }
}
