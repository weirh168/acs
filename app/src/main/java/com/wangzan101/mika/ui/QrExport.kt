package com.wangzan101.mika.ui

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.util.Log

/**
 * 把登录二维码存进相册:同一台手机上用「微信 › 扫一扫 › 相册」就能扫,不必再截图。
 * Android 10+ 走 MediaStore,不需要存储权限。
 */
internal object QrExport {
    private const val TAG = "MikaQrExport"

    fun bitmapFor(content: String, sizePx: Int = 720, quietZoneModules: Int = 4): Bitmap {
        val matrix = encodeQr(content)
        val modules = matrix.size + quietZoneModules * 2
        val module = (sizePx / modules).coerceAtLeast(2)
        val total = module * modules
        val bitmap = Bitmap.createBitmap(total, total, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.WHITE)
        val paint = Paint().apply { color = Color.BLACK; isAntiAlias = false }
        for (y in 0 until matrix.size) {
            for (x in 0 until matrix.size) {
                if (!matrix[x, y]) continue
                val left = ((x + quietZoneModules) * module).toFloat()
                val top = ((y + quietZoneModules) * module).toFloat()
                canvas.drawRect(left, top, left + module, top + module, paint)
            }
        }
        return bitmap
    }

    fun saveToGallery(context: Context, content: String): Boolean = runCatching {
        val bitmap = bitmapFor(content)
        val name = "acs-wechat-qr-${System.currentTimeMillis()}.png"
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/ACS")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val resolver = context.contentResolver
        val uri: Uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: return@runCatching false
        resolver.openOutputStream(uri)?.use { out ->
            if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) return@runCatching false
        } ?: return@runCatching false
        values.clear()
        values.put(MediaStore.Images.Media.IS_PENDING, 0)
        resolver.update(uri, values, null, null)
        true
    }.getOrElse {
        Log.w(TAG, "save qr failed: ${it.javaClass.simpleName}")
        false
    }
}
