package com.b5g.ui.screens

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import coil.compose.AsyncImage
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import com.b5g.data.B5gRepository
import com.b5g.engine.B5gAlarmManager
import com.b5g.model.B5gScreen
import com.b5g.service.B5gReceiverService
import com.b5g.service.B5gUssdAccessibilityBridge
import com.b5g.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class RealSimInfo(
  val slotIndex: Int,
  val subscriptionId: Int,
  val label: String,
  val shortSlotLabel: String
)

private val SIM_SLOT_REGEX = Regex("(?:Slot|SIM)\\s*(\\d+)", RegexOption.IGNORE_CASE)

private fun matchesSimSlotLabel(real: RealSimInfo, savedLabel: String): Boolean {
  if (savedLabel.isBlank()) return false
  if (real.label.equals(savedLabel, ignoreCase = true) || real.shortSlotLabel.equals(savedLabel, ignoreCase = true)) {
    return true
  }
  val realSlot = (real.slotIndex + 1).toString()
  val savedSlot = SIM_SLOT_REGEX.find(savedLabel)?.groupValues?.getOrNull(1)
  return savedSlot != null && realSlot == savedSlot
}

private fun resolveSelectedSimsForDevice(
  currentSelection: List<String>,
  realSims: List<RealSimInfo>
): Set<String> {
  if (realSims.isEmpty()) return emptySet()
  val matched = currentSelection.mapNotNull { saved ->
    realSims.firstOrNull { real -> matchesSimSlotLabel(real, saved) }?.label
  }.toSet()
  return if (matched.isNotEmpty()) matched else setOf(realSims.first().label)
}

