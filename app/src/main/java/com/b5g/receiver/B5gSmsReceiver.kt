package com.b5g.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import android.provider.Telephony
import com.b5g.data.B5gRepository
import com.b5g.engine.B5gEngine
import com.b5g.model.AuthState
import com.b5g.service.B5gReceiverService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class B5gSmsReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return
    val messages = Telephony.Sms.Intents.getMessagesFromIntent(intent)
    if (messages.isNullOrEmpty()) return

    val subId = intent.getIntExtra("subscription", -1).let {
      if (it == -1) intent.getIntExtra("android.telephony.extra.SUBSCRIPTION_INDEX", -1) else it
    }.let {
      if (it == -1) intent.getIntExtra("android.telephony.extra.SUBSCRIPTION_ID", -1) else it
    }

    val groupedBySender = LinkedHashMap<String, StringBuilder>()
    var latestTimestamp = System.currentTimeMillis()
    for (sms in messages) {
      val sender = sms.originatingAddress ?: sms.displayOriginatingAddress ?: "UNKNOWN"
      val body = sms.messageBody ?: ""
      if (sms.timestampMillis > 0L) latestTimestamp = sms.timestampMillis
      groupedBySender.getOrPut(sender) { StringBuilder() }.append(body)
    }

    val appCtx = context.applicationContext
    B5gRepository.init(appCtx)
    if (B5gRepository.authState.value == AuthState.LOGGED_IN && B5gRepository.isReceiverRunning.value) {
      B5gReceiverService.startService(appCtx)
    }

    val pendingResult = goAsync()
    val pm = appCtx.getSystemService(Context.POWER_SERVICE) as? PowerManager
    val wakeLock = try {
      pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "B5G::SmsWakeLock")?.apply {
        setReferenceCounted(false)
        acquire(25_000L)
      }
    } catch (_: Exception) {
      null
    }

    CoroutineScope(Dispatchers.IO).launch {
      try {
        for ((sender, bodyBuilder) in groupedBySender) {
          val fullBody = bodyBuilder.toString()
          if (fullBody.isNotBlank()) {
            val parts = splitConcatenatedReceipts(sender, fullBody)
            for (part in parts) {
              if (part.isNotBlank()) {
                B5gEngine.processIncomingDirectSmsAwait(
                  context = appCtx,
                  sender = sender,
                  body = part,
                  timestampMs = latestTimestamp,
                  subscriptionId = subId
                )
              }
            }
          }
        }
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

  companion object {
    private val MPESA_RECEIPT_START_REGEX = Regex("(?=(?:^|\\s)[A-Z0-9]{8,12}\\s+Confirmed\\.)")

    internal fun splitConcatenatedReceipts(sender: String, body: String): List<String> {
      val trimmed = body.trim()
      if (trimmed.isEmpty()) return emptyList()
      val looksLikePaymentSender = sender.contains("MPESA", ignoreCase = true) ||
        sender.contains("M-PESA", ignoreCase = true) ||
        trimmed.contains("Confirmed.", ignoreCase = true)
      if (!looksLikePaymentSender) return listOf(trimmed)
      val starts = MPESA_RECEIPT_START_REGEX.findAll(trimmed)
        .map { it.range.first }
        .toList()
      if (starts.size <= 1) return listOf(trimmed)
      val result = mutableListOf<String>()
      if (starts.first() > 0) {
        val prefix = trimmed.substring(0, starts.first()).trim()
        if (prefix.isNotEmpty() && !prefix.contains("balance", ignoreCase = true)) {
          result.add(prefix)
        }
      }
      for (i in starts.indices) {
        val start = starts[i]
        val end = if (i + 1 < starts.size) starts[i + 1] else trimmed.length
        val chunk = trimmed.substring(start, end).trim()
        if (chunk.isNotEmpty()) {
          result.add(chunk)
        }
      }
      return result.ifEmpty { listOf(trimmed) }
    }
  }
}
