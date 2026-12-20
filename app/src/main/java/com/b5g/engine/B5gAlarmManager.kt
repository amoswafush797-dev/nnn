package com.b5g.engine

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.media.ToneGenerator
import android.os.Build
import androidx.core.app.NotificationCompat
import com.b5g.MainActivity
import com.b5g.model.B5gSettings
import com.b5g.service.B5gReceiverService
import com.example.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.Locale

object B5gAlarmManager {
  private const val ALARM_CHANNEL_ID = "b5g_low_airtime_alarm_channel"
  private const val ALARM_NOTIFICATION_ID = 6101
  private const val AUTO_SILENCE_MS = 25_000L

  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
  private var mediaPlayer: MediaPlayer? = null
  private var autoStopJob: Job? = null

  @Volatile
  private var wasBelowThreshold: Boolean = false

  @Volatile
  private var hasObservedRealBalance: Boolean = false

  private val isVerifyingBalance = java.util.concurrent.atomic.AtomicBoolean(false)

  // Optional callback set by B5gEngine or unit tests to verify real-time *144# balance.
  @Volatile
  internal var balanceVerifier: (suspend (Context) -> Pair<Boolean, Double?>)? = null

  private val _isAlarmRinging = MutableStateFlow(false)
  val isAlarmRinging: StateFlow<Boolean> = _isAlarmRinging.asStateFlow()

  private val _activeAlarmMessage = MutableStateFlow<String?>(null)
  val activeAlarmMessage: StateFlow<String?> = _activeAlarmMessage.asStateFlow()

  fun shouldTriggerLowAirtimeAlarm(
    enabled: Boolean,
    threshold: Double,
    balance: Double,
    wasPreviouslyBelow: Boolean
  ): Boolean {
    if (!enabled || threshold <= 0.0) return false
    return balance <= threshold && !wasPreviouslyBelow
  }

  private fun formatLowAirtimeMessage(balance: Double, threshold: Double): String {
    val balFormatted = String.format(Locale.US, "%.2f", balance)
    val threshFormatted = if (threshold % 1.0 == 0.0) {
      threshold.toInt().toString()
    } else {
      String.format(Locale.US, "%.2f", threshold)
    }
    return "Your airtime balance is Ksh $balFormatted (below your Ksh $threshFormatted threshold). Please top up airtime to avoid failed orders."
  }

  fun onAirtimeBalanceUpdated(
    context: Context?,
    balance: Double,
    settings: B5gSettings,
    fromRealMeasurement: Boolean = true,
    skipLiveBalanceCheck: Boolean = false
  ) {
    if (fromRealMeasurement) {
      hasObservedRealBalance = true
    }
    if (!settings.lowAirtimeAlarmEnabled || settings.lowAirtimeThreshold <= 0.0) {
      wasBelowThreshold = false
      stopAlarm(context)
      return
    }
    if (balance > settings.lowAirtimeThreshold) {
      wasBelowThreshold = false
      stopAlarm(context)
      return
    }
    if (!hasObservedRealBalance) return
    val shouldTrigger = shouldTriggerLowAirtimeAlarm(
      enabled = settings.lowAirtimeAlarmEnabled,
      threshold = settings.lowAirtimeThreshold,
      balance = balance,
      wasPreviouslyBelow = wasBelowThreshold
    )
    if (!shouldTrigger) return

    val fallbackMsg = formatLowAirtimeMessage(balance, settings.lowAirtimeThreshold)
    if (skipLiveBalanceCheck || context == null) {
      wasBelowThreshold = true
      triggerLowAirtimeAlarm(context = context, message = fallbackMsg)
    } else {
      verifyBalanceAndTriggerAlarmIfLow(
        context = context,
        settings = settings,
        fallbackBalance = balance,
        fallbackMessage = fallbackMsg
      )
    }
  }

  fun verifyBalanceAndTriggerAlarmIfLow(
    context: Context?,
    settings: B5gSettings,
    fallbackBalance: Double,
    fallbackMessage: String
  ) {
    if (!settings.lowAirtimeAlarmEnabled || settings.lowAirtimeThreshold <= 0.0) return
    val ctx = context?.applicationContext
    if (ctx == null) {
      if (fallbackBalance <= settings.lowAirtimeThreshold) {
        wasBelowThreshold = true
        triggerLowAirtimeAlarm(context = null, message = fallbackMessage)
      }
      return
    }
    if (!isVerifyingBalance.compareAndSet(false, true)) return
    scope.launch {
      try {
        evaluateBalanceBeforeAlarmSuspend(
          context = ctx,
          settings = settings,
          fallbackBalance = fallbackBalance,
          fallbackMessage = fallbackMessage
        )
      } finally {
        isVerifyingBalance.set(false)
      }
    }
  }

