package com.b5g.data

import android.content.Context
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import com.b5g.engine.B5gEngine
import com.example.BuildConfig
import com.b5g.model.AuthState
import com.b5g.model.AutoReplyRule
import com.b5g.model.AutoReplyTrigger
import com.b5g.model.B5gSettings
import com.b5g.model.DateFilter
import com.b5g.model.DayCommission
import com.b5g.model.HostConnectionStatus
import com.b5g.model.OfferCategory
import com.b5g.model.OfferItem
import com.b5g.model.ReceiverTransaction
import com.b5g.model.SavedCustomer
import com.b5g.model.SubscriptionStatus
import com.b5g.model.TransactionFilter
import com.b5g.model.TransactionStatus
import com.b5g.network.HotspotBridgeClient
import com.b5g.service.B5gReceiverService
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.ceil
import kotlin.math.roundToInt

object B5gRepository {
  private const val PREFS_NAME = "b5g_app_prefs"
  private const val KEY_DEVICE_ID = "b5g_device_id"
  private const val KEY_SETTINGS_JSON = "b5g_settings_json"
  private const val KEY_SYNCED_OFFERS_JSON = "b5g_synced_offers_json"
  private const val KEY_LOCAL_OFFERS_JSON = "b5g_local_offers_json"
  private const val KEY_DELETED_OFFER_IDS = "b5g_deleted_offer_ids"
  private const val KEY_PENDING_UPSERT_OFFER_IDS = "b5g_pending_upsert_offer_ids"
  private const val KEY_PENDING_DELETE_OFFER_IDS = "b5g_pending_delete_offer_ids"
  private const val KEY_TRANSACTIONS_JSON = "b5g_transactions_json"
  private const val KEY_AUTOREPLY_JSON = "b5g_autoreply_json"
  private const val KEY_CUSTOMERS_JSON = "b5g_customers_json"
  private const val KEY_RUNNING = "b5g_running"
  private const val KEY_AIRTIME_BALANCE = "b5g_airtime_balance"
  private const val KEY_AIRTIME_BALANCE_KNOWN = "b5g_airtime_balance_known"
  private const val KEY_SALES_AIRTIME_DAY_MS = "b5g_sales_airtime_day_ms"
  private const val KEY_SALES_AIRTIME_USED_TODAY = "b5g_sales_airtime_used_today"
  private const val KEY_NO_EXPIRY_TOKENS = "b5g_no_expiry_tokens"
  private const val KEY_OFFERS_VERSION = "b5g_offers_version"
  private const val KEY_CLAIMED_CMD_IDS = "b5g_claimed_cmd_ids"
  private const val KEY_PROCESSED_COMMISSION_KEYS = "b5g_processed_commission_keys"
  private const val KEY_ADMIN_PHONE = "b5g_admin_sambaza_phone"
  private const val KEY_SAMBAZA_TEMPLATE = "b5g_sambaza_ussd_template"
  private const val KEY_PLANS_JSON = "b5g_subscription_plans_json"
  private const val KEY_SUB_PLAN_NAME = "b5g_sub_plan_name"
  private const val KEY_SUB_EXPIRES_MS = "b5g_sub_expires_ms"
  private const val KEY_IS_LOGGED_IN = "b5g_is_logged_in"
  private const val KEY_AUTH_TOKEN = "b5g_auth_token"
  private const val KEY_CURRENT_USER_JSON = "b5g_current_user_json"
  private const val KEY_INSTALL_TIME_MS = "b5g_install_time_ms"

  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
  private val persistDispatcher = Dispatchers.IO.limitedParallelism(1)

  private var prefs: SharedPreferences? = null
  private var appContext: Context? = null
  private var networkCallbackRegistered = false

  private val moshi: Moshi by lazy {
    Moshi.Builder()
      .addLast(KotlinJsonAdapterFactory())
      .build()
  }

  private val settingsAdapter by lazy { moshi.adapter(B5gSettings::class.java) }
  private val offersListAdapter by lazy {
    moshi.adapter<List<OfferItem>>(Types.newParameterizedType(List::class.java, OfferItem::class.java))
  }
  private val txListAdapter by lazy {
    moshi.adapter<List<ReceiverTransaction>>(
      Types.newParameterizedType(List::class.java, ReceiverTransaction::class.java)
    )
  }
  private val autoReplyListAdapter by lazy {
    moshi.adapter<List<AutoReplyRule>>(
      Types.newParameterizedType(List::class.java, AutoReplyRule::class.java)
    )
  }
  private val customersListAdapter by lazy {
    moshi.adapter<List<SavedCustomer>>(
      Types.newParameterizedType(List::class.java, SavedCustomer::class.java)
    )
  }
  private val plansListAdapter by lazy {
    moshi.adapter<List<SubscriptionPlanDto>>(
      Types.newParameterizedType(List::class.java, SubscriptionPlanDto::class.java)
    )
  }
  private val userAdapter by lazy { moshi.adapter(UserDto::class.java) }

  private val claimedCommandIds = ConcurrentHashMap.newKeySet<String>()
  private val deletedOfferIds = ConcurrentHashMap.newKeySet<String>()
  private val pendingUpsertOfferIds = ConcurrentHashMap.newKeySet<String>()
  private val pendingDeleteOfferIds = ConcurrentHashMap.newKeySet<String>()
  private val processedCommissionKeys = ConcurrentHashMap.newKeySet<String>()

  private val WHITESPACE_REGEX = Regex("\\s+")
  private val NON_DIGIT_PLUS_REGEX = Regex("[^0-9+]")
  private val VALID_KENYAN_017_REGEX = Regex("0[17]\\d{8}")
  private val SAFARICOM_SENDER_SHORTCODES = setOf(
    "100", "140", "144", "160", "180", "200", "234", "400", "411", "444", "455", "456",
    "544", "555", "1313", "2323", "4040", "22122", "22234", "22345", "22444"
  )
  private val SAFARICOM_RECIPIENT_PHONE_REGEX = Regex(
    "(?:for|to|beneficiary|recipient|customer|number|msisdn|account|mobile|line)\\s*:?\\s*((?:\\+?254[\\s-]?|0[\\s-]?)?[17](?:[\\s-]?\\d){8}(?!\\d)|(?:\\+?254|0)?[17][0-9]{0,5}[*Xx]+[0-9*Xx]{0,9}(?![A-Za-z0-9*]))",
    RegexOption.IGNORE_CASE
  )
  private val SAFARICOM_FULL_254_OR_0_REGEX = Regex("(?:\\+?254|0)[\\s-]?[17](?:[\\s-]?\\d){8}(?!\\d)")
  private val SAFARICOM_FULL_9_REGEX = Regex("(?<![A-Za-z0-9])[17](?:[\\s-]?\\d){8}(?!\\d)")
  private val SAFARICOM_MASKED_PHONE_REGEX = Regex("(?<![A-Za-z0-9])(?:\\+?254|0)?[17][0-9]{0,5}[*Xx]+[0-9*Xx]{0,9}(?![A-Za-z0-9*])")
  private val COMMISSION_SPECIFIC_REGEXES = listOf(
    Regex("(?:commissions?|commisions?|earned|awarded|credited|bonus|incentive)(?:\\s+(?:of|is|was))?\\s*:?\\s*(?:KShs?|KES|Shs?|Ksh)\\.?\\s*([0-9,]+(?:\\.[0-9]+)?)", RegexOption.IGNORE_CASE),
    Regex("(?:KShs?|KES|Shs?|Ksh)\\.?\\s*([0-9,]+(?:\\.[0-9]+)?)\\s*(?:airtime\\s+)?(?:commissions?|commisions?|bonus|incentive)", RegexOption.IGNORE_CASE),
    Regex("(?:commissions?|commisions?|earned|awarded|credited|bonus)\\s*(?:of|is|:)?\\s*([0-9,]+(?:\\.[0-9]+)?)\\s*(?:/=|bob|shs?\\b)", RegexOption.IGNORE_CASE)
  )
  private val COMMISSION_BALANCE_CLAUSE_REGEX = Regex(
    "(?:your\\s+)?(?:new\\s+)?(?:airtime|m-?pesa|business)?\\s*balance\\s*(?:is|=|:)\\s*(?:KShs?|KES|Shs?|Ksh)?\\.?\\s*[0-9,]+(?:\\.[0-9]+)?",
    RegexOption.IGNORE_CASE
  )
  private val COMMISSION_CURRENCY_REGEX = Regex("(?:KShs?|KES|Shs?|Ksh)\\.?\\s*([0-9,]+(?:\\.[0-9]+)?)", RegexOption.IGNORE_CASE)
  private val COMMISSION_SLASH_EQ_REGEX = Regex("([0-9,]+(?:\\.[0-9]+)?)\\s*/=")
  private val PATA_TWICE_SMS_REGEX = Regex("\\b(sms|texts?|messages?)\\b")
  private val PATA_TWICE_VOICE_REGEX = Regex("\\b(mins?|minutes?|voice|talktime|credo|airtime|sambaza)\\b")
  private val PATA_TWICE_NUM_MINS_REGEX = Regex("\\d+\\s*mins?\\b")
  private val PATA_TWICE_DATA_REGEX = Regex("\\b(data|bundles?)\\b")
  private val PATA_TWICE_DATA_SIZE_REGEX = Regex("\\d+(?:\\.\\d+)?\\s*(?:mb|mbs|gb|gbs|tb)\\b")

  private val TIME_FORMAT_LOCAL = ThreadLocal.withInitial {
    SimpleDateFormat("hh:mm a", Locale.getDefault())
  }
  private val DATE_FORMAT_LOCAL = ThreadLocal.withInitial {
    SimpleDateFormat("dd MMM yyyy", Locale.getDefault())
  }

  @Volatile
  var offersVersion: Long = 0L
    private set

  @Volatile
  var deviceId: String = "b5g-${UUID.randomUUID().toString().take(8)}"
    private set

  @Volatile
  var installTimestampMs: Long = 0L
    private set

  private val _authState = MutableStateFlow(AuthState.LOGGED_OUT)
  val authState: StateFlow<AuthState> = _authState.asStateFlow()

  private val _currentUser = MutableStateFlow<UserDto?>(null)
  val currentUser: StateFlow<UserDto?> = _currentUser.asStateFlow()

  private val _authToken = MutableStateFlow<String?>(null)
  val authToken: StateFlow<String?> = _authToken.asStateFlow()

  private val _authMessage = MutableStateFlow<String?>(null)
  val authMessage: StateFlow<String?> = _authMessage.asStateFlow()

  private val _resetPhone = MutableStateFlow("")
  val resetPhone: StateFlow<String> = _resetPhone.asStateFlow()

  private val _adminSambazaPhone = MutableStateFlow("0790873635")
  val adminSambazaPhone: StateFlow<String> = _adminSambazaPhone.asStateFlow()

  private val _sambazaUssdTemplate = MutableStateFlow("*140*{{amount}}*{{admin_phone}}#")
  val sambazaUssdTemplate: StateFlow<String> = _sambazaUssdTemplate.asStateFlow()

  private val _subscriptionPlans = MutableStateFlow<List<SubscriptionPlanDto>>(
    listOf(
      SubscriptionPlanDto(1, "Daily Pass", "24 Hours Full Access", 1, 50, false),
      SubscriptionPlanDto(2, "Weekly Pro", "7 Days Unlimited Orders", 7, 250, true),
      SubscriptionPlanDto(3, "Monthly Unlimited", "30 Days Full Automation", 30, 800, false)
    )
  )
  val subscriptionPlans: StateFlow<List<SubscriptionPlanDto>> = _subscriptionPlans.asStateFlow()

  private val _subscriptionStatus = MutableStateFlow(SubscriptionStatus())
  val subscriptionStatus: StateFlow<SubscriptionStatus> = _subscriptionStatus.asStateFlow()

  private val _isFetchingPackages = MutableStateFlow(false)
  val isFetchingPackages: StateFlow<Boolean> = _isFetchingPackages.asStateFlow()

  private val _settings = MutableStateFlow(B5gSettings())
  val settings: StateFlow<B5gSettings> = _settings.asStateFlow()

  private val _syncedOffers = MutableStateFlow<List<OfferItem>>(emptyList())
  val syncedOffers: StateFlow<List<OfferItem>> = _syncedOffers.asStateFlow()

  private val _localOffers = MutableStateFlow<List<OfferItem>>(emptyList())
  val localOffers: StateFlow<List<OfferItem>> = _localOffers.asStateFlow()

  private val _mergedOffers = MutableStateFlow<List<OfferItem>>(emptyList())
  val mergedOffers: StateFlow<List<OfferItem>> = _mergedOffers.asStateFlow()

  private val _transactions = MutableStateFlow<List<ReceiverTransaction>>(emptyList())
  val transactions: StateFlow<List<ReceiverTransaction>> = _transactions.asStateFlow()

