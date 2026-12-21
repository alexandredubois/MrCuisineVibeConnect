package app.toque.recipes

import android.app.Service
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.os.Parcel
import android.os.Process
import app.toque.core.recipes.GitHubRecipes
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException

/** Bound only by Toque. Decode and inspect metadata exclusively inside an isolated UID. */
class PhotoDecodeService : Service() {
    private val endpoint = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            if (code != IBinder.FIRST_CALL_TRANSACTION) return super.onTransact(code, data, reply, flags)
            val socket = data.readFileDescriptor() ?: return false
            socket.use {
                check(Binder.getCallingUid() != Process.myUid())
                check(if (Build.VERSION.SDK_INT >= 28) Process.isIsolated() else Process.myUid() != applicationInfo.uid)
                try {
                    val input = DataInputStream(FileInputStream(it.fileDescriptor))
                    val output = DataOutputStream(FileOutputStream(it.fileDescriptor))
                    val size = input.readInt()
                    require(size in 1..GitHubRecipes.MAX_PHOTO_BYTES)
                    val bitmap = decode(ByteArray(size).also(input::readFully))
                    if (bitmap == null) output.writeInt(0)
                    else try {
                        PhotoPixels.write(output, bitmap)
                    } finally {
                        bitmap.recycle()
                    }
                } catch (_: IOException) {
                    // The client closed the socket or the transfer was incomplete.
                }
            }
            return true
        }
    }

    override fun onBind(intent: Intent): IBinder = endpoint

    internal companion object {
        private fun ByteArray.at(offset: Int, vararg signature: Int) =
            size >= offset + signature.size && signature.indices.all { (this[offset + it].toInt() and 255) == signature[it] }

        fun decode(data: ByteArray): Bitmap? {
            val mime = when {
                data.at(0, 0xff, 0xd8, 0xff) -> "image/jpeg"
                data.at(0, 137, 80, 78, 71, 13, 10, 26, 10) -> "image/png"
                data.at(0, 82, 73, 70, 70) && data.at(8, 87, 69, 66, 80) -> "image/webp"
                else -> return null
            }
            val info = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(data, 0, data.size, info)
            if (info.outMimeType != mime || info.outWidth !in 1..16384 || info.outHeight !in 1..16384 ||
                info.outWidth.toLong() * info.outHeight > 64_000_000L) return null
            var sample = 1
            while (maxOf(info.outWidth, info.outHeight) / sample >= 2 * PhotoPixels.EDGE) sample *= 2
            val bitmap = BitmapFactory.decodeByteArray(data, 0, data.size,
                BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
            val matrix = Matrix()
            val scale = minOf(1f, PhotoPixels.EDGE.toFloat() / maxOf(bitmap.width, bitmap.height))
            matrix.setScale(scale, scale)
            // API 23's EXIF reader needs a file path. The isolated worker has no private storage.
            if (mime == "image/jpeg" && Build.VERSION.SDK_INT >= 24) {
                val orientation = try {
                    ExifInterface(ByteArrayInputStream(data)).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1)
                } catch (_: IOException) { 1 }
                when (orientation) {
                    2 -> matrix.postScale(-1f, 1f)
                    3 -> matrix.postRotate(180f)
                    4 -> matrix.postScale(1f, -1f)
                    5 -> { matrix.postRotate(90f); matrix.postScale(-1f, 1f) }
                    6 -> matrix.postRotate(90f)
                    7 -> { matrix.postRotate(90f); matrix.postScale(1f, -1f) }
                    8 -> matrix.postRotate(270f)
                }
            }
            if (matrix.isIdentity) return bitmap
            val result = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
            if (result !== bitmap) bitmap.recycle()
            return result
        }
    }
}