@SuppressLint("MissingPermission")
fun queryRealSimCards(context: Context): List<RealSimInfo> {
  val sims = mutableListOf<RealSimInfo>()
  try {
    if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) {
      return emptyList()
    }
    val subscriptionManager = context.getSystemService(Context.TELEPHONY_SUBSCRIPTION_SERVICE) as? SubscriptionManager
      ?: return emptyList()
    val telephonyManager = context.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
    val infoList = subscriptionManager.activeSubscriptionInfoList.orEmpty()
    val seenSlots = mutableSetOf<Int>()
    for (info in infoList.sortedBy { it.simSlotIndex }) {
      val slotIndex = info.simSlotIndex
      if (slotIndex < 0) continue
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && info.isOpportunistic) continue
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && telephonyManager != null) {
        val simState = telephonyManager.getSimState(slotIndex)
        if (simState == TelephonyManager.SIM_STATE_ABSENT || simState == TelephonyManager.SIM_STATE_UNKNOWN) {
          continue
        }
      }
      if (!seenSlots.add(slotIndex)) continue
      val carrier = info.carrierName?.toString()?.trim()?.takeIf { it.isNotBlank() }
        ?: info.displayName?.toString()?.trim()?.takeIf { it.isNotBlank() }
        ?: "SIM ${slotIndex + 1}"
      val shortLabel = "SIM ${slotIndex + 1}"
      sims.add(
        RealSimInfo(
          slotIndex = slotIndex,
          subscriptionId = info.subscriptionId,
          label = "$carrier (Slot ${slotIndex + 1})",
          shortSlotLabel = shortLabel
        )
      )
    }
  } catch (_: Exception) {}
  return sims
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun B5gSettingsScreen(
  onBack: () -> Unit,
  onNavigate: (B5gScreen) -> Unit
) {
  val context = LocalContext.current
  val lifecycleOwner = LocalLifecycleOwner.current
  val settings by B5gRepository.settings.collectAsState()

  var selectedSims by remember(settings) { mutableStateOf(settings.paymentReceiveSims.toSet()) }
  var processMpesa by remember(settings) { mutableStateOf(settings.processMpesa) }
  var processTill by remember(settings) { mutableStateOf(settings.processTill) }
  var processPaybill by remember(settings) { mutableStateOf(settings.processPaybill) }
  var processHostHotspot by remember(settings) { mutableStateOf(settings.processHostHotspot) }
  var autoSaveContacts by remember(settings) { mutableStateOf(settings.autoSaveContacts) }
  var autoMatchMasked by remember(settings) { mutableStateOf(settings.autoMatchMaskedViaCallsAndSms) }
  var b5gPortalEnabled by remember(settings) { mutableStateOf(settings.b5gPortalEnabled) }
  var engageBotEnabled by remember(settings) { mutableStateOf(settings.engageBotEnabled) }
  var avatarUrl by remember(settings) { mutableStateOf(settings.avatarUrl) }
  var selectedFont by remember(settings) { mutableStateOf(settings.appFont) }
  var lowAirtimeAlarmEnabled by remember(settings) { mutableStateOf(settings.lowAirtimeAlarmEnabled) }
  var lowAirtimeThresholdStr by remember {
    mutableStateOf(
      if (settings.lowAirtimeThreshold % 1.0 == 0.0) {
        settings.lowAirtimeThreshold.toInt().toString()
      } else {
        settings.lowAirtimeThreshold.toString()
      }
    )
  }
  val isAlarmRinging by B5gAlarmManager.isAlarmRinging.collectAsState()
  val currentAirtimeBalance by B5gRepository.airtimeBalance.collectAsState()
  var showEditNameDialog by remember { mutableStateOf(false) }
  var editNameInput by remember(settings.deviceDisplayName) { mutableStateOf(settings.deviceDisplayName) }

  fun checkSmsGranted(): Boolean {
    return ContextCompat.checkSelfPermission(context, Manifest.permission.RECEIVE_SMS) == PackageManager.PERMISSION_GRANTED &&
      ContextCompat.checkSelfPermission(context, Manifest.permission.READ_SMS) == PackageManager.PERMISSION_GRANTED
  }

  fun checkSendSmsGranted(): Boolean {
    return ContextCompat.checkSelfPermission(context, Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED
  }

  fun checkContactsGranted(): Boolean {
    return ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED &&
      ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_CONTACTS) == PackageManager.PERMISSION_GRANTED
  }

  fun checkPhoneStateGranted(): Boolean {
    return ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED
  }

  fun checkPhoneCallGranted(): Boolean {
    return checkPhoneStateGranted() &&
      ContextCompat.checkSelfPermission(context, Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED
  }

  fun checkCameraGranted(): Boolean {
    return ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
  }

  fun checkNotificationsGranted(): Boolean {
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
      ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    } else {
      true
    }
  }

  fun checkBatteryUnrestricted(): Boolean {
    val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return true
    return pm.isIgnoringBatteryOptimizations(context.packageName)
  }

  var hasSms by remember { mutableStateOf(checkSmsGranted()) }
  var hasSendSms by remember { mutableStateOf(checkSendSmsGranted()) }
  var hasContacts by remember { mutableStateOf(checkContactsGranted()) }
  var hasPhoneState by remember { mutableStateOf(checkPhoneStateGranted()) }
  var hasPhoneCall by remember { mutableStateOf(checkPhoneCallGranted()) }
  var hasCamera by remember { mutableStateOf(checkCameraGranted()) }
  var hasNotifications by remember { mutableStateOf(checkNotificationsGranted()) }
  var hasBatteryUnrestricted by remember { mutableStateOf(checkBatteryUnrestricted()) }
  var hasAccessibility by remember { mutableStateOf(B5gUssdAccessibilityBridge.isAccessibilityEnabled(context)) }
  val settingsScope = rememberCoroutineScope()
  var realSims by remember { mutableStateOf<List<RealSimInfo>>(emptyList()) }

  LaunchedEffect(Unit) {
    val loaded = withContext(Dispatchers.IO) { queryRealSimCards(context) }
    realSims = loaded
  }

  LaunchedEffect(realSims) {
    if (realSims.isNotEmpty()) {
      val resolved = resolveSelectedSimsForDevice(
        currentSelection = settings.paymentReceiveSims,
        realSims = realSims
      )
      val currentExec = settings.executionSim.trim()
      val isSystemDefault = currentExec.equals("System Default", ignoreCase = true)
      val matchedExecSim = realSims.firstOrNull { matchesSimSlotLabel(it, currentExec) }
      val resolvedExecSim = when {
        isSystemDefault -> "System Default"
        matchedExecSim != null -> matchedExecSim.label
        else -> realSims.first().label
      }
      if (resolved != selectedSims || resolvedExecSim != settings.executionSim) {
        selectedSims = resolved
        B5gRepository.updateSettings(
          settings.copy(
            paymentReceiveSims = resolved.toList(),
            executionSim = resolvedExecSim
          )
        )
      }
    }
  }

  fun refreshPermissionStates() {
    hasSms = checkSmsGranted()
    hasSendSms = checkSendSmsGranted()
    hasContacts = checkContactsGranted()
    hasPhoneState = checkPhoneStateGranted()
    hasPhoneCall = checkPhoneCallGranted()
    hasCamera = checkCameraGranted()
    hasNotifications = checkNotificationsGranted()
    hasBatteryUnrestricted = checkBatteryUnrestricted()
    hasAccessibility = B5gUssdAccessibilityBridge.isAccessibilityEnabled(context)
    settingsScope.launch {
      val loaded = withContext(Dispatchers.IO) { queryRealSimCards(context) }
      realSims = loaded
    }
    if (hasNotifications && B5gRepository.isReceiverRunning.value) {
      B5gReceiverService.startService(context)
    }
  }

  val permissionLauncher = rememberLauncherForActivityResult(
    contract = ActivityResultContracts.RequestMultiplePermissions()
  ) { _ ->
    refreshPermissionStates()
  }

  val batteryLauncher = rememberLauncherForActivityResult(
    contract = ActivityResultContracts.StartActivityForResult()
  ) {
    refreshPermissionStates()
  }

  DisposableEffect(lifecycleOwner) {
    val observer = LifecycleEventObserver { _, event ->
      if (event == Lifecycle.Event.ON_RESUME) {
        refreshPermissionStates()
      }
    }
    lifecycleOwner.lifecycle.addObserver(observer)
    onDispose {
      lifecycleOwner.lifecycle.removeObserver(observer)
    }
  }

  fun persistSettings(
    sims: Set<String> = selectedSims,
    execSim: String = settings.executionSim,
    replySim: String = settings.autoReplySim,
    mpesa: Boolean = processMpesa,
    till: Boolean = processTill,
    paybill: Boolean = processPaybill,
    hotspot: Boolean = processHostHotspot,
    saveContacts: Boolean = autoSaveContacts,
    matchMasked: Boolean = autoMatchMasked,
    b5gPortal: Boolean = b5gPortalEnabled,
    engageBot: Boolean = engageBotEnabled,
    avatar: String = avatarUrl,
    font: String = selectedFont,
    lowAirtimeEnabled: Boolean = lowAirtimeAlarmEnabled,
    lowAirtimeThresh: Double = lowAirtimeThresholdStr.toDoubleOrNull()?.coerceAtLeast(1.0)
      ?: settings.lowAirtimeThreshold
  ) {
    B5gRepository.updateSettings(
      settings.copy(
        paymentReceiveSims = sims.toList(),
        executionSim = execSim,
        autoReplySim = replySim,
        processMpesa = mpesa,
        processTill = till,
        processPaybill = paybill,
        processHostHotspot = hotspot,
        autoSaveContacts = saveContacts,
        autoMatchMaskedViaCallsAndSms = matchMasked,
        b5gPortalEnabled = b5gPortal,
        engageBotEnabled = engageBot,
        avatarUrl = avatar,
        appFont = font,
        lowAirtimeAlarmEnabled = lowAirtimeEnabled,
        lowAirtimeThreshold = lowAirtimeThresh
      )
    )
  }

  LaunchedEffect(lowAirtimeThresholdStr) {
    kotlinx.coroutines.delay(450L)
    val parsed = lowAirtimeThresholdStr.toDoubleOrNull()
    if (parsed != null && parsed > 0.0 && parsed != settings.lowAirtimeThreshold) {
      persistSettings(lowAirtimeThresh = parsed)
    }
  }

  val photoPickerLauncher = rememberLauncherForActivityResult(
    contract = ActivityResultContracts.PickVisualMedia()
  ) { uri ->
    if (uri != null) {
      avatarUrl = uri.toString()
      persistSettings(avatar = avatarUrl)
    }
  }

  Scaffold(
    topBar = {
      TopAppBar(
        title = { Text("Settings", color = TextPrimary) },
        navigationIcon = {
          IconButton(onClick = onBack, modifier = Modifier.minimumInteractiveComponentSize()) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = TextPrimary)
          }
        },
        colors = TopAppBarDefaults.topAppBarColors(containerColor = DarkBackground)
      )
    },
    containerColor = DarkBackground
  ) { padding ->
    LazyColumn(
      modifier = Modifier
        .fillMaxSize()
        .padding(padding),
      contentPadding = PaddingValues(16.dp),
      verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
      // Profile / Receiver Card matching Host
      item(key = "settings_profile", contentType = "settings_card") {
      Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = DarkSurface),
        modifier = Modifier.fillMaxWidth()
      ) {
        Row(
          modifier = Modifier.padding(16.dp),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(16.dp)
        ) {
          Box(
            modifier = Modifier
              .size(64.dp)
              .clip(CircleShape)
              .background(DarkSurfaceVariant),
            contentAlignment = Alignment.Center
          ) {
            if (avatarUrl.isNotBlank()) {
              AsyncImage(
                model = avatarUrl,
                contentDescription = "Device Avatar",
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
              )
            } else {
              Icon(Icons.Default.Person, contentDescription = null, tint = TextSecondary, modifier = Modifier.size(36.dp))
            }
          }
          Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.weight(1f)) {
            Row(
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
              Text(
                text = settings.deviceDisplayName,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = TextPrimary,
                modifier = Modifier.weight(1f, fill = false)
              )
              IconButton(
                onClick = { showEditNameDialog = true },
                modifier = Modifier
                  .minimumInteractiveComponentSize()
                  .testTag("b5g_edit_device_name_button")
              ) {
                Icon(Icons.Default.Edit, contentDescription = "Edit Name", tint = PrimaryGreen, modifier = Modifier.size(18.dp))
              }
            }
            Text(text = "B5G Device • ${B5gRepository.deviceId.take(14)}", style = MaterialTheme.typography.bodySmall, color = TextSecondary)
            OutlinedButton(
              onClick = {
                photoPickerLauncher.launch(
                  PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                )
              },
              shape = RoundedCornerShape(8.dp),
              contentPadding = PaddingValues(horizontal = 12.dp, vertical = 2.dp),
              modifier = Modifier.minimumInteractiveComponentSize()
            ) {
              Icon(Icons.Default.Upload, contentDescription = null, modifier = Modifier.size(14.dp))
              Spacer(modifier = Modifier.width(4.dp))
              Text("Edit", style = MaterialTheme.typography.labelSmall)
            }
          }
        }
      }
      }

      // USSD Execution SIM Card (Always visible so user can choose USSD SIM anytime)
      item(key = "settings_ussd_sim", contentType = "settings_card") {
      Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = DarkSurface),
        modifier = Modifier.fillMaxWidth()
      ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
          ) {
            Row(
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
              Icon(Icons.Default.Dialpad, contentDescription = null, tint = PrimaryGreen, modifier = Modifier.size(18.dp))
              Text(text = "USSD EXECUTION SIM", style = MaterialTheme.typography.labelMedium, color = TextSecondary)
            }
            Surface(
              shape = RoundedCornerShape(8.dp),
              color = PrimaryGreen.copy(alpha = 0.16f)
            ) {
              Text(
                text = settings.executionSim.ifBlank { "SIM 1" },
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                color = PrimaryGreen,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
              )
            }
          }

          Text(
            text = "Choose which SIM card runs bundle USSD codes, Quick Dial, *144# balance checks, and Sambaza subscriptions:",
            style = MaterialTheme.typography.bodySmall,
            color = TextSecondary
          )

          if (realSims.isNotEmpty()) {
            realSims.forEach { sim ->
              val isExec = matchesSimSlotLabel(sim, settings.executionSim)
              Surface(
                shape = RoundedCornerShape(12.dp),
                color = if (isExec) PrimaryGreen.copy(alpha = 0.16f) else DarkSurfaceVariant,
                border = BorderStroke(1.dp, if (isExec) PrimaryGreen else BorderColor.copy(alpha = 0.45f)),
                modifier = Modifier
                  .fillMaxWidth()
                  .minimumInteractiveComponentSize()
                  .clip(RoundedCornerShape(12.dp))
                  .clickable { persistSettings(execSim = sim.label) }
                  .testTag("b5g_exec_sim_${sim.slotIndex + 1}")
              ) {
                Row(
                  modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                  verticalAlignment = Alignment.CenterVertically,
                  horizontalArrangement = Arrangement.SpaceBetween
                ) {
                  Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.weight(1f)
                  ) {
                    Icon(
                      imageVector = Icons.Default.SimCard,
                      contentDescription = null,
                      tint = if (isExec) PrimaryGreen else TextSecondary,
                      modifier = Modifier.size(20.dp)
                    )
                    Column {
                      Text(
                        text = sim.label,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Bold,
                        color = if (isExec) PrimaryGreen else TextPrimary
                      )
                      Text(
                        text = if (isExec) "Selected for USSD dialing" else "Tap to run USSD on ${sim.shortSlotLabel}",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (isExec) PrimaryGreen else TextSecondary
                      )
                    }
                  }
                  RadioButton(
                    selected = isExec,
                    onClick = null,
                    colors = RadioButtonDefaults.colors(
                      selectedColor = PrimaryGreen,
                      unselectedColor = TextSecondary
                    )
                  )
                }
              }
            }
          } else {
            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
              listOf("SIM 1", "SIM 2").forEachIndexed { idx, slotLabel ->
                val isExec = settings.executionSim.equals(slotLabel, ignoreCase = true) ||
                  settings.executionSim.contains("Slot ${idx + 1}", ignoreCase = true)
                OutlinedButton(
                  onClick = { persistSettings(execSim = slotLabel) },
                  modifier = Modifier
                    .weight(1f)
                    .minimumInteractiveComponentSize()
                    .testTag("b5g_exec_sim_${idx + 1}"),
                  shape = RoundedCornerShape(10.dp),
                  colors = ButtonDefaults.outlinedButtonColors(
                    containerColor = if (isExec) PrimaryGreen else DarkSurfaceVariant,
                    contentColor = if (isExec) DarkBackground else TextPrimary
                  ),
                  border = null
                ) {
                  Text(slotLabel, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodySmall)
                }
              }
            }
          }

          val isSystemDefault = settings.executionSim.equals("System Default", ignoreCase = true)
          Surface(
            shape = RoundedCornerShape(10.dp),
            color = if (isSystemDefault) PrimaryGreen.copy(alpha = 0.16f) else DarkSurfaceVariant,
            border = BorderStroke(1.dp, if (isSystemDefault) PrimaryGreen else BorderColor.copy(alpha = 0.4f)),
            modifier = Modifier
              .fillMaxWidth()
              .minimumInteractiveComponentSize()
              .clip(RoundedCornerShape(10.dp))
              .clickable { persistSettings(execSim = "System Default") }
              .testTag("b5g_exec_sim_default")
          ) {
            Row(
              modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.SpaceBetween
            ) {
              Text(
                text = "System Default Calling SIM",
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.SemiBold,
                color = if (isSystemDefault) PrimaryGreen else TextPrimary
              )
              RadioButton(
                selected = isSystemDefault,
                onClick = null,
                colors = RadioButtonDefaults.colors(
                  selectedColor = PrimaryGreen,
                  unselectedColor = TextSecondary
                )
              )
            }
          }
        }
      }
      }

      // SIM Setup Card (Real SIMs inserted in device) matching Host
      item(key = "settings_sim_setup", contentType = "settings_card") {
      Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = DarkSurface),
        modifier = Modifier.fillMaxWidth()
      ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
          ) {
            Text(text = "SIM SETUP", style = MaterialTheme.typography.labelMedium, color = TextSecondary)
            if (realSims.size >= 2) {
              val allSelected = realSims.all { it.label in selectedSims }
              Surface(
                shape = RoundedCornerShape(8.dp),
                color = if (allSelected) PrimaryGreen.copy(alpha = 0.2f) else DarkSurfaceVariant,
                modifier = Modifier
                  .minimumInteractiveComponentSize()
                  .clip(RoundedCornerShape(8.dp))
                  .clickable {
                    val updated = if (allSelected) {
                      setOf(realSims.first().label)
                    } else {
                      realSims.map { it.label }.toSet()
                    }
                    selectedSims = updated
                    persistSettings(sims = updated)
                  }
              ) {
                Text(
                  text = if (allSelected) "Both Selected ✓" else "Select Both",
                  modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                  style = MaterialTheme.typography.labelSmall,
                  fontWeight = FontWeight.Bold,
                  color = if (allSelected) PrimaryGreen else TextPrimary
                )
              }
            }
          }

          Text(
            text = when {
              !hasPhoneState -> "Allow phone permission to detect inserted SIM card(s):"
              realSims.size >= 2 -> "Select SIM(s) to receive payments:"
              realSims.size == 1 -> "Active SIM slot detected:"
              else -> "No active SIM card inserted:"
            },
            style = MaterialTheme.typography.bodyMedium,
            color = TextPrimary
          )

          if (!hasPhoneState) {
            OutlinedButton(
              onClick = {
                permissionLauncher.launch(arrayOf(Manifest.permission.READ_PHONE_STATE, Manifest.permission.CALL_PHONE))
              },
              modifier = Modifier
                .fillMaxWidth()
                .minimumInteractiveComponentSize(),
              shape = RoundedCornerShape(10.dp),
              colors = ButtonDefaults.outlinedButtonColors(contentColor = PrimaryGreen)
            ) {
              Icon(Icons.Default.SimCard, contentDescription = null, modifier = Modifier.size(18.dp))
              Spacer(modifier = Modifier.width(8.dp))
              Text("Detect Inserted SIM(s)", fontWeight = FontWeight.Bold)
            }
          } else if (realSims.isEmpty()) {
            Text(
              text = "No SIM card found in this phone.",
              style = MaterialTheme.typography.bodySmall,
              color = StatusAmber
            )
          } else {
            fun toggleSim(simLabel: String) {
              val isCurrentlySelected = simLabel in selectedSims
              if (isCurrentlySelected && selectedSims.size <= 1) {
                Toast.makeText(context, "At least one active SIM must stay selected", Toast.LENGTH_SHORT).show()
                return
              }
              val updated = if (isCurrentlySelected) selectedSims - simLabel else selectedSims + simLabel
              selectedSims = updated
              persistSettings(sims = updated)
            }

            realSims.forEach { sim ->
              val isChecked = sim.label in selectedSims
              Row(
                modifier = Modifier
                  .fillMaxWidth()
                  .minimumInteractiveComponentSize()
                  .clip(RoundedCornerShape(10.dp))
                  .clickable { toggleSim(sim.label) }
                  .padding(vertical = 4.dp, horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
              ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                  Icon(
                    Icons.Default.SimCard,
                    contentDescription = null,
                    tint = if (isChecked) PrimaryGreen else TextSecondary,
                    modifier = Modifier.size(20.dp)
                  )
                  Column {
                    Text(text = sim.label, style = MaterialTheme.typography.bodyMedium, color = TextPrimary, fontWeight = FontWeight.Bold)
                    Text(
                      text = if (isChecked) "Active SIM • Enabled" else "Tap to enable",
                      style = MaterialTheme.typography.bodySmall,
                      color = if (isChecked) PrimaryGreen else TextSecondary
                    )
                  }
                }
                Checkbox(
                  checked = isChecked,
                  onCheckedChange = { toggleSim(sim.label) },
                  colors = CheckboxDefaults.colors(
                    checkedColor = PrimaryGreen,
                    checkmarkColor = DarkBackground,
                    uncheckedColor = TextSecondary
                  )
                )
              }
            }

            if (realSims.isNotEmpty()) {
              HorizontalDivider(color = BorderColor.copy(alpha = 0.5f))
              Text(text = "AUTO-REPLY SMS SIM", style = MaterialTheme.typography.labelSmall, color = TextSecondary)
              Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
              ) {
                realSims.forEach { sim ->
                  val isReply = realSims.size == 1 ||
                    settings.autoReplySim.equals(sim.shortSlotLabel, ignoreCase = true) ||
                    settings.autoReplySim.equals(sim.label, ignoreCase = true)
                  OutlinedButton(
                    onClick = { persistSettings(replySim = sim.shortSlotLabel) },
                    modifier = Modifier
                      .weight(1f)
                      .minimumInteractiveComponentSize()
                      .testTag("b5g_autoreply_sim_${sim.slotIndex + 1}"),
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.outlinedButtonColors(
                      containerColor = if (isReply) PrimaryGreen else DarkSurfaceVariant,
                      contentColor = if (isReply) DarkBackground else TextPrimary
                    ),
                    border = null
                  ) {
                    Text(sim.label, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                  }
                }
              }
            }
          }
        }
      }
      }

      // Message Processing Card matching Host
      item(key = "settings_message_processing", contentType = "settings_card") {
      Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = DarkSurface),
        modifier = Modifier.fillMaxWidth()
      ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
          Text(text = "MESSAGE PROCESSING", style = MaterialTheme.typography.labelMedium, color = TextSecondary)

          listOf(
            "Process M-PESA Messages" to processMpesa,
            "Process Till Messages" to processTill,
            "Process Paybill Messages" to processPaybill,
            "Process Host Hotspot" to processHostHotspot
          ).forEach { (label, state) ->
            fun updateToggle(newVal: Boolean) {
              when (label) {
                "Process M-PESA Messages" -> {
                  processMpesa = newVal
                  persistSettings(mpesa = newVal)
                }
                "Process Till Messages" -> {
                  processTill = newVal
                  persistSettings(till = newVal)
                }
                "Process Paybill Messages" -> {
                  processPaybill = newVal
                  persistSettings(paybill = newVal)
                }
                "Process Host Hotspot" -> {
                  processHostHotspot = newVal
                  persistSettings(hotspot = newVal)
                }
              }
            }
            Row(
              modifier = Modifier
                .fillMaxWidth()
                .minimumInteractiveComponentSize()
                .clip(RoundedCornerShape(10.dp))
                .clickable { updateToggle(!state) }
                .padding(vertical = 2.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.SpaceBetween
            ) {
              Text(text = label, style = MaterialTheme.typography.bodyMedium, color = TextPrimary, fontWeight = FontWeight.Medium)
              Checkbox(
                checked = state,
                onCheckedChange = { newVal -> updateToggle(newVal) },
                colors = CheckboxDefaults.colors(
                  checkedColor = PrimaryGreen,
                  checkmarkColor = DarkBackground,
                  uncheckedColor = TextSecondary
                )
              )
            }
          }

          HorizontalDivider(color = BorderColor.copy(alpha = 0.5f))
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .minimumInteractiveComponentSize()
              .clip(RoundedCornerShape(10.dp))
              .clickable { onNavigate(B5gScreen.AuthorizedSenders) }
              .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
          ) {
            Column(modifier = Modifier.weight(1f)) {
              Text("Authorized Senders", style = MaterialTheme.typography.bodyMedium, color = TextPrimary, fontWeight = FontWeight.Medium)
              Text("Messages from these senders will be processed too", style = MaterialTheme.typography.labelSmall, color = TextSecondary)
            }
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = "Authorized Senders", tint = TextSecondary)
          }
        }
      }
      }

      // B5G Portal Card (replaces Hybrid Portal)
      item(key = "settings_portal", contentType = "settings_card") {
      Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = DarkSurface),
        modifier = Modifier.fillMaxWidth()
      ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
          ) {
            Text(text = "B5G PORTAL", style = MaterialTheme.typography.labelMedium, color = TextSecondary)
            Surface(
              shape = RoundedCornerShape(8.dp),
              color = if (b5gPortalEnabled) PrimaryGreen.copy(alpha = 0.18f) else DarkSurfaceVariant
            ) {
              Text(
                text = if (b5gPortalEnabled) "Active" else "Off",
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                color = if (b5gPortalEnabled) PrimaryGreen else TextSecondary,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
              )
            }
          }
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .minimumInteractiveComponentSize()
              .clip(RoundedCornerShape(10.dp))
              .clickable {
                b5gPortalEnabled = !b5gPortalEnabled
                persistSettings(b5gPortal = b5gPortalEnabled)
              }
              .padding(vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
          ) {
            Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
              Text(text = "Enable B5G Portal", style = MaterialTheme.typography.bodyMedium, color = TextPrimary, fontWeight = FontWeight.Medium)
              Text(text = "Sync and fulfill remote orders routed through B5G Portal & SiteLink", style = MaterialTheme.typography.labelSmall, color = TextSecondary)
            }
            Checkbox(
              checked = b5gPortalEnabled,
              onCheckedChange = {
                b5gPortalEnabled = it
                persistSettings(b5gPortal = it)
              },
              colors = CheckboxDefaults.colors(
                checkedColor = PrimaryGreen,
                checkmarkColor = DarkBackground,
                uncheckedColor = TextSecondary
              ),
              modifier = Modifier.testTag("b5g_portal_switch")
            )
          }
        }
      }
      }

      // Customer Tools Card matching Host style
      item(key = "settings_customer_tools", contentType = "settings_card") {
      Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = DarkSurface),
        modifier = Modifier.fillMaxWidth()
      ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
          Text(text = "CUSTOMERS & TOOLS", style = MaterialTheme.typography.labelMedium, color = TextSecondary)

          Row(
            modifier = Modifier
              .fillMaxWidth()
              .minimumInteractiveComponentSize()
              .clip(RoundedCornerShape(10.dp))
              .clickable {
                autoSaveContacts = !autoSaveContacts
                persistSettings(saveContacts = autoSaveContacts)
              }
              .padding(vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
          ) {
            Text(text = "Auto-Save Contacts", style = MaterialTheme.typography.bodyMedium, color = TextPrimary, fontWeight = FontWeight.Medium)
            Checkbox(
              checked = autoSaveContacts,
              onCheckedChange = {
                autoSaveContacts = it
                persistSettings(saveContacts = it)
              },
              colors = CheckboxDefaults.colors(
                checkedColor = PrimaryGreen,
                checkmarkColor = DarkBackground,
                uncheckedColor = TextSecondary
              )
            )
          }

          Row(
            modifier = Modifier
              .fillMaxWidth()
              .minimumInteractiveComponentSize()
              .clip(RoundedCornerShape(10.dp))
              .clickable {
                autoMatchMasked = !autoMatchMasked
                persistSettings(matchMasked = autoMatchMasked)
              }
              .padding(vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
          ) {
            Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
              Text(text = "Match Masked via Calls & SMS", style = MaterialTheme.typography.bodyMedium, color = TextPrimary, fontWeight = FontWeight.Medium)
              Text(text = "Resolve masked numbers via Please Call Me, Reverse Call, SMS, or calls", style = MaterialTheme.typography.labelSmall, color = TextSecondary)
            }
            Checkbox(
              checked = autoMatchMasked,
              onCheckedChange = {
                autoMatchMasked = it
                persistSettings(matchMasked = it)
              },
              colors = CheckboxDefaults.colors(
                checkedColor = PrimaryGreen,
                checkmarkColor = DarkBackground,
                uncheckedColor = TextSecondary
              )
            )
          }

          Row(
            modifier = Modifier
              .fillMaxWidth()
              .minimumInteractiveComponentSize()
              .clip(RoundedCornerShape(10.dp))
              .clickable {
                engageBotEnabled = !engageBotEnabled
                persistSettings(engageBot = engageBotEnabled)
              }
              .padding(vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
          ) {
            Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
              Text(text = "EngageBot", style = MaterialTheme.typography.bodyMedium, color = TextPrimary, fontWeight = FontWeight.Medium)
              Text(text = "Automatically send SMS replies from active AutoReply rules", style = MaterialTheme.typography.labelSmall, color = TextSecondary)
            }
            Checkbox(
              checked = engageBotEnabled,
              onCheckedChange = {
                engageBotEnabled = it
                persistSettings(engageBot = it)
              },
              colors = CheckboxDefaults.colors(
                checkedColor = PrimaryGreen,
                checkmarkColor = DarkBackground,
                uncheckedColor = TextSecondary
              ),
              modifier = Modifier.testTag("b5g_engagebot_switch")
            )
          }

          HorizontalDivider(color = BorderColor.copy(alpha = 0.5f))
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .minimumInteractiveComponentSize()
              .clip(RoundedCornerShape(10.dp))
              .clickable { onNavigate(B5gScreen.CustomersBlacklist) }
              .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
          ) {
            Column(modifier = Modifier.weight(1f)) {
              Text("BlackList", style = MaterialTheme.typography.bodyMedium, color = TextPrimary, fontWeight = FontWeight.Medium)
              Text("Blocked customers will not be fulfilled", style = MaterialTheme.typography.labelSmall, color = TextSecondary)
            }
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = "BlackList", tint = TextSecondary)
          }
        }
      }
      }

      // Compact Permissions Card matching Host
      item(key = "settings_permissions", contentType = "settings_card") {
      Card(
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = DarkSurface),
        modifier = Modifier.fillMaxWidth()
      ) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
          Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Icon(Icons.Default.Security, contentDescription = null, tint = PrimaryGreen, modifier = Modifier.size(16.dp))
            Text(text = "APP PERMISSIONS", style = MaterialTheme.typography.labelSmall, color = TextSecondary)
          }

          CompactPermissionRow(
            title = "Receive & Read SMS",
            subtitle = "Instant M-PESA & commission scan",
            enabled = hasSms,
            onRequest = {
              if (!hasSms) {
                permissionLauncher.launch(arrayOf(Manifest.permission.RECEIVE_SMS, Manifest.permission.READ_SMS))
              } else {
                Toast.makeText(context, "SMS permission is enabled", Toast.LENGTH_SHORT).show()
              }
            }
          )

          CompactPermissionRow(
            title = "Send SMS",
            subtitle = "Automated customer replies",
            enabled = hasSendSms,
            onRequest = {
              if (!hasSendSms) {
                permissionLauncher.launch(arrayOf(Manifest.permission.SEND_SMS))
              } else {
                Toast.makeText(context, "Send SMS permission is enabled", Toast.LENGTH_SHORT).show()
              }
            }
          )

          CompactPermissionRow(
            title = "Contacts Access",
            subtitle = "Save customer phone contacts",
            enabled = hasContacts,
            onRequest = {
              if (!hasContacts) {
                permissionLauncher.launch(arrayOf(Manifest.permission.READ_CONTACTS, Manifest.permission.WRITE_CONTACTS))
              } else {
                Toast.makeText(context, "Contacts permission is enabled", Toast.LENGTH_SHORT).show()
              }
            }
          )

          CompactPermissionRow(
            title = "SIM & USSD Calling",
            subtitle = "Automatic bundle USSD execution",
            enabled = hasPhoneCall,
            onRequest = {
              if (!hasPhoneCall) {
                permissionLauncher.launch(arrayOf(Manifest.permission.READ_PHONE_STATE, Manifest.permission.CALL_PHONE))
              } else {
                Toast.makeText(context, "SIM & USSD permission is enabled", Toast.LENGTH_SHORT).show()
              }
            }
          )

          CompactPermissionRow(
            title = "Camera (QR Scanner)",
            subtitle = "Scan Host Hotspot QR code",
            enabled = hasCamera,
            onRequest = {
              if (!hasCamera) {
                permissionLauncher.launch(arrayOf(Manifest.permission.CAMERA))
              } else {
                Toast.makeText(context, "Camera permission is enabled", Toast.LENGTH_SHORT).show()
              }
            }
          )

          CompactPermissionRow(
            title = "Notifications",
            subtitle = "Keep background service active",
            enabled = hasNotifications,
            onRequest = {
              if (!hasNotifications && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                permissionLauncher.launch(arrayOf(Manifest.permission.POST_NOTIFICATIONS))
              } else {
                Toast.makeText(context, "Notifications permission is enabled", Toast.LENGTH_SHORT).show()
              }
            }
          )

          CompactPermissionRow(
            title = "USSD Popup Reader (Accessibility)",
            subtitle = "Read *144# popups & dial interactive USSD",
            enabled = hasAccessibility,
            onRequest = {
              if (!B5gUssdAccessibilityBridge.openAccessibilitySettings(context)) {
                Toast.makeText(context, "Open Settings > Accessibility > B5G USSD Reader", Toast.LENGTH_LONG).show()
              } else if (!hasAccessibility) {
                Toast.makeText(context, "Enable 'B5G USSD Reader' in Accessibility", Toast.LENGTH_LONG).show()
              }
            }
          )

          CompactPermissionRow(
            title = "Run While Locked (Battery)",
            subtitle = "Fulfill & stay connected on lock",
            enabled = hasBatteryUnrestricted,
            onRequest = {
              if (!hasBatteryUnrestricted) {
                try {
                  val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                    data = Uri.parse("package:${context.packageName}")
                  }
                  batteryLauncher.launch(intent)
                } catch (_: Exception) {
                  try {
                    batteryLauncher.launch(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                  } catch (_: Exception) {
                    Toast.makeText(context, "Open Battery settings and select Unrestricted", Toast.LENGTH_LONG).show()
                  }
                }
              } else {
                Toast.makeText(context, "Unrestricted background mode enabled", Toast.LENGTH_SHORT).show()
              }
            }
          )
        }
      }
      }

      // Appearance & Font Card (last cards)
      item(key = "settings_appearance", contentType = "settings_card") {
      Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = DarkSurface),
        modifier = Modifier.fillMaxWidth()
      ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
          ) {
            Row(
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
              Icon(Icons.Default.TextFields, contentDescription = null, tint = PrimaryGreen, modifier = Modifier.size(18.dp))
              Text(text = "APPEARANCE & FONT", style = MaterialTheme.typography.labelMedium, color = TextSecondary)
            }
            Surface(
              shape = RoundedCornerShape(8.dp),
              color = PrimaryGreen.copy(alpha = 0.16f)
            ) {
              Text(
                text = selectedFont,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                color = PrimaryGreen,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
              )
            }
          }

          Text(
            text = "Choose the font style used across the app:",
            style = MaterialTheme.typography.bodySmall,
            color = TextSecondary
          )

          AppFontOptions.chunked(2).forEach { rowOptions ->
            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
              rowOptions.forEach { option ->
                val isSelected = selectedFont.equals(option.id, ignoreCase = true)
                Surface(
                  shape = RoundedCornerShape(12.dp),
                  color = if (isSelected) PrimaryGreen.copy(alpha = 0.18f) else DarkSurfaceVariant,
                  border = BorderStroke(1.dp, if (isSelected) PrimaryGreen else BorderColor.copy(alpha = 0.5f)),
                  modifier = Modifier
                    .weight(1f)
                    .minimumInteractiveComponentSize()
                    .clip(RoundedCornerShape(12.dp))
                    .clickable {
                      selectedFont = option.id
                      persistSettings(font = option.id)
                    }
                    .testTag("b5g_font_${option.id.lowercase().replace(" ", "_")}")
                ) {
                  Row(
                    modifier = Modifier
                      .fillMaxWidth()
                      .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                  ) {
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                      Text(
                        text = option.displayName,
                        fontFamily = option.fontFamily,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Bold,
                        color = if (isSelected) PrimaryGreen else TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                      )
                      Text(
                        text = option.subtitle,
                        fontFamily = option.fontFamily,
                        style = MaterialTheme.typography.labelSmall,
                        color = TextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                      )
                    }
                    if (isSelected) {
                      Icon(
                        imageVector = Icons.Default.CheckCircle,
                        contentDescription = "Selected font",
                        tint = PrimaryGreen,
                        modifier = Modifier.size(16.dp)
                      )
                    }
                  }
                }
              }
              if (rowOptions.size == 1) {
                Spacer(modifier = Modifier.weight(1f))
              }
            }
          }
        }
      }
      }

      // Low Airtime Alarm Card (last card)
      item(key = "settings_low_airtime_alarm", contentType = "settings_card") {
      Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = DarkSurface),
        modifier = Modifier.fillMaxWidth()
      ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .minimumInteractiveComponentSize()
              .clip(RoundedCornerShape(10.dp))
              .clickable {
                lowAirtimeAlarmEnabled = !lowAirtimeAlarmEnabled
                persistSettings(lowAirtimeEnabled = lowAirtimeAlarmEnabled)
              },
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
          ) {
            Row(
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(8.dp),
              modifier = Modifier.weight(1f)
            ) {
              Icon(
                imageVector = Icons.Default.NotificationsActive,
                contentDescription = null,
                tint = if (lowAirtimeAlarmEnabled) StatusAmber else TextSecondary,
                modifier = Modifier.size(18.dp)
              )
              Text(text = "LOW AIRTIME ALARM", style = MaterialTheme.typography.labelMedium, color = TextSecondary)
            }
            Checkbox(
              checked = lowAirtimeAlarmEnabled,
              onCheckedChange = { enabled ->
                lowAirtimeAlarmEnabled = enabled
                persistSettings(lowAirtimeEnabled = enabled)
              },
              modifier = Modifier.testTag("b5g_low_airtime_alarm_switch"),
              colors = CheckboxDefaults.colors(
                checkedColor = PrimaryGreen,
                checkmarkColor = DarkBackground,
                uncheckedColor = TextSecondary
              )
            )
          }

          Text(
            text = "Ring an alarm when your airtime balance (currently Ksh ${currentAirtimeBalance.toInt()}) drops to or below this amount:",
            style = MaterialTheme.typography.bodySmall,
            color = TextSecondary
          )

          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
          ) {
            listOf(20, 50, 100, 200).forEach { preset ->
              val currentVal = lowAirtimeThresholdStr.toDoubleOrNull()?.toInt()
              val isPreset = currentVal == preset
              Surface(
                shape = RoundedCornerShape(10.dp),
                color = if (isPreset) PrimaryGreen.copy(alpha = 0.18f) else DarkSurfaceVariant,
                border = BorderStroke(1.dp, if (isPreset) PrimaryGreen else BorderColor.copy(alpha = 0.45f)),
                modifier = Modifier
                  .weight(1f)
                  .minimumInteractiveComponentSize()
                  .clip(RoundedCornerShape(10.dp))
                  .clickable {
                    lowAirtimeThresholdStr = preset.toString()
                    persistSettings(lowAirtimeThresh = preset.toDouble())
                  }
              ) {
                Box(
                  modifier = Modifier.padding(vertical = 8.dp),
                  contentAlignment = Alignment.Center
                ) {
                  Text(
                    text = "Ksh $preset",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = if (isPreset) PrimaryGreen else TextPrimary
                  )
                }
              }
            }
          }

          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
          ) {
            OutlinedTextField(
              value = lowAirtimeThresholdStr,
              onValueChange = { input ->
                lowAirtimeThresholdStr = input.filter { it.isDigit() || it == '.' }
              },
              label = { Text("Minimum Airtime (KES)", color = TextSecondary) },
              singleLine = true,
              keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
              modifier = Modifier
                .weight(1f)
                .testTag("b5g_low_airtime_threshold_input"),
              shape = RoundedCornerShape(12.dp),
              colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = PrimaryGreen,
                unfocusedBorderColor = BorderColor,
                focusedTextColor = TextPrimary,
                unfocusedTextColor = TextPrimary,
                cursorColor = PrimaryGreen
              )
            )
            OutlinedButton(
              onClick = {
                if (isAlarmRinging) {
                  B5gAlarmManager.stopAlarm(context)
                } else {
                  val thresh = lowAirtimeThresholdStr.toDoubleOrNull()?.toInt() ?: settings.lowAirtimeThreshold.toInt()
                  B5gAlarmManager.triggerLowAirtimeAlarm(
                    context = context,
                    message = "Test alert: Airtime balance alarm is set for Ksh $thresh or below."
                  )
                }
              },
              shape = RoundedCornerShape(12.dp),
              border = BorderStroke(1.dp, if (isAlarmRinging) StatusRed else StatusAmber),
              modifier = Modifier
                .heightIn(min = 48.dp)
                .testTag("b5g_test_airtime_alarm_button")
            ) {
              Icon(
                imageVector = if (isAlarmRinging) Icons.Default.NotificationsOff else Icons.Default.VolumeUp,
                contentDescription = null,
                tint = if (isAlarmRinging) StatusRed else StatusAmber,
                modifier = Modifier.size(18.dp)
              )
              Spacer(modifier = Modifier.width(6.dp))
              Text(
                text = if (isAlarmRinging) "Stop" else "Test",
                color = if (isAlarmRinging) StatusRed else StatusAmber,
                fontWeight = FontWeight.Bold
              )
            }
          }
        }
      }
      }
    }
  }

  if (showEditNameDialog) {
    AlertDialog(
      onDismissRequest = { showEditNameDialog = false },
      containerColor = DarkSurface,
      title = { Text("Display Name", color = TextPrimary, fontWeight = FontWeight.Bold) },
      text = {
        OutlinedTextField(
          value = editNameInput,
          onValueChange = { editNameInput = it },
          singleLine = true,
          label = { Text("Device / Business Name") },
          colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = PrimaryGreen,
            unfocusedBorderColor = BorderColor,
            focusedTextColor = TextPrimary,
            unfocusedTextColor = TextPrimary
          )
        )
      },
      confirmButton = {
        TextButton(
          onClick = {
            if (editNameInput.isNotBlank()) {
              B5gRepository.updateSettings(settings.copy(deviceDisplayName = editNameInput.trim()))
            }
            showEditNameDialog = false
          }
        ) {
          Text("Done", color = PrimaryGreen, fontWeight = FontWeight.Bold)
        }
      },
      dismissButton = {
        TextButton(onClick = { showEditNameDialog = false }) {
          Text("Cancel", color = TextSecondary)
        }
      }
    )
  }
}

@Composable
private fun CompactPermissionRow(
  title: String,
  subtitle: String,
  enabled: Boolean,
  onRequest: () -> Unit
) {
  Row(
    modifier = Modifier
      .fillMaxWidth()
      .minimumInteractiveComponentSize()
      .clip(RoundedCornerShape(10.dp))
      .clickable(onClick = onRequest)
      .padding(vertical = 2.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.SpaceBetween
  ) {
    Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
      Text(text = title, style = MaterialTheme.typography.bodySmall, color = TextPrimary, fontWeight = FontWeight.Bold)
      Text(text = subtitle, style = MaterialTheme.typography.labelSmall, color = TextSecondary)
    }
    Checkbox(
      checked = enabled,
      onCheckedChange = { onRequest() },
      colors = CheckboxDefaults.colors(
        checkedColor = PrimaryGreen,
        checkmarkColor = DarkBackground,
        uncheckedColor = StatusAmber
      )
    )
  }
}
