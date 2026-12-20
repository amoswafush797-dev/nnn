package com.b5g.service

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.b5g.MainActivity
import com.example.R
import com.b5g.data.B5gRepository
import com.b5g.engine.B5gEngine
import com.b5g.model.HostConnectionState
import com.b5g.model.TransactionStatus
import com.b5g.receiver.B5gBootReceiver
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

class B5gReceiverService : Service() {
  private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
  private var statusJob: Job? = null
  private var wakeLock: PowerManager.WakeLock? = null
  private var wifiLock: WifiManager.WifiLock? = null
  private var screenStateReceiver: BroadcastReceiver? = null

  override fun onBind(intent: Intent?): IBinder? = null

  override fun onCreate() {
    super.onCreate()
    B5gRepository.init(applicationContext)
    B5gEngine.ensureCommissionObserverRegistered(applicationContext)
    createNotificationChannel()
    acquireLocks()
    registerScreenStateReceiver()
  }

  private fun registerScreenStateReceiver() {
    if (screenStateReceiver != null) return
    val receiver = object : BroadcastReceiver() {
      override fun onReceive(context: Context?, intent: Intent?) {
        when (intent?.action) {
          Intent.ACTION_SCREEN_OFF,
          Intent.ACTION_SCREEN_ON,
          Intent.ACTION_USER_PRESENT -> {
            if (B5gRepository.isReceiverRunning.value) {
              acquireLocks()
              B5gEngine.start(applicationContext)
              scheduleKeepAlive(applicationContext, 60_000L)
            }
          }
        }
      }
    }
    val filter = IntentFilter().apply {
      addAction(Intent.ACTION_SCREEN_OFF)
      addAction(Intent.ACTION_SCREEN_ON)
      addAction(Intent.ACTION_USER_PRESENT)
    }
    try {
      ContextCompat.registerReceiver(
        applicationContext,
        receiver,
        filter,
        ContextCompat.RECEIVER_NOT_EXPORTED
      )
      screenStateReceiver = receiver
    } catch (_: Exception) {}
  }

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    if (intent?.action == ACTION_STOP) {
      com.b5g.engine.B5gAlarmManager.stopAlarm(applicationContext)
      cancelKeepAlive(applicationContext)
      stopSelf()
      return START_NOT_STICKY
    }
    if (intent?.action == ACTION_STOP_ALARM) {
      com.b5g.engine.B5gAlarmManager.stopAlarm(applicationContext)
      return START_STICKY
    }

    acquireLocks()

