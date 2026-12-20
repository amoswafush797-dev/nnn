package com.b5g.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.b5g.data.B5gRepository
import com.b5g.model.AuthState
import com.b5g.service.B5gReceiverService

class B5gBootReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    val action = intent.action ?: return
    val supported = action == Intent.ACTION_BOOT_COMPLETED ||
      action == "android.intent.action.QUICKBOOT_POWERON" ||
      action == Intent.ACTION_MY_PACKAGE_REPLACED ||
      action == Intent.ACTION_USER_PRESENT ||
      action == ACTION_KEEP_ALIVE
    if (!supported) return

    val appCtx = context.applicationContext
    B5gRepository.init(appCtx)
    if (B5gRepository.authState.value == AuthState.LOGGED_IN && B5gRepository.isReceiverRunning.value) {
      B5gReceiverService.startService(appCtx)
    }
  }

  companion object {
    const val ACTION_KEEP_ALIVE = "com.b5g.action.KEEP_ALIVE"
  }
}
