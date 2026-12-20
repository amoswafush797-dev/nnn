package com.b5g.model

import androidx.compose.runtime.Immutable
import com.squareup.moshi.JsonClass

enum class AuthState {
  LOGGED_OUT,
  LOGGING_IN,
  REGISTERING,
  LOGGED_IN,
  FORGOT_PASSWORD,
  RESET_PASSWORD
}

@Immutable
data class SubscriptionStatus(
  val isActive: Boolean = false,
  val planName: String = "None",
  val expiresEpochMs: Long = 0L,
  val daysLeft: Int = 0
)

enum class OfferCategory {
  ALL,
  DATA,
  MINUTES,
  SMS,
  TUNUKIWA
}

@Immutable
@JsonClass(generateAdapter = true)
data class OfferSignatureStep(
  val stepIndex: Int,
  val stepLabel: String,
  val inputToken: String,
  val isPhoneInput: Boolean = false,
  val expectedKeywords: List<String> = emptyList(),
  val rawResponseSnippet: String = ""
)

@Immutable
@JsonClass(generateAdapter = true)
data class OfferSignature(
  val enabled: Boolean = false,
  val autoSwitchOnChange: Boolean = false,
  val alternativeUssdCode: String = "",
  val testPhone: String = "0722002100",
  val steps: List<OfferSignatureStep> = emptyList(),
  val finalResponseSample: String = "",
  val taughtAtMs: Long = 0L
)

@Immutable
@JsonClass(generateAdapter = true)
data class OfferItem(
  val id: String,
  val name: String,
  val category: OfferCategory,
  val triggerAmount: Double,
  val ussdCode: String,
  val isAdvanced: Boolean = false,
  val limitActiveHours: Boolean = false,
  val startTime: String = "07:00 AM",
  val endTime: String = "07:00 PM",
  val signature: OfferSignature? = null
)

data class ForwardedCommand(
  val id: String,
  val txCode: String,
  val offerName: String,
  val ussdCommand: String,
  val customerPhone: String,
  val amount: Double,
  val sender: String,
  val timestampMs: Long,
  val offerId: String? = null,
  val offerCategory: OfferCategory? = null,
  val fullMessage: String = "",
  val isAdvanced: Boolean = false
)

enum class TransactionStatus(val label: String) {
  SUCCESSFUL("Successful"),
  AWAITING_COMMISSION("Awaiting Commission"),
  FAILED("Failed"),
  PENDING("Pending"),
  UNMATCHED("Unmatched"),
  SCHEDULED("Scheduled"),
  SITELINK("SiteLink"),
  ERROR("Error")
}

enum class TransactionFilter(val label: String) {
  LIVE("Live"),
  ALL("All"),
  SUCCESSFUL("Successful"),
  AWAITING_COMMISSION("Awaiting Commission"),
  PATA_TWICE("Pata Twice"),
  FAILED("Failed"),
  PENDING("Pending"),
  UNMATCHED("Unmatched"),
  SCHEDULED("Scheduled"),
  SITELINK("SiteLink"),
  ERROR("Error")
}

enum class DateFilter(val label: String) {
  TODAY("Today"),
  YESTERDAY("Yesterday"),
  LAST_7_DAYS("Last 7 days"),
  LAST_30_DAYS("Last 30 days")
}

@Immutable
@JsonClass(generateAdapter = true)
data class ReceiverTransaction(
  val id: String,
  val customerName: String,
  val customerPhone: String,
  val txCode: String,
  val offerName: String,
  val ussdCommand: String,
  val amount: Double,
  val commissionEarned: Double = 0.0,
  val status: TransactionStatus,
  val source: String = "Host Hotspot",
  val rawMessage: String = "",
  val ussdResponse: String = "",
  val safaricomConfirmationMessage: String = "",
  val autoReplySent: Boolean = false,
  val timestampMs: Long = System.currentTimeMillis(),
  val offerCategory: OfferCategory? = null
)

