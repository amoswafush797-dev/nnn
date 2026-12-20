package com.b5g.engine

import android.Manifest
import android.annotation.SuppressLint
import android.content.ContentProviderOperation
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.PowerManager
import android.os.Process
import android.provider.ContactsContract
import android.provider.Telephony
import android.telecom.TelecomManager
import android.telephony.SmsManager
import android.telephony.SubscriptionManager
import android.util.Log
import java.util.concurrent.atomic.AtomicBoolean
import androidx.core.content.ContextCompat
import com.b5g.data.B5gRepository
import com.b5g.model.AutoReplyRule
import com.b5g.model.AutoReplyTrigger
import com.b5g.model.ForwardedCommand
import com.b5g.model.HostConnectionState
import com.b5g.model.HostConnectionStatus
import com.b5g.model.OfferItem
import com.b5g.model.ReceiverTransaction
import com.b5g.model.SavedCustomer
import com.b5g.model.TransactionStatus
import com.b5g.network.HostMaskedQuery
import com.b5g.network.HostRegisterResult
import com.b5g.network.HotspotBridgeClient
import com.b5g.service.B5gUssdAccessibilityBridge
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

object B5gEngine {
  private const val TAG = "B5gEngine"
  private const val POLL_INTERVAL_MS = 100L
  private const val USSD_TIMEOUT_MS = 15_000L

  enum class UssdOutcome {
    SUCCESS,
    ALREADY_RECOMMENDED,
    FAILED
  }

  private data class ExecutionTask(
    val context: Context,
    val command: ForwardedCommand,
    val txId: String
  )

  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  private var pollingJob: Job? = null
  private var workerJob: Job? = null
  private val executionQueue = Channel<ExecutionTask>(Channel.UNLIMITED)

  private data class RecentTrigger(
    val phones: List<String>,
    val text: String,
    val isExplicitCallbackOrCall: Boolean,
    val sourceLabel: String,
    val timestampMs: Long
  )

  private val recentTriggers = ArrayDeque<RecentTrigger>()
  private val recentTriggerLock = Any()
  private val checkedHostMaskedAtMs = ConcurrentHashMap<String, Long>()

  @Volatile
  private var latestTriggerRecordedAtMs: Long = 0L

  @Volatile
  private var isRegisteredOnCurrentHost: Boolean = false

  @Volatile
  private var registeredHostKey: String = ""

  @Volatile
  private var commandsReceivedCount: Int = 0

  @Volatile
  private var lastAppContext: Context? = null

  private val offerSyncInFlight = AtomicBoolean(false)
  private val offerSyncDirty = AtomicBoolean(false)

  @Volatile
  internal var testSmsSender: ((destination: String, body: String) -> Boolean)? = null

  @Volatile
  private var lastCommissionInboxScanMs: Long = 0L

  private var smsCommissionObserver: ContentObserver? = null
  private val isScanningCommissionInbox = AtomicBoolean(false)
  private val pendingCommissionRescan = AtomicBoolean(false)
  private val seenNonCommissionSmsIds = ConcurrentHashMap.newKeySet<Long>()
  private val isScanningDirectInbox = AtomicBoolean(false)
  private val seenDirectInboxIds = ConcurrentHashMap.newKeySet<Long>()
  private val isExecutingUssd = AtomicBoolean(false)
  const val PENDING_SUBSCRIPTION_REASON = "Pending — active subscription required to run USSD"
  const val PENDING_LOW_AIRTIME_REASON = "Pending — airtime credit depleted. Top up or refresh balance to run"
  private val pendingQueueCount = java.util.concurrent.atomic.AtomicInteger(0)
  private val inFlightTxIds = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
  private val pendingQueueWakeLockRef = java.util.concurrent.atomic.AtomicReference<PowerManager.WakeLock?>(null)
  private val queueHandoffLock = Any()
  private val NON_DIGIT_PLUS_REGEX = Regex("[^0-9+]")
  private val VALID_KENYAN_017_REGEX = Regex("0[17][0-9]{8}")
  private val TRIGGER_KENYAN_PHONE_REGEX = Regex("(?:\\+?254|0)[\\s-]?[17](?:[\\s-]?\\d){8}|(?<!\\d)[17](?:[\\s-]?\\d){8}(?!\\d)")

  @Volatile
  internal var testUssdExecutor: (suspend (String) -> Pair<Boolean, String>)? = null

  @Volatile
  internal var testInteractiveUssdExecutor: (
    suspend (
      rootDialCode: String,
      inputs: List<String>,
      dismissAfterLast: Boolean,
      onPopupStep: (suspend (Int, String) -> Unit)?
    ) -> Pair<Boolean, String>
  )? = null