  private val defaultAutoReplyRules = listOf(
    AutoReplyRule(
      id = "preset_already_recommended",
      name = "Offer Already Recommended",
      triggers = listOf(AutoReplyTrigger.ALREADY_RECOMMENDED),
      isActive = false,
      replyMessage = "Hello <firstName>, you have already purchased this offer today. Please try again tomorrow."
    ),
    AutoReplyRule(
      id = "preset_failed_request",
      name = "Failed Request",
      triggers = listOf(AutoReplyTrigger.FAILED_TRANSACTION),
      isActive = false,
      replyMessage = "Hello <firstName>, Your request failed. Please hold as we look into the issue."
    ),
    AutoReplyRule(
      id = "preset_unavailable_offer",
      name = "Unavailable Offer",
      triggers = listOf(AutoReplyTrigger.OFFER_UNAVAILABLE),
      isActive = false,
      replyMessage = "Hi <firstName>, there is no offer matching the amount you have paid. Please pay the correct amount."
    ),
    AutoReplyRule(
      id = "preset_app_paused",
      name = "App Paused",
      triggers = listOf(AutoReplyTrigger.APP_PAUSED),
      isActive = false,
      replyMessage = "Hi <firstName>, there is an issue affecting our systems. You will however get your offer as soon as possible."
    ),
    AutoReplyRule(
      id = "preset_customer_blacklisted",
      name = "Customer Blacklisted",
      triggers = listOf(AutoReplyTrigger.BLACKLISTED_CUSTOMER),
      isActive = false,
      replyMessage = "Hi <firstName>, there is an issue affecting your account. Please reach out to us for assistance."
    )
  )

  private val _autoReplyRules = MutableStateFlow(defaultAutoReplyRules)
  val autoReplyRules: StateFlow<List<AutoReplyRule>> = _autoReplyRules.asStateFlow()

  private val _customers = MutableStateFlow<List<SavedCustomer>>(emptyList())
  val customers: StateFlow<List<SavedCustomer>> = _customers.asStateFlow()

  private val _isReceiverRunning = MutableStateFlow(true)
  val isReceiverRunning: StateFlow<Boolean> = _isReceiverRunning.asStateFlow()

  private val _connectionStatus = MutableStateFlow(HostConnectionStatus())
  val connectionStatus: StateFlow<HostConnectionStatus> = _connectionStatus.asStateFlow()

  private val _airtimeBalance = MutableStateFlow(0.0)
  val airtimeBalance: StateFlow<Double> = _airtimeBalance.asStateFlow()

  private val _airtimeBalanceKnown = MutableStateFlow(false)
  val airtimeBalanceKnown: StateFlow<Boolean> = _airtimeBalanceKnown.asStateFlow()

  @Volatile
  private var salesAirtimeDayMs: Long = 0L

  private val _airtimeUsedToday = MutableStateFlow(0.0)
  val airtimeUsedToday: StateFlow<Double> = _airtimeUsedToday.asStateFlow()

  private val _noExpiryTokens = MutableStateFlow(0)
  val noExpiryTokens: StateFlow<Int> = _noExpiryTokens.asStateFlow()

  private val _availableUpdate = MutableStateFlow<AppUpdateInfo?>(null)
  val availableUpdate: StateFlow<AppUpdateInfo?> = _availableUpdate.asStateFlow()

  private val _showUpdatePopup = MutableStateFlow(false)
  val showUpdatePopup: StateFlow<Boolean> = _showUpdatePopup.asStateFlow()

  private val _isCheckingUpdates = MutableStateFlow(false)
  val isCheckingUpdates: StateFlow<Boolean> = _isCheckingUpdates.asStateFlow()

  private val _updateStatusMessage = MutableStateFlow<String?>(null)
  val updateStatusMessage: StateFlow<String?> = _updateStatusMessage.asStateFlow()

  @Volatile
  private var snoozedUpdateSignature: String? = null

  @Volatile
  private var lastUpdateCheckMs: Long = 0L

  fun init(context: Context) {
    val appCtx = context.applicationContext
    val sp = appCtx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    if (prefs === sp) return
    appContext = appCtx
    prefs = sp

    val savedId = sp.getString(KEY_DEVICE_ID, null)
    if (!savedId.isNullOrBlank()) {
      deviceId = savedId
    } else {
      val modelSlug = "${Build.MANUFACTURER}-${Build.MODEL}"
        .replace(Regex("[^A-Za-z0-9_-]"), "")
        .take(12)
      val generated = "b5g-$modelSlug-${UUID.randomUUID().toString().take(4)}"
      deviceId = generated
      sp.edit().putString(KEY_DEVICE_ID, generated).apply()
    }

    val pkgInstallTime = try {
      appCtx.packageManager.getPackageInfo(appCtx.packageName, 0).firstInstallTime
    } catch (_: Exception) {
      0L
    }
    val savedInstallTs = sp.getLong(KEY_INSTALL_TIME_MS, 0L)
    val resolvedInstallTs = when {
      savedInstallTs > 0L && pkgInstallTime > 0L -> maxOf(savedInstallTs, pkgInstallTime)
      savedInstallTs > 0L -> savedInstallTs
      pkgInstallTime > 0L -> pkgInstallTime
      else -> System.currentTimeMillis()
    }
    installTimestampMs = resolvedInstallTs
    if (resolvedInstallTs != savedInstallTs) {
      sp.edit().putLong(KEY_INSTALL_TIME_MS, resolvedInstallTs).apply()
    }

    _isReceiverRunning.value = sp.getBoolean(KEY_RUNNING, true)
    val savedBalance = sp.getFloat(KEY_AIRTIME_BALANCE, 0f).toDouble()
    _airtimeBalance.value = savedBalance
    _airtimeBalanceKnown.value = sp.getBoolean(KEY_AIRTIME_BALANCE_KNOWN, false) || savedBalance > 0.0
    _noExpiryTokens.value = sp.getInt(KEY_NO_EXPIRY_TOKENS, 0)
    offersVersion = sp.getLong(KEY_OFFERS_VERSION, 0L)
    claimedCommandIds.addAll(sp.getStringSet(KEY_CLAIMED_CMD_IDS, emptySet()).orEmpty())
    deletedOfferIds.addAll(sp.getStringSet(KEY_DELETED_OFFER_IDS, emptySet()).orEmpty())
    pendingUpsertOfferIds.addAll(sp.getStringSet(KEY_PENDING_UPSERT_OFFER_IDS, emptySet()).orEmpty())
    pendingDeleteOfferIds.addAll(sp.getStringSet(KEY_PENDING_DELETE_OFFER_IDS, emptySet()).orEmpty())
    processedCommissionKeys.addAll(sp.getStringSet(KEY_PROCESSED_COMMISSION_KEYS, emptySet()).orEmpty())

    sp.getString(KEY_SETTINGS_JSON, null)?.let { json ->
      try {
        settingsAdapter.fromJson(json)?.let { _settings.value = it }
      } catch (_: Exception) {}
    }

    if (_settings.value.deviceDisplayName == "B5G") {
      val friendly = Build.MODEL?.takeIf { it.isNotBlank() } ?: "B5G"
      _settings.value = _settings.value.copy(deviceDisplayName = friendly)
    }

    sp.getString(KEY_SYNCED_OFFERS_JSON, null)?.let { json ->
      try {
        offersListAdapter.fromJson(json)?.let { _syncedOffers.value = it }
      } catch (_: Exception) {}
    }
    sp.getString(KEY_LOCAL_OFFERS_JSON, null)?.let { json ->
      try {
        offersListAdapter.fromJson(json)?.let { _localOffers.value = it }
      } catch (_: Exception) {}
    }
    recomputeMergedOffers()

    sp.getString(KEY_TRANSACTIONS_JSON, null)?.let { json ->
      try {
        txListAdapter.fromJson(json)?.let { _transactions.value = it }
      } catch (_: Exception) {}
    }
    loadSalesAirtimeUsedToday(sp, _transactions.value)
    if (sp.contains(KEY_AUTOREPLY_JSON)) {
      sp.getString(KEY_AUTOREPLY_JSON, null)?.let { json ->
        try {
          autoReplyListAdapter.fromJson(json)?.let { _autoReplyRules.value = it }
        } catch (_: Exception) {}
      }
    }
    sp.getString(KEY_CUSTOMERS_JSON, null)?.let { json ->
      try {
        customersListAdapter.fromJson(json)?.let { _customers.value = it }
      } catch (_: Exception) {}
    }

    loadPersistedSubscriptionAndPlans(sp)
    if (sp.getBoolean(KEY_IS_LOGGED_IN, false)) {
      _authToken.value = sp.getString(KEY_AUTH_TOKEN, null)
      sp.getString(KEY_CURRENT_USER_JSON, null)?.let { uJson ->
        try {
          _currentUser.value = userAdapter.fromJson(uJson)
        } catch (_: Exception) {}
      }
      _authState.value = AuthState.LOGGED_IN
    }
    registerNetworkConnectivityObserver(appCtx)

    val detected = HotspotBridgeClient.detectHotspotGatewayIp(appCtx)
    val initialIp = if (detected.isNotBlank() && _settings.value.hostIpAddress == "192.168.43.1") {
      detected
    } else {
      _settings.value.hostIpAddress
    }
    _connectionStatus.update {
      it.copy(
        hostIp = initialIp,
        port = _settings.value.hostPort,
        syncedOffersCount = _syncedOffers.value.size
      )
    }
  }

  // --- Auth & Subscriptions ---

  fun setAuthState(state: AuthState) {
    _authState.value = state
  }

  fun setResetPhone(phone: String) {
    _resetPhone.value = phone
  }

  fun enterViaHotspot() {
    _authState.value = AuthState.LOGGED_IN
    persistAuthSession(isLoggedIn = true, token = _authToken.value, user = _currentUser.value)
    val ctx = appContext ?: return
    if (_isReceiverRunning.value) {
      B5gReceiverService.startService(ctx)
      B5gEngine.start(ctx)
    }
  }

  fun logout() {
    _authToken.value = null
    _currentUser.value = null
    _authState.value = AuthState.LOGGED_OUT
    persistAuthSession(isLoggedIn = false, token = null, user = null)
  }

  private fun persistAuthSession(isLoggedIn: Boolean, token: String?, user: UserDto?) {
    val sp = prefs ?: return
    val edit = sp.edit().putBoolean(KEY_IS_LOGGED_IN, isLoggedIn)
    if (isLoggedIn) {
      if (token != null) edit.putString(KEY_AUTH_TOKEN, token) else edit.remove(KEY_AUTH_TOKEN)
      if (user != null) {
        try {
          edit.putString(KEY_CURRENT_USER_JSON, userAdapter.toJson(user))
        } catch (_: Exception) {}
      }
    } else {
      edit.remove(KEY_AUTH_TOKEN).remove(KEY_CURRENT_USER_JSON)
    }
    edit.apply()
  }

  internal fun isDeviceOnlineForLogin(context: Context?): Boolean {
    if (context == null) return true
    return try {
      val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? android.net.ConnectivityManager
        ?: return true
      val network = cm.activeNetwork ?: return false
      val caps = cm.getNetworkCapabilities(network) ?: return false
      caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
    } catch (_: Exception) {
      true
    }
  }

  internal fun formatLoginHttpError(code: Int, rawErrorBody: String?): String {
    val body = rawErrorBody?.trim().orEmpty()
    val extracted = if (body.startsWith("{")) {
      try {
        val json = org.json.JSONObject(body)
        json.optString("message", "").ifBlank { json.optString("error", "") }.trim()
      } catch (_: Exception) {
        ""
      }
    } else {
      body
    }
    return when {
      code in 500..599 -> "Connection error: Server is temporarily unavailable ($code). Please try again."
      code == 401 || code == 403 -> extracted.ifBlank { "Wrong phone number or password. Please check your credentials." }
      extracted.isNotBlank() -> extracted
      else -> "Wrong phone number or password. Please check your credentials."
    }
  }

  internal fun formatLoginException(e: Throwable): String {
    return when (e) {
      is java.net.UnknownHostException,
      is java.net.ConnectException,
      is java.net.NoRouteToHostException,
      is java.net.SocketTimeoutException,
      is java.io.InterruptedIOException,
      is javax.net.ssl.SSLException,
      is java.io.IOException -> "Connection error: Unable to reach the server. Check your internet connection and try again."
      else -> "Connection error: ${e.localizedMessage ?: "Unable to sign in right now. Check your internet connection."}"
    }
  }