enum class AutoReplyTrigger(val label: String) {
  SUCCESSFUL_TRANSACTION("Successful Transaction"),
  FAILED_TRANSACTION("Failed Transaction"),
  OFFER_UNAVAILABLE("Offer Unavailable"),
  ALREADY_RECOMMENDED("Already Recommended"),
  APP_PAUSED("App Paused"),
  BLACKLISTED_CUSTOMER("Blacklisted Customer")
}

@Immutable
@JsonClass(generateAdapter = true)
data class AutoReplyRule(
  val id: String,
  val name: String,
  val triggers: List<AutoReplyTrigger> = emptyList(),
  val specificAmounts: List<Int> = emptyList(),
  val isActive: Boolean = false,
  val replyMessage: String
)

@Immutable
@JsonClass(generateAdapter = true)
data class SavedCustomer(
  val phone: String,
  val name: String,
  val totalOrders: Int = 1,
  val lastOffer: String = "",
  val lastSeenMs: Long = System.currentTimeMillis()
)

@Immutable
@JsonClass(generateAdapter = true)
data class B5gSettings(
  val deviceDisplayName: String = "B5G",
  val avatarUrl: String = "",
  val hostIpAddress: String = "192.168.43.1",
  val hostPort: Int = 8080,
  val hostWifiSsid: String = "B5G-Connect_Hotspot_5G",
  val hostWifiPass: String = "b5gconnectpass",
  val paymentReceiveSims: List<String> = listOf("SIM 1", "SIM 2"),
  val executionSim: String = "SIM 1",
  val autoReplySim: String = "SIM 1",
  val processMpesa: Boolean = true,
  val processTill: Boolean = true,
  val processPaybill: Boolean = true,
  val processHostHotspot: Boolean = true,
  val autoSaveContacts: Boolean = true,
  val autoMatchMaskedViaCallsAndSms: Boolean = true,
  val b5gPortalEnabled: Boolean = false,
  val engageBotEnabled: Boolean = true,
  val commissionRatePercent: Double = 6.0,
  val airtimeDiscountPercent: Double = 0.0,
  val authorizedSenders: List<String> = listOf("MPESA"),
  val blacklistedNumbers: List<String> = emptyList(),
  val disabledOfferIds: List<String> = emptyList(),
  val appFont: String = "System",
  val lowAirtimeAlarmEnabled: Boolean = false,
  val lowAirtimeThreshold: Double = 50.0
)

enum class HostConnectionState {
  DISCONNECTED,
  CONNECTING,
  CONNECTED,
  REMOVED_BY_HOST,
  ERROR
}

@Immutable
data class HostConnectionStatus(
  val state: HostConnectionState = HostConnectionState.DISCONNECTED,
  val hostIp: String = "192.168.43.1",
  val port: Int = 8080,
  val message: String = "Tap QR to connect to B5G-Connect Host",
  val lastPollTimeMs: Long = 0L,
  val syncedOffersCount: Int = 0,
  val commandsReceivedCount: Int = 0
)

@Immutable
data class DayCommission(
  val dayLabel: String,
  val amount: Double
)

sealed class B5gScreen {
  object Dashboard : B5gScreen()
  data class Transactions(
    val initialFilter: TransactionFilter = TransactionFilter.LIVE,
    val initialSearchOpen: Boolean = false
  ) : B5gScreen()
  data class TransactionDetail(
    val txId: String,
    val returnScreen: B5gScreen = Dashboard
  ) : B5gScreen()
  object MyOffers : B5gScreen()
  data class AddOffer(
    val offerToEdit: OfferItem? = null,
    val initialCategory: OfferCategory = OfferCategory.DATA
  ) : B5gScreen()
  object AutoReplyList : B5gScreen()
  data class CreateAutoReply(val ruleToEdit: AutoReplyRule? = null) : B5gScreen()
  object ConnectHost : B5gScreen()
  object QuickDial : B5gScreen()
  object CustomersBlacklist : B5gScreen()
  object AuthorizedSenders : B5gScreen()
  object Settings : B5gScreen()
  object Subscription : B5gScreen()
  object Updates : B5gScreen()
  object Analytics : B5gScreen()
}
