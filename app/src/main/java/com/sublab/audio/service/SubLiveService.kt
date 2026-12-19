package com.sublab.audio.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.graphics.drawable.IconCompat
import com.sublab.audio.MainActivity
import com.sublab.audio.R
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class SubLiveNotifData(
    val active: Boolean = false,
    val modelCode: String = "SVi-1230-HR",
    val trackTitle: String = "SubLab",
    val freqHz: Int = 17,
    val excursionPct: Int = 0,
    val watts: Int = 0,
    val canPostPromoted: Boolean = false
)

class SubLiveService : Service() {

    override fun onCreate() {
        super.onCreate()
        createChannel()
        updatePromotedStatus(applicationContext)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START_OR_UPDATE -> {
                val model = intent.getStringExtra(EXTRA_MODEL) ?: "SVi-1230-HR"
                val title = intent.getStringExtra(EXTRA_TITLE) ?: "SubLab"
                val hz = intent.getIntExtra(EXTRA_HZ, 17)
                val exc = intent.getIntExtra(EXTRA_EXC, 0)
                val watts = intent.getIntExtra(EXTRA_WATTS, 0)
                val data = SubLiveNotifData(
                    active = true,
                    modelCode = model,
                    trackTitle = title,
                    freqHz = hz,
                    excursionPct = exc,
                    watts = watts,
                    canPostPromoted = canPostPromoted(applicationContext)
                )
                val wasActive = _liveState.value.active
                _liveState.value = data
                val notif = buildLiveNotification(data)
                if (!wasActive) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        startForeground(
                            NOTIFICATION_ID,
                            notif,
                            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
                        )
                    } else {
                        startForeground(NOTIFICATION_ID, notif)
                    }
                } else {
                    runCatching {
                        NotificationManagerCompat.from(this).notify(NOTIFICATION_ID, notif)
                    }
                }
            }
            ACTION_STOP -> {
                _liveState.value = _liveState.value.copy(active = false)
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    private fun buildLiveNotification(data: SubLiveNotifData): Notification {
        val openIntent = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = PendingIntent.getService(
            this, 1,
            Intent(this, SubLiveService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val segments = listOf(
            NotificationCompat.ProgressStyle.Segment(45).setColor(Color.parseColor("#38BDF8")),
            NotificationCompat.ProgressStyle.Segment(35).setColor(Color.parseColor("#D9A441")),
            NotificationCompat.ProgressStyle.Segment(20).setColor(Color.parseColor("#FF2E4C"))
        )

        val points = listOf(
            NotificationCompat.ProgressStyle.Point(45).setColor(Color.WHITE),
            NotificationCompat.ProgressStyle.Point(80).setColor(Color.WHITE)
        )

        val progressStyle = NotificationCompat.ProgressStyle()
            .setStyledByProgress(false)
            .setProgressSegments(segments)
            .setProgressPoints(points)
            .setProgress(data.excursionPct.coerceIn(2, 100))
            .setProgressTrackerIcon(IconCompat.createWithResource(this, R.drawable.ic_tracker_sub))

        val chip = "${data.freqHz}Hz"

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_sub_notif)
            .setContentTitle("${data.modelCode} • ${data.freqHz} Hz")
            .setContentText("${data.trackTitle} • ${data.watts}W RMS")
            .setContentIntent(openIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setRequestPromotedOngoing(true)
            .setShortCriticalText(chip.take(6))
            .setStyle(progressStyle)
            .addAction(0, "بستن AOD", stopIntent)
            .build()
    }

    private fun createChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            CHANNEL_ID,
            "SubLab Live Bass (AOD)",
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = "نمایش زنده فرکانس بیس و میزان اکسکرژن ساب روی AOD و صفحه قفل"
            setSound(null, null)
            enableVibration(false)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }
        nm.createNotificationChannel(channel)
    }

    companion object {
        const val CHANNEL_ID = "sublab_live_aod_v1"
        const val NOTIFICATION_ID = 2601
        const val ACTION_START_OR_UPDATE = "com.sublab.audio.UPDATE_LIVE"
        const val ACTION_STOP = "com.sublab.audio.STOP_LIVE"
        const val EXTRA_MODEL = "extra_model"
        const val EXTRA_TITLE = "extra_title"
        const val EXTRA_HZ = "extra_hz"
        const val EXTRA_EXC = "extra_exc"
        const val EXTRA_WATTS = "extra_watts"

        private val _liveState = MutableStateFlow(SubLiveNotifData())
        val liveState: StateFlow<SubLiveNotifData> = _liveState.asStateFlow()

        fun canPostPromoted(context: Context): Boolean {
            return runCatching {
                NotificationManagerCompat.from(context).canPostPromotedNotifications()
            }.getOrDefault(false)
        }

        fun updatePromotedStatus(context: Context) {
            _liveState.value = _liveState.value.copy(canPostPromoted = canPostPromoted(context))
        }

        fun startOrUpdate(context: Context, model: String, title: String, hz: Int, excPct: Int, watts: Int) {
            val intent = Intent(context, SubLiveService::class.java).apply {
                action = ACTION_START_OR_UPDATE
                putExtra(EXTRA_MODEL, model)
                putExtra(EXTRA_TITLE, title)
                putExtra(EXTRA_HZ, hz)
                putExtra(EXTRA_EXC, excPct)
                putExtra(EXTRA_WATTS, watts)
            }
            if (!_liveState.value.active) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context, SubLiveService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }
    }
}