  private fun acquireQueueHandoffWakeLock(context: Context) {
    if (testUssdExecutor != null) return
    try {
      val appCtx = context.applicationContext ?: return
      val pm = appCtx.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
      synchronized(queueHandoffLock) {
        val existing = pendingQueueWakeLockRef.get()
        if (existing == null || !existing.isHeld) {
          val lock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "B5G::QueueHandoffLock").apply {
            setReferenceCounted(false)
            acquire(USSD_TIMEOUT_MS + 15_000L)
          }
          pendingQueueWakeLockRef.set(lock)
        } else {
          existing.acquire(USSD_TIMEOUT_MS + 15_000L)
        }
      }
    } catch (_: Exception) {}
  }

  private fun releaseQueueHandoffWakeLockIfIdle() {
    try {
      synchronized(queueHandoffLock) {
        if (!isExecutingUssd.get() && pendingQueueCount.get() <= 0) {
          val existing = pendingQueueWakeLockRef.getAndSet(null)
          if (existing?.isHeld == true) existing.release()
        }
      }
    } catch (_: Exception) {}
  }

  private val smsObserverThread: HandlerThread by lazy {
    HandlerThread("B5gSmsObserverThread", Process.THREAD_PRIORITY_BACKGROUND).apply { start() }
  }
  private val smsObserverHandler: Handler by lazy {
    Handler(smsObserverThread.looper)
  }

  data class CommissionScanSummary(
    val scannedMessages: Int = 0,
    val updatedTransactions: Int = 0,
    val totalCommissionAdded: Double = 0.0,
    val permissionMissing: Boolean = false
  )

  fun notifyLocalOfferChanged() {
    offerSyncDirty.set(true)
    val ctx = lastAppContext ?: return
    if (!isRegisteredOnCurrentHost || !B5gRepository.settings.value.processHostHotspot) return
    scope.launch {
      pushPendingOfferChanges(ctx)
    }
  }

  fun pushPendingOfferChanges(
    context: Context,
    hostIpOverride: String? = null,
    portOverride: Int? = null
  ): Boolean {
    if (!B5gRepository.hasPendingOfferChanges()) return true
    if (!offerSyncInFlight.compareAndSet(false, true)) {
      offerSyncDirty.set(true)
      return false
    }
    val appCtx = context.applicationContext
    lastAppContext = appCtx
    var allSucceeded = true
    try {
      do {
        offerSyncDirty.set(false)
        val snapshot = B5gRepository.getPendingOfferSyncSnapshot()
        if (snapshot.upserts.isEmpty() && snapshot.deletes.isEmpty()) break
        val settings = B5gRepository.settings.value
        val hostIp = (hostIpOverride ?: settings.hostIpAddress).trim()
        val port = portOverride ?: settings.hostPort
        if (hostIp.isBlank()) {
          allSucceeded = false
          break
        }
        val res = HotspotBridgeClient.syncOffersToHost(
          hostIp = hostIp,
          port = port,
          deviceId = B5gRepository.deviceId,
          upserts = snapshot.upserts,
          deletes = snapshot.deletes,
          context = appCtx
        )
        if (res.ok) {
          val sentUpsertMap = snapshot.upserts.associateBy { it.id }
          val ackedUpsertMap = if (res.appliedUpsertIds.isNotEmpty()) {
            sentUpsertMap.filterKeys { it in res.appliedUpsertIds }
          } else {
            sentUpsertMap
          }
          val sentDeleteSet = snapshot.deletes.toSet()
          val ackedDeleteSet = if (res.appliedDeleteIds.isNotEmpty()) {
            sentDeleteSet.filter { it in res.appliedDeleteIds }.toSet()
          } else {
            sentDeleteSet
          }
          B5gRepository.acknowledgeOfferSync(
            sentUpserts = ackedUpsertMap,
            sentDeleteIds = ackedDeleteSet,
            hostOffers = res.offers,
            hostVersion = res.offersVersion
          )
        } else {
          allSucceeded = false
          break
        }
      } while (offerSyncDirty.get() && B5gRepository.hasPendingOfferChanges())
    } finally {
      offerSyncInFlight.set(false)
    }
    return allSucceeded
  }

  fun start(context: Context) {
    val appCtx = context.applicationContext
    lastAppContext = appCtx
    B5gRepository.init(appCtx)
    ensureWorkerRunning()
    registerCommissionSmsObserver(appCtx)
    if (pollingJob?.isActive == true) return

    pollingJob = scope.launch {
      scanSafaricomCommissionInbox(appCtx)
      scanIncomingPaymentInbox(appCtx)
      while (isActive && B5gRepository.isReceiverRunning.value) {
        val nowMs = System.currentTimeMillis()
        val hasOpenConfirmationTargets = B5gRepository.transactions.value.any {
          it.status == TransactionStatus.AWAITING_COMMISSION ||
            it.status == TransactionStatus.PENDING ||
            ((it.status == TransactionStatus.FAILED || it.status == TransactionStatus.ERROR) &&
              nowMs - it.timestampMs <= 15 * 60_000L)
        }
        val commissionPollMs = if (hasOpenConfirmationTargets) 2_000L else 5_000L
        if (nowMs - lastCommissionInboxScanMs >= commissionPollMs) {
          lastCommissionInboxScanMs = nowMs
          scanSafaricomCommissionInbox(appCtx)
          scanIncomingPaymentInbox(appCtx)
        }
        val settings = B5gRepository.settings.value
        val gatewayIp = HotspotBridgeClient.detectHotspotGatewayIp(appCtx)
        val configuredIp = settings.hostIpAddress.ifBlank { gatewayIp }
        val port = settings.hostPort
        val hostKey = "$configuredIp:$port"
        var hadImmediateCommands = false

        if (settings.processHostHotspot) {
          if (!isRegisteredOnCurrentHost || registeredHostKey != hostKey) {
            val probeIps = HotspotBridgeClient.detectCandidateHostIps(
              context = appCtx,
              primaryHostIp = configuredIp,
              savedHostIp = gatewayIp
            ).take(3)
            var activeIp = configuredIp
            var reg = HostRegisterResult(ok = false, message = "Waiting for Host")
            B5gRepository.updateConnectionStatus(
              HostConnectionStatus(
                state = HostConnectionState.CONNECTING,
                hostIp = configuredIp,
                port = port,
                message = "Connecting to B5G-Connect Host ($configuredIp)...",
                syncedOffersCount = B5gRepository.syncedOffers.value.size,
                commandsReceivedCount = commandsReceivedCount
              )
            )
            for (candidateIp in probeIps) {
              val attempt = HotspotBridgeClient.registerWithHost(
                hostIp = candidateIp,
                port = port,
                deviceId = B5gRepository.deviceId,
                deviceName = settings.deviceDisplayName,
                b5gPortalEnabled = settings.b5gPortalEnabled,
                context = appCtx
              )
              reg = attempt
              if (attempt.ok) {
                activeIp = candidateIp
                break
              }
            }
            if (reg.ok) {
              if (activeIp != settings.hostIpAddress) {
                B5gRepository.updateSettings(settings.copy(hostIpAddress = activeIp))
              }
              isRegisteredOnCurrentHost = true
              registeredHostKey = "$activeIp:$port"
              val pushedOnRegister = if (B5gRepository.hasPendingOfferChanges()) {
                pushPendingOfferChanges(appCtx, activeIp, port)
              } else {
                false
              }
              if (!pushedOnRegister && (reg.offers.isNotEmpty() || reg.offersVersion > 0L)) {
                B5gRepository.updateSyncedOffers(reg.offers, reg.offersVersion)
              }
              if (reg.maskedQueries.isNotEmpty()) {
                processHostMaskedQueries(appCtx, activeIp, port, reg.maskedQueries)
              }
              B5gRepository.updateConnectionStatus(
                HostConnectionStatus(
                  state = HostConnectionState.CONNECTED,
                  hostIp = activeIp,
                  port = port,
                  message = "Connected to B5G-Connect Host (${reg.routing})",
                  lastPollTimeMs = System.currentTimeMillis(),
                  syncedOffersCount = B5gRepository.syncedOffers.value.size,
                  commandsReceivedCount = commandsReceivedCount
                )
              )
            } else {
              isRegisteredOnCurrentHost = false
              B5gRepository.updateConnectionStatus(
                HostConnectionStatus(
                  state = HostConnectionState.DISCONNECTED,
                  hostIp = configuredIp,
                  port = port,
                  message = "Waiting for Host at $configuredIp:$port (${reg.message})",
                  syncedOffersCount = B5gRepository.syncedOffers.value.size,
                  commandsReceivedCount = commandsReceivedCount
                )
              )
              delay(1_000L)
              continue
            }
          }

          val activeHostIp = B5gRepository.settings.value.hostIpAddress.ifBlank { configuredIp }
          if (B5gRepository.hasPendingOfferChanges()) {
            pushPendingOfferChanges(appCtx, activeHostIp, port)
          }
          val poll = HotspotBridgeClient.pollHost(
            hostIp = activeHostIp,
            port = port,
            deviceId = B5gRepository.deviceId,
            deviceName = settings.deviceDisplayName,
            offersVersion = B5gRepository.offersVersion,
            b5gPortalEnabled = settings.b5gPortalEnabled,
            context = appCtx
          )
          when {
            poll.removed -> {
              isRegisteredOnCurrentHost = false
              B5gRepository.updateConnectionStatus(
                HostConnectionStatus(
                  state = HostConnectionState.REMOVED_BY_HOST,
                  hostIp = activeHostIp,
                  port = port,
                  message = "Device removed by Host. Tap Connect Host to re-register.",
                  syncedOffersCount = B5gRepository.syncedOffers.value.size,
                  commandsReceivedCount = commandsReceivedCount
                )
              )
            }
            poll.ok -> {
              if (poll.offersUpdated && (poll.offers.isNotEmpty() || poll.offersVersion > 0L)) {
                B5gRepository.updateSyncedOffers(poll.offers, poll.offersVersion)
              }
              if (poll.commands.isNotEmpty()) {
                hadImmediateCommands = true
                for (cmd in poll.commands) {
                  val isPortalOrder = cmd.sender.contains("Portal", ignoreCase = true) ||
                    cmd.sender.contains("SiteLink", ignoreCase = true) ||
                    cmd.id.startsWith("portal_", ignoreCase = true) ||
                    cmd.id.startsWith("sitelink_", ignoreCase = true)
                  if (isPortalOrder && !settings.b5gPortalEnabled) {
                    continue
                  }
                  val orderSource = if (isPortalOrder) "B5G Portal" else "Host Hotspot"
                  onCommandArrived(appCtx, cmd, source = orderSource)
                }
              }
              if (poll.maskedQueries.isNotEmpty()) {
                processHostMaskedQueries(appCtx, activeHostIp, port, poll.maskedQueries)
              }
              B5gRepository.updateConnectionStatus(
                HostConnectionStatus(
                  state = HostConnectionState.CONNECTED,
                  hostIp = activeHostIp,
                  port = port,
                  message = if (settings.b5gPortalEnabled) "Connected • Hotspot & B5G Portal Live" else "Connected • Hotspot Live",
                  lastPollTimeMs = System.currentTimeMillis(),
                  syncedOffersCount = B5gRepository.syncedOffers.value.size,
                  commandsReceivedCount = commandsReceivedCount
                )
              )
            }
            else -> {
              isRegisteredOnCurrentHost = false
              B5gRepository.updateConnectionStatus(
                HostConnectionStatus(
                  state = HostConnectionState.ERROR,
                  hostIp = activeHostIp,
                  port = port,
                  message = "Host connection lost (${poll.error}). Retrying...",
                  syncedOffersCount = B5gRepository.syncedOffers.value.size,
                  commandsReceivedCount = commandsReceivedCount
                )
              )
            }
          }
        } else {
          if (isRegisteredOnCurrentHost || B5gRepository.connectionStatus.value.state != HostConnectionState.DISCONNECTED) {
            val prevHost = registeredHostKey
            isRegisteredOnCurrentHost = false
            registeredHostKey = ""
            if (prevHost.contains(":")) {
              val prevIp = prevHost.substringBeforeLast(":")
              val prevPort = prevHost.substringAfterLast(":").toIntOrNull() ?: port
              scope.launch(Dispatchers.IO) {
                HotspotBridgeClient.notifyDisconnect(prevIp, prevPort, B5gRepository.deviceId, appCtx)
              }
            }
            B5gRepository.updateConnectionStatus(
              HostConnectionStatus(
                state = HostConnectionState.DISCONNECTED,
                hostIp = configuredIp,
                port = port,
                message = "Host Hotspot disabled in Settings",
                syncedOffersCount = B5gRepository.syncedOffers.value.size,
                commandsReceivedCount = commandsReceivedCount
              )
            )
          }
        }
        if (!hadImmediateCommands) {
          val nextDelayMs = if (!settings.processHostHotspot || !isRegisteredOnCurrentHost) 1_500L else POLL_INTERVAL_MS
          delay(nextDelayMs)
        }
      }
    }
  }

  fun stop() {
    val wasRegistered = isRegisteredOnCurrentHost
    val prevHost = registeredHostKey
    val ctx = lastAppContext
    pollingJob?.cancel()
    pollingJob = null
    isRegisteredOnCurrentHost = false
    registeredHostKey = ""
    lastCommissionInboxScanMs = 0L
    if (wasRegistered && prevHost.contains(":")) {
      val prevIp = prevHost.substringBeforeLast(":")
      val prevPort = prevHost.substringAfterLast(":").toIntOrNull() ?: 8080
      scope.launch(Dispatchers.IO) {
        HotspotBridgeClient.notifyDisconnect(prevIp, prevPort, B5gRepository.deviceId, ctx)
      }
    }
  }

  suspend fun connectWithQrCredentials(
    context: Context,
    creds: com.b5g.network.WifiQrCredentials,
    defaultPort: Int = 8080
  ): HostRegisterResult {
    val appCtx = context.applicationContext
    B5gRepository.init(appCtx)
    val port = creds.port ?: defaultPort
    val currentSettings = B5gRepository.settings.value
    if (creds.ssid.isNotBlank()) {
      B5gRepository.updateSettings(
        currentSettings.copy(
          hostWifiSsid = creds.ssid,
          hostWifiPass = creds.password,
          hostPort = port
        )
      )
    }

    // 1. Try connecting directly over the current Wi-Fi/Hotspot first
    val directResult = connectNow(
      context = appCtx,
      hostIp = creds.hostIp.orEmpty(),
      port = port,
      candidateIps = creds.candidateIps
    )
    if (directResult.ok) return directResult

    // 2. If unreachable and QR provides a real Wi-Fi SSID, try WifiNetworkSpecifier (Android 10+)
    val isLegacyDummySsid = creds.ssid.equals("B5G-Connect_Hotspot_5G", ignoreCase = true)
    if (creds.ssid.isNotBlank() && !isLegacyDummySsid) {
      B5gRepository.updateConnectionStatus(
        HostConnectionStatus(
          state = HostConnectionState.CONNECTING,
          hostIp = creds.hostIp ?: currentSettings.hostIpAddress,
          port = port,
          message = "Joining Wi-Fi ${creds.ssid}...",
          syncedOffersCount = B5gRepository.syncedOffers.value.size,
          commandsReceivedCount = commandsReceivedCount
        )
      )
      val wifiNet = HotspotBridgeClient.connectToWifiIfNeededAndBind(
        context = appCtx,
        ssid = creds.ssid,
        password = creds.password
      )
      if (wifiNet != null) {
        delay(500L)
        return connectNow(
          context = appCtx,
          hostIp = creds.hostIp.orEmpty(),
          port = port,
          candidateIps = creds.candidateIps
        )
      }
    }

    return directResult
  }

  fun connectNow(
    context: Context,
    hostIp: String,
    port: Int = 8080,
    candidateIps: List<String> = emptyList()
  ): HostRegisterResult {
    val appCtx = context.applicationContext
    B5gRepository.init(appCtx)
    val savedSettings = B5gRepository.settings.value
    val candidates = HotspotBridgeClient.detectCandidateHostIps(
      context = appCtx,
      primaryHostIp = hostIp,
      extraIps = candidateIps,
      savedHostIp = savedSettings.hostIpAddress
    )
    val displayTarget = hostIp.trim().ifBlank { candidates.firstOrNull() ?: "192.168.43.1" }
    isRegisteredOnCurrentHost = false
    registeredHostKey = ""

    var winningIp = displayTarget
    var lastReg = HostRegisterResult(ok = false, message = "Host unreachable")
    for (candidate in candidates) {
      val reg = HotspotBridgeClient.registerWithHost(
        hostIp = candidate,
        port = port,
        deviceId = B5gRepository.deviceId,
        deviceName = savedSettings.deviceDisplayName,
        b5gPortalEnabled = savedSettings.b5gPortalEnabled,
        context = appCtx
      )
      if (reg.ok) {
        winningIp = candidate
        lastReg = reg
        break
      }
      // Keep the most informative error (prefer actual QR/target IP message)
      if (candidate == displayTarget || lastReg.message == "Host unreachable") {
        lastReg = reg
      }
    }

    if (lastReg.ok) {
      val updated = B5gRepository.settings.value.copy(hostIpAddress = winningIp, hostPort = port)
      B5gRepository.updateSettings(updated)
      isRegisteredOnCurrentHost = true
      registeredHostKey = "$winningIp:$port"
      lastAppContext = appCtx
      val pushedOnConnect = if (B5gRepository.hasPendingOfferChanges()) {
        pushPendingOfferChanges(appCtx, winningIp, port)
      } else {
        false
      }
      if (!pushedOnConnect && (lastReg.offers.isNotEmpty() || lastReg.offersVersion > 0L)) {
        B5gRepository.updateSyncedOffers(lastReg.offers, lastReg.offersVersion)
      }
      if (lastReg.maskedQueries.isNotEmpty()) {
        processHostMaskedQueries(appCtx, winningIp, port, lastReg.maskedQueries)
      }
      B5gRepository.updateConnectionStatus(
        HostConnectionStatus(
          state = HostConnectionState.CONNECTED,
          hostIp = winningIp,
          port = port,
          message = "Connected to Host (${lastReg.routing})",
          lastPollTimeMs = System.currentTimeMillis(),
          syncedOffersCount = B5gRepository.syncedOffers.value.size,
          commandsReceivedCount = commandsReceivedCount
        )
      )
      if (B5gRepository.isReceiverRunning.value) {
        start(appCtx)
      }
    } else {
      B5gRepository.updateConnectionStatus(
        HostConnectionStatus(
          state = HostConnectionState.ERROR,
          hostIp = displayTarget,
          port = port,
          message = "Could not connect to $displayTarget:$port (${lastReg.message})",
          syncedOffersCount = B5gRepository.syncedOffers.value.size,
          commandsReceivedCount = commandsReceivedCount
        )
      )
    }
    return lastReg
  }

  fun processIncomingDirectSms(
    context: Context,
    sender: String,
    body: String,
    timestampMs: Long,
    subscriptionId: Int
  ) {
    val appCtx = context.applicationContext
    B5gRepository.init(appCtx)
    scope.launch {
      processIncomingDirectSmsAwait(appCtx, sender, body, timestampMs, subscriptionId)
    }
  }

  fun processIncomingDirectSmsAwait(
    context: Context,
    sender: String,
    body: String,
    timestampMs: Long,
    subscriptionId: Int
  ) {
    val appCtx = context.applicationContext
    B5gRepository.init(appCtx)
    val installTs = B5gRepository.installTimestampMs
    if (timestampMs > 0L && installTs > 0L && timestampMs < installTs) return
    val settings = B5gRepository.settings.value
    maybeUpdateAirtimeBalanceFromSms(sender, body)
    val commissionSms = B5gRepository.parseSafaricomCommissionSms(sender, body)
    if (commissionSms != null) {
      val smsTs = if (timestampMs > 0L) timestampMs else System.currentTimeMillis()
      applySafaricomCommissionSms(
        parsed = commissionSms,
        smsTimestampMs = smsTs,
        smsKey = null,
        allowStandaloneRecord = false
      )
      return
    }
    val parsed = B5gRepository.parseMpesaPayment(sender, body)
    if (parsed == null) {
      if (settings.autoMatchMaskedViaCallsAndSms) {
        val candidatePhones = extractKenyanPhonesFromTrigger(sender, body)
        if (candidatePhones.isNotEmpty()) {
          val isExplicit = isPleaseCallMeOrReverseCallText(body) || isKenyanPhoneAddress(sender)
          val sourceLabel = when {
            body.contains("reverse", ignoreCase = true) -> "Reverse Call SMS"
            isPleaseCallMeOrReverseCallText(body) -> "Please Call Me"
            else -> "SMS"
          }
          handleIncomingMaskTrigger(
            context = appCtx,
            candidatePhones = candidatePhones,
            triggerText = body,
            isExplicitCallOrCallback = isExplicit,
            sourceLabel = sourceLabel,
            timestampMs = if (timestampMs > 0L) timestampMs else System.currentTimeMillis()
          )
        }
      }
      return
    }
    if (!isPaymentReceiveSimAllowed(appCtx, subscriptionId)) return
    val isCustomAuthorizedSender = settings.authorizedSenders.any {
      !it.equals("MPESA", ignoreCase = true) &&
        !it.equals("M-PESA", ignoreCase = true) &&
        it.equals(sender.trim(), ignoreCase = true)
    }
    val allowed = when {
      isCustomAuthorizedSender -> true
      parsed.isPaybill -> settings.processPaybill
      parsed.isTill -> settings.processTill
      else -> settings.processMpesa
    }
    if (!allowed) return

    val cmd = ForwardedCommand(
      id = "sms_${parsed.txCode.ifBlank { System.nanoTime().toString() }}",
      txCode = parsed.txCode,
      offerName = "",
      ussdCommand = "",
      customerPhone = parsed.phone,
      amount = parsed.amount,
      sender = parsed.senderName,
      timestampMs = if (timestampMs > 0L) timestampMs else System.currentTimeMillis(),
      fullMessage = body
    )
    onCommandArrived(appCtx, cmd, source = "Direct SMS")
  }

  fun ensureCommissionObserverRegistered(context: Context) {
    registerCommissionSmsObserver(context.applicationContext)
  }

  private fun registerCommissionSmsObserver(context: Context) {
    if (smsCommissionObserver != null) return
    if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_SMS) != PackageManager.PERMISSION_GRANTED) {
      return
    }
    val appCtx = context.applicationContext
    val observer = object : ContentObserver(smsObserverHandler) {
      override fun onChange(selfChange: Boolean) {
        super.onChange(selfChange)
        // Scan Safaricom confirmations immediately in parallel without waiting for direct payment scan.
        scope.launch {
          scanSafaricomCommissionInbox(appCtx)
        }
        if (B5gRepository.isReceiverRunning.value) {
          scope.launch {
            scanIncomingPaymentInbox(appCtx)
          }
        }
      }
    }
    try {
      appCtx.contentResolver.registerContentObserver(Telephony.Sms.CONTENT_URI, true, observer)
      smsCommissionObserver = observer
    } catch (_: Exception) {}
  }

  fun scanIncomingPaymentInbox(context: Context) {
    val appCtx = context.applicationContext
    B5gRepository.init(appCtx)
    if (!B5gRepository.isReceiverRunning.value) return
    if (ContextCompat.checkSelfPermission(appCtx, Manifest.permission.READ_SMS) != PackageManager.PERMISSION_GRANTED) {
      return
    }
    if (!isScanningDirectInbox.compareAndSet(false, true)) return
    try {
      val installTs = B5gRepository.installTimestampMs.takeIf { it > 0L } ?: return
      val cursor = try {
        appCtx.contentResolver.query(
          Telephony.Sms.Inbox.CONTENT_URI,
          arrayOf(
            Telephony.Sms._ID,
            Telephony.Sms.ADDRESS,
            Telephony.Sms.BODY,
            Telephony.Sms.DATE,
            Telephony.Sms.SUBSCRIPTION_ID
          ),
          "${Telephony.Sms.DATE} >= ?",
          arrayOf(installTs.toString()),
          "${Telephony.Sms.DATE} ASC, ${Telephony.Sms._ID} ASC"
        )
      } catch (_: Exception) {
        try {
          appCtx.contentResolver.query(
            Telephony.Sms.Inbox.CONTENT_URI,
            arrayOf(
              Telephony.Sms._ID,
              Telephony.Sms.ADDRESS,
              Telephony.Sms.BODY,
              Telephony.Sms.DATE
            ),
            "${Telephony.Sms.DATE} >= ?",
            arrayOf(installTs.toString()),
            "${Telephony.Sms.DATE} ASC, ${Telephony.Sms._ID} ASC"
          )
        } catch (_: Exception) {
          null
        }
      }
      cursor?.use { c ->
        val idCol = c.getColumnIndex(Telephony.Sms._ID)
        val addrCol = c.getColumnIndex(Telephony.Sms.ADDRESS)
        val bodyCol = c.getColumnIndex(Telephony.Sms.BODY)
        val dateCol = c.getColumnIndex(Telephony.Sms.DATE)
        val subCol = c.getColumnIndex(Telephony.Sms.SUBSCRIPTION_ID)
        while (c.moveToNext()) {
          val smsId = if (idCol >= 0) c.getLong(idCol) else continue
          if (!seenDirectInboxIds.add(smsId)) continue
          val dateMs = if (dateCol >= 0) c.getLong(dateCol) else System.currentTimeMillis()
          if (dateMs < installTs) continue
          val sender = if (addrCol >= 0) c.getString(addrCol).orEmpty() else ""
          val body = if (bodyCol >= 0) c.getString(bodyCol).orEmpty() else ""
          if (body.isBlank()) continue
          val subId = if (subCol >= 0) c.getInt(subCol) else -1
          processIncomingDirectSmsAwait(appCtx, sender, body, dateMs, subId)
        }
      }
    } catch (_: Exception) {
    } finally {
      isScanningDirectInbox.set(false)
    }
  }

  fun scanSafaricomCommissionInbox(
    context: Context,
    maxDays: Int = 7
  ): CommissionScanSummary {
    val appCtx = context.applicationContext
    B5gRepository.init(appCtx)
    if (ContextCompat.checkSelfPermission(appCtx, Manifest.permission.READ_SMS) != PackageManager.PERMISSION_GRANTED) {
      return CommissionScanSummary(permissionMissing = true)
    }
    registerCommissionSmsObserver(appCtx)
    if (!isScanningCommissionInbox.compareAndSet(false, true)) {
      pendingCommissionRescan.set(true)
      return CommissionScanSummary()
    }
    return try {
      var scanned = 0
      var updated = 0
      var addedCommission = 0.0
      val projection = arrayOf(
        Telephony.Sms._ID,
        Telephony.Sms.ADDRESS,
        Telephony.Sms.BODY,
        Telephony.Sms.DATE
      )
      do {
        pendingCommissionRescan.set(false)
        val now = System.currentTimeMillis()
        val startOfWeek = Calendar.getInstance().apply {
          timeInMillis = now
          set(Calendar.DAY_OF_WEEK, Calendar.SUNDAY)
          set(Calendar.HOUR_OF_DAY, 0)
          set(Calendar.MINUTE, 0)
          set(Calendar.SECOND, 0)
          set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val installTs = B5gRepository.installTimestampMs
        val defaultWindowSince = minOf(startOfWeek, now - maxDays * 86_400_000L)
        val sinceMs = if (installTs > 0L) maxOf(defaultWindowSince, installTs) else defaultWindowSince

        val cursor = try {
          appCtx.contentResolver.query(
            Telephony.Sms.Inbox.CONTENT_URI,
            projection,
            "${Telephony.Sms.DATE} >= ?",
            arrayOf(sinceMs.toString()),
            "${Telephony.Sms.DATE} DESC, ${Telephony.Sms._ID} DESC"
          )
        } catch (_: Exception) {
          null
        } ?: try {
          appCtx.contentResolver.query(
            Telephony.Sms.Inbox.CONTENT_URI,
            projection,
            null,
            null,
            "${Telephony.Sms.DATE} DESC"
          )
        } catch (_: Exception) {
          null
        }

        cursor?.use { c ->
          val idCol = c.getColumnIndex(Telephony.Sms._ID)
          val addrCol = c.getColumnIndex(Telephony.Sms.ADDRESS)
          val bodyCol = c.getColumnIndex(Telephony.Sms.BODY)
          val dateCol = c.getColumnIndex(Telephony.Sms.DATE)
          while (c.moveToNext()) {
            val smsId = if (idCol >= 0) c.getLong(idCol) else 0L
            if (smsId > 0L && seenNonCommissionSmsIds.contains(smsId)) continue
            val inboxKey = if (smsId > 0L) "inbox_$smsId" else null
            if (inboxKey != null && B5gRepository.isCommissionSmsClaimed(inboxKey)) continue

            val rawDateMs = if (dateCol >= 0) c.getLong(dateCol) else now
            val dateMs = if (rawDateMs in 1_000_000_000L..9_999_999_999L) rawDateMs * 1000L else rawDateMs
            if (dateMs < sinceMs) continue
            if (installTs > 0L && dateMs < installTs) continue
            val sender = if (addrCol >= 0) c.getString(addrCol).orEmpty() else ""
            val body = if (bodyCol >= 0) c.getString(bodyCol).orEmpty() else ""
            if (body.isBlank()) continue
            scanned++

            val parsed = B5gRepository.parseSafaricomCommissionSms(sender, body)
            if (parsed == null) {
              if (smsId > 0L) {
                if (seenNonCommissionSmsIds.size > 10_000) seenNonCommissionSmsIds.clear()
                seenNonCommissionSmsIds.add(smsId)
              }
              continue
            }
            val tx = applySafaricomCommissionSms(
              parsed = parsed,
              smsTimestampMs = dateMs,
              smsKey = inboxKey,
              allowStandaloneRecord = false
            )
            if (tx != null) {
              updated++
              if (parsed.commissionAmount > 0.0) {
                addedCommission += parsed.commissionAmount
              }
            }
          }
        }
      } while (pendingCommissionRescan.getAndSet(false))

      CommissionScanSummary(
        scannedMessages = scanned,
        updatedTransactions = updated,
        totalCommissionAdded = addedCommission,
        permissionMissing = false
      )
    } catch (e: Exception) {
      Log.e(TAG, "Error scanning Safaricom commission SMS inbox", e)
      CommissionScanSummary()
    } finally {
      pendingCommissionRescan.set(false)
      isScanningCommissionInbox.set(false)
    }
  }

  private fun extractBroadCarrierPrefixMask(maskedPhone: String): String? {
    val cleaned = maskedPhone
      .replace('x', '*')
      .replace('X', '*')
      .replace("+", "")
      .replace(" ", "")
      .replace("-", "")
      .trim()
    if (!cleaned.contains("*")) return null
    val prefix = cleaned.substringBefore("*").filter { it.isDigit() }
    val suffix = cleaned.substringAfterLast("*").filter { it.isDigit() }
    if (suffix.isNotEmpty() || prefix.length >= 4) return null
    return when {
      prefix.startsWith("2547") || prefix.startsWith("07") || prefix == "7" -> "07"
      prefix.startsWith("2541") || prefix.startsWith("01") || prefix == "1" -> "01"
      else -> null
    }
  }

  private fun commissionPhoneMatches(txPhone: String, smsPhone: String): Boolean {
    if (smsPhone.isBlank() || txPhone.isBlank()) return false
    if (smsPhone.contains("*")) {
      return matchMaskedPattern(smsPhone, txPhone)
    }
    if (txPhone.contains("*")) {
      return matchMaskedPattern(txPhone, smsPhone)
    }
    val normTx = B5gRepository.normalizeKenyanPhone(txPhone)
    val normSms = B5gRepository.normalizeKenyanPhone(smsPhone)
    return normTx.isNotBlank() && normTx == normSms
  }

  private fun commissionMatchesAnyPhone(txPhone: String, candidatePhones: List<String>): Boolean {
    return candidatePhones.any { candidate -> commissionPhoneMatches(txPhone, candidate) }
  }

  @Synchronized
  fun applySafaricomCommissionSms(
    parsed: B5gRepository.ParsedCommission,
    smsTimestampMs: Long = System.currentTimeMillis(),
    smsKey: String? = null,
    allowStandaloneRecord: Boolean = false
  ): ReceiverTransaction? {
    if (smsKey != null && B5gRepository.isCommissionSmsClaimed(smsKey)) return null
    val bodyDedupKey = "cbody_${smsTimestampMs / 1000L}_${parsed.rawMessage.lowercase(Locale.ROOT).hashCode()}"
    if (B5gRepository.isCommissionSmsClaimed(bodyDedupKey)) {
      if (smsKey != null) B5gRepository.tryClaimCommissionSmsKey(smsKey)
      return null
    }

    val all = B5gRepository.transactions.value
    val maxFutureSkewMs = 10 * 60_000L
    val phones = parsed.candidatePhones
      .ifEmpty { listOfNotNull(parsed.customerPhone.takeIf { it.isNotBlank() }) }

    val broadCarrierPrefixes = phones.mapNotNull { extractBroadCarrierPrefixMask(it) }.distinct()

    val target = if (phones.isNotEmpty()) {
      all.filter {
        it.status == TransactionStatus.AWAITING_COMMISSION &&
          commissionMatchesAnyPhone(it.customerPhone, phones) &&
          it.timestampMs <= smsTimestampMs + maxFutureSkewMs
      }.minByOrNull { abs(smsTimestampMs - it.timestampMs) }
        ?: all.filter {
          it.status == TransactionStatus.SUCCESSFUL &&
            it.commissionEarned <= 0.0 &&
            commissionMatchesAnyPhone(it.customerPhone, phones) &&
            it.timestampMs <= smsTimestampMs + maxFutureSkewMs
        }.minByOrNull { abs(smsTimestampMs - it.timestampMs) }
        ?: all.filter {
          it.status == TransactionStatus.PENDING &&
            commissionMatchesAnyPhone(it.customerPhone, phones) &&
            it.timestampMs <= smsTimestampMs + maxFutureSkewMs
        }.minByOrNull { abs(smsTimestampMs - it.timestampMs) }
        ?: all.filter {
          (it.status == TransactionStatus.FAILED || it.status == TransactionStatus.ERROR) &&
            !it.ussdResponse.contains("blacklisted", ignoreCase = true) &&
            !it.ussdResponse.contains("no active offer", ignoreCase = true) &&
            commissionMatchesAnyPhone(it.customerPhone, phones) &&
            it.timestampMs <= smsTimestampMs + maxFutureSkewMs &&
            smsTimestampMs - it.timestampMs <= 12 * 3_600_000L
        }.minByOrNull { abs(smsTimestampMs - it.timestampMs) }
        ?: if (broadCarrierPrefixes.isNotEmpty()) {
          all.filter { tx ->
            val norm = B5gRepository.normalizeKenyanPhone(tx.customerPhone)
            tx.status == TransactionStatus.AWAITING_COMMISSION &&
              broadCarrierPrefixes.any { norm.startsWith(it) } &&
              tx.timestampMs <= smsTimestampMs + maxFutureSkewMs &&
              smsTimestampMs - tx.timestampMs <= 30 * 60_000L
          }.minByOrNull { abs(smsTimestampMs - it.timestampMs) }
            ?: all.filter { tx ->
              val norm = B5gRepository.normalizeKenyanPhone(tx.customerPhone)
              tx.status == TransactionStatus.PENDING &&
                broadCarrierPrefixes.any { norm.startsWith(it) } &&
                tx.timestampMs <= smsTimestampMs + maxFutureSkewMs &&
                smsTimestampMs - tx.timestampMs <= 15 * 60_000L
            }.takeIf { it.size == 1 }?.firstOrNull()
            ?: all.filter { tx ->
              val norm = B5gRepository.normalizeKenyanPhone(tx.customerPhone)
              (tx.status == TransactionStatus.FAILED || tx.status == TransactionStatus.ERROR) &&
                !tx.ussdResponse.contains("blacklisted", ignoreCase = true) &&
                !tx.ussdResponse.contains("no active offer", ignoreCase = true) &&
                broadCarrierPrefixes.any { norm.startsWith(it) } &&
                tx.timestampMs <= smsTimestampMs + maxFutureSkewMs &&
                smsTimestampMs - tx.timestampMs <= 15 * 60_000L
            }.takeIf { it.size == 1 }?.firstOrNull()
        } else {
          null
        }
    } else {
      null
    } ?: if (parsed.commissionAmount > 0.0) {
      all.filter {
        it.status == TransactionStatus.AWAITING_COMMISSION &&
          it.timestampMs <= smsTimestampMs + maxFutureSkewMs &&
          smsTimestampMs - it.timestampMs <= 24 * 3_600_000L
      }.minByOrNull { abs(smsTimestampMs - it.timestampMs) }
        ?: if (phones.isEmpty()) {
          val dayStart = B5gRepository.startOfDayMs(smsTimestampMs)
          all.filter {
            it.status == TransactionStatus.SUCCESSFUL &&
              it.commissionEarned <= 0.0 &&
              it.timestampMs >= dayStart &&
              it.timestampMs <= smsTimestampMs + maxFutureSkewMs
          }.minByOrNull { abs(smsTimestampMs - it.timestampMs) }
        } else {
          null
        }
    } else {
      null
    }

    if (target != null) {
      if (smsKey != null) B5gRepository.tryClaimCommissionSmsKey(smsKey)
      B5gRepository.tryClaimCommissionSmsKey(bodyDedupKey)

      val wasNotPreviouslySucceeded = target.status == TransactionStatus.FAILED ||
        target.status == TransactionStatus.ERROR ||
        target.status == TransactionStatus.PENDING
      if (wasNotPreviouslySucceeded) {
        B5gRepository.deductAirtimeOnSuccess(target.amount)
        B5gRepository.recordCustomer(target.customerPhone, target.customerName, target.offerName)
      }

      val updatedCommission = if (parsed.commissionAmount > 0.0) parsed.commissionAmount else target.commissionEarned
      val isExactSafaricom = B5gRepository.isExactSafaricomSenderId(parsed.sender)
      val suffix = if (parsed.commissionAmount > 0.0) {
        "Commission Ksh ${parsed.commissionAmount} received"
      } else {
        "Safaricom confirmation SMS received"
      }
      B5gRepository.updateTransaction(
        id = target.id,
        status = TransactionStatus.SUCCESSFUL,
        commissionEarned = updatedCommission,
        ussdResponse = "${target.ussdResponse.ifBlank { "USSD fulfilled" }} • $suffix",
        safaricomConfirmationMessage = if (isExactSafaricom) parsed.rawMessage else null
      )
      return B5gRepository.transactions.value.firstOrNull { it.id == target.id }
    }

    if (allowStandaloneRecord && parsed.commissionAmount > 0.0) {
      val alreadyCredited = all.any { existing ->
        existing.rawMessage == parsed.rawMessage ||
          (parsed.customerPhone.isNotBlank() &&
            commissionPhoneMatches(existing.customerPhone, parsed.customerPhone) &&
            abs(existing.timestampMs - smsTimestampMs) <= 5 * 60_000L &&
            existing.commissionEarned > 0.0)
      }
      if (smsKey != null) B5gRepository.tryClaimCommissionSmsKey(smsKey)
      B5gRepository.tryClaimCommissionSmsKey(bodyDedupKey)
      if (alreadyCredited) return null

      val txId = "comm_${smsTimestampMs}_${parsed.rawMessage.hashCode()}"
      val created = ReceiverTransaction(
        id = txId,
        customerName = parsed.customerPhone.ifBlank { "Safaricom Commission" },
        customerPhone = parsed.customerPhone,
        txCode = "",
        offerName = "Safaricom Commission",
        ussdCommand = "",
        amount = 0.0,
        status = TransactionStatus.SUCCESSFUL,
        source = "Safaricom SMS",
        rawMessage = parsed.rawMessage,
        ussdResponse = "Commission Ksh ${parsed.commissionAmount} fetched from Safaricom SMS",
        safaricomConfirmationMessage = if (B5gRepository.isExactSafaricomSenderId(parsed.sender)) parsed.rawMessage else "",
        commissionEarned = parsed.commissionAmount,
        timestampMs = smsTimestampMs
      )
      B5gRepository.addTransaction(created)
      return created
    }

    return null
  }

  @SuppressLint("MissingPermission")
  private fun isPaymentReceiveSimAllowed(context: Context, subscriptionId: Int): Boolean {
    if (subscriptionId <= 0) return true
    val selected = B5gRepository.settings.value.paymentReceiveSims
    if (selected.isEmpty()) return false
    if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) {
      return true
    }
    return try {
      val sm = context.getSystemService(Context.TELEPHONY_SUBSCRIPTION_SERVICE) as? SubscriptionManager ?: return true
      val info = sm.activeSubscriptionInfoList?.find { it.subscriptionId == subscriptionId } ?: return true
      val slotNum = info.simSlotIndex + 1
      val carrier = info.carrierName?.toString()?.trim().orEmpty()
      selected.any { label ->
        label.contains("SIM $slotNum", ignoreCase = true) ||
          label.contains("Slot $slotNum", ignoreCase = true) ||
          (carrier.isNotBlank() && label.contains(carrier, ignoreCase = true))
      }
    } catch (_: Exception) {
      true
    }
  }

  fun isPendingForSubscription(tx: ReceiverTransaction): Boolean {
    return tx.status == TransactionStatus.PENDING &&
      tx.ussdResponse.contains("subscription", ignoreCase = true)
  }

  fun isPendingForLowAirtime(tx: ReceiverTransaction): Boolean {
    return tx.status == TransactionStatus.PENDING &&
      (tx.ussdResponse.contains("airtime", ignoreCase = true) ||
        tx.ussdResponse.contains("credit depleted", ignoreCase = true) ||
        tx.ussdResponse.contains("insufficient", ignoreCase = true))
  }

  fun isInsufficientAirtimeResponse(response: String): Boolean {
    val lower = response.lowercase(Locale.ROOT)
    return lower.contains("insufficient") ||
      lower.contains("not enough credit") ||
      lower.contains("not enough airtime") ||
      lower.contains("low balance") ||
      lower.contains("balance is low") ||
      lower.contains("do not have enough airtime") ||
      lower.contains("account balance is too low")
  }

  fun pendingBlockedReason(requiredAmount: Double): String? {
    if (!B5gRepository.hasActiveSubscription()) return PENDING_SUBSCRIPTION_REASON
    if (B5gRepository.isCreditDepletedFor(requiredAmount)) return PENDING_LOW_AIRTIME_REASON
    return null
  }

  private fun enqueueExecutionTask(context: Context, cmd: ForwardedCommand, txId: String): Boolean {
    if (!inFlightTxIds.add(txId)) return false
    val appCtx = context.applicationContext
    ensureWorkerRunning()
    acquireQueueHandoffWakeLock(appCtx)
    pendingQueueCount.incrementAndGet()
    val sent = executionQueue.trySend(ExecutionTask(appCtx, cmd, txId)).isSuccess
    if (!sent) {
      pendingQueueCount.decrementAndGet()
      inFlightTxIds.remove(txId)
    }
    return sent
  }

  fun processPendingSubscriptionTransactions(context: Context): Int =
    processPendingEligibleTransactions(context)

  fun processPendingCreditTransactions(context: Context): Int =
    processPendingEligibleTransactions(context)

  fun processPendingEligibleTransactions(context: Context): Int {
    if (!B5gRepository.hasActiveSubscription()) return 0
    val appCtx = context.applicationContext
    lastAppContext = appCtx
    val waiting = B5gRepository.transactions.value
      .filter { tx ->
        (isPendingForSubscription(tx) || isPendingForLowAirtime(tx)) &&
          tx.ussdCommand.isNotBlank() &&
          tx.customerPhone.isNotBlank() &&
          tx.id !in inFlightTxIds
      }
      .sortedBy { it.timestampMs }
    if (waiting.isEmpty()) return 0

    val balanceKnown = B5gRepository.airtimeBalanceKnown.value
    var remainingCredit = B5gRepository.airtimeBalance.value
    var queued = 0
    waiting.forEach { tx ->
      val needed = tx.amount.coerceAtLeast(0.0)
      if (balanceKnown && (remainingCredit <= 0.0 || (needed > 0.0 && remainingCredit < needed))) {
        if (!isPendingForLowAirtime(tx)) {
          B5gRepository.updateTransaction(
            id = tx.id,
            status = TransactionStatus.PENDING,
            ussdResponse = PENDING_LOW_AIRTIME_REASON
          )
        }
        return@forEach
      }
      if (balanceKnown && needed > 0.0) {
        remainingCredit = (remainingCredit - needed).coerceAtLeast(0.0)
      }
      val cmdSeed = ForwardedCommand(
        id = tx.id,
        txCode = tx.txCode,
        offerName = tx.offerName,
        ussdCommand = tx.ussdCommand,
        customerPhone = tx.customerPhone,
        amount = tx.amount,
        sender = tx.customerName,
        timestampMs = tx.timestampMs,
        offerCategory = tx.offerCategory,
        fullMessage = tx.rawMessage
      )
      val matchedOffer = findMatchingActiveOffer(cmdSeed)
      val cmd = cmdSeed.copy(
        offerId = matchedOffer?.id,
        offerCategory = matchedOffer?.category ?: tx.offerCategory,
        isAdvanced = matchedOffer?.isAdvanced ?: false
      )
      B5gRepository.updateTransaction(
        id = tx.id,
        status = TransactionStatus.PENDING,
        ussdResponse = "Running pending USSD..."
      )
      if (enqueueExecutionTask(appCtx, cmd, tx.id)) {
        queued++
      }
    }
    return queued
  }

  fun retryTransaction(context: Context, tx: ReceiverTransaction) {
    val appCtx = context.applicationContext
    val blockedReason = pendingBlockedReason(tx.amount)
    if (blockedReason != null) {
      B5gRepository.updateTransaction(
        id = tx.id,
        status = TransactionStatus.PENDING,
        ussdResponse = blockedReason
      )
      return
    }
    val cmd = ForwardedCommand(
      id = tx.id,
      txCode = tx.txCode,
      offerName = tx.offerName,
      ussdCommand = tx.ussdCommand,
      customerPhone = tx.customerPhone,
      amount = tx.amount,
      sender = tx.customerName,
      timestampMs = tx.timestampMs,
      offerCategory = tx.offerCategory,
      fullMessage = tx.rawMessage
    )
    B5gRepository.updateTransaction(
      id = tx.id,
      status = TransactionStatus.PENDING,
      ussdResponse = "Retrying execution..."
    )
    enqueueExecutionTask(appCtx, cmd, tx.id)
  }

  fun isRetryableTransaction(tx: ReceiverTransaction): Boolean {
    return tx.status == TransactionStatus.FAILED ||
      tx.status == TransactionStatus.ERROR ||
      tx.status == TransactionStatus.UNMATCHED
  }

  fun retryTransactions(context: Context, transactions: List<ReceiverTransaction>): Int {
    val retryable = transactions.filter { isRetryableTransaction(it) }
    if (retryable.isEmpty()) return 0
    val appCtx = context.applicationContext
    retryable.forEach { tx ->
      retryTransaction(appCtx, tx)
    }
    return retryable.size
  }

  private fun onCommandArrived(context: Context, cmd: ForwardedCommand, source: String) {
    val claimKey = cmd.txCode.takeIf { it.isNotBlank() }?.let { "tx_$it" } ?: "cmd_${cmd.id}"
    if (!B5gRepository.tryClaimCommandId(claimKey)) return

    commandsReceivedCount++
    var normalizedPhone = B5gRepository.normalizeKenyanPhone(cmd.customerPhone).ifBlank { cmd.customerPhone }
    val customerName = cmd.sender.ifBlank {
      B5gRepository.parseMpesaPayment("MPESA", cmd.fullMessage)?.senderName ?: normalizedPhone
    }.ifBlank { "Customer" }

    var workingBody = cmd.fullMessage
    if (normalizedPhone.isBlank() || normalizedPhone.contains("*") || normalizedPhone.equals("MASKED", ignoreCase = true)) {
      val contactPhone = lookupMaskedPhoneInContacts(context, normalizedPhone, customerName)
      val recentPhone = if (contactPhone == null && B5gRepository.settings.value.autoMatchMaskedViaCallsAndSms) {
        lookupMaskedPhoneInRecentTriggers(
          maskedPhone = normalizedPhone,
          senderName = customerName,
          txCode = cmd.txCode,
          paymentTimestampMs = cmd.timestampMs
        )
      } else {
        null
      }
      val resolved = contactPhone ?: recentPhone
      if (!resolved.isNullOrBlank()) {
        normalizedPhone = resolved
        workingBody = fillFullPhoneInMessageBody(workingBody, resolved, customerName)
      }
    }

    val parsedFallback = if (cmd.amount <= 0.0 && workingBody.isNotBlank()) {
      B5gRepository.parseMpesaPayment("MPESA", workingBody)
    } else null
    val effectiveAmount = if (cmd.amount > 0.0) cmd.amount else (parsedFallback?.amount ?: 0.0)
    val workingCmd = cmd.copy(
      customerPhone = normalizedPhone,
      amount = effectiveAmount,
      fullMessage = workingBody
    )
    val matchingOffer = findMatchingActiveOffer(workingCmd)
    val resolvedOfferName = when {
      matchingOffer != null && (workingCmd.offerName.isBlank() || workingCmd.offerName.startsWith("Unmatched", ignoreCase = true)) ->
        matchingOffer.name
      workingCmd.offerName.isNotBlank() -> workingCmd.offerName
      matchingOffer != null -> matchingOffer.name
      else -> "KES ${workingCmd.amount.toInt()} Offer"
    }
    val resolvedUssd = when {
      matchingOffer != null -> substituteUssdPhone(matchingOffer.ussdCode, normalizedPhone)
      workingCmd.ussdCommand.isNotBlank() && !workingCmd.ussdCommand.contains("**") ->
        substituteUssdPhone(workingCmd.ussdCommand, normalizedPhone)
      else -> ""
    }

    val txId = workingCmd.id.ifBlank { "b5g_${System.currentTimeMillis()}_${workingCmd.txCode}" }

    if (B5gRepository.isBlacklisted(normalizedPhone)) {
      val autoReplied = dispatchAutoReplyIfEnabled(
        context = context,
        trigger = AutoReplyTrigger.BLACKLISTED_CUSTOMER,
        customerPhone = normalizedPhone,
        customerName = customerName,
        txCode = cmd.txCode,
        amount = cmd.amount,
        offerName = resolvedOfferName,
        offerPrice = matchingOffer?.triggerAmount ?: cmd.amount
      )
      val resolvedOfferCategory = matchingOffer?.category ?: workingCmd.offerCategory
      B5gRepository.addTransaction(
        ReceiverTransaction(
          id = txId,
          customerName = customerName,
          customerPhone = normalizedPhone,
          txCode = workingCmd.txCode,
          offerName = resolvedOfferName,
          ussdCommand = resolvedUssd,
          amount = workingCmd.amount,
          status = TransactionStatus.FAILED,
          source = source,
          rawMessage = workingBody,
          ussdResponse = "Customer blacklisted",
          autoReplySent = autoReplied,
          timestampMs = workingCmd.timestampMs,
          offerCategory = resolvedOfferCategory
        )
      )
      return
    }

    val resolvedOfferCategory = matchingOffer?.category ?: workingCmd.offerCategory
    if (!B5gRepository.isReceiverRunning.value) {
      val autoReplied = dispatchAutoReplyIfEnabled(
        context = context,
        trigger = AutoReplyTrigger.APP_PAUSED,
        customerPhone = normalizedPhone,
        customerName = customerName,
        txCode = workingCmd.txCode,
        amount = workingCmd.amount,
        offerName = resolvedOfferName,
        offerPrice = matchingOffer?.triggerAmount ?: workingCmd.amount
      )
      B5gRepository.addTransaction(
        ReceiverTransaction(
          id = txId,
          customerName = customerName,
          customerPhone = normalizedPhone,
          txCode = workingCmd.txCode,
          offerName = resolvedOfferName,
          ussdCommand = resolvedUssd,
          amount = workingCmd.amount,
          status = TransactionStatus.PENDING,
          source = source,
          rawMessage = workingBody,
          ussdResponse = "Paused — tap Resume to process",
          autoReplySent = autoReplied,
          timestampMs = workingCmd.timestampMs,
          offerCategory = resolvedOfferCategory
        )
      )
      return
    }

    val isPhoneValidForAutoReply = normalizedPhone.isNotBlank() &&
      !normalizedPhone.contains("*") &&
      !normalizedPhone.equals("MASKED", ignoreCase = true)

    val specificAmountRule = if (isPhoneValidForAutoReply && B5gRepository.settings.value.engageBotEnabled) {
      findSpecificAmountAutoReplyRule(
        rules = B5gRepository.autoReplyRules.value,
        amount = workingCmd.amount
      )
    } else {
      null
    }

    if (specificAmountRule != null) {
      val autoReplied = dispatchSpecificAmountAutoReply(
        context = context,
        rule = specificAmountRule,
        customerPhone = normalizedPhone,
        customerName = customerName,
        txCode = workingCmd.txCode,
        amount = workingCmd.amount,
        offerName = resolvedOfferName,
        offerPrice = matchingOffer?.triggerAmount ?: workingCmd.amount
      )
      B5gRepository.recordCustomer(normalizedPhone, customerName, resolvedOfferName)
      B5gRepository.addTransaction(
        ReceiverTransaction(
          id = txId,
          customerName = customerName,
          customerPhone = normalizedPhone,
          txCode = workingCmd.txCode,
          offerName = resolvedOfferName,
          ussdCommand = "",
          amount = workingCmd.amount,
          status = TransactionStatus.SUCCESSFUL,
          source = source,
          rawMessage = workingBody,
          ussdResponse = if (autoReplied) {
            "Auto-reply sent (${specificAmountRule.name}) — USSD skipped"
          } else {
            "Matched specific-amount rule (${specificAmountRule.name}) — USSD skipped (SMS not sent; check SEND_SMS permission/EngageBot)"
          },
          autoReplySent = autoReplied,
          timestampMs = workingCmd.timestampMs,
          offerCategory = resolvedOfferCategory
        )
      )
      return
    }

    if (resolvedUssd.isBlank() || !isPhoneValidForAutoReply) {
      val autoReplied = dispatchAutoReplyIfEnabled(
        context = context,
        trigger = AutoReplyTrigger.OFFER_UNAVAILABLE,
        customerPhone = normalizedPhone,
        customerName = customerName,
        txCode = workingCmd.txCode,
        amount = workingCmd.amount,
        offerName = resolvedOfferName,
        offerPrice = workingCmd.amount
      )
      B5gRepository.addTransaction(
        ReceiverTransaction(
          id = txId,
          customerName = customerName,
          customerPhone = normalizedPhone,
          txCode = workingCmd.txCode,
          offerName = resolvedOfferName,
          ussdCommand = resolvedUssd,
          amount = workingCmd.amount,
          status = TransactionStatus.UNMATCHED,
          source = source,
          rawMessage = workingBody,
          ussdResponse = if (normalizedPhone.isBlank() || normalizedPhone.contains("*") || normalizedPhone.equals("MASKED", ignoreCase = true)) {
            "Masked/missing customer phone"
          } else {
            "No active offer for KES ${workingCmd.amount.toInt()}"
          },
          autoReplySent = autoReplied,
          timestampMs = workingCmd.timestampMs,
          offerCategory = resolvedOfferCategory
        )
      )
      return
    }

    val blockedReason = pendingBlockedReason(workingCmd.amount)
    if (blockedReason != null) {
      B5gRepository.addTransaction(
        ReceiverTransaction(
          id = txId,
          customerName = customerName,
          customerPhone = normalizedPhone,
          txCode = workingCmd.txCode,
          offerName = resolvedOfferName,
          ussdCommand = resolvedUssd,
          amount = workingCmd.amount,
          status = TransactionStatus.PENDING,
          source = source,
          rawMessage = workingBody,
          ussdResponse = blockedReason,
          timestampMs = workingCmd.timestampMs,
          offerCategory = resolvedOfferCategory
        )
      )
      return
    }

    val activeNow = isExecutingUssd.get()
    val alreadyQueued = pendingQueueCount.get()
    val queuePosition = (if (activeNow) 1 else 0) + alreadyQueued + 1
    val pendingReason = if (queuePosition > 1) {
      "Pending (#$queuePosition) — waiting in queue..."
    } else {
      "Pending — starting USSD..."
    }
    B5gRepository.addTransaction(
      ReceiverTransaction(
        id = txId,
        customerName = customerName,
        customerPhone = normalizedPhone,
        txCode = workingCmd.txCode,
        offerName = resolvedOfferName,
        ussdCommand = resolvedUssd,
        amount = workingCmd.amount,
        status = TransactionStatus.PENDING,
        source = source,
        rawMessage = workingBody,
        ussdResponse = pendingReason,
        timestampMs = workingCmd.timestampMs,
        offerCategory = resolvedOfferCategory
      )
    )
    enqueueExecutionTask(
      context = context,
      cmd = workingCmd.copy(
        customerPhone = normalizedPhone,
        ussdCommand = resolvedUssd,
        offerName = resolvedOfferName,
        sender = customerName,
        offerId = matchingOffer?.id ?: workingCmd.offerId,
        offerCategory = matchingOffer?.category ?: workingCmd.offerCategory,
        isAdvanced = matchingOffer?.isAdvanced ?: workingCmd.isAdvanced
      ),
      txId = txId
    )
  }

  @Synchronized
  private fun ensureWorkerRunning() {
    if (workerJob?.isActive == true) return
    workerJob = scope.launch {
      for (task in executionQueue) {
        // Mark executing BEFORE decrementing pendingQueueCount so the handoff WakeLock never drops between queued orders.
        isExecutingUssd.set(true)
        pendingQueueCount.updateAndGet { c -> if (c > 0) c - 1 else 0 }
        try {
          processExecutionTask(task)
        } catch (e: Exception) {
          Log.e(TAG, "Execution worker error", e)
          isExecutingUssd.set(false)
          releaseQueueHandoffWakeLockIfIdle()
          B5gRepository.updateTransaction(
            id = task.txId,
            status = TransactionStatus.ERROR,
            ussdResponse = e.localizedMessage ?: "Execution error"
          )
        }
      }
    }
  }

  private suspend fun processExecutionTask(task: ExecutionTask) {
    isExecutingUssd.set(true)
    val ctx = task.context
    val pm = ctx.getSystemService(Context.POWER_SERVICE) as? PowerManager
    val lock = try {
      pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "B5G::UssdWakeLock")?.apply {
        setReferenceCounted(false)
        acquire(USSD_TIMEOUT_MS)
      }
    } catch (_: Exception) { null }

    try {
      val cmd = task.command
      val phone = B5gRepository.normalizeKenyanPhone(cmd.customerPhone).ifBlank { cmd.customerPhone }
      val effectiveOffer = findMatchingActiveOffer(cmd)
      val matchingOffer = if (cmd.ussdCommand.isNotBlank()) null else effectiveOffer
      var ussdToDial = substituteUssdPhone(
        cmd.ussdCommand.ifBlank { matchingOffer?.ussdCode.orEmpty() },
        phone
      )
      if (ussdToDial.isBlank()) {
        val sentReply = dispatchAutoReplyIfEnabled(
          context = ctx,
          trigger = AutoReplyTrigger.OFFER_UNAVAILABLE,
          customerPhone = phone,
          customerName = cmd.sender,
          txCode = cmd.txCode,
          amount = cmd.amount,
          offerName = cmd.offerName,
          offerPrice = cmd.amount
        )
        B5gRepository.updateTransaction(
          id = task.txId,
          status = TransactionStatus.UNMATCHED,
          ussdResponse = "No matching active offer USSD",
          autoReplySent = sentReply
        )
        return
      }

      val blockedReason = pendingBlockedReason(cmd.amount)
      if (blockedReason != null) {
        B5gRepository.updateTransaction(
          id = task.txId,
          status = TransactionStatus.PENDING,
          ussdResponse = blockedReason,
          ussdCommand = ussdToDial
        )
        return
      }

      val resolvedOfferPrice = effectiveOffer?.triggerAmount ?: cmd.amount
      var usedAlternativeCode = false
      var alternativeCodeNote = ""
      if (effectiveOffer?.signature?.enabled == true) {
        B5gRepository.updateTransaction(
          id = task.txId,
          status = TransactionStatus.PENDING,
          ussdResponse = "Verifying offer signature..."
        )
        when (val sigResult = OfferSignatureManager.verifyOfferBeforeExecution(ctx, effectiveOffer, phone)) {
          is OfferSignatureManager.VerificationResult.HarmfulChangeDetected -> {
            B5gRepository.updateTransaction(
              id = task.txId,
              status = TransactionStatus.FAILED,
              ussdResponse = sigResult.reason,
              ussdCommand = ussdToDial
            )
            scope.launch(Dispatchers.IO) {
              val sentReply = dispatchAutoReplyIfEnabled(
                context = ctx,
                trigger = AutoReplyTrigger.FAILED_TRANSACTION,
                customerPhone = phone,
                customerName = cmd.sender,
                txCode = cmd.txCode,
                amount = cmd.amount,
                offerName = cmd.offerName,
                offerPrice = resolvedOfferPrice
              )
              if (sentReply) {
                val latestStatus = B5gRepository.transactions.value
                  .firstOrNull { it.id == task.txId }?.status ?: TransactionStatus.FAILED
                B5gRepository.updateTransaction(id = task.txId, status = latestStatus, autoReplySent = true)
              }
            }
            return
          }
          is OfferSignatureManager.VerificationResult.Verified -> {
            if (sigResult.ussdToExecute.isNotBlank()) {
              ussdToDial = sigResult.ussdToExecute
            }
            usedAlternativeCode = sigResult.usedAlternativeCode
            alternativeCodeNote = sigResult.alternativeReason
          }
        }
      }

      B5gRepository.updateTransaction(
        id = task.txId,
        status = TransactionStatus.PENDING,
        ussdResponse = if (usedAlternativeCode) "Running alternative USSD code..." else "Executing USSD..."
      )
      val isAdvancedExecution = effectiveOffer?.isAdvanced == true || cmd.isAdvanced || ussdToDial.contains("->")
      var (ussdOk, rawResponse) = executeReceiverUssd(
        context = ctx,
        ussdCode = ussdToDial,
        isAdvanced = isAdvancedExecution
      )
      var harmfulFinalReason = if (!usedAlternativeCode && effectiveOffer?.signature?.enabled == true) {
        OfferSignatureManager.isFinalResponseHarmfulMismatch(effectiveOffer, rawResponse)
      } else {
        null
      }
      val altTemplate = effectiveOffer?.signature?.alternativeUssdCode?.trim().orEmpty()
      if (harmfulFinalReason != null &&
        effectiveOffer?.signature?.autoSwitchOnChange == true &&
        altTemplate.isNotBlank()
      ) {
        val altDial = substituteUssdPhone(altTemplate, phone)
        usedAlternativeCode = true
        alternativeCodeNote = "Signature changed — switched to alternative code"
        ussdToDial = altDial
        B5gRepository.updateTransaction(
          id = task.txId,
          status = TransactionStatus.PENDING,
          ussdResponse = "Signature changed — running alternative USSD code...",
          ussdCommand = altDial
        )
        val altResult = executeReceiverUssd(
          context = ctx,
          ussdCode = altDial,
          isAdvanced = isAdvancedExecution || altDial.contains("->")
        )
        ussdOk = altResult.first
        rawResponse = altResult.second
        harmfulFinalReason = null
      }
      val outcome = if (harmfulFinalReason != null) {
        UssdOutcome.FAILED
      } else {
        classifyUssdResult(ussdOk, rawResponse)
      }
      val effectiveUssdResponse = when {
        harmfulFinalReason != null -> harmfulFinalReason
        usedAlternativeCode && alternativeCodeNote.isNotBlank() ->
          if (rawResponse.isBlank()) alternativeCodeNote else "$alternativeCodeNote • $rawResponse"
        else -> rawResponse
      }

      val settings = B5gRepository.settings.value
      when (outcome) {
        UssdOutcome.SUCCESS -> {
          val inlineCommission = if (effectiveUssdResponse.contains("commission", ignoreCase = true)) {
            parseAirtimeBalanceFromUssd(effectiveUssdResponse)
          } else {
            null
          }
          val finalStatus = if (inlineCommission != null) {
            TransactionStatus.SUCCESSFUL
          } else {
            TransactionStatus.AWAITING_COMMISSION
          }
          val commission = inlineCommission ?: 0.0
          B5gRepository.deductAirtimeOnSuccess(cmd.amount)
          B5gRepository.updateTransaction(
            id = task.txId,
            status = finalStatus,
            ussdResponse = effectiveUssdResponse.ifBlank { "USSD fulfilled — awaiting Safaricom commission SMS" },
            commissionEarned = commission,
            ussdCommand = ussdToDial
          )
          // Offload contact, SMS auto-reply, and fast Safaricom confirmation scan so queued USSD orders fire with 0ms wait.
          schedulePostUssdConfirmationScan(ctx, task.txId)
          scope.launch(Dispatchers.IO) {
            B5gRepository.recordCustomer(phone, cmd.sender, cmd.offerName)
            if (settings.autoSaveContacts) {
              saveCustomerToAndroidContacts(ctx, cmd.sender, phone)
            }
            val sentReply = dispatchAutoReplyIfEnabled(
              context = ctx,
              trigger = AutoReplyTrigger.SUCCESSFUL_TRANSACTION,
              customerPhone = phone,
              customerName = cmd.sender,
              txCode = cmd.txCode,
              amount = cmd.amount,
              offerName = cmd.offerName,
              offerPrice = resolvedOfferPrice
            )
            if (sentReply) {
              val latestStatus = B5gRepository.transactions.value
                .firstOrNull { it.id == task.txId }?.status ?: finalStatus
              B5gRepository.updateTransaction(id = task.txId, status = latestStatus, autoReplySent = true)
            }
          }
        }
        UssdOutcome.ALREADY_RECOMMENDED -> {
          B5gRepository.updateTransaction(
            id = task.txId,
            status = TransactionStatus.FAILED,
            ussdResponse = rawResponse.ifBlank { "Offer already recommended" },
            ussdCommand = ussdToDial
          )
          scope.launch(Dispatchers.IO) {
            val sentReply = dispatchAutoReplyIfEnabled(
              context = ctx,
              trigger = AutoReplyTrigger.ALREADY_RECOMMENDED,
              customerPhone = phone,
              customerName = cmd.sender,
              txCode = cmd.txCode,
              amount = cmd.amount,
              offerName = cmd.offerName,
              offerPrice = resolvedOfferPrice
            )
            if (sentReply) {
              val latestStatus = B5gRepository.transactions.value
                .firstOrNull { it.id == task.txId }?.status ?: TransactionStatus.FAILED
              B5gRepository.updateTransaction(id = task.txId, status = latestStatus, autoReplySent = true)
            }
          }
        }
        UssdOutcome.FAILED -> {
          val insufficientCredit = isInsufficientAirtimeResponse(effectiveUssdResponse)
          if (insufficientCredit) {
            val parsedBal = parseAirtimeBalanceFromUssd(effectiveUssdResponse)
            val fallbackDepleted = when {
              parsedBal != null -> parsedBal
              B5gRepository.airtimeBalance.value >= cmd.amount -> 0.0
              else -> null
            }
            B5gRepository.markAirtimeBalanceKnownDepleted(fallbackDepleted)
            if (settings.lowAirtimeAlarmEnabled) {
              B5gAlarmManager.verifyBalanceAndTriggerAlarmIfLow(
                context = ctx,
                settings = settings,
                fallbackBalance = B5gRepository.airtimeBalance.value,
                fallbackMessage = "USSD reported insufficient airtime: ${effectiveUssdResponse.take(120)}"
              )
            }
            val reasonText = if (effectiveUssdResponse.isBlank()) {
              PENDING_LOW_AIRTIME_REASON
            } else {
              "$PENDING_LOW_AIRTIME_REASON (${effectiveUssdResponse.take(100)})"
            }
            B5gRepository.updateTransaction(
              id = task.txId,
              status = TransactionStatus.PENDING,
              ussdResponse = reasonText,
              ussdCommand = ussdToDial
            )
            return
          }
          B5gRepository.updateTransaction(
            id = task.txId,
            status = TransactionStatus.FAILED,
            ussdResponse = effectiveUssdResponse.ifBlank { "USSD failed" },
            ussdCommand = ussdToDial
          )
          if (!effectiveUssdResponse.contains("blacklisted", ignoreCase = true) &&
            !effectiveUssdResponse.contains("no active offer", ignoreCase = true)
          ) {
            schedulePostUssdConfirmationScan(ctx, task.txId)
          }
          scope.launch(Dispatchers.IO) {
            val sentReply = dispatchAutoReplyIfEnabled(
              context = ctx,
              trigger = AutoReplyTrigger.FAILED_TRANSACTION,
              customerPhone = phone,
              customerName = cmd.sender,
              txCode = cmd.txCode,
              amount = cmd.amount,
              offerName = cmd.offerName,
              offerPrice = resolvedOfferPrice
            )
            if (sentReply) {
              val latestStatus = B5gRepository.transactions.value
                .firstOrNull { it.id == task.txId }?.status ?: TransactionStatus.FAILED
              B5gRepository.updateTransaction(id = task.txId, status = latestStatus, autoReplySent = true)
            }
          }
        }
      }
    } finally {
      inFlightTxIds.remove(task.txId)
      isExecutingUssd.set(false)
      try {
        if (lock?.isHeld == true) lock.release()
      } catch (_: Exception) {}
      releaseQueueHandoffWakeLockIfIdle()
    }
  }

  private fun schedulePostUssdConfirmationScan(context: Context, txId: String) {
    if (testUssdExecutor != null || testInteractiveUssdExecutor != null) return
    val appCtx = context.applicationContext ?: return
    if (ContextCompat.checkSelfPermission(appCtx, Manifest.permission.READ_SMS) != PackageManager.PERMISSION_GRANTED) {
      return
    }
    scope.launch(Dispatchers.IO) {
      val delaysMs = longArrayOf(0L, 400L, 1_200L, 2_800L)
      for (waitMs in delaysMs) {
        if (waitMs > 0L) delay(waitMs)
        val tx = B5gRepository.transactions.value.firstOrNull { it.id == txId } ?: break
        if (tx.status == TransactionStatus.SUCCESSFUL && tx.commissionEarned > 0.0) break
        scanSafaricomCommissionInbox(appCtx)
        val refreshed = B5gRepository.transactions.value.firstOrNull { it.id == txId }
        if (refreshed?.status == TransactionStatus.SUCCESSFUL &&
          (waitMs >= 1_200L || refreshed.commissionEarned > 0.0)
        ) {
          break
        }
      }
    }
  }

  private fun findMatchingActiveOffer(cmd: ForwardedCommand): OfferItem? {
    val all = B5gRepository.mergedOffers.value
    val byId = cmd.offerId?.let { id ->
      all.find {
        it.id == id &&
          B5gRepository.isOfferEnabled(it.id) &&
          (cmd.amount <= 0.0 || abs(it.triggerAmount - cmd.amount) < 0.01) &&
          isWithinActiveHours(it)
      }
    }
    if (byId != null) return byId
    val amountMatches = all.filter { offer ->
      B5gRepository.isOfferEnabled(offer.id) &&
        abs(offer.triggerAmount - cmd.amount) < 0.01 &&
        isWithinActiveHours(offer)
    }
    if (amountMatches.isEmpty()) return null
    return cmd.offerCategory?.let { cat ->
      amountMatches.firstOrNull { it.category == cat }
    } ?: amountMatches.first()
  }

  private fun isWithinActiveHours(offer: OfferItem): Boolean {
    if (!offer.limitActiveHours) return true
    return try {
      val parser = SimpleDateFormat("hh:mm a", Locale.US)
      val startParsed = parser.parse(offer.startTime.trim()) ?: return true
      val endParsed = parser.parse(offer.endTime.trim()) ?: return true
      val nowCal = Calendar.getInstance()
      val nowMinutes = nowCal.get(Calendar.HOUR_OF_DAY) * 60 + nowCal.get(Calendar.MINUTE)
      val sCal = Calendar.getInstance().apply { time = startParsed }
      val startMinutes = sCal.get(Calendar.HOUR_OF_DAY) * 60 + sCal.get(Calendar.MINUTE)
      val eCal = Calendar.getInstance().apply { time = endParsed }
      val endMinutes = eCal.get(Calendar.HOUR_OF_DAY) * 60 + eCal.get(Calendar.MINUTE)
      if (startMinutes <= endMinutes) nowMinutes in startMinutes..endMinutes
      else nowMinutes >= startMinutes || nowMinutes <= endMinutes
    } catch (_: Exception) {
      true
    }
  }

  private fun hasExplicitZeroAirtimeBalance(text: String): Boolean {
    return Regex(
      "(?:main\\s+airtime|your\\s+airtime\\s+balance|airtime\\s*(?:bal(?:ance)?)?)\\s*(?:is\\s*[:=]?|[:=-])\\s*(?:KShs?|KES|Ksh|Shs?)?\\.?\\s*0+(?:\\.0+)?\\b",
      RegexOption.IGNORE_CASE
    ).containsMatchIn(text)
  }

  fun onUssdPopupTextObserved(
    context: Context,
    popupText: String,
    forceBalanceCheck: Boolean = false
  ): Boolean {
    val clean = popupText.replace(Regex("\\s+"), " ").trim()
    if (clean.isBlank()) return false
    val lower = clean.lowercase(Locale.ROOT)
    if (lower.contains("invalid mmi") ||
      lower.contains("connection problem") ||
      lower.contains("ussd error") ||
      lower.contains("insufficient")
    ) {
      return false
    }
    if (lower.contains("m-pesa balance") ||
      lower.contains("business balance") ||
      lower.contains("pochi balance")
    ) {
      return false
    }
    val hasExplicitMainAirtimePhrase = lower.contains("your airtime balance") ||
      lower.contains("main airtime") ||
      lower.contains("airtime balance") ||
      lower.contains("airtime bal") ||
      lower.contains("airtime:")
    if (!forceBalanceCheck) {
      val looksLikeBundleMenuOrReceipt = lower.contains("you have successfully") ||
        lower.contains("you have bought") ||
        lower.contains("you have purchased") ||
        lower.contains("pay with") ||
        lower.contains("enter customer") ||
        lower.contains("sell data") ||
        lower.contains("bingwa")
      if (looksLikeBundleMenuOrReceipt && !hasExplicitMainAirtimePhrase) {
        return false
      }
      if (!hasExplicitMainAirtimePhrase) {
        return false
      }
    }
    val parsed = parseAirtimeBalanceFromUssd(clean) ?: return false
    B5gRepository.init(context.applicationContext)
    if (parsed <= 0.0 && B5gRepository.airtimeBalance.value > 0.0 && !hasExplicitZeroAirtimeBalance(clean)) {
      return false
    }
    B5gRepository.updateAirtimeBalance(parsed)
    return true
  }

  @SuppressLint("MissingPermission")
  fun dialRawUssdDirectly(context: Context, ussdCode: String): Boolean {
    return try {
      val appCtx = context.applicationContext
      if (ContextCompat.checkSelfPermission(appCtx, Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED) {
        return false
      }
      appCtx.startActivity(createUssdCallIntent(appCtx, ussdCode))
      true
    } catch (_: Exception) {
      false
    }
  }

  suspend fun executeInteractiveUssdViaAccessibility(
    context: Context,
    rootDialCode: String,
    inputs: List<String>,
    dismissAfterLast: Boolean = true,
    onPopupStep: (suspend (stepIndex: Int, popupText: String) -> Unit)? = null
  ): Pair<Boolean, String> {
    testInteractiveUssdExecutor?.let { hook ->
      return hook(rootDialCode, inputs, dismissAfterLast, onPopupStep)
    }
    val appCtx = context.applicationContext
    if (ContextCompat.checkSelfPermission(appCtx, Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED) {
      return false to "Phone Call permission not granted"
    }
    if (!B5gUssdAccessibilityBridge.isAccessibilityEnabled(appCtx)) {
      return false to "USSD Accessibility service is not enabled"
    }

    val session = B5gUssdAccessibilityBridge.beginInteractiveSession()
    return try {
      appCtx.startActivity(createUssdCallIntent(appCtx, rootDialCode))
      var currentPopup = B5gUssdAccessibilityBridge.awaitNextPopup(
        session = session,
        timeoutMs = USSD_TIMEOUT_MS,
        preferInputField = inputs.isNotEmpty()
      ) ?: return false to "USSD popup timed out ($rootDialCode)"

      for (stepIndex in 0..inputs.size) {
        onPopupStep?.invoke(stepIndex, currentPopup.text)
        if (stepIndex == inputs.size) {
          if (dismissAfterLast) {
            B5gUssdAccessibilityBridge.dismissCurrentPopupWithRetry()
          }
          return true to currentPopup.text
        }
        val inputToken = inputs[stepIndex]
        session.drainPendingEvents()
        val submitStartMs = System.currentTimeMillis()
        val submitted = B5gUssdAccessibilityBridge.submitInputOnCurrentPopup(inputToken)
        if (!submitted) {
          B5gUssdAccessibilityBridge.dismissCurrentPopupWithRetry()
          val snippet = currentPopup.text.replace("\n", " / ").take(80)
          return false to "Could not enter '$inputToken' into USSD popup at step ${stepIndex + 1} ($snippet)"
        }
        val nextPopup = B5gUssdAccessibilityBridge.awaitNextPopup(
          session = session,
          timeoutMs = USSD_TIMEOUT_MS,
          previousText = currentPopup.text,
          preferInputField = stepIndex < inputs.size - 1,
          minTimestampMs = submitStartMs
        ) ?: run {
          B5gUssdAccessibilityBridge.dismissCurrentPopupWithRetry()
          return false to "USSD menu closed or timed out after step ${stepIndex + 1}"
        }
        currentPopup = nextPopup
      }
      true to currentPopup.text
    } catch (e: Exception) {
      B5gUssdAccessibilityBridge.dismissCurrentPopup()
      false to (e.localizedMessage ?: "Interactive USSD failed")
    } finally {
      B5gUssdAccessibilityBridge.endInteractiveSession(session)
    }
  }

  suspend fun refreshAirtimeBalance(context: Context): Pair<Boolean, String> {
    val (ok, response, _) = refreshAirtimeBalanceWithParsed(context, skipAlarmCheck = false)
    return ok to response
  }

  internal suspend fun refreshAirtimeBalanceWithParsed(
    context: Context,
    skipAlarmCheck: Boolean
  ): Triple<Boolean, String, Double?> {
    val appCtx = context.applicationContext
    B5gRepository.init(appCtx)
    B5gUssdAccessibilityBridge.markBalancePopupExpected(25_000L)
    return try {
      val (ok, response) = executeReceiverUssd(appCtx, "*144#")
      val parsed = parseAirtimeBalanceFromUssd(response)
      if (parsed != null && (parsed > 0.0 || hasExplicitZeroAirtimeBalance(response) || B5gRepository.airtimeBalance.value <= 0.0)) {
        // skipLiveBalanceCheck = true so a fresh *144# reading doesn't trigger a second *144# dial
        B5gRepository.updateAirtimeBalance(
          balance = parsed,
          skipAlarmCheck = skipAlarmCheck,
          skipLiveBalanceCheck = true
        )
        return Triple(true, response, parsed)
      }
      if (!ok && testUssdExecutor == null && testInteractiveUssdExecutor == null && dialRawUssdDirectly(appCtx, "*144#")) {
        return Triple(
          true,
          "Dialed *144#. Enable B5G USSD Reader in Accessibility Settings to capture balance popups automatically.",
          null
        )
      }
      Triple(ok, response, null)
    } finally {
      B5gUssdAccessibilityBridge.clearBalancePopupExpected()
    }
  }

  suspend fun executeReceiverUssd(
    context: Context,
    ussdCode: String,
    isAdvanced: Boolean = false
  ): Pair<Boolean, String> {
    val advancedSequences = if (isAdvanced) parseAdvancedUssdSequences(ussdCode) else emptyList()
    val collapsedSteps = if (isAdvanced) emptyList() else parseUssdExecutionSteps(ussdCode)
    val stepCount = if (isAdvanced) advancedSequences.size else collapsedSteps.size
    if (stepCount == 0) return false to "Empty USSD command"

    val overrideExec = testUssdExecutor
    val hasTestHook = overrideExec != null || testInteractiveUssdExecutor != null
    val appCtx = if (hasTestHook) context else context.applicationContext

    // Ensure CPU and locked display/radio rail stay awake so USSD dials even when the phone is locked.
    val pm = if (!hasTestHook) {
      try { appCtx.getSystemService(Context.POWER_SERVICE) as? PowerManager } catch (_: Exception) { null }
    } else null
    val cpuWakeLock = try {
      pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "B5G::UssdExecCpuLock")?.apply {
        setReferenceCounted(false)
        acquire((USSD_TIMEOUT_MS + 5_000L) * stepCount.coerceAtLeast(1))
      }
    } catch (_: Exception) { null }
    @Suppress("DEPRECATION")
    val lockScreenWakeLock = try {
      if (pm != null && !pm.isInteractive) {
        pm.newWakeLock(
          PowerManager.SCREEN_DIM_WAKE_LOCK or
            PowerManager.ACQUIRE_CAUSES_WAKEUP or
            PowerManager.ON_AFTER_RELEASE,
          "B5G::UssdLockWake"
        ).apply {
          setReferenceCounted(false)
          acquire((USSD_TIMEOUT_MS + 2_000L) * stepCount.coerceAtLeast(1))
        }
      } else {
        null
      }
    } catch (_: Exception) { null }

    try {
      var lastResult: Pair<Boolean, String> = false to "Empty USSD command"
      if (overrideExec != null) {
        val codesToRun = if (isAdvanced) {
          advancedSequences.map { seq ->
            if (seq.inputs.isEmpty()) seq.rootDialCode
            else "${seq.rootDialCode.removeSuffix("#")}*${seq.inputs.joinToString("*")}#"
          }
        } else {
          collapsedSteps
        }
        for (stepCode in codesToRun) {
          val stepResult = overrideExec(stepCode)
          lastResult = stepResult
          if (classifyUssdResult(stepResult.first, stepResult.second) != UssdOutcome.SUCCESS) {
            return stepResult
          }
        }
        return lastResult
      }

      val hasAccessibility = testInteractiveUssdExecutor != null ||
        B5gUssdAccessibilityBridge.isAccessibilityEnabled(appCtx)
      if (!hasAccessibility) {
        return false to "USSD Accessibility service is not enabled. Enable B5G USSD Reader in Accessibility Settings."
      }

      if (isAdvanced) {
        for ((index, seq) in advancedSequences.withIndex()) {
          if (index > 0 && testInteractiveUssdExecutor == null) {
            B5gUssdAccessibilityBridge.awaitNoActivePopup()
          }
          val stepResult = executeInteractiveUssdViaAccessibility(
            context = appCtx,
            rootDialCode = seq.rootDialCode,
            inputs = seq.inputs,
            dismissAfterLast = true
          )
          lastResult = stepResult
          if (classifyUssdResult(stepResult.first, stepResult.second) != UssdOutcome.SUCCESS) {
            return stepResult
          }
        }
        return lastResult
      }

      for ((index, stepCode) in collapsedSteps.withIndex()) {
        if (index > 0 && testInteractiveUssdExecutor == null) {
          B5gUssdAccessibilityBridge.awaitNoActivePopup()
        }
        val stepResult = executeInteractiveUssdViaAccessibility(
          context = appCtx,
          rootDialCode = stepCode,
          inputs = emptyList(),
          dismissAfterLast = true
        )
        lastResult = stepResult
        if (classifyUssdResult(stepResult.first, stepResult.second) != UssdOutcome.SUCCESS) {
          return stepResult
        }
      }
      return lastResult
    } finally {
      try {
        if (lockScreenWakeLock?.isHeld == true) lockScreenWakeLock.release()
      } catch (_: Exception) {}
      try {
        if (cpuWakeLock?.isHeld == true) cpuWakeLock.release()
      } catch (_: Exception) {}
    }
  }

  fun resolveExecutionSimSlot(simLabel: String): Int? {
    val clean = simLabel.trim()
    if (clean.isBlank() || clean.equals("System Default", ignoreCase = true) || clean.equals("Default", ignoreCase = true)) {
      return null
    }
    return Regex("(?:Slot|SIM)\\s*(\\d+)", RegexOption.IGNORE_CASE)
      .find(clean)
      ?.groupValues
      ?.getOrNull(1)
      ?.toIntOrNull()
  }

  @SuppressLint("MissingPermission")
  private fun findSubscriptionIdForLabel(context: Context, simLabel: String): Int? {
    val clean = simLabel.trim()
    if (clean.isBlank() || clean.equals("System Default", ignoreCase = true) || clean.equals("Default", ignoreCase = true)) {
      return null
    }
    if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) {
      return null
    }
    return try {
      val sm = context.getSystemService(Context.TELEPHONY_SUBSCRIPTION_SERVICE) as? SubscriptionManager
        ?: return null
      val infos = sm.activeSubscriptionInfoList.orEmpty()
      if (infos.isEmpty()) return null
      val slotMatch = resolveExecutionSimSlot(clean)
      val matched = if (slotMatch != null) {
        infos.find { it.simSlotIndex + 1 == slotMatch }
      } else {
        infos.find {
          val carrier = it.carrierName?.toString().orEmpty()
          val display = it.displayName?.toString().orEmpty()
          (carrier.isNotBlank() && clean.contains(carrier, ignoreCase = true)) ||
            (display.isNotBlank() && clean.contains(display, ignoreCase = true))
        }
      } ?: if (infos.size == 1) infos.first() else null
      matched?.subscriptionId
    } catch (_: Exception) {
      null
    }
  }

  @SuppressLint("MissingPermission")
  fun createUssdCallIntent(context: Context, ussdCode: String): Intent {
    val intent = Intent(Intent.ACTION_CALL, Uri.parse("tel:" + Uri.encode(ussdCode))).apply {
      addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) {
      return intent
    }
    try {
      val simLabel = B5gRepository.settings.value.executionSim
      val slotMatch = resolveExecutionSimSlot(simLabel) ?: return intent
      val subId = findSubscriptionIdForLabel(context, simLabel)
      val telecom = context.getSystemService(Context.TELECOM_SERVICE) as? TelecomManager ?: return intent
      val accounts = telecom.callCapablePhoneAccounts
      val matchedAccount = accounts.firstOrNull { handle ->
        val id = handle.id.orEmpty()
        (subId != null && id == subId.toString()) ||
          id.endsWith(":${slotMatch - 1}") ||
          id.equals("SIM$slotMatch", ignoreCase = true)
      } ?: accounts.getOrNull(slotMatch - 1)
      if (matchedAccount != null) {
        intent.putExtra(TelecomManager.EXTRA_PHONE_ACCOUNT_HANDLE, matchedAccount)
      }
    } catch (_: Exception) {}
    return intent
  }

  fun dispatchAutoReplyIfEnabled(
    context: Context,
    trigger: AutoReplyTrigger,
    customerPhone: String,
    customerName: String,
    txCode: String,
    amount: Double,
    offerName: String,
    offerPrice: Double
  ): Boolean {
    if (!B5gRepository.settings.value.engageBotEnabled) {
      Log.d(TAG, "AutoReply skipped: EngageBot disabled in Settings")
      return false
    }
    val rule = findMatchingAutoReplyRule(
      rules = B5gRepository.autoReplyRules.value,
      trigger = trigger,
      amount = amount
    ) ?: return false

    return dispatchAutoReplyForRule(
      context = context,
      rule = rule,
      customerPhone = customerPhone,
      customerName = customerName,
      txCode = txCode,
      amount = amount,
      offerName = offerName,
      offerPrice = offerPrice
    )
  }

  fun dispatchSpecificAmountAutoReply(
    context: Context,
    rule: AutoReplyRule,
    customerPhone: String,
    customerName: String,
    txCode: String,
    amount: Double,
    offerName: String,
    offerPrice: Double
  ): Boolean {
    if (!B5gRepository.settings.value.engageBotEnabled) {
      Log.d(TAG, "Specific-amount AutoReply skipped: EngageBot disabled in Settings")
      return false
    }
    return dispatchAutoReplyForRule(
      context = context,
      rule = rule,
      customerPhone = customerPhone,
      customerName = customerName,
      txCode = txCode,
      amount = amount,
      offerName = offerName,
      offerPrice = offerPrice
    )
  }

  private fun dispatchAutoReplyForRule(
    context: Context,
    rule: AutoReplyRule,
    customerPhone: String,
    customerName: String,
    txCode: String,
    amount: Double,
    offerName: String,
    offerPrice: Double
  ): Boolean {
    val cleanPhone = B5gRepository.normalizeKenyanPhone(customerPhone).ifBlank { customerPhone.trim() }
    if (cleanPhone.isBlank() || cleanPhone.contains("*")) return false
    val text = B5gRepository.formatAutoReplyMessage(
      template = rule.replyMessage,
      customerName = customerName,
      mpesaCode = txCode,
      amount = amount,
      offerName = offerName,
      offerPrice = offerPrice,
      phone = cleanPhone
    )
    if (text.isBlank()) return false
    val override = testSmsSender
    if (override != null) {
      return override(cleanPhone, text)
    }
    if (ContextCompat.checkSelfPermission(context, Manifest.permission.SEND_SMS) != PackageManager.PERMISSION_GRANTED) {
      Log.w(TAG, "AutoReply skipped: SEND_SMS permission not granted")
      return false
    }
    return sendSmsOnAutoReplySim(context, cleanPhone, text)
  }

  fun sendCustomerSms(
    context: Context,
    customer: SavedCustomer,
    messageTemplate: String
  ): Boolean {
    val cleanPhone = B5gRepository.normalizeKenyanPhone(customer.phone).ifBlank { customer.phone.trim() }
    if (cleanPhone.isBlank() || cleanPhone.contains("*")) return false
    val body = B5gRepository.formatCustomerSmsMessage(messageTemplate, customer).trim()
    if (body.isBlank()) return false
    val override = testSmsSender
    if (override != null) {
      return override(cleanPhone, body)
    }
    if (ContextCompat.checkSelfPermission(context, Manifest.permission.SEND_SMS) != PackageManager.PERMISSION_GRANTED) {
      return false
    }
    return sendSmsOnAutoReplySim(context, cleanPhone, body)
  }

  fun sendBulkCustomerSms(
    context: Context,
    customers: List<SavedCustomer>,
    messageTemplate: String
  ): Pair<Int, Int> {
    var sent = 0
    val uniqueCustomers = customers.distinctBy {
      B5gRepository.normalizeKenyanPhone(it.phone).ifBlank { it.phone.trim() }
    }
    for (customer in uniqueCustomers) {
      if (sendCustomerSms(context, customer, messageTemplate)) {
        sent++
      }
    }
    return sent to uniqueCustomers.size
  }

  @Suppress("DEPRECATION")
  private fun sendSmsOnAutoReplySim(context: Context, destination: String, body: String): Boolean {
    val simLabel = B5gRepository.settings.value.autoReplySim
    val subId = findSubscriptionIdForLabel(context, simLabel)
    val preferredManager = try {
      when {
        subId != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
          context.getSystemService(SmsManager::class.java)?.createForSubscriptionId(subId)
        }
        subId != null -> {
          SmsManager.getSmsManagerForSubscriptionId(subId)
        }
        else -> null
      }
    } catch (e: Exception) {
      Log.w(TAG, "Preferred AutoReply SIM unavailable ($simLabel), falling back to default SIM", e)
      null
    }
    val defaultManager = try {
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        context.getSystemService(SmsManager::class.java)
      } else {
        SmsManager.getDefault()
      }
    } catch (_: Exception) {
      null
    }
    val smsManager = preferredManager ?: defaultManager ?: return false

    return try {
      sendWithSmsManager(smsManager, destination, body)
      true
    } catch (e: Exception) {
      if (preferredManager != null && defaultManager != null && preferredManager !== defaultManager) {
        try {
          Log.w(TAG, "AutoReply send failed on $simLabel, retrying default SIM", e)
          sendWithSmsManager(defaultManager, destination, body)
          return true
        } catch (fallbackErr: Exception) {
          Log.e(TAG, "Auto-reply SMS fallback failed", fallbackErr)
          return false
        }
      }
      Log.e(TAG, "Auto-reply SMS failed", e)
      false
    }
  }

  @Suppress("DEPRECATION")
  private fun sendWithSmsManager(smsManager: SmsManager, destination: String, body: String) {
    val parts = smsManager.divideMessage(body)
    if (parts.size > 1) {
      smsManager.sendMultipartTextMessage(destination, null, parts, null, null)
    } else {
      smsManager.sendTextMessage(destination, null, body, null, null)
    }
  }

  private fun saveCustomerToAndroidContacts(context: Context, name: String, phone: String) {
    if (ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
      return
    }
    val cleanName = name.trim()
    val cleanPhone = normalizeValidKenyanMobile(phone) ?: B5gRepository.normalizeKenyanPhone(phone)
    if (cleanName.isBlank() || cleanPhone.isBlank() || cleanPhone.contains("*") || cleanPhone.length < 9) return
    if (contactPhoneAlreadyExists(context, cleanPhone)) return
    try {
      val ops = ArrayList<ContentProviderOperation>().apply {
        add(
          ContentProviderOperation.newInsert(ContactsContract.RawContacts.CONTENT_URI)
            .withValue(ContactsContract.RawContacts.ACCOUNT_TYPE, null)
            .withValue(ContactsContract.RawContacts.ACCOUNT_NAME, null)
            .build()
        )
        add(
          ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
            .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
            .withValue(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE)
            .withValue(ContactsContract.CommonDataKinds.StructuredName.DISPLAY_NAME, cleanName)
            .build()
        )
        add(
          ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
            .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
            .withValue(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE)
            .withValue(ContactsContract.CommonDataKinds.Phone.NUMBER, cleanPhone)
            .withValue(ContactsContract.CommonDataKinds.Phone.TYPE, ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE)
            .build()
        )
      }
      context.contentResolver.applyBatch(ContactsContract.AUTHORITY, ops)
    } catch (_: Exception) {}
  }

  private fun contactPhoneAlreadyExists(context: Context, cleanPhone: String): Boolean {
    if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
      return false
    }
    return try {
      val lookupUri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(cleanPhone))
      context.contentResolver.query(
        lookupUri,
        arrayOf(ContactsContract.PhoneLookup._ID),
        null,
        null,
        null
      )?.use { cursor ->
        cursor.moveToFirst()
      } == true
    } catch (_: Exception) {
      false
    }
  }

  // --- Pure Kotlin logic helpers ---

  fun substituteUssdPhone(template: String, phone: String): String {
    if (template.isBlank()) return ""
    val safePhone = Regex.escapeReplacement(phone)
    return template
      .replace("{{phone}}", phone, ignoreCase = true)
      .replace("{{bh}}", phone, ignoreCase = true)
      .replace("<phone>", phone, ignoreCase = true)
      .replace("BH", phone, ignoreCase = false)
      .replace(Regex("\\bp\\b", RegexOption.IGNORE_CASE), safePhone)
      .replace(Regex("\\bn\\b", RegexOption.IGNORE_CASE), safePhone)
  }

  fun parseUssdExecutionSteps(rawUssd: String): List<String> {
    val trimmed = rawUssd.trim()
    if (trimmed.isBlank()) return emptyList()
    val rawTokens = trimmed
      .split(Regex("\\s*(?:->|;|\\||>|,|\\n)+\\s*"))
      .map { it.trim() }
      .filter { it.isNotBlank() }
    if (rawTokens.isEmpty()) return emptyList()
    if (rawTokens.size == 1) return listOf(rawTokens.first())

    val first = rawTokens.first()
    val rest = rawTokens.drop(1)
    // Collapse root + menu replies (e.g. *180# -> 5 -> 2 -> 0712345678 -> 1) into 1-shot direct USSD.
    if (first.startsWith("*") && rest.none { it.startsWith("*") }) {
      val rootBody = first.removeSuffix("#").trimEnd('*')
      val cleanedReplies = rest.map { it.removeSuffix("#").trim('*') }.filter { it.isNotBlank() }
      val collapsed = if (cleanedReplies.isEmpty()) {
        if (first.endsWith("#")) first else "$rootBody#"
      } else {
        "$rootBody*${cleanedReplies.joinToString("*")}#"
      }
      return listOf(collapsed)
    }

    // Multiple independent full USSD commands execute back-to-back with 0ms idle gap.
    return rawTokens
  }

  data class AdvancedUssdSequence(
    val rootDialCode: String,
    val inputs: List<String>
  )

  fun parseAdvancedUssdSequences(rawUssd: String): List<AdvancedUssdSequence> {
    val trimmed = rawUssd.trim()
    if (trimmed.isBlank()) return emptyList()

    val rawTokens = trimmed
      .split(Regex("\\s*(?:->|;|\\||>|,|\\n)+\\s*"))
      .map { it.trim() }
      .filter { it.isNotBlank() }
    if (rawTokens.isEmpty()) return emptyList()

    val groups = mutableListOf<MutableList<String>>()
    for (token in rawTokens) {
      if (token.startsWith("*") || groups.isEmpty()) {
        groups.add(mutableListOf(token))
      } else {
        groups.last().add(token)
      }
    }

    return groups.mapNotNull { group ->
      val rootToken = group.firstOrNull()?.trim().orEmpty()
      if (rootToken.isBlank()) return@mapNotNull null
      val explicitInputs = group.drop(1)
        .map { it.removeSuffix("#").trim('*').trim() }
        .filter { it.isNotBlank() }

      if (explicitInputs.isNotEmpty()) {
        val rootDial = if (rootToken.endsWith("#")) rootToken else "${rootToken.trimEnd('*')}#"
        AdvancedUssdSequence(rootDialCode = rootDial, inputs = explicitInputs)
      } else {
        val stripped = rootToken.removePrefix("*").removeSuffix("#")
        val starParts = stripped.split("*").map { it.trim() }.filter { it.isNotBlank() }
        when {
          starParts.isEmpty() -> AdvancedUssdSequence(rootDialCode = rootToken, inputs = emptyList())
          starParts.size == 1 -> {
            val rootDial = if (rootToken.endsWith("#")) rootToken else "*${starParts.first()}#"
            AdvancedUssdSequence(rootDialCode = rootDial, inputs = emptyList())
          }
          else -> {
            val rootDial = "*${starParts.first()}#"
            AdvancedUssdSequence(rootDialCode = rootDial, inputs = starParts.drop(1))
          }
        }
      }
    }
  }

  fun classifyUssdResult(ussdOk: Boolean, response: String): UssdOutcome {
    if (!ussdOk) return UssdOutcome.FAILED
    val lower = response.lowercase(Locale.ROOT)
    if (lower.contains("already") || lower.contains("not eligible") || lower.contains("active bundle")) {
      return UssdOutcome.ALREADY_RECOMMENDED
    }
    val failKeywords = listOf(
      "insufficient",
      "not enough",
      "low balance",
      "failed",
      "unable",
      "invalid",
      "error",
      "declined",
      "sorry",
      "try again",
      "unsuccessful"
    )
    return if (failKeywords.any { lower.contains(it) }) {
      UssdOutcome.FAILED
    } else {
      UssdOutcome.SUCCESS
    }
  }

  fun findSpecificAmountAutoReplyRule(
    rules: List<AutoReplyRule>,
    amount: Double
  ): AutoReplyRule? {
    val amtInt = amount.toInt()
    val amtRounded = amount.roundToInt()
    return rules
      .asSequence()
      .filter { rule ->
        val amountMatches = rule.specificAmounts.isNotEmpty() &&
          (amtInt in rule.specificAmounts || amtRounded in rule.specificAmounts)
        // Intercept USSD when the rule targets this specific amount broadly (all triggers)
        // or targets normal fulfillment / unavailable offers. Do NOT intercept for failure-only rules.
        val interceptEligible = rule.triggers.isEmpty() ||
          AutoReplyTrigger.SUCCESSFUL_TRANSACTION in rule.triggers ||
          AutoReplyTrigger.OFFER_UNAVAILABLE in rule.triggers
        rule.isActive && amountMatches && interceptEligible
      }
      .maxByOrNull { rule ->
        var score = 0
        if (!rule.id.startsWith("preset_")) score += 4
        if (rule.triggers.isEmpty()) score += 2
        if (AutoReplyTrigger.SUCCESSFUL_TRANSACTION in rule.triggers) score += 1
        score
      }
  }

  fun findMatchingAutoReplyRule(
    rules: List<AutoReplyRule>,
    trigger: AutoReplyTrigger,
    amount: Double
  ): AutoReplyRule? {
    val amtInt = amount.toInt()
    val amtRounded = amount.roundToInt()
    return rules
      .asSequence()
      .filter { rule ->
        val triggerMatches = rule.triggers.isEmpty() || trigger in rule.triggers
        val amountMatches = rule.specificAmounts.isEmpty() ||
          amtInt in rule.specificAmounts ||
          amtRounded in rule.specificAmounts
        rule.isActive && triggerMatches && amountMatches
      }
      .maxByOrNull { rule ->
        var score = 0
        if (rule.specificAmounts.isNotEmpty()) score += 4
        if (trigger in rule.triggers) score += 2
        if (!rule.id.startsWith("preset_")) score += 1
        score
      }
  }

  private fun maybeUpdateAirtimeBalanceFromSms(sender: String, body: String) {
    val cleanSender = sender.trim()
    val cleanBody = body.replace(Regex("\\s+"), " ").trim()
    if (cleanBody.isBlank()) return
    val lower = cleanBody.lowercase(Locale.ROOT)
    val isCarrierSender = cleanSender.equals("144", ignoreCase = true) ||
      cleanSender.contains("safaricom", ignoreCase = true) ||
      cleanSender.equals("234", ignoreCase = true) ||
      cleanSender.equals("100", ignoreCase = true) ||
      cleanSender.equals("456", ignoreCase = true)
    if (!isCarrierSender) return
    val isMpesaText = lower.contains("m-pesa balance") ||
      lower.contains("business balance") ||
      lower.contains("pochi balance") ||
      lower.contains("confirmed. you have received")
    if (isMpesaText) return

    val isExplicitAirtimeBal = lower.contains("airtime balance") ||
      lower.contains("main airtime") ||
      lower.contains("airtime bal") ||
      lower.contains("airtime:")
    val isBundleOrderOrCommission = lower.contains("you have successfully") ||
      lower.contains("you have bought") ||
      lower.contains("you have purchased") ||
      lower.contains("for selling") ||
      lower.contains("commission")
    if (isBundleOrderOrCommission && !isExplicitAirtimeBal) return

    val mentionsAirtimeBal = isExplicitAirtimeBal ||
      lower.contains("recharged your account") ||
      lower.contains("topped up") ||
      lower.contains("new balance is") ||
      (cleanSender == "144" && (
        lower.contains("your balance is") ||
          lower.contains("current balance") ||
          lower.contains("main account") ||
          lower.contains("bal:") ||
          lower.contains("airtime")
        ))
    if (!mentionsAirtimeBal) return
    val parsed = parseAirtimeBalanceFromUssd(cleanBody) ?: return
    if (parsed <= 0.0 && B5gRepository.airtimeBalance.value > 0.0 && !hasExplicitZeroAirtimeBalance(cleanBody)) {
      return
    }
    B5gRepository.updateAirtimeBalance(parsed)
  }

  fun parseAirtimeBalanceFromUssd(response: String): Double? {
    val normalized = response.replace(Regex("\\s+"), " ").trim()
    if (normalized.isBlank()) return null
    val lower = normalized.lowercase(Locale.ROOT)
    if (lower.startsWith("ussd error code") ||
      lower == "ussd timed out" ||
      lower == "empty ussd command" ||
      lower.contains("invalid mmi") ||
      lower.contains("service unavailable") ||
      lower.contains("unable to process")
    ) {
      return null
    }

    val nonMainAirtimeRegex = Regex(
      "(?:okoa(?:\\s+jahazi)?|debt|loan|bonus|promotional|promo|free|sambaza|tunukiwa|bingwa)\\s+airtime(?:\\s+(?:bal(?:ance)?|debt))?\\s*(?:is\\s*[:=]?|[:=-])?\\s*(?:KShs?|KES|Ksh|Shs?)?\\.?\\s*[0-9,]+(?:\\.[0-9]+)?(?:\\s*(?:KShs?|KES|Ksh|Shs?|/=|/-))?",
      RegexOption.IGNORE_CASE
    )
    val withoutSecondaryAirtime = normalized.replace(nonMainAirtimeRegex, " ")

    // Priority 1: Explicitly labeled Main Airtime / Airtime Balance (requires delimiter, 'is', or currency so menu numbers like "1. Airtime\n0. Cancel" never match)
    val airtimeRegexes = listOf(
      Regex(
        "(?:Main\\s+Airtime|Main\\s+Account|Prepay\\s+Balance)(?:\\s+(?:Bal(?:ance)?))?(?:\\s+is\\s*|\\s*[:=-]\\s*|\\s+(?=(?:KShs?|KES|Ksh|Shs?)\\.?\\s*\\d))(?:KShs?|KES|Ksh|Shs?)?\\.?\\s*([0-9,]+(?:\\.[0-9]+)?)(?!\\s*(?:MB|GB|KB|min|mins|sms|points?))",
        RegexOption.IGNORE_CASE
      ),
      Regex(
        "Airtime(?:\\s+(?:Bal(?:ance)?))?(?:\\s+is\\s*|\\s*[:=-]\\s*|\\s+(?=(?:KShs?|KES|Ksh|Shs?)\\.?\\s*\\d))(?:KShs?|KES|Ksh|Shs?)?\\.?\\s*([0-9,]+(?:\\.[0-9]+)?)(?!\\s*(?:MB|GB|KB|min|mins|sms|points?))",
        RegexOption.IGNORE_CASE
      )
    )
    for (regex in airtimeRegexes) {
      val match = regex.find(withoutSecondaryAirtime)
      val value = match?.groupValues?.getOrNull(1)?.replace(",", "")?.toDoubleOrNull()
      if (value != null) return value
    }

    // Strip non-airtime balances (Okoa, Bonga points, Data, Minutes, SMS, Debt, Bonus, Bundles, etc.) before generic matching
    val nonAirtimeClauseRegex = Regex(
      "(?:okoa(?:\\s+jahazi)?|debt|loan|bonga(?:\\s+points?)?|data|bundles?|voice|minutes?|mins|sms|bonus|promotional|promo|free|sambaza|tunukiwa|bingwa|flex|roaming|unbilled|credit\\s+limit|expiry|valid|commission|awarded|earned)(?:\\s+[a-z]+){0,2}\\s*(?:bal(?:ance)?\\s*)?(?:is\\s*[:=]?|[:=-])?\\s*(?:KShs?|KES|Ksh|Shs?)?\\.?\\s*[0-9,]+(?:\\.[0-9]+)?(?:\\s*(?:KShs?|KES|Ksh|Shs?|/=|/-|MB|GB|KB|min|mins|sms|points?))?",
      RegexOption.IGNORE_CASE
    )
    val cleanedGeneral = withoutSecondaryAirtime.replace(nonAirtimeClauseRegex, " ")

    // Priority 2: Labeled Balance / Bal (only on cleanedGeneral so stripped 0.00 balances never leak back)
    val balanceLabelRegex = Regex(
      "(?:Your\\s+|Current\\s+|Account\\s+)?Bal(?:ance)?(?:\\s+is|\\s*[:=-])\\s*(?:KShs?|KES|Ksh|Shs?)?\\.?\\s*([0-9,]+(?:\\.[0-9]+)?)(?!\\s*(?:MB|GB|KB|min|mins|sms|points?|%))",
      RegexOption.IGNORE_CASE
    )
    val labeledVal = balanceLabelRegex.find(cleanedGeneral)?.groupValues?.getOrNull(1)?.replace(",", "")?.toDoubleOrNull()
    if (labeledVal != null) return labeledVal

    // Priority 3: Currency prefix/suffix strictly on cleanedGeneral
    val currencyRegexes = listOf(
      Regex("(?:KShs?|KES|Ksh|Shs?)\\.?\\s*([0-9,]+(?:\\.[0-9]+)?)", RegexOption.IGNORE_CASE),
      Regex("\\b([0-9,]+(?:\\.[0-9]+)?)\\s*(?:KShs?|KES|Ksh|Shs?|/=|/-)", RegexOption.IGNORE_CASE)
    )
    for (regex in currencyRegexes) {
      val value = regex.find(cleanedGeneral)?.groupValues?.getOrNull(1)?.replace(",", "")?.toDoubleOrNull()
      if (value != null) return value
    }
    return null
  }

  // --- Masked Phone Resolution (Please Call Me / Reverse Call / SMS / Call / Contacts) ---

  data class MaskedCandidate(
    val id: String,
    val maskedPhone: String,
    val senderName: String,
    val txCode: String,
    val timestampMs: Long
  )

  fun processIncomingCallAwait(
    context: Context,
    incomingNumber: String,
    timestampMs: Long = System.currentTimeMillis()
  ): Int {
    val appCtx = context.applicationContext
    B5gRepository.init(appCtx)
    ensureWorkerRunning()
    if (!B5gRepository.settings.value.autoMatchMaskedViaCallsAndSms) return 0

    val normalized = normalizeValidKenyanMobile(incomingNumber) ?: return 0
    return handleIncomingMaskTrigger(
      context = appCtx,
      candidatePhones = listOf(normalized),
      triggerText = "",
      isExplicitCallOrCallback = true,
      sourceLabel = "Incoming Call",
      timestampMs = timestampMs
    )
  }

  fun handleIncomingMaskTrigger(
    context: Context,
    candidatePhones: List<String>,
    triggerText: String,
    isExplicitCallOrCallback: Boolean,
    sourceLabel: String,
    timestampMs: Long = System.currentTimeMillis()
  ): Int {
    val cleanPhones = candidatePhones.mapNotNull { normalizeValidKenyanMobile(it) }.distinct()
    if (cleanPhones.isEmpty()) return 0

    recordRecentTrigger(RecentTrigger(cleanPhones, triggerText, isExplicitCallOrCallback, sourceLabel, timestampMs))

    val appCtx = context.applicationContext
    val settings = B5gRepository.settings.value
    if (settings.processHostHotspot) {
      val hostIp = settings.hostIpAddress.ifBlank {
        HotspotBridgeClient.detectHotspotGatewayIp(appCtx)
      }
      if (hostIp.isNotBlank()) {
        val sendBlock: () -> Unit = {
          HotspotBridgeClient.reportMaskTriggerToHost(
            hostIp = hostIp,
            port = settings.hostPort,
            deviceId = B5gRepository.deviceId,
            phones = cleanPhones,
            triggerText = triggerText,
            isExplicit = isExplicitCallOrCallback,
            source = sourceLabel,
            timestampMs = timestampMs,
            context = appCtx
          )
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
          scope.launch { sendBlock() }
        } else {
          sendBlock()
        }
      }
    }

    val awaitingMasked = B5gRepository.transactions.value
      .filter { tx ->
        tx.status == TransactionStatus.UNMATCHED && isPhoneMissingOrMasked(tx.customerPhone)
      }
      .map { tx ->
        MaskedCandidate(
          id = tx.id,
          maskedPhone = tx.customerPhone,
          senderName = tx.customerName,
          txCode = tx.txCode,
          timestampMs = tx.timestampMs
        )
      }
    if (awaitingMasked.isEmpty()) return 0

    val matches = matchMaskedEntriesWithTrigger(
      candidates = awaitingMasked,
      triggerPhones = cleanPhones,
      triggerText = triggerText,
      isExplicitCallOrCallback = isExplicitCallOrCallback,
      triggerTimeMs = timestampMs
    )
    var resolvedCount = 0
    for ((txId, fullPhone) in matches) {
      if (resolveUnmatchedMaskedTransaction(context, txId, fullPhone, sourceLabel)) {
        resolvedCount++
      }
    }
    return resolvedCount
  }

  @Synchronized
  private fun resolveUnmatchedMaskedTransaction(
    context: Context,
    txId: String,
    fullPhone: String,
    sourceLabel: String
  ): Boolean {
    val tx = B5gRepository.transactions.value.firstOrNull { it.id == txId } ?: return false
    if (tx.status != TransactionStatus.UNMATCHED || !isPhoneMissingOrMasked(tx.customerPhone)) {
      return false
    }

    val cleanPhone = normalizeValidKenyanMobile(fullPhone)
      ?: B5gRepository.normalizeKenyanPhone(fullPhone).ifBlank { fullPhone }
    val completedRaw = fillFullPhoneInMessageBody(tx.rawMessage, cleanPhone, tx.customerName)
    val updatedCmdSeed = ForwardedCommand(
      id = tx.id,
      txCode = tx.txCode,
      offerName = "",
      ussdCommand = "",
      customerPhone = cleanPhone,
      amount = tx.amount,
      sender = tx.customerName,
      timestampMs = tx.timestampMs,
      fullMessage = completedRaw
    )
    val matchingOffer = findMatchingActiveOffer(updatedCmdSeed)
    val resolvedOfferName = matchingOffer?.name ?: tx.offerName.ifBlank { "KES ${tx.amount.toInt()} Offer" }
    val resolvedUssd = when {
      matchingOffer != null -> substituteUssdPhone(matchingOffer.ussdCode, cleanPhone)
      tx.ussdCommand.isNotBlank() && !tx.ussdCommand.contains("**") -> substituteUssdPhone(tx.ussdCommand, cleanPhone)
      else -> ""
    }

    val settings = B5gRepository.settings.value
    if (settings.autoSaveContacts && tx.customerName.isNotBlank()) {
      saveCustomerToAndroidContacts(context, tx.customerName, cleanPhone)
    }

    if (B5gRepository.isBlacklisted(cleanPhone)) {
      val autoReplied = dispatchAutoReplyIfEnabled(
        context = context,
        trigger = AutoReplyTrigger.BLACKLISTED_CUSTOMER,
        customerPhone = cleanPhone,
        customerName = tx.customerName,
        txCode = tx.txCode,
        amount = tx.amount,
        offerName = resolvedOfferName,
        offerPrice = matchingOffer?.triggerAmount ?: tx.amount
      )
      B5gRepository.updateTransaction(
        id = tx.id,
        status = TransactionStatus.FAILED,
        ussdResponse = "Matched via $sourceLabel ($cleanPhone) • Customer blacklisted",
        autoReplySent = autoReplied,
        offerName = resolvedOfferName,
        ussdCommand = resolvedUssd,
        customerPhone = cleanPhone,
        rawMessage = completedRaw
      )
      return true
    }

    val specificAmountRule = if (B5gRepository.settings.value.engageBotEnabled) {
      findSpecificAmountAutoReplyRule(
        rules = B5gRepository.autoReplyRules.value,
        amount = tx.amount
      )
    } else {
      null
    }
    if (specificAmountRule != null) {
      val autoReplied = dispatchSpecificAmountAutoReply(
        context = context,
        rule = specificAmountRule,
        customerPhone = cleanPhone,
        customerName = tx.customerName,
        txCode = tx.txCode,
        amount = tx.amount,
        offerName = resolvedOfferName,
        offerPrice = matchingOffer?.triggerAmount ?: tx.amount
      )
      B5gRepository.recordCustomer(cleanPhone, tx.customerName, resolvedOfferName)
      B5gRepository.updateTransaction(
        id = tx.id,
        status = TransactionStatus.SUCCESSFUL,
        ussdResponse = if (autoReplied) {
          "Matched via $sourceLabel ($cleanPhone) • Auto-reply sent (${specificAmountRule.name}) — USSD skipped"
        } else {
          "Matched via $sourceLabel ($cleanPhone) • Specific-amount rule (${specificAmountRule.name}) — USSD skipped"
        },
        autoReplySent = autoReplied,
        offerName = resolvedOfferName,
        ussdCommand = "",
        customerPhone = cleanPhone,
        rawMessage = completedRaw
      )
      return true
    }

    if (resolvedUssd.isBlank()) {
      val autoReplied = dispatchAutoReplyIfEnabled(
        context = context,
        trigger = AutoReplyTrigger.OFFER_UNAVAILABLE,
        customerPhone = cleanPhone,
        customerName = tx.customerName,
        txCode = tx.txCode,
        amount = tx.amount,
        offerName = resolvedOfferName,
        offerPrice = tx.amount
      )
      B5gRepository.updateTransaction(
        id = tx.id,
        status = TransactionStatus.UNMATCHED,
        ussdResponse = "Matched via $sourceLabel ($cleanPhone) • No active offer for KES ${tx.amount.toInt()}",
        autoReplySent = autoReplied,
        offerName = resolvedOfferName,
        ussdCommand = "",
        customerPhone = cleanPhone,
        rawMessage = completedRaw
      )
      return true
    }

    if (!B5gRepository.isReceiverRunning.value) {
      B5gRepository.updateTransaction(
        id = tx.id,
        status = TransactionStatus.PENDING,
        ussdResponse = "Matched via $sourceLabel ($cleanPhone) • Paused — tap Resume",
        offerName = resolvedOfferName,
        ussdCommand = resolvedUssd,
        customerPhone = cleanPhone,
        rawMessage = completedRaw
      )
      return true
    }

    val blockedReason = pendingBlockedReason(tx.amount)
    if (blockedReason != null) {
      B5gRepository.updateTransaction(
        id = tx.id,
        status = TransactionStatus.PENDING,
        ussdResponse = "Matched via $sourceLabel ($cleanPhone) • $blockedReason",
        offerName = resolvedOfferName,
        ussdCommand = resolvedUssd,
        customerPhone = cleanPhone,
        rawMessage = completedRaw
      )
      return true
    }

    B5gRepository.updateTransaction(
      id = tx.id,
      status = TransactionStatus.PENDING,
      ussdResponse = "Matched via $sourceLabel ($cleanPhone). Executing USSD...",
      offerName = resolvedOfferName,
      ussdCommand = resolvedUssd,
      customerPhone = cleanPhone,
      rawMessage = completedRaw
    )
    enqueueExecutionTask(
      context = context,
      cmd = updatedCmdSeed.copy(
        offerName = resolvedOfferName,
        ussdCommand = resolvedUssd,
        offerId = matchingOffer?.id,
        offerCategory = matchingOffer?.category,
        isAdvanced = matchingOffer?.isAdvanced ?: false
      ),
      txId = tx.id
    )
    return true
  }

  fun processHostMaskedQueries(
    context: Context,
    hostIp: String,
    port: Int,
    queries: List<HostMaskedQuery>,
    nowMs: Long = System.currentTimeMillis()
  ): Int {
    if (hostIp.isBlank() || queries.isEmpty()) return 0
    val appCtx = context.applicationContext
    val settings = B5gRepository.settings.value
    var resolvedCount = 0

    if (checkedHostMaskedAtMs.size > 100) {
      val staleCutoff = nowMs - 60_000L
      checkedHostMaskedAtMs.entries.removeIf { it.value < staleCutoff }
    }

    for (q in queries) {
      val lastChecked = checkedHostMaskedAtMs[q.id] ?: 0L
      val hasNewTrigger = latestTriggerRecordedAtMs > lastChecked
      if (!hasNewTrigger && (nowMs - lastChecked) < 12_000L) continue
      checkedHostMaskedAtMs[q.id] = nowMs

      val contactPhone = lookupMaskedPhoneInContacts(appCtx, q.maskedPhone, q.senderName)
      val triggerPhone = if (contactPhone == null && settings.autoMatchMaskedViaCallsAndSms) {
        lookupMaskedPhoneInRecentTriggers(
          maskedPhone = q.maskedPhone,
          senderName = q.senderName,
          txCode = q.txCode,
          paymentTimestampMs = q.timestampMs.takeIf { it > 0L } ?: nowMs
        )
      } else {
        null
      }

      val resolvedPhone = contactPhone ?: triggerPhone ?: continue
      val sourceLabel = if (contactPhone != null) {
        "Receiver Contacts (${settings.deviceDisplayName.ifBlank { "B5G" }})"
      } else {
        "Receiver Call/SMS (${settings.deviceDisplayName.ifBlank { "B5G" }})"
      }
      if (triggerPhone != null && settings.autoSaveContacts && q.senderName.isNotBlank()) {
        saveCustomerToAndroidContacts(appCtx, q.senderName, resolvedPhone)
      }
      val res = HotspotBridgeClient.reportResolvedMaskedToHost(
        hostIp = hostIp,
        port = port,
        deviceId = B5gRepository.deviceId,
        messageId = q.id,
        resolvedPhone = resolvedPhone,
        source = sourceLabel,
        context = appCtx
      )
      if (res.ok && res.resolved) {
        resolvedCount++
      }
    }
    return resolvedCount
  }

  private fun isPhoneMissingOrMasked(phone: String): Boolean {
    val clean = phone.trim()
    return clean.isBlank() || clean.contains("*") || clean.equals("MASKED", ignoreCase = true)
  }

  private fun recordRecentTrigger(trigger: RecentTrigger) {
    val cutoff = trigger.timestampMs - 15 * 60_000L
    latestTriggerRecordedAtMs = System.currentTimeMillis()
    synchronized(recentTriggerLock) {
      while (recentTriggers.isNotEmpty() && recentTriggers.first().timestampMs < cutoff) {
        recentTriggers.removeFirst()
      }
      recentTriggers.addLast(trigger)
      while (recentTriggers.size > 50) {
        recentTriggers.removeFirst()
      }
    }
  }

  private fun lookupMaskedPhoneInRecentTriggers(
    maskedPhone: String,
    senderName: String,
    txCode: String,
    paymentTimestampMs: Long
  ): String? {
    val snapshot = synchronized(recentTriggerLock) {
      recentTriggers.filter { paymentTimestampMs - it.timestampMs in -60_000L..(10 * 60_000L) }.asReversed()
    }
    for (trig in snapshot) {
      for (phone in trig.phones) {
        if (maskedPhone.contains("*") && matchMaskedPattern(maskedPhone, phone)) {
          return phone
        }
        val nameOrTxMatch = (txCode.isNotBlank() && trig.text.contains(txCode, ignoreCase = true)) ||
          (senderName.isNotBlank() && contactNamesMatch(trig.text, senderName))
        if (nameOrTxMatch) {
          return phone
        }
      }
    }
    return null
  }

  fun lookupMaskedPhoneInContacts(
    context: Context,
    maskedPhone: String,
    senderName: String
  ): String? {
    if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) !=
      PackageManager.PERMISSION_GRANTED
    ) {
      return null
    }
    val entries = mutableListOf<Pair<String, String>>()
    try {
      context.contentResolver.query(
        ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
        arrayOf(
          ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
          ContactsContract.CommonDataKinds.Phone.NUMBER
        ),
        null,
        null,
        null
      )?.use { cursor ->
        val nameCol = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
        val numCol = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
        while (cursor.moveToNext()) {
          val displayName = if (nameCol >= 0) cursor.getString(nameCol) ?: "" else ""
          val rawNum = if (numCol >= 0) cursor.getString(numCol) ?: "" else ""
          val normalized = normalizeValidKenyanMobile(rawNum)
          if (normalized != null) {
            entries.add(displayName to normalized)
          }
        }
      }
    } catch (_: Exception) {}
    if (entries.isEmpty()) return null

    val byPattern = entries.filter { (_, phone) -> matchMaskedPattern(maskedPhone, phone) }
    byPattern.firstOrNull { (name, _) -> contactNamesMatch(name, senderName) }?.let { return it.second }
    if (byPattern.size == 1) return byPattern.first().second

    if (senderName.isNotBlank() && !maskedPhone.contains("*")) {
      val byName = entries.filter { (name, _) -> contactNamesMatch(name, senderName) }.distinctBy { it.second }
      if (byName.size == 1) return byName.first().second
    }
    return null
  }

  fun fillFullPhoneInMessageBody(
    body: String,
    resolvedPhone: String,
    senderName: String = ""
  ): String {
    val fullPhone = normalizeValidKenyanMobile(resolvedPhone) ?: B5gRepository.normalizeKenyanPhone(resolvedPhone)
    if (fullPhone.isBlank()) return body

    val maskedPattern = Regex("(?:\\+?254|0)[0-9]{0,5}(?:[*Xx]+\\s*)+[0-9*Xx]{0,6}")
    if (maskedPattern.containsMatchIn(body)) {
      return maskedPattern.replace(body, Regex.escapeReplacement(fullPhone))
    }

    val intlDigits = if (fullPhone.startsWith("0") && fullPhone.length >= 10) {
      "254" + fullPhone.substring(1)
    } else {
      fullPhone
    }
    if (body.contains(fullPhone) || body.contains(intlDigits)) {
      return body
    }

    if (senderName.isNotBlank()) {
      val fromClauseRegex = Regex(
        "((?:from|recvd from)\\s+${Regex.escape(senderName.trim())})(?=\\s+on\\s+|\\s+at\\s+|\\.|$)",
        RegexOption.IGNORE_CASE
      )
      val match = fromClauseRegex.find(body)
      if (match != null) {
        return body.replaceRange(match.range, "${match.groupValues[1]} $fullPhone")
      }
    }

    return if (body.isBlank()) fullPhone else "$body ($fullPhone)"
  }

  fun normalizeValidKenyanMobile(raw: String): String? {
    val clean = raw.replace(NON_DIGIT_PLUS_REGEX, "")
    val normalized = when {
      clean.startsWith("+254") && clean.length == 13 -> "0" + clean.substring(4)
      clean.startsWith("254") && clean.length == 12 -> "0" + clean.substring(3)
      clean.length == 9 && (clean.startsWith("7") || clean.startsWith("1")) -> "0$clean"
      clean.startsWith("0") && clean.length == 10 -> clean
      else -> return null
    }
    return if (VALID_KENYAN_017_REGEX.matches(normalized)) normalized else null
  }

  fun isKenyanPhoneAddress(sender: String): Boolean {
    return normalizeValidKenyanMobile(sender) != null
  }

  fun isPleaseCallMeOrReverseCallText(body: String): Boolean {
    val lower = body.lowercase(Locale.ROOT)
    return lower.contains("please call") ||
      lower.contains("pls call") ||
      lower.contains("call me") ||
      lower.contains("reverse call") ||
      lower.contains("missed call") ||
      lower.contains("callback")
  }

  fun extractKenyanPhonesFromTrigger(sender: String, body: String): List<String> {
    val result = LinkedHashSet<String>()
    normalizeValidKenyanMobile(sender)?.let { result.add(it) }
    for (match in TRIGGER_KENYAN_PHONE_REGEX.findAll(body)) {
      normalizeValidKenyanMobile(match.value)?.let { result.add(it) }
    }
    return result.toList()
  }

  fun matchMaskedPattern(maskedPhone: String, candidatePhone: String): Boolean {
    val candidate = normalizeValidKenyanMobile(candidatePhone) ?: return false
    val intlDigits = "254" + candidate.substring(1)
    val cleanedMasked = maskedPhone
      .replace('x', '*')
      .replace('X', '*')
      .replace("+", "")
      .replace(" ", "")
      .replace("-", "")
      .trim()
    if (!cleanedMasked.contains("*")) return false

    val prefix = cleanedMasked.substringBefore("*").filter { it.isDigit() }
    val suffix = cleanedMasked.substringAfterLast("*").filter { it.isDigit() }
    if (prefix.isEmpty() && suffix.length < 3) return false
    if (suffix.isEmpty() && prefix.length < 4) return false

    val prefixVariants = buildSet {
      if (prefix.isNotEmpty()) {
        add(prefix)
        when {
          prefix.startsWith("254") && prefix.length > 3 -> {
            add("0" + prefix.substring(3))
            add(prefix.substring(3))
          }
          prefix.startsWith("0") && prefix.length > 1 -> {
            add("254" + prefix.substring(1))
            add(prefix.substring(1))
          }
          prefix.startsWith("7") || prefix.startsWith("1") -> {
            add("0$prefix")
            add("254$prefix")
          }
        }
      }
    }

    val prefixOk = prefixVariants.isEmpty() ||
      prefixVariants.any { candidate.startsWith(it) || intlDigits.startsWith(it) }
    val suffixOk = suffix.isEmpty() || candidate.endsWith(suffix)
    return prefixOk && suffixOk
  }

  fun matchMaskedEntriesWithTrigger(
    candidates: List<MaskedCandidate>,
    triggerPhones: List<String>,
    triggerText: String,
    isExplicitCallOrCallback: Boolean,
    triggerTimeMs: Long
  ): List<Pair<String, String>> {
    val normalizedTriggers = triggerPhones.mapNotNull { normalizeValidKenyanMobile(it) }.distinct()
    if (candidates.isEmpty() || normalizedTriggers.isEmpty()) return emptyList()

    val matched = mutableListOf<Pair<String, String>>()
    val matchedIds = HashSet<String>()

    for (item in candidates) {
      val matchingPhone = normalizedTriggers.firstOrNull { phone ->
        matchMaskedPattern(item.maskedPhone, phone)
      }
      if (matchingPhone != null && matchedIds.add(item.id)) {
        matched.add(item.id to matchingPhone)
      }
    }

    // Do not fall back to another customer's unnumbered masked transaction once a pattern matched.
    if (matched.isNotEmpty()) return matched

    val unnumbered = candidates.filter { item ->
      item.id !in matchedIds &&
        !item.maskedPhone.any { it.isDigit() } &&
        !item.maskedPhone.contains("*")
    }
    if (unnumbered.isEmpty()) return matched

    val primaryPhone = normalizedTriggers.first()
    val nameOrTxMatch = unnumbered
      .filter { item ->
        (item.txCode.isNotBlank() && triggerText.contains(item.txCode, ignoreCase = true)) ||
          (item.senderName.isNotBlank() && contactNamesMatch(triggerText, item.senderName))
      }
      .maxByOrNull { it.timestampMs }

    if (nameOrTxMatch != null) {
      matched.add(nameOrTxMatch.id to primaryPhone)
      return matched
    }

    val recent30m = unnumbered
      .filter { triggerTimeMs - it.timestampMs in -60_000L..(30 * 60_000L) }
      .sortedByDescending { it.timestampMs }

    val fallbackCandidate = when {
      recent30m.size == 1 -> recent30m.first()
      isExplicitCallOrCallback -> recent30m.firstOrNull { triggerTimeMs - it.timestampMs <= 15 * 60_000L }
      else -> null
    }
    if (fallbackCandidate != null) {
      matched.add(fallbackCandidate.id to primaryPhone)
    }
    return matched
  }

  private fun contactNamesMatch(contactName: String, mpesaName: String): Boolean {
    val c = contactName.trim()
    val m = mpesaName.trim()
    if (c.isEmpty() || m.isEmpty()) return false
    if (c.contains(m, ignoreCase = true) || m.contains(c, ignoreCase = true)) return true
    val mTokens = m.split(Regex("\\s+")).filter { it.length >= 3 }
    val cTokens = c.split(Regex("\\s+")).filter { it.length >= 3 }
    return mTokens.any { mt -> cTokens.any { ct -> ct.equals(mt, ignoreCase = true) } }
  }
}
