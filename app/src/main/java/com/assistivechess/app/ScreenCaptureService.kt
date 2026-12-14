package com.assistivechess.app

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.graphics.drawable.Icon
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import android.view.WindowManager
import com.assistivechess.core.vision.RgbFrame

/**
 * Foreground service that owns the MediaProjection session.
 *
 * Android 14+ rules followed here:
 *  - foregroundServiceType="mediaProjection" in the manifest plus the
 *    FOREGROUND_SERVICE_MEDIA_PROJECTION permission;
 *  - startForeground() is called BEFORE getMediaProjection();
 *  - a fresh user consent token for every session, used once;
 *  - a MediaProjection.Callback is registered before createVirtualDisplay(),
 *    and createVirtualDisplay() is called only once per projection.
 * The ongoing notification (with a Stop button) is visible the whole time.
 */
class ScreenCaptureService : Service() {

    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var thread: HandlerThread? = null
    private var lastFrameAt = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> { stopSelf(); return START_NOT_STICKY }
            ACTION_BEST_MOVE -> { CoachSession.bestMove(); if (projection == null) stopSelf(); return START_NOT_STICKY }
            ACTION_SCAN -> { CoachSession.scan(); if (projection == null) stopSelf(); return START_NOT_STICKY }
        }
        val notification = build(this, "Open your chess app. Use Best move and Scan here or on the floating card.")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        if (projection != null) return START_NOT_STICKY // already running

        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED) ?: Activity.RESULT_CANCELED
        val data: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent?.getParcelableExtra(EXTRA_DATA, Intent::class.java)
        } else {
            @Suppress("DEPRECATION") intent?.getParcelableExtra(EXTRA_DATA)
        }
        if (resultCode != Activity.RESULT_OK || data == null) {
            stopSelf()
            return START_NOT_STICKY
        }

        val mpm = getSystemService(MediaProjectionManager::class.java)
        val mp = try { mpm.getMediaProjection(resultCode, data) } catch (e: Exception) { Log.e(TAG, "Projection refused", e); null }
        if (mp == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        projection = mp
        startCapture(mp)
        CoachSession.onCaptureStarted()
        return START_NOT_STICKY
    }

    private fun startCapture(mp: MediaProjection) {
        val ht = HandlerThread("screen-capture").also { it.start() }
        thread = ht
        val handler = Handler(ht.looper)

        mp.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                // User revoked capture from the status bar chip, or the session ended.
                stopSelf()
            }
        }, handler)

        val (fullW, fullH, dpi) = screenSize()
        // Half resolution is plenty for reading a board and much faster.
        val w = (fullW / 2).coerceAtLeast(1)
        val h = (fullH / 2).coerceAtLeast(1)
        CoachSession.frameScale = w.toFloat() / fullW
        val ir = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2)
        reader = ir
        ir.setOnImageAvailableListener({ r ->
            val image = try { r.acquireLatestImage() } catch (_: Exception) { null } ?: return@setOnImageAvailableListener
            try {
                val now = SystemClock.elapsedRealtime()
                if (now - lastFrameAt >= FRAME_INTERVAL_MS && !CoachSession.isBusy()) {
                    lastFrameAt = now
                    CoachSession.submitFrame(toFrame(image))
                }
            } catch (e: Exception) {
                Log.e(TAG, "Frame conversion failed", e)
            } finally {
                image.close()
            }
        }, handler)

        display = mp.createVirtualDisplay(
            "chess-coach-capture", w, h, dpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            ir.surface, null, handler,
        )
    }

    private fun screenSize(): Triple<Int, Int, Int> {
        val wm = getSystemService(WindowManager::class.java)
        val dpi = resources.displayMetrics.densityDpi
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val b = wm.maximumWindowMetrics.bounds
            Triple(b.width(), b.height(), dpi)
        } else {
            val m = android.util.DisplayMetrics()
            @Suppress("DEPRECATION") wm.defaultDisplay.getRealMetrics(m)
            Triple(m.widthPixels, m.heightPixels, dpi)
        }
    }

    /** RGBA_8888 image (with row padding) -> ARGB IntArray frame. */
    private fun toFrame(image: Image): RgbFrame {
        val plane = image.planes[0]
        val buf = plane.buffer
        val w = image.width; val h = image.height
        val rowStride = plane.rowStride; val pixelStride = plane.pixelStride
        val bytes = ByteArray(buf.remaining())
        buf.get(bytes)
        val px = IntArray(w * h)
        for (y in 0 until h) {
            var i = y * rowStride
            val row = y * w
            for (x in 0 until w) {
                val r = bytes[i].toInt() and 0xff
                val g = bytes[i + 1].toInt() and 0xff
                val b = bytes[i + 2].toInt() and 0xff
                px[row + x] = (0xff shl 24) or (r shl 16) or (g shl 8) or b
                i += pixelStride
            }
        }
        return RgbFrame(w, h, px)
    }

    override fun onDestroy() {
        try { display?.release() } catch (_: Exception) {}
        try { reader?.close() } catch (_: Exception) {}
        try { projection?.stop() } catch (_: Exception) {}
        thread?.quitSafely()
        display = null; reader = null; projection = null; thread = null
        CoachSession.onCaptureStopped()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "ScreenCapture"
        const val ACTION_STOP = "com.assistivechess.app.STOP_CAPTURE"
        const val ACTION_BEST_MOVE = "com.assistivechess.app.BEST_MOVE"
        const val ACTION_SCAN = "com.assistivechess.app.SCAN"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_DATA = "projection_data"
        private const val CHANNEL_ID = "screen_coaching"
        private const val NOTIFICATION_ID = 7
        private const val FRAME_INTERVAL_MS = 400L

        private fun action(ctx: Context, action: String, req: Int, label: String, icon: Int): Notification.Action {
            val pi = PendingIntent.getService(
                ctx, req, Intent(ctx, ScreenCaptureService::class.java).setAction(action),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            return Notification.Action.Builder(Icon.createWithResource(ctx, icon), label, pi).build()
        }

        /**
         * The ongoing notification doubles as a control panel: Best move, Scan
         * and Stop work from the notification shade even without the floating card.
         */
        fun build(ctx: Context, text: String): Notification {
            val nm = ctx.getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                nm.createNotificationChannel(NotificationChannel(CHANNEL_ID, ctx.getString(R.string.capture_channel), NotificationManager.IMPORTANCE_LOW))
            }
            val open = PendingIntent.getActivity(
                ctx, 2, Intent(ctx, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            return Notification.Builder(ctx, CHANNEL_ID)
                .setContentTitle("♞ Chess Coach is reading your screen")
                .setContentText(text)
                .setStyle(Notification.BigTextStyle().bigText(text))
                .setSmallIcon(android.R.drawable.ic_menu_view)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(open)
                .addAction(action(ctx, ACTION_BEST_MOVE, 3, "★ Best move", android.R.drawable.star_on))
                .addAction(action(ctx, ACTION_SCAN, 4, "Scan", android.R.drawable.ic_menu_search))
                .addAction(action(ctx, ACTION_STOP, 1, "Stop", android.R.drawable.ic_menu_close_clear_cancel))
                .build()
        }

        /** Shows the latest coach message in the notification. */
        fun update(ctx: Context, text: String) {
            try {
                ctx.getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, build(ctx, text))
            } catch (_: Exception) {}
        }

        fun start(ctx: Context, resultCode: Int, data: Intent) {
            val i = Intent(ctx, ScreenCaptureService::class.java)
                .putExtra(EXTRA_RESULT_CODE, resultCode)
                .putExtra(EXTRA_DATA, data)
            ctx.startForegroundService(i)
        }
    }
}