  internal suspend fun evaluateBalanceBeforeAlarmSuspend(
    context: Context,
    settings: B5gSettings,
    fallbackBalance: Double,
    fallbackMessage: String
  ): Boolean {
    if (!settings.lowAirtimeAlarmEnabled || settings.lowAirtimeThreshold <= 0.0) {
      wasBelowThreshold = false
      stopAlarm(context)
      return false
    }
    val verifier = balanceVerifier ?: { c ->
      val (ok, _, parsed) = B5gEngine.refreshAirtimeBalanceWithParsed(c, skipAlarmCheck = true)
      ok to parsed
    }
    val (checkedOk, freshBalance) = try {
      verifier(context)
    } catch (_: Exception) {
      false to null
    }
    if (checkedOk && freshBalance != null) {
      hasObservedRealBalance = true
      if (freshBalance > settings.lowAirtimeThreshold) {
        wasBelowThreshold = false
        stopAlarm(context)
        return false
      }
      wasBelowThreshold = true
      triggerLowAirtimeAlarm(
        context = context,
        message = formatLowAirtimeMessage(freshBalance, settings.lowAirtimeThreshold)
      )
      return true
    }
    // *144# failed/unavailable — fall back to ringing with the last known alert message
    wasBelowThreshold = true
    triggerLowAirtimeAlarm(context = context, message = fallbackMessage)
    return true
  }

  internal fun resetStateForTest() {
    wasBelowThreshold = false
    hasObservedRealBalance = false
    isVerifyingBalance.set(false)
    balanceVerifier = null
    stopAlarm(null)
  }

  fun onAlarmSettingsChanged(
    context: Context?,
    settings: B5gSettings,
    currentBalance: Double
  ) {
    if (!settings.lowAirtimeAlarmEnabled) {
      wasBelowThreshold = false
      stopAlarm(context)
      return
    }
    // Reset edge tracker when threshold changes so a newly higher threshold can warn if already observed
    wasBelowThreshold = false
    if (hasObservedRealBalance && currentBalance <= settings.lowAirtimeThreshold) {
      onAirtimeBalanceUpdated(context, currentBalance, settings, fromRealMeasurement = true)
    }
  }

  fun triggerLowAirtimeAlarm(context: Context?, message: String) {
    _activeAlarmMessage.value = message
    val ctx = context?.applicationContext ?: return
    startAlarmSound(ctx)
    postAlarmNotification(ctx, message)
  }

  fun stopAlarm(context: Context? = null) {
    autoStopJob?.cancel()
    autoStopJob = null
    try {
      mediaPlayer?.let { mp ->
        if (mp.isPlaying) mp.stop()
        mp.release()
      }
    } catch (_: Exception) {}
    mediaPlayer = null
    _isAlarmRinging.value = false
    _activeAlarmMessage.value = null
    try {
      val nm = context?.applicationContext?.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
      nm?.cancel(ALARM_NOTIFICATION_ID)
    } catch (_: Exception) {}
  }

  private fun startAlarmSound(context: Context) {
    try {
      mediaPlayer?.let { mp ->
        if (mp.isPlaying) mp.stop()
        mp.release()
      }
    } catch (_: Exception) {}
    mediaPlayer = null
    _isAlarmRinging.value = true

    try {
      val alarmUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
        ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
        ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)

      if (alarmUri != null) {
        val mp = MediaPlayer().apply {
          setAudioAttributes(
            AudioAttributes.Builder()
              .setUsage(AudioAttributes.USAGE_ALARM)
              .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
              .build()
          )
          setDataSource(context, alarmUri)
          isLooping = true
          prepare()
          start()
        }
        mediaPlayer = mp
      } else {
        ToneGenerator(AudioManager.STREAM_ALARM, 90).startTone(ToneGenerator.TONE_CDMA_ALERT_CALL_GUARD, 1500)
      }
    } catch (_: Exception) {
      try {
        ToneGenerator(AudioManager.STREAM_ALARM, 90).startTone(ToneGenerator.TONE_CDMA_ALERT_CALL_GUARD, 1500)
      } catch (_: Exception) {}
    }

    autoStopJob?.cancel()
    autoStopJob = scope.launch {
      delay(AUTO_SILENCE_MS)
      try {
        mediaPlayer?.let { mp ->
          if (mp.isPlaying) mp.stop()
          mp.release()
        }
      } catch (_: Exception) {}
      mediaPlayer = null
      _isAlarmRinging.value = false
    }
  }

  private fun postAlarmNotification(context: Context, message: String) {
    try {
      val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        val channel = NotificationChannel(
          ALARM_CHANNEL_ID,
          "Low Airtime Alarm",
          NotificationManager.IMPORTANCE_HIGH
        ).apply {
          description = "Alerts when airtime balance drops below your configured minimum"
          enableVibration(true)
        }
        nm.createNotificationChannel(channel)
      }

      val openIntent = Intent(context, MainActivity::class.java).apply {
        flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
      }
      val openPending = PendingIntent.getActivity(
        context,
        6102,
        openIntent,
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
      )

      val stopIntent = Intent(context, B5gReceiverService::class.java).apply {
        action = B5gReceiverService.ACTION_STOP_ALARM
      }
      val stopPending = PendingIntent.getService(
        context,
        6103,
        stopIntent,
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
      )

      val notification = NotificationCompat.Builder(context, ALARM_CHANNEL_ID)
        .setSmallIcon(R.drawable.logo)
        .setContentTitle("Low Airtime Balance Alarm")
        .setContentText(message)
        .setStyle(NotificationCompat.BigTextStyle().bigText(message))
        .setPriority(NotificationCompat.PRIORITY_HIGH)
        .setCategory(NotificationCompat.CATEGORY_ALARM)
        .setAutoCancel(true)
        .setContentIntent(openPending)
        .addAction(0, "Stop Alarm", stopPending)
        .build()

      nm.notify(ALARM_NOTIFICATION_ID, notification)
    } catch (_: Exception) {}
  }
}
