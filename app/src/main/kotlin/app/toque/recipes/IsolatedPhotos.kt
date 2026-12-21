package app.toque.recipes

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.graphics.Bitmap
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import java.io.Closeable
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** One connection per sync, used only off the main thread. No in-process fallback. */
internal class IsolatedPhotos(private val context: Context) : Closeable {
    private val ready = CountDownLatch(1)
    private val main = Handler(Looper.getMainLooper())
    private var bound = false
    @Volatile private var binder: IBinder? = null
    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, service: IBinder) {
            binder = service
            ready.countDown()
        }
        override fun onServiceDisconnected(name: ComponentName) { binder = null }
    }

    fun decode(bytes: ByteArray): Bitmap? {
        check(Looper.myLooper() != Looper.getMainLooper())
        if (!bound) {
            bound = context.bindService(Intent(context, PhotoDecodeService::class.java), connection, Context.BIND_AUTO_CREATE)
            check(bound && ready.await(10, TimeUnit.SECONDS)) { "Photo service unavailable" }
        }
        val remote = checkNotNull(binder)
        val pair = ParcelFileDescriptor.createSocketPair()
        pair[0].use { local ->
            pair[1].use { worker ->
                val request = Parcel.obtain()
                try {
                    request.writeFileDescriptor(worker.fileDescriptor)
                    check(remote.transact(IBinder.FIRST_CALL_TRANSACTION, request, null, IBinder.FLAG_ONEWAY))
                } finally {
                    request.recycle()
                }
            }
            // No callbacks, file paths or deserialized objects from the worker. Limit the wait
            // even if the worker hangs while reading the original image or returning its pixels.
            val fd = local.fileDescriptor
            val timeout = Runnable { runCatching { Os.shutdown(fd, OsConstants.SHUT_RDWR) } }
            main.postDelayed(timeout, 15_000)
            try {
                val out = DataOutputStream(FileOutputStream(fd))
                out.writeInt(bytes.size)
                out.write(bytes)
                out.flush()
                return PhotoPixels.read(DataInputStream(FileInputStream(fd)))
            } finally {
                main.removeCallbacks(timeout)
            }
        }
    }

    override fun close() {
        if (bound) context.unbindService(connection)
        bound = false
    }
}

/** Fixed ARGB rows. Validate both dimensions before allocating any output in the parent. */
internal object PhotoPixels {
    const val EDGE = 1024

    fun write(output: DataOutputStream, image: Bitmap) {
        val width = image.width
        val row = IntArray(width)
        val buffer = ByteBuffer.allocate(width * 4)
        val ints = buffer.asIntBuffer()
        output.writeInt(width)
        output.writeInt(image.height)
        for (y in 0 until image.height) {
            image.getPixels(row, 0, width, 0, y, width, 1)
            ints.rewind()
            ints.put(row)
            output.write(buffer.array())
        }
        output.flush()
    }

    fun read(input: DataInputStream): Bitmap? {
        val width = input.readInt()
        if (width == 0) return null
        val height = input.readInt()
        require(width in 1..EDGE && height in 1..EDGE)
        val row = IntArray(width)
        val buffer = ByteBuffer.allocate(width * 4)
        val ints = buffer.asIntBuffer()
        val image = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            for (y in 0 until height) {
                input.readFully(buffer.array())
                ints.rewind()
                ints.get(row)
                image.setPixels(row, 0, width, 0, y, width, 1)
            }
            return image
        } catch (e: Exception) {
            image.recycle()
            throw e
        }
    }
}
