package com.pocketlink.app

import android.content.ContentValues
import android.content.Context
import android.os.Environment
import android.provider.MediaStore
import android.webkit.MimeTypeMap

/**
 * Куда сохраняются файлы с ПК.
 * Android 10+: общая папка «Загрузки/PocketLink» через MediaStore (разрешения не нужны).
 */
object IncomingStorage {

    fun open(context: Context, name: String): IncomingTarget? {
        val resolver = context.contentResolver
        val ext = name.substringAfterLast('.', "").lowercase()
        val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"

        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/PocketLink")
            put(MediaStore.MediaColumns.IS_PENDING, 1) // пока файл пишется, другие приложения его не видят
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return null
        val out = try {
            resolver.openOutputStream(uri)
        } catch (e: Exception) {
            null
        }
        if (out == null) {
            runCatching { resolver.delete(uri, null, null) }
            return null
        }
        return IncomingTarget(out) { success ->
            if (success) {
                val done = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
                try {
                    check(resolver.update(uri, done, null, null) == 1) { "Не удалось опубликовать файл в Загрузках" }
                } catch (e: Exception) {
                    runCatching { resolver.delete(uri, null, null) }
                    throw e
                }
            } else {
                resolver.delete(uri, null, null)
            }
        }
    }
}