    val notification = buildNotification(
      successCount = B5gRepository.transactions.value.count { it.status == TransactionStatus.SUCCESSFUL },
      connected = B5gRepository.connectionStatus.value.state == HostConnectionState.CONNECTED
    )
    val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
      ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
    } else {
      0
    }
    ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, fgsType)

    B5gEngine.start(applicationContext)
    observeStatusUpdates()
    scheduleKeepAlive(applicationContext, 60_000L)

    return START_STICKY
  }

  private fun observeStatusUpdates() {
    if (statusJob?.isActive == true) return
    statusJob = serviceScope.launch {
      combine(B5gRepository.transactions, B5gRepository.connectionStatus) { txs, conn ->
        txs.count { it.status == TransactionStatus.SUCCESSFUL } to (conn.state == HostConnectionState.CONNECTED)
      }
        .distinctUntilChanged()
        .collect { (doneCount, connected) ->
          val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
          nm?.notify(NOTIFICATION_ID, buildNotification(doneCount, connected))
        }
    }
  }

  private fun acquireLocks() {
    try {
      val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
      if (pm != null && wakeLock == null) {
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_LOCK_TAG).apply {
          setReferenceCounted(false)
          acquire()
        }
      }
    } catch (_: Exception) {}

    try {
      val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
      if (wm != null && wifiLock == null) {
        val lockMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
          WifiManager.WIFI_MODE_FULL_LOW_LATENCY
        } else {
          @Suppress("DEPRECATION")
          WifiManager.WIFI_MODE_FULL_HIGH_PERF
        }
        wifiLock = wm.createWifiLock(lockMode, WIFI_LOCK_TAG).apply {
          setReferenceCounted(false)
          acquire()
        }
      }
    } catch (_: Exception) {}
  }

  private fun releaseLocks() {
    try {
      if (wakeLock?.isHeld == true) wakeLock?.release()
    } catch (_: Exception) {}
    wakeLock = null

    try {
      if (wifiLock?.isHeld == true) wifiLock?.release()
    } catch (_: Exception) {}
    wifiLock = null
  }

  private fun createNotificationChannel() {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
      val channel = NotificationChannel(
        CHANNEL_ID,
        "B5G Background Receiver",
        NotificationManager.IMPORTANCE_LOW
      ).apply {
        description = "Keeps B5G Hotspot listener, offer sync, and USSD automation active"
        setShowBadge(false)
      }
      nm.createNotificationChannel(channel)
    }
  }

  private fun buildNotification(successCount: Int, connected: Boolean): Notification {
    val openIntent = Intent(this, MainActivity::class.java).apply {
      flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
    }
    val pendingIntent = PendingIntent.getActivity(
      this,
      0,
      openIntent,
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    return NotificationCompat.Builder(this, CHANNEL_ID)
      .setContentTitle("B5G Active")
      .setContentText(
        if (connected) "Host Connected • Executed: $successCount"
        else "Waiting for Host Hotspot • Executed: $successCount"
      )
      .setSmallIcon(R.drawable.logo)
      .setOngoing(true)
      .setOnlyAlertOnce(true)
      .setCategory(NotificationCompat.CATEGORY_SERVICE)
      .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
      .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
      .setContentIntent(pendingIntent)
      .build()
  }

  override fun onTaskRemoved(rootIntent: Intent?) {
    if (B5gRepository.isReceiverRunning.value) {
      scheduleKeepAlive(applicationContext, 2_000L)
    }
    super.onTaskRemoved(rootIntent)
  }

  override fun onTimeout(startId: Int, fgsType: Int) {
    if (B5gRepository.isReceiverRunning.value) {
      scheduleKeepAlive(applicationContext, 2_000L)
    }
    stopSelf()
  }

  override fun onDestroy() {
    statusJob?.cancel()
    serviceScope.cancel()
    screenStateReceiver?.let { receiver ->
      try {
        applicationContext.unregisterReceiver(receiver)
      } catch (_: Exception) {}
    }
    screenStateReceiver = null
    releaseLocks()
    if (!B5gRepository.isReceiverRunning.value) {
      B5gEngine.stop()
    } else {
      scheduleKeepAlive(applicationContext, 1_500L)
    }
    super.onDestroy()
  }

  companion object {
    private const val CHANNEL_ID = "b5g_receiver_service_channel"
    private const val NOTIFICATION_ID = 6001
    private const val KEEP_ALIVE_REQ_CODE = 6002
    private const val WAKE_LOCK_TAG = "B5G::ReceiverWakeLock"
    private const val WIFI_LOCK_TAG = "B5G::ReceiverWifiLock"
    private const val ACTION_STOP = "com.b5g.service.ACTION_STOP"
    const val ACTION_STOP_ALARM = "com.b5g.service.ACTION_STOP_ALARM"

    fun startService(context: Context) {
      val appCtx = context.applicationContext
      val intent = Intent(appCtx, B5gReceiverService::class.java)
      try {
        ContextCompat.startForegroundService(appCtx, intent)
      } catch (_: Exception) {
        B5gEngine.start(appCtx)
      }
    }

    fun stopService(context: Context) {
      val appCtx = context.applicationContext
      cancelKeepAlive(appCtx)
      try {
        appCtx.stopService(Intent(appCtx, B5gReceiverService::class.java))
      } catch (_: Exception) {}
      B5gEngine.stop()
    }

    private fun keepAlivePendingIntent(context: Context): PendingIntent {
      val intent = Intent(context, B5gBootReceiver::class.java).apply {
        action = B5gBootReceiver.ACTION_KEEP_ALIVE
      }
      return PendingIntent.getBroadcast(
        context,
        KEEP_ALIVE_REQ_CODE,
        intent,
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
      )
    }

    fun scheduleKeepAlive(context: Context, delayMs: Long) {
      try {
        val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val triggerAt = SystemClock.elapsedRealtime() + delayMs
        am.setAndAllowWhileIdle(
          AlarmManager.ELAPSED_REALTIME_WAKEUP,
          triggerAt,
          keepAlivePendingIntent(context)
        )
      } catch (_: Exception) {}
    }

    fun cancelKeepAlive(context: Context) {
      try {
        val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        am.cancel(keepAlivePendingIntent(context))
      } catch (_: Exception) {}
    }
  }
}