  suspend fun login(phone: String, pass: String): Boolean {
    _authMessage.value = null
    if (!isDeviceOnlineForLogin(appContext)) {
      _authMessage.value = "Connection error: No internet connection. Please check your data or Wi-Fi and try again."
      return false
    }
    return try {
      val response = B5gAuthApi.instance.login(LoginRequest(phone, pass))
      if (response.isSuccessful && response.body() != null) {
        val body = response.body()!!
        _authToken.value = body.token
        _currentUser.value = body.user
        persistAuthSession(isLoggedIn = true, token = body.token, user = body.user)
        if (!body.adminSambazaPhone.isNullOrBlank()) {
          _adminSambazaPhone.value = body.adminSambazaPhone
        }
        if (!body.sambazaUssdTemplate.isNullOrBlank()) {
          _sambazaUssdTemplate.value = body.sambazaUssdTemplate
        }
        val paidPlans = body.subscriptionPlans?.let(::filterPaidPlans).orEmpty()
        if (paidPlans.isNotEmpty()) {
          _subscriptionPlans.value = paidPlans
        }
        saveSubscriptionConfig(body.adminSambazaPhone, body.sambazaUssdTemplate, paidPlans)
        body.user?.let { user ->
          if (!isTrialSubscription(user.planName, user.status) &&
            user.subscriptionExpiresEpochMs > _subscriptionStatus.value.expiresEpochMs
          ) {
            prefs?.edit()
              ?.putString(KEY_SUB_PLAN_NAME, user.planName)
              ?.putLong(KEY_SUB_EXPIRES_MS, user.subscriptionExpiresEpochMs)
              ?.apply()
            refreshSubscriptionStatus(user.planName, user.subscriptionExpiresEpochMs)
            appContext?.let { ctx ->
              B5gEngine.processPendingEligibleTransactions(ctx)
            }
          }
        }
        _authMessage.value = body.message
        _authState.value = AuthState.LOGGED_IN
        fetchSubscriptionPackages()
        appContext?.let { ctx ->
          if (_isReceiverRunning.value) {
            B5gReceiverService.startService(ctx)
            B5gEngine.start(ctx)
          }
        }
        true
      } else {
        val errBody = try { response.errorBody()?.string() } catch (_: Exception) { null }
        _authMessage.value = formatLoginHttpError(response.code(), errBody)
        false
      }
    } catch (e: Exception) {
      _authMessage.value = formatLoginException(e)
      false
    }
  }

  suspend fun register(fullName: String, phone: String, pass: String): Boolean {
    return try {
      val response = B5gAuthApi.instance.register(RegisterRequest(fullName, phone, pass))
      if (response.isSuccessful && response.body() != null) {
        val body = response.body()!!
        _authToken.value = body.token
        _currentUser.value = body.user
        persistAuthSession(isLoggedIn = true, token = body.token, user = body.user)
        if (!body.adminSambazaPhone.isNullOrBlank()) {
          _adminSambazaPhone.value = body.adminSambazaPhone
        }
        if (!body.sambazaUssdTemplate.isNullOrBlank()) {
          _sambazaUssdTemplate.value = body.sambazaUssdTemplate
        }
        val paidPlans = body.subscriptionPlans?.let(::filterPaidPlans).orEmpty()
        if (paidPlans.isNotEmpty()) {
          _subscriptionPlans.value = paidPlans
        }
        saveSubscriptionConfig(body.adminSambazaPhone, body.sambazaUssdTemplate, paidPlans)
        prefs?.edit()
          ?.remove(KEY_SUB_PLAN_NAME)
          ?.remove(KEY_SUB_EXPIRES_MS)
          ?.apply()
        refreshSubscriptionStatus("None", 0L)
        _authMessage.value = body.message
        _authState.value = AuthState.LOGGED_IN
        fetchSubscriptionPackages()
        appContext?.let { ctx ->
          if (_isReceiverRunning.value) {
            B5gReceiverService.startService(ctx)
            B5gEngine.start(ctx)
          }
        }
        true
      } else {
        _authMessage.value = "Registration failed: ${response.errorBody()?.string() ?: "Phone already registered"}"
        false
      }
    } catch (e: Exception) {
      _authMessage.value = "Network error: ${e.localizedMessage}"
      false
    }
  }

  suspend fun forgotPassword(phone: String): Boolean {
    return try {
      val response = B5gAuthApi.instance.forgotPassword(ForgotPasswordRequest(phone))
      if (response.isSuccessful && response.body() != null) {
        _resetPhone.value = phone
        _authMessage.value = response.body()!!.message
        _authState.value = AuthState.RESET_PASSWORD
        true
      } else {
        _authMessage.value = "Error: Invalid phone number"
        false
      }
    } catch (e: Exception) {
      _authMessage.value = "Network error: ${e.localizedMessage}"
      false
    }
  }

  suspend fun resetPassword(phone: String, otp: String, newPass: String): Boolean {
    return try {
      val response = B5gAuthApi.instance.resetPassword(ResetPasswordRequest(phone, otp, newPass))
      if (response.isSuccessful && response.body() != null) {
        _authMessage.value = response.body()!!.message
        _authState.value = AuthState.LOGGED_OUT
        true
      } else {
        _authMessage.value = "Reset failed: Invalid OTP"
        false
      }
    } catch (e: Exception) {
      _authMessage.value = "Network error: ${e.localizedMessage}"
      false
    }
  }

  suspend fun fetchSubscriptionPackages(): Boolean {
    if (_isFetchingPackages.value) return false
    _isFetchingPackages.value = true
    return try {
      val token = _authToken.value
      val authHeader = token?.let { "Bearer $it" }
      val response = B5gAuthApi.instance.getSubscriptionPackages(authHeader)
      if (response.isSuccessful && response.body() != null) {
        val body = response.body()!!
        if (!body.adminSambazaPhone.isNullOrBlank()) {
          _adminSambazaPhone.value = body.adminSambazaPhone
        }
        if (!body.sambazaUssdTemplate.isNullOrBlank()) {
          _sambazaUssdTemplate.value = body.sambazaUssdTemplate
        }
        val paidPlans = body.subscriptionPlans?.let(::filterPaidPlans).orEmpty()
        if (paidPlans.isNotEmpty()) {
          _subscriptionPlans.value = paidPlans
        }
        saveSubscriptionConfig(body.adminSambazaPhone, body.sambazaUssdTemplate, paidPlans)
        true
      } else {
        false
      }
    } catch (_: Exception) {
      false
    } finally {
      _isFetchingPackages.value = false
    }
  }

  private fun isTrialSubscription(planName: String?, status: String? = null): Boolean {
    val nameLower = planName?.lowercase(Locale.ROOT).orEmpty()
    val statusLower = status?.lowercase(Locale.ROOT).orEmpty()
    return nameLower.contains("trial") ||
      nameLower.contains("free") ||
      statusLower.contains("trial") ||
      statusLower.contains("free")
  }

  private fun filterPaidPlans(plans: List<SubscriptionPlanDto>): List<SubscriptionPlanDto> {
    return plans.filter { plan ->
      plan.airtimePrice > 0 &&
        !plan.name.contains("trial", ignoreCase = true) &&
        !plan.name.contains("free", ignoreCase = true) &&
        !plan.description.contains("free trial", ignoreCase = true)
    }
  }

  private fun loadPersistedSubscriptionAndPlans(sp: SharedPreferences) {
    sp.getString(KEY_ADMIN_PHONE, null)?.takeIf { it.isNotBlank() }?.let {
      _adminSambazaPhone.value = it
    }
    sp.getString(KEY_SAMBAZA_TEMPLATE, null)?.takeIf { it.isNotBlank() }?.let {
      _sambazaUssdTemplate.value = it
    }
    sp.getString(KEY_PLANS_JSON, null)?.let { json ->
      try {
        plansListAdapter.fromJson(json)?.let { parsed ->
          val paidPlans = filterPaidPlans(parsed)
          if (paidPlans.isNotEmpty()) {
            _subscriptionPlans.value = paidPlans
          }
        }
      } catch (_: Exception) {}
    }
    val subPlan = sp.getString(KEY_SUB_PLAN_NAME, "None") ?: "None"
    val subExpires = sp.getLong(KEY_SUB_EXPIRES_MS, 0L)
    if (isTrialSubscription(subPlan)) {
      sp.edit()
        .remove(KEY_SUB_PLAN_NAME)
        .remove(KEY_SUB_EXPIRES_MS)
        .apply()
      refreshSubscriptionStatus("None", 0L)
    } else {
      refreshSubscriptionStatus(subPlan, subExpires)
    }
  }

  private fun saveSubscriptionConfig(
    adminPhone: String?,
    template: String?,
    plans: List<SubscriptionPlanDto>?
  ) {
    val sp = prefs ?: return
    val edit = sp.edit()
    if (!adminPhone.isNullOrBlank()) edit.putString(KEY_ADMIN_PHONE, adminPhone)
    if (!template.isNullOrBlank()) edit.putString(KEY_SAMBAZA_TEMPLATE, template)
    val paidPlans = plans?.let(::filterPaidPlans)
    if (!paidPlans.isNullOrEmpty()) {
      try {
        edit.putString(KEY_PLANS_JSON, plansListAdapter.toJson(paidPlans))
      } catch (_: Exception) {}
    }
    edit.apply()
  }

  private fun refreshSubscriptionStatus(planName: String, expiresEpochMs: Long) {
    val now = System.currentTimeMillis()
    val isTrial = isTrialSubscription(planName)
    val remainingMs = if (isTrial) 0L else expiresEpochMs - now
    val isActive = !isTrial && remainingMs > 0L
    val daysLeft = if (isActive) {
      ceil(remainingMs.toDouble() / 86_400_000.0).toInt().coerceAtLeast(1)
    } else {
      0
    }
    _subscriptionStatus.value = SubscriptionStatus(
      isActive = isActive,
      planName = if (isActive) planName else "None",
      expiresEpochMs = if (isActive) expiresEpochMs else 0L,
      daysLeft = daysLeft
    )
  }

  fun hasActiveSubscription(): Boolean {
    val sub = _subscriptionStatus.value
    val now = System.currentTimeMillis()
    if (!sub.isActive || isTrialSubscription(sub.planName) || sub.expiresEpochMs <= now) {
      if (sub.isActive) {
        prefs?.edit()
          ?.remove(KEY_SUB_PLAN_NAME)
          ?.remove(KEY_SUB_EXPIRES_MS)
          ?.apply()
        refreshSubscriptionStatus("None", 0L)
      }
      return false
    }
    return true
  }

