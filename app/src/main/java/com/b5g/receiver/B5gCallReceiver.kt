package com.b5g.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import android.telephony.TelephonyManager
import android.util.Log
import com.b5g.data.B5gRepository
import com.b5g.engine.B5gEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class B5gCallReceiver : BroadcastReceiver() {
  @Suppress("DEPRECATION")
  override fun onReceive(context: Context?, intent: Intent?) {
    if (context == null || intent?.action != TelephonyManager.ACTION_PHONE_STATE_CHANGED) return
    val state = intent.getStringExtra(TelephonyManager.EXTRA_STATE)
    if (state != TelephonyManager.EXTRA_STATE_RINGING) return

    val incomingNumber = intent.getStringExtra(TelephonyManager.EXTRA_INCOMING_NUMBER)
      ?.takeIf { it.isNotBlank() }
      ?: intent.getStringExtra("incoming_number")?.takeIf { it.isNotBlank() }
      ?: return

    val appCtx = context.applicationContext
    B5gRepository.init(appCtx)
    if (B5gRepository.authState.value == com.b5g.model.AuthState.LOGGED_IN && B5gRepository.isReceiverRunning.value) {
      com.b5g.service.B5gReceiverService.startService(appCtx)
    }

    val pendingResult = goAsync()
    val pm = appCtx.getSystemService(Context.POWER_SERVICE) as? PowerManager
    val wakeLock = try {
      pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "B5G::CallMatchWakeLock")?.apply {
        setReferenceCounted(false)
        acquire(15_000L)
      }
    } catch (_: Exception) {
      null
    }

    CoroutineScope(Dispatchers.IO).launch {
      try {
        Log.d("B5gCallReceiver", "Incoming call trigger check")
        B5gEngine.processIncomingCallAwait(appCtx, incomingNumber)
      } finally {
        try {
          if (wakeLock?.isHeld == true) wakeLock.release()
        } catch (_: Exception) {}
        try {
          pendingResult.finish()
        } catch (_: Exception) {}
      }
    }
  }
}
