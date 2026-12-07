package com.example.photoexif

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.exifinterface.media.ExifInterface
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Locale

/** Значения пяти редактируемых тегов. */
data class ExifValues(
    val date: String?,
    val latitude: Double?,
    val longitude: Double?,
    val make: String?,
    val model: String?
)

data class ExifResult(
    val values: ExifValues,
    val extras: List<Pair<String, String>>
)

object ExifHelper {

    const val DATE_PATTERN = "yyyy:MM:dd HH:mm:ss"

    fun isValidDate(text: String): Boolean = try {
        val f = SimpleDateFormat(DATE_PATTERN, Locale.US)
        f.isLenient = false
        f.parse(text) != null && text.length == DATE_PATTERN.length
    } catch (e: Exception) {
        false
    }

    /**
     * Для MediaStore-URI на Android 10+ GPS-теги по умолчанию вырезаются.
     * Чтобы получить оригинал, нужен ACCESS_MEDIA_LOCATION + setRequireOriginal.
     */
    private fun originalUri(uri: Uri): Uri {
        if (Build.VERSION.SDK_INT >= 29 && uri.authority == MediaStore.AUTHORITY) {
            return try {
                MediaStore.setRequireOriginal(uri)
            } catch (e: Exception) {
                uri
            }
        }
        return uri
    }

    private fun openForRead(context: Context, uri: Uri) =
        try {
            context.contentResolver.openInputStream(originalUri(uri))
        } catch (e: Exception) {
            // нет ACCESS_MEDIA_LOCATION — читаем без GPS
            context.contentResolver.openInputStream(uri)
        } ?: throw IOException("Cannot open $uri")

    fun read(context: Context, uri: Uri): ExifResult {
        openForRead(context, uri).use { stream ->
            val exif = ExifInterface(stream)
            val latLong = exif.latLong
            val values = ExifValues(
                date = exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)
                    ?: exif.getAttribute(ExifInterface.TAG_DATETIME),
                latitude = latLong?.get(0),
                longitude = latLong?.get(1),
                make = exif.getAttribute(ExifInterface.TAG_MAKE),
                model = exif.getAttribute(ExifInterface.TAG_MODEL)
            )
            val extraTags = listOf(
                "Ширина" to ExifInterface.TAG_IMAGE_WIDTH,
                "Высота" to ExifInterface.TAG_IMAGE_LENGTH,
                "Ориентация" to ExifInterface.TAG_ORIENTATION,
                "Выдержка" to ExifInterface.TAG_EXPOSURE_TIME,
                "Диафрагма (F)" to ExifInterface.TAG_F_NUMBER,
                "ISO" to ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY,
                "Фокусное расстояние" to ExifInterface.TAG_FOCAL_LENGTH,
                "ПО" to ExifInterface.TAG_SOFTWARE
            )
            val extras = extraTags.mapNotNull { (label, tag) ->
                exif.getAttribute(tag)?.let { label to it }
            }
            return ExifResult(values, extras)
        }
    }

    private val WRITABLE_TYPES = setOf("image/jpeg", "image/png", "image/webp")

    /** ExifInterface 1.3.7 умеет сохранять теги только в JPEG, PNG и WebP (HEIC/HEIF — только чтение). */
    fun isWritable(context: Context, uri: Uri): Boolean {
        val type = context.contentResolver.getType(uri)?.lowercase(Locale.US) ?: return true
        return type in WRITABLE_TYPES
    }

    /**
     * Записывает в файл только те теги, которые отличаются от [original].
     * Так правка даты не затрагивает GPS, даже если координаты не удалось прочитать.
     * Бросает SecurityException, если нет прав на запись.
     */
    fun write(context: Context, uri: Uri, original: ExifValues, v: ExifValues) {
        if (!isWritable(context, uri)) {
            throw IOException(context.getString(R.string.err_format_unsupported))
        }
        if (v == original) return

        val pfd = context.contentResolver.openFileDescriptor(uri, "rw")
            ?: throw IOException("Cannot open $uri for writing")
        pfd.use {
            val exif = ExifInterface(it.fileDescriptor)

            if (v.date != original.date) {
                exif.setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, v.date)
                exif.setAttribute(ExifInterface.TAG_DATETIME, v.date)
                exif.setAttribute(ExifInterface.TAG_DATETIME_DIGITIZED, v.date)
            }

            if (v.latitude != original.latitude || v.longitude != original.longitude) {
                if (v.latitude != null && v.longitude != null) {
                    exif.setLatLong(v.latitude, v.longitude)
                } else {
                    // координаты явно очищены пользователем (раньше они были прочитаны)
                    exif.setAttribute(ExifInterface.TAG_GPS_LATITUDE, null)
                    exif.setAttribute(ExifInterface.TAG_GPS_LATITUDE_REF, null)
                    exif.setAttribute(ExifInterface.TAG_GPS_LONGITUDE, null)
                    exif.setAttribute(ExifInterface.TAG_GPS_LONGITUDE_REF, null)
                }
            }

            if (v.make != original.make) exif.setAttribute(ExifInterface.TAG_MAKE, v.make)
            if (v.model != original.model) exif.setAttribute(ExifInterface.TAG_MODEL, v.model)
            exif.saveAttributes()
        }
    }

    /** Загружает уменьшенную копию с учётом ориентации из Exif. Вызывать вне UI-потока. */
    fun loadBitmap(context: Context, uri: Uri, maxSize: Int = 2048): Bitmap? {
        val resolver = context.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0) return null

        var sample = 1
        while (bounds.outWidth / sample > maxSize || bounds.outHeight / sample > maxSize) sample *= 2

        val bitmap = resolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
        } ?: return null

        val orientation = try {
            resolver.openInputStream(uri)?.use {
                ExifInterface(it).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL
                )
            } ?: ExifInterface.ORIENTATION_NORMAL
        } catch (e: Exception) {
            ExifInterface.ORIENTATION_NORMAL
        }

        val m = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> m.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> m.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> m.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> m.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> m.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> { m.postRotate(90f); m.postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_TRANSVERSE -> { m.postRotate(270f); m.postScale(-1f, 1f) }
            else -> return bitmap
        }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, m, true)
    }
}