  private fun registerNetworkConnectivityObserver(context: Context) {
    if (networkCallbackRegistered) return
    val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
    try {
      val caps = cm.getNetworkCapabilities(cm.activeNetwork)
      if (caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true) {
        scope.launch {
          fetchSubscriptionPackages()
          checkForUpdates(manual = false)
        }
      }
      cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
          scope.launch {
            fetchSubscriptionPackages()
            checkForUpdates(manual = false)
          }
        }
      })
      networkCallbackRegistered = true
    } catch (_: Exception) {}
  }

  suspend fun checkForUpdates(manual: Boolean = false): AppUpdateInfo? {
    val now = System.currentTimeMillis()
    if (!manual && now - lastUpdateCheckMs < 60_000L && _availableUpdate.value == null) {
      return _availableUpdate.value
    }
    if (_isCheckingUpdates.value) return _availableUpdate.value
    _isCheckingUpdates.value = true
    return try {
      val response = B5gAuthApi.instance.checkUpdates(
        appType = "receiver",
        versionCode = BuildConfig.VERSION_CODE,
        versionName = BuildConfig.VERSION_NAME
      )
      lastUpdateCheckMs = System.currentTimeMillis()
      if (response.isSuccessful) {
        val rawBody = response.body()?.string().orEmpty()
        val parsed = AppUpdateChecker.parseUpdateResponse(
          rawJson = rawBody,
          expectedApp = "receiver",
          currentVersionCode = BuildConfig.VERSION_CODE,
          currentVersionName = BuildConfig.VERSION_NAME
        )
        _availableUpdate.value = parsed
        if (parsed != null) {
          val label = parsed.versionName.ifBlank { parsed.versionCode.toString() }
          _updateStatusMessage.value = "Version $label is available"
          if (manual || snoozedUpdateSignature != parsed.versionSignature) {
            _showUpdatePopup.value = true
          }
        } else {
          _showUpdatePopup.value = false
          _updateStatusMessage.value = if (manual) "You are on the latest version (${BuildConfig.VERSION_NAME})" else null
        }
        parsed
      } else {
        if (manual) {
          _updateStatusMessage.value = "Could not check updates (HTTP ${response.code()})"
        }
        null
      }
    } catch (_: Exception) {
      if (manual) {
        _updateStatusMessage.value = "Network error while checking updates"
      }
      null
    } finally {
      _isCheckingUpdates.value = false
    }
  }

  fun dismissUpdatePopupForLater() {
    _availableUpdate.value?.let { snoozedUpdateSignature = it.versionSignature }
    _showUpdatePopup.value = false
  }

  fun isSambazaResponseSuccessful(ussdSuccess: Boolean, responseText: String): Pair<Boolean, String> {
    if (!ussdSuccess) {
      return false to (responseText.ifBlank { "USSD execution failed" })
    }
    val lower = responseText.lowercase(Locale.ROOT)
    val failureIndicators = listOf(
      "insufficient",
      "not enough",
      "low balance",
      "balance is low",
      "failed",
      "unable",
      "invalid",
      "cannot",
      "error",
      "declined",
      "exceeded",
      "not allowed",
      "sorry",
      "try again",
      "unsuccessful",
      "less than"
    )
    val matchedFailure = failureIndicators.firstOrNull { lower.contains(it) }
    return if (matchedFailure != null) {
      false to responseText
    } else {
      true to responseText
    }
  }

  fun activateSubscriptionFromSambaza(plan: SubscriptionPlanDto) {
    val now = System.currentTimeMillis()
    val currentExpires = _subscriptionStatus.value.expiresEpochMs
    val base = maxOf(now, currentExpires)
    val newExpires = base + plan.durationDays * 86_400_000L
    prefs?.edit()
      ?.putString(KEY_SUB_PLAN_NAME, plan.name)
      ?.putLong(KEY_SUB_EXPIRES_MS, newExpires)
      ?.apply()
    refreshSubscriptionStatus(plan.name, newExpires)
    appContext?.let { ctx ->
      B5gEngine.processPendingEligibleTransactions(ctx)
    }
  }

  // --- Receiver Controls & Data ---

  fun toggleReceiverRunning() {
    val newState = !_isReceiverRunning.value
    _isReceiverRunning.value = newState
    prefs?.edit()?.putBoolean(KEY_RUNNING, newState)?.apply()
    val ctx = appContext ?: return
    if (newState) {
      B5gReceiverService.startService(ctx)
      B5gEngine.start(ctx)
    } else {
      B5gEngine.stop()
      B5gReceiverService.stopService(ctx)
    }
  }

  fun updateSettings(newSettings: B5gSettings) {
    val previous = _settings.value
    _settings.value = newSettings
    _connectionStatus.update { it.copy(hostIp = newSettings.hostIpAddress, port = newSettings.hostPort) }
    if (
      previous.lowAirtimeAlarmEnabled != newSettings.lowAirtimeAlarmEnabled ||
      previous.lowAirtimeThreshold != newSettings.lowAirtimeThreshold
    ) {
      com.b5g.engine.B5gAlarmManager.onAlarmSettingsChanged(appContext, newSettings, _airtimeBalance.value)
    }
    val sp = prefs ?: return
    scope.launch(persistDispatcher) {
      try {
        sp.edit().putString(KEY_SETTINGS_JSON, settingsAdapter.toJson(newSettings)).apply()
      } catch (_: Exception) {}
    }
  }

  data class PendingOfferSyncSnapshot(
    val upserts: List<OfferItem>,
    val deletes: List<String>
  )

  fun hasPendingOfferChanges(): Boolean {
    return pendingUpsertOfferIds.isNotEmpty() || pendingDeleteOfferIds.isNotEmpty()
  }

  fun getPendingOfferSyncSnapshot(): PendingOfferSyncSnapshot {
    val localMap = _localOffers.value.associateBy { it.id }
    val syncedMap = _syncedOffers.value.associateBy { it.id }
    val upserts = pendingUpsertOfferIds.mapNotNull { id ->
      localMap[id] ?: syncedMap[id]
    }
    val upsertIdSet = upserts.map { it.id }.toSet()
    val deletes = pendingDeleteOfferIds.filterNot { it in upsertIdSet }
    return PendingOfferSyncSnapshot(upserts = upserts, deletes = deletes)
  }

  private fun offersMatchForSync(a: OfferItem, b: OfferItem): Boolean {
    return a.id == b.id &&
      a.name == b.name &&
      a.category == b.category &&
      a.triggerAmount == b.triggerAmount &&
      a.ussdCode == b.ussdCode &&
      a.isAdvanced == b.isAdvanced &&
      a.limitActiveHours == b.limitActiveHours &&
      a.startTime == b.startTime &&
      a.endTime == b.endTime
  }

  private fun mergeHostOffersPreservingSignatures(
    incoming: List<OfferItem>,
    existingSynced: List<OfferItem>,
    existingLocal: List<OfferItem>
  ): List<OfferItem> {
    val sigById = HashMap<String, com.b5g.model.OfferSignature>()
    existingSynced.forEach { if (it.signature != null) sigById[it.id] = it.signature }
    existingLocal.forEach { if (it.signature != null) sigById[it.id] = it.signature }
    return incoming.map { offer ->
      val preserved = offer.signature ?: sigById[offer.id]
      if (preserved != null) offer.copy(signature = preserved) else offer
    }
  }

  fun acknowledgeOfferSync(
    sentUpserts: Map<String, OfferItem>,
    sentDeleteIds: Set<String>,
    hostOffers: List<OfferItem>,
    hostVersion: Long
  ) {
    val currentLocalMap = _localOffers.value.associateBy { it.id }
    val ackedUpsertIds = mutableSetOf<String>()
    for ((id, sentOffer) in sentUpserts) {
      val currentLocal = currentLocalMap[id]
      if (currentLocal == null || offersMatchForSync(currentLocal, sentOffer)) {
        pendingUpsertOfferIds.remove(id)
        ackedUpsertIds.add(id)
      }
    }
    val ackedDeleteIds = mutableSetOf<String>()
    for (id in sentDeleteIds) {
      if (id !in pendingUpsertOfferIds) {
        pendingDeleteOfferIds.remove(id)
        deletedOfferIds.remove(id)
        ackedDeleteIds.add(id)
      }
    }

    val previousSynced = _syncedOffers.value
    val previousSyncedIds = previousSynced.map { it.id }.toSet()
    val mergedHostOffers = if (hostOffers.isNotEmpty() || hostVersion > 0L) {
      mergeHostOffersPreservingSignatures(hostOffers, previousSynced, _localOffers.value)
    } else {
      previousSynced
    }
    val incomingIds = mergedHostOffers.map { it.id }.toSet()

    var updatedLocal = emptyList<OfferItem>()
    _localOffers.update { current ->
      updatedLocal = current.filterNot { item ->
        when {
          item.id in ackedDeleteIds -> true
          item.id in ackedUpsertIds -> true
          item.id in pendingUpsertOfferIds -> false
          item.id in incomingIds || item.id in previousSyncedIds -> true
          else -> false
        }
      }
      updatedLocal
    }

    if (hostOffers.isNotEmpty() || hostVersion > 0L) {
      offersVersion = hostVersion
      _syncedOffers.value = mergedHostOffers
    }
    recomputeMergedOffers()
    _connectionStatus.update { it.copy(syncedOffersCount = _syncedOffers.value.size) }
    persistOfferState(
      synced = _syncedOffers.value,
      local = updatedLocal,
      version = offersVersion
    )
  }

  fun updateSyncedOffers(offers: List<OfferItem>, version: Long) {
    val previousSynced = _syncedOffers.value
    val previousSyncedIds = previousSynced.map { it.id }.toSet()
    val mergedHostOffers = mergeHostOffersPreservingSignatures(offers, previousSynced, _localOffers.value)
    val incomingIds = mergedHostOffers.map { it.id }.toSet()

    var updatedLocal = emptyList<OfferItem>()
    _localOffers.update { current ->
      updatedLocal = current.filterNot { item ->
        // Remove stale previously-synced local copies on Host edit/delete unless Receiver has an un-pushed change
        item.id !in pendingUpsertOfferIds && (item.id in incomingIds || item.id in previousSyncedIds)
      }
      updatedLocal
    }

    offersVersion = version
    _syncedOffers.value = mergedHostOffers
    recomputeMergedOffers()
    _connectionStatus.update { it.copy(syncedOffersCount = mergedHostOffers.size) }
    persistOfferState(
      synced = mergedHostOffers,
      local = updatedLocal,
      version = version
    )
  }

  fun addOrUpdateLocalOffer(offer: OfferItem) {
    deletedOfferIds.remove(offer.id)
    pendingDeleteOfferIds.remove(offer.id)
    pendingUpsertOfferIds.add(offer.id)

    var updated = emptyList<OfferItem>()
    _localOffers.update { current ->
      val exists = current.any { it.id == offer.id }
      updated = if (exists) current.map { if (it.id == offer.id) offer else it } else listOf(offer) + current
      updated
    }
    var updatedSynced = _syncedOffers.value
    if (updatedSynced.any { it.id == offer.id }) {
      _syncedOffers.update { current ->
        updatedSynced = current.map { if (it.id == offer.id) offer else it }
        updatedSynced
      }
    }
    recomputeMergedOffers()
    persistOfferState(
      synced = updatedSynced,
      local = updated,
      version = offersVersion
    )
    B5gEngine.notifyLocalOfferChanged()
  }

  fun deleteLocalOffer(offerId: String) {
    deleteOffer(offerId)
  }

  fun deleteOffer(offerId: String) {
    pendingUpsertOfferIds.remove(offerId)
    pendingDeleteOfferIds.add(offerId)
    deletedOfferIds.add(offerId)
    var updatedLocal = emptyList<OfferItem>()
    _localOffers.update { current ->
      updatedLocal = current.filterNot { it.id == offerId }
      updatedLocal
    }
    var updatedSynced = emptyList<OfferItem>()
    _syncedOffers.update { current ->
      updatedSynced = current.filterNot { it.id == offerId }
      updatedSynced
    }
    recomputeMergedOffers()
    _connectionStatus.update { it.copy(syncedOffersCount = updatedSynced.size) }
    persistOfferState(
      synced = updatedSynced,
      local = updatedLocal,
      version = offersVersion
    )
    B5gEngine.notifyLocalOfferChanged()
  }

  private fun persistOfferState(
    synced: List<OfferItem>,
    local: List<OfferItem>,
    version: Long
  ) {
    val sp = prefs ?: return
    val deletedCopy = HashSet(deletedOfferIds)
    val pendingUpsertsCopy = HashSet(pendingUpsertOfferIds)
    val pendingDeletesCopy = HashSet(pendingDeleteOfferIds)
    scope.launch(persistDispatcher) {
      try {
        sp.edit()
          .putLong(KEY_OFFERS_VERSION, version)
          .putString(KEY_SYNCED_OFFERS_JSON, offersListAdapter.toJson(synced))
          .putString(KEY_LOCAL_OFFERS_JSON, offersListAdapter.toJson(local))
          .putStringSet(KEY_DELETED_OFFER_IDS, deletedCopy)
          .putStringSet(KEY_PENDING_UPSERT_OFFER_IDS, pendingUpsertsCopy)
          .putStringSet(KEY_PENDING_DELETE_OFFER_IDS, pendingDeletesCopy)
          .apply()
      } catch (_: Exception) {}
    }
  }

  fun toggleOfferEnabled(offerId: String, enabled: Boolean) {
    val disabled = _settings.value.disabledOfferIds.toMutableSet()
    if (enabled) disabled.remove(offerId) else disabled.add(offerId)
    updateSettings(_settings.value.copy(disabledOfferIds = disabled.toList()))
  }

  fun isOfferEnabled(offerId: String): Boolean {
    return offerId !in _settings.value.disabledOfferIds
  }

  private fun saveLocalOffers(list: List<OfferItem>) {
    val sp = prefs ?: return
    scope.launch(persistDispatcher) {
      try {
        sp.edit().putString(KEY_LOCAL_OFFERS_JSON, offersListAdapter.toJson(list)).apply()
      } catch (_: Exception) {}
    }
  }

  private fun recomputeMergedOffers() {
    val localMap = _localOffers.value.associateBy { it.id }
    val syncedWithEdits = _syncedOffers.value
      .filterNot { it.id in deletedOfferIds }
      .map { synced -> localMap[synced.id] ?: synced }
    val syncedIds = syncedWithEdits.map { it.id }.toSet()
    val uniqueLocal = _localOffers.value.filter { it.id !in syncedIds && it.id !in deletedOfferIds }
    _mergedOffers.value = syncedWithEdits + uniqueLocal
  }

  fun tryClaimCommandId(cmdId: String): Boolean {
    if (cmdId.isBlank()) return false
    val added = claimedCommandIds.add(cmdId)
    if (added) {
      val sp = prefs
      if (sp != null) {
        scope.launch(persistDispatcher) {
          sp.edit().putStringSet(KEY_CLAIMED_CMD_IDS, HashSet(claimedCommandIds)).apply()
        }
      }
    }
    return added
  }

  fun isCommissionSmsClaimed(key: String): Boolean = key.isNotBlank() && key in processedCommissionKeys

  fun tryClaimCommissionSmsKey(key: String): Boolean {
    if (key.isBlank()) return false
    val added = processedCommissionKeys.add(key)
    if (added) {
      val sp = prefs
      if (sp != null) {
        val snapshot = if (processedCommissionKeys.size > 600) {
          processedCommissionKeys.toList().takeLast(450).toHashSet()
        } else {
          HashSet(processedCommissionKeys)
        }
        scope.launch(persistDispatcher) {
          sp.edit().putStringSet(KEY_PROCESSED_COMMISSION_KEYS, snapshot).apply()
        }
      }
    }
    return added
  }

  fun addTransaction(tx: ReceiverTransaction) {
    var updated = emptyList<ReceiverTransaction>()
    _transactions.update { current ->
      updated = listOf(tx) + current.filterNot { it.id == tx.id }
      updated
    }
    saveTransactions(updated)
  }

  fun updateTransaction(
    id: String,
    status: TransactionStatus,
    ussdResponse: String = "",
    commissionEarned: Double? = null,
    autoReplySent: Boolean? = null,
    offerName: String? = null,
    ussdCommand: String? = null,
    customerPhone: String? = null,
    rawMessage: String? = null,
    safaricomConfirmationMessage: String? = null
  ) {
    var updated = emptyList<ReceiverTransaction>()
    _transactions.update { current ->
      updated = current.map { tx ->
        if (tx.id == id) {
          tx.copy(
            status = status,
            ussdResponse = ussdResponse.ifBlank { tx.ussdResponse },
            commissionEarned = commissionEarned ?: tx.commissionEarned,
            autoReplySent = autoReplySent ?: tx.autoReplySent,
            offerName = offerName ?: tx.offerName,
            ussdCommand = ussdCommand ?: tx.ussdCommand,
            customerPhone = customerPhone ?: tx.customerPhone,
            rawMessage = rawMessage ?: tx.rawMessage,
            safaricomConfirmationMessage = safaricomConfirmationMessage ?: tx.safaricomConfirmationMessage
          )
        } else {
          tx
        }
      }
      updated
    }
    saveTransactions(updated)
  }

  fun editTransaction(
    id: String,
    customerName: String,
    customerPhone: String,
    offerName: String,
    ussdCommand: String,
    amount: Double,
    status: TransactionStatus? = null,
    ussdResponse: String? = null
  ) {
    val normalizedPhone = normalizeKenyanPhone(customerPhone).ifBlank { customerPhone.trim() }
    var updated = emptyList<ReceiverTransaction>()
    _transactions.update { current ->
      updated = current.map { tx ->
        if (tx.id == id) {
          tx.copy(
            customerName = customerName.trim().ifBlank { tx.customerName },
            customerPhone = normalizedPhone.ifBlank { tx.customerPhone },
            offerName = offerName.trim().ifBlank { tx.offerName },
            ussdCommand = ussdCommand.trim(),
            amount = amount.coerceAtLeast(0.0),
            status = status ?: tx.status,
            ussdResponse = ussdResponse ?: tx.ussdResponse
          )
        } else {
          tx
        }
      }
      updated
    }
    saveTransactions(updated)
  }

  fun deleteTransaction(id: String) {
    deleteTransactions(setOf(id))
  }

  fun deleteTransactions(ids: Set<String>) {
    if (ids.isEmpty()) return
    var updated = emptyList<ReceiverTransaction>()
    _transactions.update { current ->
      val beforeTodaySales = calculateAirtimeUsedToday(current)
      ensureSalesAirtimeAtLeast(beforeTodaySales)
      updated = current.filterNot { it.id in ids }
      updated
    }
    saveTransactions(updated)
  }

  private fun saveTransactions(list: List<ReceiverTransaction>) {
    val sp = prefs ?: return
    val snapshot = list.take(400)
    scope.launch(persistDispatcher) {
      try {
        sp.edit().putString(KEY_TRANSACTIONS_JSON, txListAdapter.toJson(snapshot)).apply()
      } catch (_: Exception) {}
    }
  }

  fun toggleAutoReplyRule(ruleId: String, active: Boolean) {
    var updated = emptyList<AutoReplyRule>()
    _autoReplyRules.update { current ->
      updated = current.map { if (it.id == ruleId) it.copy(isActive = active) else it }
      updated
    }
    saveAutoReplyRules(updated)
  }

  fun saveAutoReplyRule(rule: AutoReplyRule) {
    var updated = emptyList<AutoReplyRule>()
    _autoReplyRules.update { current ->
      val exists = current.any { it.id == rule.id }
      updated = if (exists) current.map { if (it.id == rule.id) rule else it } else listOf(rule) + current
      updated
    }
    saveAutoReplyRules(updated)
  }

  fun deleteAutoReplyRule(ruleId: String) {
    var updated = emptyList<AutoReplyRule>()
    _autoReplyRules.update { current ->
      updated = current.filterNot { it.id == ruleId }
      updated
    }
    saveAutoReplyRules(updated)
  }

  private fun saveAutoReplyRules(list: List<AutoReplyRule>) {
    val sp = prefs ?: return
    scope.launch(persistDispatcher) {
      try {
        sp.edit().putString(KEY_AUTOREPLY_JSON, autoReplyListAdapter.toJson(list)).apply()
      } catch (_: Exception) {}
    }
  }

  fun recordCustomer(phone: String, name: String, offerName: String) {
    val cleanPhone = normalizeKenyanPhone(phone).ifBlank { phone.trim() }
    if (cleanPhone.isBlank() || cleanPhone.contains("*") || cleanPhone.equals("MASKED", ignoreCase = true)) {
      return
    }
    var updated = emptyList<SavedCustomer>()
    _customers.update { current ->
      val existing = current.find { it.phone == cleanPhone }
      updated = if (existing != null) {
        val refreshed = existing.copy(
          name = name.ifBlank { existing.name },
          totalOrders = existing.totalOrders + 1,
          lastOffer = offerName.ifBlank { existing.lastOffer },
          lastSeenMs = System.currentTimeMillis()
        )
        listOf(refreshed) + current.filterNot { it.phone == cleanPhone }
      } else {
        listOf(
          SavedCustomer(
            phone = cleanPhone,
            name = name.ifBlank { cleanPhone },
            totalOrders = 1,
            lastOffer = offerName
          )
        ) + current
      }
      updated
    }
    saveCustomers(updated)
  }

  fun updateCustomer(originalPhone: String, newName: String, newPhone: String) {
    val cleanNewPhone = normalizeKenyanPhone(newPhone).ifBlank { newPhone.trim() }
    if (cleanNewPhone.isBlank()) return
    val cleanName = newName.trim().ifBlank { cleanNewPhone }
    var updated = emptyList<SavedCustomer>()
    _customers.update { current ->
      val existing = current.find { it.phone == originalPhone } ?: current.find { it.phone == cleanNewPhone }
      val edited = (existing ?: SavedCustomer(phone = cleanNewPhone, name = cleanName)).copy(
        phone = cleanNewPhone,
        name = cleanName
      )
      updated = listOf(edited) + current.filterNot { it.phone == originalPhone || it.phone == cleanNewPhone }
      updated
    }
    saveCustomers(updated)
  }

  fun deleteCustomer(phone: String) {
    var updated = emptyList<SavedCustomer>()
    _customers.update { current ->
      updated = current.filterNot { it.phone == phone }
      updated
    }
    saveCustomers(updated)
  }

  private fun saveCustomers(list: List<SavedCustomer>) {
    val sp = prefs ?: return
    scope.launch(persistDispatcher) {
      try {
        sp.edit().putString(KEY_CUSTOMERS_JSON, customersListAdapter.toJson(list)).apply()
      } catch (_: Exception) {}
    }
  }

  fun isBlacklisted(phone: String): Boolean {
    val normalized = normalizeKenyanPhone(phone)
    val raw = phone.trim()
    return _settings.value.blacklistedNumbers.any { entry ->
      val nEntry = normalizeKenyanPhone(entry)
      entry == raw || (normalized.isNotBlank() && nEntry == normalized)
    }
  }

  fun addToBlacklist(phone: String) {
    val clean = normalizeKenyanPhone(phone).ifBlank { phone.trim() }
    if (clean.isBlank()) return
    val current = _settings.value.blacklistedNumbers
    if (clean !in current) {
      updateSettings(_settings.value.copy(blacklistedNumbers = listOf(clean) + current))
    }
  }

  fun removeFromBlacklist(phone: String) {
    updateSettings(
      _settings.value.copy(
        blacklistedNumbers = _settings.value.blacklistedNumbers.filterNot { it == phone }
      )
    )
  }

  fun addAuthorizedSender(sender: String) {
    val clean = sender.trim()
    if (clean.isBlank()) return
    val current = _settings.value.authorizedSenders
    if (current.none { it.equals(clean, ignoreCase = true) }) {
      updateSettings(_settings.value.copy(authorizedSenders = current + clean))
    }
  }

  fun removeAuthorizedSender(sender: String) {
    updateSettings(
      _settings.value.copy(
        authorizedSenders = _settings.value.authorizedSenders.filterNot { it.equals(sender, ignoreCase = true) }
      )
    )
  }

  fun updateConnectionStatus(status: HostConnectionStatus) {
    _connectionStatus.value = status
  }

  fun updateAirtimeBalance(
    balance: Double,
    skipAlarmCheck: Boolean = false,
    skipLiveBalanceCheck: Boolean = false
  ) {
    val clamped = balance.coerceAtLeast(0.0)
    _airtimeBalance.value = clamped
    _airtimeBalanceKnown.value = true
    prefs?.edit()
      ?.putFloat(KEY_AIRTIME_BALANCE, clamped.toFloat())
      ?.putBoolean(KEY_AIRTIME_BALANCE_KNOWN, true)
      ?.apply()
    if (!skipAlarmCheck) {
      com.b5g.engine.B5gAlarmManager.onAirtimeBalanceUpdated(
        context = appContext,
        balance = clamped,
        settings = _settings.value,
        fromRealMeasurement = true,
        skipLiveBalanceCheck = skipLiveBalanceCheck
      )
    }
    if (clamped > 0.0) {
      appContext?.let { ctx ->
        B5gEngine.processPendingCreditTransactions(ctx)
      }
    }
  }

  fun isCreditDepletedFor(requiredAmount: Double): Boolean {
    if (!_airtimeBalanceKnown.value) return false
    val balance = _airtimeBalance.value
    if (balance <= 0.0) return true
    return requiredAmount > 0.0 && balance < requiredAmount
  }

  fun markAirtimeBalanceKnownDepleted(currentBalance: Double? = null) {
    _airtimeBalanceKnown.value = true
    val edit = prefs?.edit()?.putBoolean(KEY_AIRTIME_BALANCE_KNOWN, true)
    if (currentBalance != null) {
      val clamped = currentBalance.coerceAtLeast(0.0)
      _airtimeBalance.value = clamped
      edit?.putFloat(KEY_AIRTIME_BALANCE, clamped.toFloat())
    }
    edit?.apply()
  }

  internal fun clearSubscriptionAndCreditStateForTest() {
    _airtimeBalance.value = 0.0
    _airtimeBalanceKnown.value = false
    prefs?.edit()
      ?.remove(KEY_SUB_PLAN_NAME)
      ?.remove(KEY_SUB_EXPIRES_MS)
      ?.remove(KEY_AIRTIME_BALANCE)
      ?.remove(KEY_AIRTIME_BALANCE_KNOWN)
      ?.apply()
    refreshSubscriptionStatus("None", 0L)
  }

  private fun loadSalesAirtimeUsedToday(
    sp: SharedPreferences,
    loadedTransactions: List<ReceiverTransaction>,
    nowMs: Long = System.currentTimeMillis()
  ) {
    val todayStart = startOfDayMs(nowMs)
    val savedDay = sp.getLong(KEY_SALES_AIRTIME_DAY_MS, 0L)
    val savedUsed = if (savedDay == todayStart) {
      java.lang.Double.longBitsToDouble(sp.getLong(KEY_SALES_AIRTIME_USED_TODAY, 0L))
        .takeIf { it.isFinite() && it >= 0.0 } ?: 0.0
    } else {
      0.0
    }
    val txTodaySum = calculateAirtimeUsedToday(loadedTransactions, nowMs)
    val resolved = maxOf(savedUsed, txTodaySum)
    salesAirtimeDayMs = todayStart
    _airtimeUsedToday.value = resolved
    sp.edit()
      .putLong(KEY_SALES_AIRTIME_DAY_MS, todayStart)
      .putLong(KEY_SALES_AIRTIME_USED_TODAY, java.lang.Double.doubleToRawLongBits(resolved))
      .apply()
  }

  private fun syncSalesAirtimeDay(nowMs: Long = System.currentTimeMillis()): Long {
    val todayStart = startOfDayMs(nowMs)
    if (salesAirtimeDayMs != todayStart) {
      salesAirtimeDayMs = todayStart
      _airtimeUsedToday.value = 0.0
      prefs?.edit()
        ?.putLong(KEY_SALES_AIRTIME_DAY_MS, todayStart)
        ?.putLong(KEY_SALES_AIRTIME_USED_TODAY, java.lang.Double.doubleToRawLongBits(0.0))
        ?.apply()
    }
    return todayStart
  }

  private fun ensureSalesAirtimeAtLeast(minAmount: Double, nowMs: Long = System.currentTimeMillis()) {
    if (minAmount <= 0.0) return
    val todayStart = syncSalesAirtimeDay(nowMs)
    val current = _airtimeUsedToday.value
    if (minAmount > current) {
      _airtimeUsedToday.value = minAmount
      prefs?.edit()
        ?.putLong(KEY_SALES_AIRTIME_DAY_MS, todayStart)
        ?.putLong(KEY_SALES_AIRTIME_USED_TODAY, java.lang.Double.doubleToRawLongBits(minAmount))
        ?.apply()
    }
  }

  fun recordSalesAirtimeUsedToday(amount: Double, nowMs: Long = System.currentTimeMillis()) {
    if (amount <= 0.0 || !amount.isFinite()) return
    val todayStart = syncSalesAirtimeDay(nowMs)
    val next = (_airtimeUsedToday.value + amount).coerceAtLeast(0.0)
    _airtimeUsedToday.value = next
    prefs?.edit()
      ?.putLong(KEY_SALES_AIRTIME_DAY_MS, todayStart)
      ?.putLong(KEY_SALES_AIRTIME_USED_TODAY, java.lang.Double.doubleToRawLongBits(next))
      ?.apply()
  }

  fun resolveAirtimeUsedToday(
    transactions: List<ReceiverTransaction>,
    nowMs: Long = System.currentTimeMillis()
  ): Double {
    val todayStart = syncSalesAirtimeDay(nowMs)
    val txTodaySum = calculateAirtimeUsedToday(transactions, nowMs)
    val ledger = if (salesAirtimeDayMs == todayStart) _airtimeUsedToday.value else 0.0
    return maxOf(ledger, txTodaySum)
  }

  internal fun resetSalesAirtimeUsedTodayForTest(nowMs: Long = System.currentTimeMillis()) {
    val todayStart = startOfDayMs(nowMs)
    salesAirtimeDayMs = todayStart
    _airtimeUsedToday.value = 0.0
    prefs?.edit()
      ?.putLong(KEY_SALES_AIRTIME_DAY_MS, todayStart)
      ?.putLong(KEY_SALES_AIRTIME_USED_TODAY, java.lang.Double.doubleToRawLongBits(0.0))
      ?.apply()
  }

  fun deductAirtimeOnSuccess(amount: Double) {
    if (amount > 0.0) {
      recordSalesAirtimeUsedToday(amount)
    }
    val current = _airtimeBalance.value
    if (current > 0.0) {
      updateAirtimeBalance((current - amount).coerceAtLeast(0.0))
    }
  }

  fun addNoExpiryTokens(count: Int) {
    val next = (_noExpiryTokens.value + count).coerceAtLeast(0)
    _noExpiryTokens.value = next
    prefs?.edit()?.putInt(KEY_NO_EXPIRY_TOKENS, next)?.apply()
  }

  // --- Pure utility helpers ---

  fun normalizeKenyanPhone(raw: String): String {
    if (raw.isEmpty()) return ""
    // Fast-path for already-normalized 10-digit Kenyan numbers (07xxxxxxxx / 01xxxxxxxx)
    if (raw.length == 10 && raw[0] == '0' && (raw[1] == '7' || raw[1] == '1')) {
      var allDigits = true
      for (i in 2 until 10) {
        if (raw[i] !in '0'..'9') {
          allDigits = false
          break
        }
      }
      if (allDigits) return raw
    }
    val clean = raw.replace(NON_DIGIT_PLUS_REGEX, "")
    return when {
      clean.startsWith("+254") && clean.length >= 13 -> "0" + clean.substring(4)
      clean.startsWith("254") && clean.length >= 12 -> "0" + clean.substring(3)
      clean.length == 9 && (clean.startsWith("7") || clean.startsWith("1")) -> "0$clean"
      else -> clean
    }
  }

  data class ParsedMpesa(
    val txCode: String,
    val amount: Double,
    val senderName: String,
    val phone: String,
    val isMasked: Boolean,
    val isTill: Boolean,
    val isPaybill: Boolean
  )

  fun parseMpesaPayment(sender: String, body: String): ParsedMpesa? {
    val normalizedBody = body.replace(Regex("\\s+"), " ").trim()
    if (normalizedBody.isBlank()) return null

    val lower = normalizedBody.lowercase(Locale.ROOT)
    val senderTrimmed = sender.trim()
    val isCommissionOrSafaricomSender = senderTrimmed.contains("safaricom", ignoreCase = true) ||
      senderTrimmed.contains("bingwa", ignoreCase = true) ||
      senderTrimmed.contains("tunukiwa", ignoreCase = true) ||
      senderTrimmed.contains("sambaza", ignoreCase = true) ||
      senderTrimmed in setOf("180", "144", "140", "160", "200", "234", "400", "411", "444", "455", "456", "544", "555", "100", "1313", "2323", "4040", "22122", "22234", "22345", "22444")
    val isCommissionOrFulfillmentMessage = lower.contains("commission") ||
      lower.contains("commision") ||
      lower.contains("for selling") ||
      lower.contains("dear partner") ||
      lower.contains("successfully bought") ||
      lower.contains("successfully purchased") ||
      lower.contains("successfully gifted") ||
      lower.contains("you have bought") ||
      lower.contains("you have purchased") ||
      (lower.contains("earned") && (lower.contains("bundle") || lower.contains("offer") || lower.contains("bingwa") || lower.contains("ksh") || lower.contains("kes") || lower.contains("/="))) ||
      (lower.contains("bonus") && (lower.contains("bingwa") || lower.contains("tunukiwa") || lower.contains("airtime"))) ||
      ((lower.contains("bingwa") || lower.contains("tunukiwa")) && lower.contains("airtime"))
    if (isCommissionOrSafaricomSender || isCommissionOrFulfillmentMessage) return null

    val isMpesaSender = sender.contains("MPESA", ignoreCase = true) ||
      sender.contains("M-PESA", ignoreCase = true) ||
      _settings.value.authorizedSenders.any { it.equals(senderTrimmed, ignoreCase = true) }
    val hasCurrency = normalizedBody.contains("Ksh", ignoreCase = true) ||
      normalizedBody.contains("KES", ignoreCase = true)
    if (!isMpesaSender && !hasCurrency) return null

    val isIncoming = lower.contains("received") || lower.contains("recvd")
    if (!isIncoming) return null

    val txRegex = Regex("\\b([A-Z0-9]{8,12})\\s+Confirmed", RegexOption.IGNORE_CASE)
    val txCode = txRegex.find(normalizedBody)?.groupValues?.get(1)?.uppercase(Locale.ROOT) ?: ""

    val receivedPrefixRegex = Regex(
      "(?:received|recvd)\\s+(?:from\\s+.+?\\s+)?(?:KSh|KES|KSH)\\.?\\s*([0-9,]+(?:\\.[0-9]+)?)",
      RegexOption.IGNORE_CASE
    )
    val receivedSuffixRegex = Regex(
      "(?:KSh|KES|KSH)\\.?\\s*([0-9,]+(?:\\.[0-9]+)?)\\s+(?:received|recvd)",
      RegexOption.IGNORE_CASE
    )
    val genericAmountRegex = Regex("(?:KSh|KES|KSH)\\.?\\s*([0-9,]+(?:\\.[0-9]+)?)", RegexOption.IGNORE_CASE)
    val slashEqRegex = Regex("\\b([0-9,]+(?:\\.[0-9]+)?)\\s*/=")
    val amountMatch = receivedPrefixRegex.find(normalizedBody)
      ?: receivedSuffixRegex.find(normalizedBody)
      ?: genericAmountRegex.find(normalizedBody)
      ?: slashEqRegex.find(normalizedBody)
      ?: return null
    val amount = amountMatch.groupValues[1].replace(",", "").toDoubleOrNull() ?: return null

    val fromPhoneRegex = Regex(
      "(?:from|recvd from)\\s+(.+?)\\s+((?:\\+?254|0)[0-9*Xx]{6,12})(?=\\s|\\.|,|$)",
      RegexOption.IGNORE_CASE
    )
    val fromMatch = fromPhoneRegex.find(normalizedBody)
    val senderNameNoPhone = if (fromMatch == null) {
      Regex("(?:from|recvd from)\\s+(.+?)(?:\\s+on\\s+|\\s+at\\s+|\\.|$)", RegexOption.IGNORE_CASE)
        .find(normalizedBody)?.groupValues?.get(1)?.trim()
    } else null
    val senderName = fromMatch?.groupValues?.get(1)?.trim()
      ?: senderNameNoPhone?.takeIf { it.isNotBlank() }
      ?: "CUSTOMER"

    val rawPhone = (fromMatch?.groupValues?.get(2)?.trim() ?: run {
      Regex("(?:\\+?254|0)[0-9*Xx]{7,12}").find(normalizedBody)?.value ?: ""
    }).replace('x', '*').replace('X', '*')

    if (rawPhone.isBlank() && !isMpesaSender && txCode.isBlank()) return null

    val isMasked = rawPhone.isBlank() || rawPhone.contains("*")
    val phone = when {
      rawPhone.isBlank() -> ""
      rawPhone.contains("*") -> rawPhone
      else -> normalizeKenyanPhone(rawPhone)
    }

    val mainClause = lower
      .substringBefore("new m-pesa balance")
      .substringBefore("new pochi balance")
      .substringBefore("separate personal")
    val isPaybill = mainClause.contains("paybill") ||
      mainClause.contains("for account") ||
      mainClause.contains("account number")
    val isTill = !isPaybill && (
      mainClause.contains("till") ||
        mainClause.contains("buy goods") ||
        lower.contains("new business balance")
      )

    return ParsedMpesa(
      txCode = txCode,
      amount = amount,
      senderName = senderName,
      phone = phone,
      isMasked = isMasked,
      isTill = isTill,
      isPaybill = isPaybill
    )
  }

  data class ParsedCommission(
    val commissionAmount: Double,
    val customerPhone: String = "",
    val rawMessage: String = "",
    val candidatePhones: List<String> = listOfNotNull(customerPhone.takeIf { it.isNotBlank() }),
    val sender: String = ""
  )

  fun isExactSafaricomSenderId(sender: String): Boolean {
    return sender.trim().equals("Safaricom", ignoreCase = true)
  }

  private fun extractSafaricomCandidatePhones(cleanBody: String): List<String> {
    val ordered = LinkedHashSet<String>()

    fun addRawCandidate(raw: String) {
      val trimmed = raw.trim()
      if (trimmed.isBlank()) return
      if (trimmed.contains('*') || trimmed.contains('x', ignoreCase = true)) {
        val cleanedMasked = trimmed.replace('x', '*').replace('X', '*').replace(" ", "").replace("-", "")
        val bodyForValidation = cleanedMasked.removePrefix("+")
        val hasValidPrefix = bodyForValidation.startsWith("2547") ||
          bodyForValidation.startsWith("2541") ||
          bodyForValidation.startsWith("07") ||
          bodyForValidation.startsWith("01") ||
          bodyForValidation.startsWith("7") ||
          bodyForValidation.startsWith("1")
        if (cleanedMasked.contains('*') && hasValidPrefix && bodyForValidation.length in 6..13) {
          ordered.add(cleanedMasked)
        }
      } else {
        val norm = normalizeKenyanPhone(trimmed)
        if (VALID_KENYAN_017_REGEX.matches(norm)) {
          ordered.add(norm)
        }
      }
    }

    // Prioritize phone numbers appearing after recipient prepositions ("for 07...", "for 7...", "for 01...", "for 1...", "for 07******89", etc.)
    SAFARICOM_RECIPIENT_PHONE_REGEX.findAll(cleanBody).forEach { match ->
      addRawCandidate(match.groupValues[1])
    }

    // Any full Kenyan mobile number (+254 / 254 / 07xx / 01xx)
    SAFARICOM_FULL_254_OR_0_REGEX.findAll(cleanBody).forEach { match ->
      addRawCandidate(match.value)
    }

    // Standalone 9-digit Kenyan number without leading 0 or 254 (e.g. 712345678, 112345678, 712 345 678)
    SAFARICOM_FULL_9_REGEX.findAll(cleanBody).forEach { match ->
      addRawCandidate(match.value)
    }

    // Any masked Kenyan phone number (07********, 7********, 01********, 1********, 07******89, 712***678, +2547******89, etc.)
    SAFARICOM_MASKED_PHONE_REGEX.findAll(cleanBody).forEach { match ->
      addRawCandidate(match.value)
    }

    return ordered.toList()
  }

  private fun isLikelySafaricomSender(senderTrimmed: String): Boolean {
    if (senderTrimmed.isEmpty()) return false
    return senderTrimmed in SAFARICOM_SENDER_SHORTCODES ||
      senderTrimmed.contains("safaricom", ignoreCase = true) ||
      senderTrimmed.contains("bingwa", ignoreCase = true) ||
      senderTrimmed.contains("tunukiwa", ignoreCase = true) ||
      senderTrimmed.contains("mpesa", ignoreCase = true) ||
      senderTrimmed.contains("m-pesa", ignoreCase = true) ||
      senderTrimmed.contains("sambaza", ignoreCase = true) ||
      senderTrimmed.equals("saf", ignoreCase = true) ||
      senderTrimmed.equals("safcom", ignoreCase = true) ||
      _settings.value.authorizedSenders.any { it.equals(senderTrimmed, ignoreCase = true) }
  }

  fun parseSafaricomCommissionSms(sender: String, body: String): ParsedCommission? {
    if (body.isBlank()) return null
    val senderTrimmed = sender.trim()
    val isSafaricomSender = isLikelySafaricomSender(senderTrimmed)

    // Ultra-fast zero-regex pre-filter so non-Safaricom inbox SMS are skipped in nanoseconds
    val hasQuickHint = body.contains("commission", ignoreCase = true) ||
      body.contains("commision", ignoreCase = true) ||
      body.contains("bought", ignoreCase = true) ||
      body.contains("purchased", ignoreCase = true) ||
      body.contains("gifted", ignoreCase = true) ||
      body.contains("activated", ignoreCase = true) ||
      body.contains("fulfilled", ignoreCase = true) ||
      body.contains("renewed", ignoreCase = true) ||
      body.contains("allocated", ignoreCase = true) ||
      body.contains("subscribed", ignoreCase = true) ||
      body.contains("confirmed", ignoreCase = true) ||
      body.contains("earned", ignoreCase = true) ||
      body.contains("awarded", ignoreCase = true) ||
      body.contains("bingwa", ignoreCase = true) ||
      body.contains("tunukiwa", ignoreCase = true) ||
      (isSafaricomSender && body.contains("successful", ignoreCase = true))
    if (!hasQuickHint) return null

    val cleanBody = body.replace(WHITESPACE_REGEX, " ").trim()
    if (cleanBody.isBlank()) return null

    val lower = cleanBody.lowercase(Locale.ROOT)
    val looksLikeIncomingMpesaPayment = (lower.contains("received ksh") ||
      lower.contains("recvd") ||
      lower.contains("new m-pesa balance") ||
      lower.contains("new business balance") ||
      lower.contains("new pochi balance")) && !lower.contains("commission")

    val looksLikeOutgoingMpesaTransfer = (lower.contains("sent to ") ||
      lower.contains("paid to ") ||
      lower.contains("withdrawn") ||
      lower.contains("transaction cost")) &&
      !lower.contains("commission") &&
      !lower.contains("bought") &&
      !lower.contains("purchased") &&
      !lower.contains("bundle") &&
      !lower.contains("bingwa") &&
      !lower.contains("tunukiwa")

    val mentionsCommission = lower.contains("commission") ||
      lower.contains("commision") ||
      (lower.contains("earned") && (lower.contains("bundle") || lower.contains("offer") || lower.contains("bingwa") || lower.contains("ksh") || lower.contains("kes") || lower.contains("/="))) ||
      (lower.contains("awarded") && (lower.contains("airtime") || lower.contains("commission") || lower.contains("bingwa"))) ||
      ((lower.contains("bingwa") || lower.contains("tunukiwa")) && (lower.contains("bonus") || lower.contains("incentive") || lower.contains("credited")))

    val candidatePhones = extractSafaricomCandidatePhones(cleanBody)
    val extractedPhone = candidatePhones.firstOrNull().orEmpty()

    if (mentionsCommission && !looksLikeIncomingMpesaPayment) {
      val commissionAmt = extractCommissionAmount(cleanBody)
      if (commissionAmt != null && commissionAmt > 0.0) {
        return ParsedCommission(
          commissionAmount = commissionAmt,
          customerPhone = extractedPhone,
          rawMessage = cleanBody,
          candidatePhones = candidatePhones,
          sender = senderTrimmed
        )
      }
    }

    val hasExplicitBoughtPhrase = lower.contains("successfully bought") ||
      lower.contains("successfully purchased") ||
      lower.contains("successfully gifted") ||
      lower.contains("successfully activated") ||
      lower.contains("successfully fulfilled") ||
      lower.contains("successfully renewed") ||
      lower.contains("successfully subscribed") ||
      lower.contains("successfully allocated") ||
      lower.contains("you have bought") ||
      lower.contains("you have purchased") ||
      lower.contains("you have gifted") ||
      (lower.contains("purchase") && lower.contains("successful"))

    val hasFulfillmentVerb = hasExplicitBoughtPhrase ||
      lower.contains("successfully") ||
      lower.contains("successful") ||
      lower.contains("confirmed") ||
      lower.contains("activated") ||
      lower.contains("fulfilled") ||
      lower.contains("purchased") ||
      lower.contains("bought") ||
      lower.contains("gifted") ||
      lower.contains("renewed") ||
      lower.contains("allocated")

    val hasProductHint = lower.contains("bundle") ||
      lower.contains("offer") ||
      lower.contains("bingwa") ||
      lower.contains("tunukiwa") ||
      lower.contains("minute") ||
      lower.contains("min") ||
      lower.contains("sms") ||
      lower.contains("data") ||
      lower.contains("gb") ||
      lower.contains("mb") ||
      lower.contains("flex") ||
      lower.contains("sambaza") ||
      lower.contains("airtime") ||
      lower.contains("ksh") ||
      lower.contains("sh") ||
      lower.contains("valid") ||
      lower.contains("all in one") ||
      lower.contains("go monthly")

    val isMpesaNamedSender = senderTrimmed.equals("MPESA", ignoreCase = true) ||
      senderTrimmed.equals("M-PESA", ignoreCase = true)

    val isFulfillmentConfirmation = !looksLikeIncomingMpesaPayment &&
      !looksLikeOutgoingMpesaTransfer &&
      candidatePhones.isNotEmpty() &&
      (
        (hasExplicitBoughtPhrase && (!isMpesaNamedSender || hasProductHint)) ||
          (isSafaricomSender && !isMpesaNamedSender && hasFulfillmentVerb && hasProductHint) ||
          (isMpesaNamedSender && hasExplicitBoughtPhrase && hasProductHint)
        )

    if (isFulfillmentConfirmation) {
      return ParsedCommission(
        commissionAmount = 0.0,
        customerPhone = extractedPhone,
        rawMessage = cleanBody,
        candidatePhones = candidatePhones,
        sender = senderTrimmed
      )
    }

    return null
  }

  private fun extractCommissionAmount(cleanBody: String): Double? {
    for (regex in COMMISSION_SPECIFIC_REGEXES) {
      val amt = regex.find(cleanBody)?.groupValues?.getOrNull(1)?.replace(",", "")?.toDoubleOrNull()
      if (amt != null && amt > 0.0) return amt
    }

    val withoutBalanceClause = cleanBody.replace(COMMISSION_BALANCE_CLAUSE_REGEX, " ")
    val currencyAmt = COMMISSION_CURRENCY_REGEX.find(withoutBalanceClause)?.groupValues?.getOrNull(1)?.replace(",", "")?.toDoubleOrNull()
    if (currencyAmt != null && currencyAmt > 0.0) return currencyAmt

    val slashAmt = COMMISSION_SLASH_EQ_REGEX.find(withoutBalanceClause)?.groupValues?.getOrNull(1)?.replace(",", "")?.toDoubleOrNull()
    return slashAmt?.takeIf { it > 0.0 }
  }

  fun splitCustomerName(fullName: String): Pair<String, String> {
    val parts = fullName.trim().split(Regex("\\s+")).filter { it.isNotBlank() }
    val locale = Locale.getDefault()
    return when {
      parts.isEmpty() -> "Customer" to ""
      parts.size == 1 -> parts[0].lowercase(locale).replaceFirstChar { it.titlecase(locale) } to ""
      else -> parts.first().lowercase(locale).replaceFirstChar { it.titlecase(locale) } to
        parts.last().lowercase(locale).replaceFirstChar { it.titlecase(locale) }
    }
  }

  fun formatAutoReplyMessage(
    template: String,
    customerName: String,
    mpesaCode: String,
    amount: Double,
    offerName: String,
    offerPrice: Double,
    phone: String = ""
  ): String {
    val (firstName, surname) = splitCustomerName(customerName)
    val fullName = listOf(firstName, surname).filter { it.isNotBlank() }.joinToString(" ").ifBlank { customerName }
    val amtInt = amount.roundToInt().toString()
    val priceInt = offerPrice.roundToInt().toString()
    return template
      .replace("<firstName>", firstName, ignoreCase = true)
      .replace("<surname>", surname, ignoreCase = true)
      .replace("<name>", fullName, ignoreCase = true)
      .replace("<phone>", phone.ifBlank { "N/A" }, ignoreCase = true)
      .replace("<mpesaCode>", mpesaCode.ifBlank { "N/A" }, ignoreCase = true)
      .replace("<amount>", amtInt, ignoreCase = true)
      .replace("<offerName>", offerName.ifBlank { "Offer" }, ignoreCase = true)
      .replace("<offerPrice>", priceInt, ignoreCase = true)
  }

  fun formatCustomerSmsMessage(template: String, customer: SavedCustomer): String {
    val (firstName, surname) = splitCustomerName(customer.name)
    val fullName = listOf(firstName, surname).filter { it.isNotBlank() }.joinToString(" ")
    return template
      .replace("<firstName>", firstName, ignoreCase = true)
      .replace("<surname>", surname, ignoreCase = true)
      .replace("<name>", fullName.ifBlank { customer.name }, ignoreCase = true)
      .replace("<phone>", customer.phone, ignoreCase = true)
      .replace("<lastOffer>", customer.lastOffer.ifBlank { "Offer" }, ignoreCase = true)
  }

  fun calculateAirtimeUsedToday(
    transactions: List<ReceiverTransaction>,
    nowMs: Long = System.currentTimeMillis()
  ): Double {
    val startOfDay = startOfDayMs(nowMs)
    return transactions
      .filter {
        it.timestampMs >= startOfDay &&
          (it.status == TransactionStatus.SUCCESSFUL || it.status == TransactionStatus.AWAITING_COMMISSION)
      }
      .sumOf { it.amount }
  }

  fun isDataOfferForPataTwice(
    tx: ReceiverTransaction,
    offers: List<OfferItem> = _mergedOffers.value
  ): Boolean {
    tx.offerCategory?.let { return it == OfferCategory.DATA }

    val cleanOfferName = tx.offerName.trim()
    if (cleanOfferName.isNotBlank()) {
      val exactMatches = offers.filter {
        it.name.trim().equals(cleanOfferName, ignoreCase = true)
      }
      if (exactMatches.isNotEmpty()) {
        val amountMatch = if (tx.amount > 0.0) {
          exactMatches.firstOrNull { kotlin.math.abs(it.triggerAmount - tx.amount) < 0.01 }
        } else {
          null
        }
        return (amountMatch ?: exactMatches.first()).category == OfferCategory.DATA
      }
    }

    val lowerName = cleanOfferName.lowercase(Locale.ROOT)
    if (lowerName.contains("tunukiwa")) return false
    if (PATA_TWICE_SMS_REGEX.containsMatchIn(lowerName)) return false
    if (PATA_TWICE_VOICE_REGEX.containsMatchIn(lowerName) ||
      PATA_TWICE_NUM_MINS_REGEX.containsMatchIn(lowerName)
    ) {
      return false
    }
    if (PATA_TWICE_DATA_REGEX.containsMatchIn(lowerName) ||
      PATA_TWICE_DATA_SIZE_REGEX.containsMatchIn(lowerName)
    ) {
      return true
    }

    if (tx.amount > 0.0) {
      val byAmount = offers.filter { kotlin.math.abs(it.triggerAmount - tx.amount) < 0.01 }
      if (byAmount.isNotEmpty()) {
        return byAmount.all { it.category == OfferCategory.DATA }
      }
    }

    return false
  }

  fun pataTwicePhonesToday(
    transactions: List<ReceiverTransaction>,
    nowMs: Long = System.currentTimeMillis(),
    offers: List<OfferItem> = _mergedOffers.value
  ): Set<String> {
    val startOfDay = startOfDayMs(nowMs)
    return transactions
      .asSequence()
      .filter {
        it.timestampMs >= startOfDay &&
          it.status != TransactionStatus.FAILED &&
          it.status != TransactionStatus.ERROR &&
          it.status != TransactionStatus.UNMATCHED &&
          isDataOfferForPataTwice(it, offers)
      }
      .map { normalizeKenyanPhone(it.customerPhone).ifBlank { it.customerPhone.trim() } }
      .filter { it.isNotBlank() && !it.contains("*") }
      .groupingBy { it }
      .eachCount()
      .filterValues { count -> count >= 2 }
      .keys
  }

  fun calculatePataTwiceCount(
    transactions: List<ReceiverTransaction>,
    nowMs: Long = System.currentTimeMillis(),
    offers: List<OfferItem> = _mergedOffers.value
  ): Int {
    return pataTwicePhonesToday(transactions, nowMs, offers).size
  }

  fun startOfDayMs(nowMs: Long = System.currentTimeMillis()): Long {
    return Calendar.getInstance().apply {
      timeInMillis = nowMs
      set(Calendar.HOUR_OF_DAY, 0)
      set(Calendar.MINUTE, 0)
      set(Calendar.SECOND, 0)
      set(Calendar.MILLISECOND, 0)
    }.timeInMillis
  }

  fun calculateWeeklyCommission(
    transactions: List<ReceiverTransaction>,
    nowMs: Long = System.currentTimeMillis()
  ): List<DayCommission> {
    val dayNames = listOf("Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat")
    val totals = DoubleArray(7) { 0.0 }
    val startOfWeek = Calendar.getInstance().apply {
      timeInMillis = nowMs
      set(Calendar.DAY_OF_WEEK, Calendar.SUNDAY)
      set(Calendar.HOUR_OF_DAY, 0)
      set(Calendar.MINUTE, 0)
      set(Calendar.SECOND, 0)
      set(Calendar.MILLISECOND, 0)
    }.timeInMillis
    val cal = Calendar.getInstance()
    for (tx in transactions) {
      if (tx.timestampMs >= startOfWeek && tx.status == TransactionStatus.SUCCESSFUL) {
        cal.timeInMillis = tx.timestampMs
        val dow = (cal.get(Calendar.DAY_OF_WEEK) - Calendar.SUNDAY).coerceIn(0, 6)
        totals[dow] += tx.commissionEarned
      }
    }
    return dayNames.mapIndexed { idx, label -> DayCommission(label, totals[idx]) }
  }

  fun matchesTransactionSearch(tx: ReceiverTransaction, query: String): Boolean {
    val q = query.trim()
    if (q.isBlank()) return true

    if (tx.customerName.contains(q, ignoreCase = true) ||
      tx.customerPhone.contains(q, ignoreCase = true) ||
      tx.offerName.contains(q, ignoreCase = true) ||
      tx.txCode.contains(q, ignoreCase = true) ||
      tx.rawMessage.contains(q, ignoreCase = true)
    ) {
      return true
    }

    val qDigits = q.filter { it.isDigit() }
    if (qDigits.length >= 4) {
      val qNormalized = normalizeKenyanPhone(qDigits).filter { it.isDigit() }
      val txPhoneNormalized = normalizeKenyanPhone(tx.customerPhone).filter { it.isDigit() }
      val txPhoneRaw = tx.customerPhone.filter { it.isDigit() }
      val qTail = qNormalized.removePrefix("0")
      if (txPhoneNormalized.contains(qNormalized) ||
        txPhoneRaw.contains(qDigits) ||
        (qTail.length >= 4 && txPhoneNormalized.contains(qTail))
      ) {
        return true
      }
    }
    return false
  }

  fun filterTransactions(
    transactions: List<ReceiverTransaction>,
    statusFilter: TransactionFilter,
    dateFilter: DateFilter,
    query: String,
    nowMs: Long = System.currentTimeMillis()
  ): List<ReceiverTransaction> {
    val todayStart = startOfDayMs(nowMs)
    val yesterdayStart = todayStart - 86_400_000L
    val sevenDaysStart = todayStart - 6 * 86_400_000L
    val thirtyDaysStart = todayStart - 29 * 86_400_000L
    val pataTwicePhones = if (statusFilter == TransactionFilter.PATA_TWICE) {
      pataTwicePhonesToday(transactions, nowMs)
    } else {
      emptySet()
    }

    return transactions.filter { tx ->
      val matchesStatus = when (statusFilter) {
        TransactionFilter.LIVE, TransactionFilter.ALL -> true
        TransactionFilter.SUCCESSFUL -> tx.status == TransactionStatus.SUCCESSFUL
        TransactionFilter.AWAITING_COMMISSION -> tx.status == TransactionStatus.AWAITING_COMMISSION
        TransactionFilter.PATA_TWICE -> {
          if (tx.timestampMs < todayStart ||
            tx.status == TransactionStatus.FAILED ||
            tx.status == TransactionStatus.ERROR ||
            tx.status == TransactionStatus.UNMATCHED
          ) {
            false
          } else {
            val normalizedPhone = normalizeKenyanPhone(tx.customerPhone).ifBlank { tx.customerPhone.trim() }
            normalizedPhone in pataTwicePhones && isDataOfferForPataTwice(tx)
          }
        }
        TransactionFilter.FAILED -> tx.status == TransactionStatus.FAILED
        TransactionFilter.PENDING -> tx.status == TransactionStatus.PENDING
        TransactionFilter.UNMATCHED -> tx.status == TransactionStatus.UNMATCHED
        TransactionFilter.SCHEDULED -> tx.status == TransactionStatus.SCHEDULED
        TransactionFilter.SITELINK -> tx.source.contains("Hotspot", ignoreCase = true) ||
          tx.source.contains("SiteLink", ignoreCase = true) ||
          tx.source.contains("Portal", ignoreCase = true) ||
          tx.status == TransactionStatus.SITELINK
        TransactionFilter.ERROR -> tx.status == TransactionStatus.ERROR || tx.status == TransactionStatus.FAILED
      }
      val matchesDate = when (dateFilter) {
        DateFilter.TODAY -> tx.timestampMs >= todayStart
        DateFilter.YESTERDAY -> tx.timestampMs in yesterdayStart until todayStart
        DateFilter.LAST_7_DAYS -> tx.timestampMs >= sevenDaysStart
        DateFilter.LAST_30_DAYS -> tx.timestampMs >= thirtyDaysStart
      }
      val matchesQuery = matchesTransactionSearch(tx, query)
      matchesStatus && matchesDate && matchesQuery
    }
  }

  enum class CustomerPurchaseFilter(val label: String) {
    TODAY("Today"),
    YESTERDAY("Yesterday"),
    DAYS_7("7 days"),
    DAYS_30("30 days"),
    ALL_TIME("All time")
  }

  data class CustomerPurchaseStats(
    val totalBoughtAllTime: Int,
    val lastPurchaseRelative: String,
    val boughtCount: Int,
    val spentTotal: Double,
    val failedCount: Int,
    val buysMostLabel: String?,
    val filteredPurchases: List<ReceiverTransaction>
  )

  fun computeCustomerPurchaseStats(
    currentTx: ReceiverTransaction,
    allTransactions: List<ReceiverTransaction>,
    filter: CustomerPurchaseFilter,
    nowMs: Long = System.currentTimeMillis()
  ): CustomerPurchaseStats {
    val targetNormPhone = normalizeKenyanPhone(currentTx.customerPhone)
      .takeIf { it.isNotBlank() && !it.contains("*") && !it.equals("MASKED", ignoreCase = true) }
    val targetName = currentTx.customerName.trim()
      .takeIf { it.isNotBlank() && !it.equals("Customer", ignoreCase = true) }

    val allCustomerTxs = allTransactions.filter { other ->
      if (targetNormPhone != null) {
        normalizeKenyanPhone(other.customerPhone) == targetNormPhone
      } else if (targetName != null) {
        other.customerName.trim().equals(targetName, ignoreCase = true)
      } else {
        other.id == currentTx.id
      }
    }.sortedByDescending { it.timestampMs }

    val totalBoughtAllTime = allCustomerTxs.count {
      it.status == TransactionStatus.SUCCESSFUL || it.status == TransactionStatus.AWAITING_COMMISSION
    }
    val lastTimestamp = allCustomerTxs.maxOfOrNull { it.timestampMs } ?: currentTx.timestampMs
    val lastRelative = formatRelativeTime(lastTimestamp, nowMs)

    val todayStart = startOfDayMs(nowMs)
    val yesterdayStart = todayStart - 86_400_000L
    val sevenDaysStart = todayStart - 6 * 86_400_000L
    val thirtyDaysStart = todayStart - 29 * 86_400_000L

    val filtered = allCustomerTxs.filter { item ->
      when (filter) {
        CustomerPurchaseFilter.TODAY -> item.timestampMs >= todayStart
        CustomerPurchaseFilter.YESTERDAY -> item.timestampMs in yesterdayStart until todayStart
        CustomerPurchaseFilter.DAYS_7 -> item.timestampMs >= sevenDaysStart
        CustomerPurchaseFilter.DAYS_30 -> item.timestampMs >= thirtyDaysStart
        CustomerPurchaseFilter.ALL_TIME -> true
      }
    }

    val boughtItems = filtered.filter {
      it.status == TransactionStatus.SUCCESSFUL || it.status == TransactionStatus.AWAITING_COMMISSION
    }
    val failedCount = filtered.count {
      it.status == TransactionStatus.FAILED || it.status == TransactionStatus.ERROR
    }
    val spentTotal = boughtItems.sumOf { it.amount }
    val mostBought = boughtItems
      .filter { it.offerName.isNotBlank() }
      .groupingBy { it.offerName }
      .eachCount()
      .maxByOrNull { it.value }
    val buysMostLabel = mostBought?.let { "${it.key} (${it.value}x)" }

    return CustomerPurchaseStats(
      totalBoughtAllTime = totalBoughtAllTime,
      lastPurchaseRelative = lastRelative,
      boughtCount = boughtItems.size,
      spentTotal = spentTotal,
      failedCount = failedCount,
      buysMostLabel = buysMostLabel,
      filteredPurchases = filtered
    )
  }

  fun isGiftTransaction(tx: ReceiverTransaction): Boolean {
    return tx.source.equals("Quick Dial", ignoreCase = true) ||
      tx.source.contains("gift", ignoreCase = true) ||
      tx.txCode.equals("QUICKDIAL", ignoreCase = true) ||
      tx.txCode.equals("GIFT", ignoreCase = true) ||
      tx.rawMessage.trim().equals("GIFT", ignoreCase = true)
  }

  fun detectMpesaFormat(tx: ReceiverTransaction): String {
    if (isGiftTransaction(tx)) return "Gift"
    val lower = tx.rawMessage.lowercase(Locale.ROOT)
    val mainClause = lower
      .substringBefore("new m-pesa balance")
      .substringBefore("new pochi balance")
      .substringBefore("separate personal")
    return when {
      mainClause.contains("paybill") || mainClause.contains("for account") || mainClause.contains("account number") -> "Paybill"
      mainClause.contains("till") || mainClause.contains("buy goods") || lower.contains("new business balance") -> "Till"
      mainClause.contains("pochi") -> "Pochi"
      lower.contains("confirmed") || lower.contains("received") -> "M-PESA"
      else -> tx.source.ifBlank { "Direct" }
    }
  }

  fun formatTransactionDateTime(timestampMs: Long, nowMs: Long = System.currentTimeMillis()): String {
    val todayStart = startOfDayMs(nowMs)
    val yesterdayStart = todayStart - 86_400_000L
    val date = Date(timestampMs)
    val timeFormat = TIME_FORMAT_LOCAL.get() ?: SimpleDateFormat("hh:mm a", Locale.getDefault())
    val timePart = timeFormat.format(date).lowercase(Locale.getDefault())
    return when {
      timestampMs >= todayStart -> "Today, $timePart"
      timestampMs >= yesterdayStart -> "Yesterday, $timePart"
      else -> {
        val dateFormat = DATE_FORMAT_LOCAL.get() ?: SimpleDateFormat("dd MMM yyyy", Locale.getDefault())
        "${dateFormat.format(date)}, $timePart"
      }
    }
  }

  fun formatRelativeTime(timestampMs: Long, nowMs: Long = System.currentTimeMillis()): String {
    val diffSec = ((nowMs - timestampMs) / 1000L).coerceAtLeast(0L)
    return when {
      diffSec < 60 -> "Just now"
      diffSec < 3600 -> "${diffSec / 60}min ago"
      diffSec < 86_400 -> "${diffSec / 3600}hr ago"
      else -> "${diffSec / 86_400}d ago"
    }
  }
}
