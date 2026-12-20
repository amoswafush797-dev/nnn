package com.b5g.ui.screens

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.HelpOutline
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.b5g.data.B5gRepository
import com.b5g.engine.B5gEngine
import com.b5g.model.*
import com.b5g.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Calendar
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt

fun greetingForHour(hourOfDay: Int): String {
  return when (hourOfDay) {
    in 0..11 -> "Good morning,"
    in 12..16 -> "Good afternoon,"
    else -> "Good evening,"
  }
}

fun resolveLoggedInDisplayName(user: com.b5g.data.UserDto?): String {
  return user?.fullName?.trim()?.takeIf { it.isNotBlank() }
    ?: user?.phone?.trim()?.takeIf { it.isNotBlank() }
    ?: "User"
}

private val QUEUE_POS_REGEX = Regex("#(\\d+)")
internal val TxDividerColor = BorderColor.copy(alpha = 0.45f)
private val ChartFallbackDays = listOf("Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat").map { DayCommission(it, 0.0) }
private val ChartGridFractions = listOf(0f, 0.5f, 1f)

private data class DashboardTxCounts(
  val successCount: Int = 0,
  val successPendingCount: Int = 0,
  val pendingExecutionCount: Int = 0,
  val failedCount: Int = 0,
  val unmatchedCount: Int = 0
)

@Composable
fun rememberGreeting(): String {
  val hour = remember { Calendar.getInstance().get(Calendar.HOUR_OF_DAY) }
  return greetingForHour(hour)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun B5gDashboardScreen(
  onNavigate: (B5gScreen) -> Unit,
  onOpenDrawer: () -> Unit
) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()

  val isRunning by B5gRepository.isReceiverRunning.collectAsState()
  val transactions by B5gRepository.transactions.collectAsState()
  val mergedOffers by B5gRepository.mergedOffers.collectAsState()
  val settings by B5gRepository.settings.collectAsState()
  val airtimeBalance by B5gRepository.airtimeBalance.collectAsState()
  val persistedAirtimeUsedToday by B5gRepository.airtimeUsedToday.collectAsState()
  val subscriptionStatus by B5gRepository.subscriptionStatus.collectAsState()
  val currentUser by B5gRepository.currentUser.collectAsState()
  val connectionStatus by B5gRepository.connectionStatus.collectAsState()
  val isHostConnected = connectionStatus.state == HostConnectionState.CONNECTED

  var showAirtimeUsed by remember { mutableStateOf(true) }
  var showAirtimeBalance by remember { mutableStateOf(true) }
  var isRefreshingBalance by remember { mutableStateOf(false) }
  var isSyncingCommission by remember { mutableStateOf(false) }
  var recentSelectionMode by remember { mutableStateOf(false) }
  var recentSelectedIds by remember { mutableStateOf<Set<String>>(emptySet()) }
  var showRecentBulkDeleteConfirm by remember { mutableStateOf(false) }

  LaunchedEffect(transactions) {
    if (recentSelectedIds.isNotEmpty()) {
      val validIds = transactions.mapTo(HashSet(transactions.size)) { it.id }
      recentSelectedIds = recentSelectedIds.intersect(validIds)
    }
  }

  BackHandler(enabled = recentSelectionMode || recentSelectedIds.isNotEmpty()) {
    recentSelectionMode = false
    recentSelectedIds = emptySet()
  }

  val greeting = rememberGreeting()
  val displayName = remember(currentUser) { resolveLoggedInDisplayName(currentUser) }

  val txCounts = remember(transactions) {
    var success = 0
    var awaiting = 0
    var pending = 0
    var failed = 0
    var unmatched = 0
    for (tx in transactions) {
      when (tx.status) {
        TransactionStatus.SUCCESSFUL -> success++
        TransactionStatus.AWAITING_COMMISSION -> awaiting++
        TransactionStatus.PENDING -> pending++
        TransactionStatus.FAILED, TransactionStatus.ERROR -> failed++
        TransactionStatus.UNMATCHED -> unmatched++
        else -> {}
      }
    }
    DashboardTxCounts(
      successCount = success,
      successPendingCount = awaiting,
      pendingExecutionCount = pending,
      failedCount = failed,
      unmatchedCount = unmatched
    )
  }
  val successCount = txCounts.successCount
  val successPendingCount = txCounts.successPendingCount
  val pendingExecutionCount = txCounts.pendingExecutionCount
  val failedCount = txCounts.failedCount
  val unmatchedCount = txCounts.unmatchedCount

  val nowMs = remember(transactions) { System.currentTimeMillis() }
  val todayStartMs = remember(nowMs) { B5gRepository.startOfDayMs(nowMs) }
  val pataTwicePhonesToday = remember(transactions, mergedOffers, nowMs) {
    B5gRepository.pataTwicePhonesToday(transactions, nowMs = nowMs, offers = mergedOffers)
  }
  val pataTwiceCount = pataTwicePhonesToday.size
  val subscriptionLabel = remember(subscriptionStatus) {
    if (subscriptionStatus.isActive) {
      val remMs = (subscriptionStatus.expiresEpochMs - System.currentTimeMillis()).coerceAtLeast(0L)
      val days = (remMs / 86_400_000L).toInt()
      val hours = ((remMs % 86_400_000L) / 3_600_000L).toInt()
      if (days > 0) "${days}d ${hours}h" else "${hours.coerceAtLeast(1)}h"
    } else {
      "Inactive"
    }
  }
  val airtimeUsedToday = remember(transactions, persistedAirtimeUsedToday) {
    B5gRepository.resolveAirtimeUsedToday(transactions)
  }
  val weeklyCommission = remember(transactions) {
    B5gRepository.calculateWeeklyCommission(transactions)
  }
  val weeklyCommissionTotal = remember(weeklyCommission) {
    weeklyCommission.sumOf { it.amount }
  }
  val recentTransactions = remember(transactions) {
    transactions.take(8)
  }
  val recentPataTwiceIds = remember(recentTransactions, pataTwicePhonesToday, todayStartMs, mergedOffers) {
    if (pataTwicePhonesToday.isEmpty()) {
      emptySet()
    } else {
      buildSet {
        for (tx in recentTransactions) {
          if (tx.timestampMs >= todayStartMs &&
            tx.status != TransactionStatus.FAILED &&
            tx.status != TransactionStatus.ERROR &&
            tx.status != TransactionStatus.UNMATCHED &&
            tx.status != TransactionStatus.PENDING
          ) {
            val norm = B5gRepository.normalizeKenyanPhone(tx.customerPhone).ifBlank { tx.customerPhone.trim() }
            if (norm.isNotBlank() && !norm.contains("*") && norm in pataTwicePhonesToday &&
              B5gRepository.isDataOfferForPataTwice(tx, mergedOffers)
            ) {
              add(tx.id)
            }
          }
        }
      }
    }
  }
  val visibleRecentIds = remember(recentTransactions) {
    recentTransactions.mapTo(HashSet(recentTransactions.size)) { it.id }
  }

  val permissionLauncher = rememberLauncherForActivityResult(
    contract = ActivityResultContracts.RequestMultiplePermissions()
  ) { }

  fun triggerCommissionSmsSync(showToast: Boolean) {
    if (isSyncingCommission) return
    val hasSmsPerm = ContextCompat.checkSelfPermission(
      context,
      Manifest.permission.READ_SMS
    ) == PackageManager.PERMISSION_GRANTED
    if (!hasSmsPerm) return
    isSyncingCommission = true
    scope.launch {
      val summary = withContext(Dispatchers.IO) {
        B5gEngine.scanSafaricomCommissionInbox(context)
      }
      isSyncingCommission = false
      if (showToast) {
        val msg = when {
          summary.updatedTransactions > 0 && summary.totalCommissionAdded > 0.0 ->
            "Updated ${summary.updatedTransactions} transaction(s) • +Ksh ${String.format(Locale.US, "%.2f", summary.totalCommissionAdded)} commission"
          summary.updatedTransactions > 0 ->
            "Updated ${summary.updatedTransactions} transaction(s) from Safaricom SMS"
          else -> "Commission up to date (no new Safaricom SMS)"
        }
        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
      }
    }
  }

  val readSmsPermissionLauncher = rememberLauncherForActivityResult(
    contract = ActivityResultContracts.RequestPermission()
  ) { granted ->
    if (granted) {
      triggerCommissionSmsSync(showToast = true)
    } else {
      Toast.makeText(context, "Allow SMS permission to fetch Safaricom commissions", Toast.LENGTH_SHORT).show()
    }
  }

  LaunchedEffect(Unit) {
    triggerCommissionSmsSync(showToast = false)
  }

  @SuppressLint("MissingPermission")
  fun triggerBalanceCheckUssd() {
    val hasCallPerm = ContextCompat.checkSelfPermission(
      context,
      Manifest.permission.CALL_PHONE
    ) == PackageManager.PERMISSION_GRANTED
    if (!hasCallPerm) {
      permissionLauncher.launch(
        arrayOf(Manifest.permission.CALL_PHONE, Manifest.permission.READ_PHONE_STATE)
      )
      Toast.makeText(context, "Allow Phone Call permission to dial *144#", Toast.LENGTH_SHORT).show()
      return
    }
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
      try {
        com.b5g.service.B5gUssdAccessibilityBridge.markBalancePopupExpected(25_000L)
        context.startActivity(B5gEngine.createUssdCallIntent(context, "*144#"))
      } catch (_: Exception) {
        Toast.makeText(context, "Unable to dial *144#", Toast.LENGTH_SHORT).show()
      }
      return
    }
    if (isRefreshingBalance) return
    isRefreshingBalance = true
    scope.launch {
      val (ok, resp) = B5gEngine.refreshAirtimeBalance(context)
      isRefreshingBalance = false
      Toast.makeText(
        context,
        if (ok) resp.ifBlank { "Airtime balance updated" } else resp,
        Toast.LENGTH_SHORT
      ).show()
    }
  }

  Scaffold(
    topBar = {
      TopAppBar(
        title = {
          Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(
              text = greeting,
              style = MaterialTheme.typography.labelLarge,
              color = TextPrimary,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
              modifier = Modifier.testTag("b5g_topbar_greeting")
            )
            Text(
              text = displayName,
              style = MaterialTheme.typography.titleLarge,
              fontWeight = FontWeight.Bold,
              color = TextPrimary,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis,
              modifier = Modifier.testTag("b5g_topbar_username")
            )
          }
        },
        navigationIcon = {
          IconButton(
            onClick = onOpenDrawer,
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .testTag("b5g_menu_button")
          ) {
            Icon(Icons.Default.Menu, contentDescription = "Open Menu", tint = TextPrimary)
          }
        },
        actions = {
          IconButton(
            onClick = { onNavigate(B5gScreen.ConnectHost) },
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .testTag("b5g_scan_qr_button")
          ) {
            Icon(
              imageVector = if (isHostConnected) Icons.Default.Wifi else Icons.Default.QrCodeScanner,
              contentDescription = if (isHostConnected) "Connected to Host" else "Connect Host QR",
              tint = if (isHostConnected) PrimaryGreen else TextPrimary
            )
          }
        },
        colors = TopAppBarDefaults.topAppBarColors(containerColor = DarkBackground)
      )
    },
    floatingActionButton = {
      Column(
        horizontalAlignment = Alignment.End,
        verticalArrangement = Arrangement.spacedBy(12.dp)
      ) {
        FloatingActionButton(
          onClick = { onNavigate(B5gScreen.QuickDial) },
          shape = RoundedCornerShape(16.dp),
          containerColor = PrimaryGreen,
          contentColor = DarkBackground,
          modifier = Modifier
            .size(52.dp)
            .testTag("b5g_quick_dial_fab")
        ) {
          Icon(
            imageVector = Icons.Default.Dialpad,
            contentDescription = "Quick Dial",
            modifier = Modifier.size(24.dp)
          )
        }

        FloatingActionButton(
          onClick = {
            B5gRepository.toggleReceiverRunning()
            Toast.makeText(
              context,
              if (isRunning) "B5G Paused" else "B5G Resumed",
              Toast.LENGTH_SHORT
            ).show()
          },
          shape = RoundedCornerShape(16.dp),
          containerColor = if (isRunning) DarkSurfaceVariant else StatusRed,
          contentColor = TextPrimary,
          modifier = Modifier
            .size(56.dp)
            .testTag("b5g_pause_resume_fab")
        ) {
          Icon(
            imageVector = if (isRunning) Icons.Default.Pause else Icons.Default.PlayArrow,
            contentDescription = if (isRunning) "Pause B5G" else "Resume B5G",
            modifier = Modifier.size(28.dp)
          )
        }
      }
    },
    containerColor = DarkBackground
  ) { padding ->
    LazyColumn(
      modifier = Modifier
        .fillMaxSize()
        .padding(padding)
        .padding(horizontal = 16.dp),
      verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
      // Stat cards row 1 — uniform compact height (62.dp) with icons
      item(key = "dashboard_stats", contentType = "stats") {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
          ) {
            B5gStatCard(
              modifier = Modifier
                .weight(1f)
                .testTag("b5g_stat_success"),
              value = "$successCount",
              label = "Success",
              icon = Icons.Default.Verified,
              iconTint = PrimaryGreen,
              iconBadgeBackground = Color.White,
              containerColor = PrimaryGreen,
              contentColor = Color.White,
              onClick = { onNavigate(B5gScreen.Transactions(TransactionFilter.SUCCESSFUL)) }
            )
            B5gStatCard(
              modifier = Modifier.weight(1f),
              value = "$successPendingCount",
              label = "Success Pending",
              icon = Icons.Default.Schedule,
              containerColor = StatusAmber,
              contentColor = DarkBackground,
              onClick = { onNavigate(B5gScreen.Transactions(TransactionFilter.AWAITING_COMMISSION)) }
            )
            B5gStatCard(
              modifier = Modifier.weight(1f),
              value = "$failedCount",
              label = "Failed",
              icon = Icons.Default.Cancel,
              containerColor = StatusRed,
              contentColor = Color.White,
              onClick = { onNavigate(B5gScreen.Transactions(TransactionFilter.FAILED)) }
            )
          }

          // Stat cards row 2 — exact same compact height (62.dp) with icons
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
          ) {
            B5gStatCard(
              modifier = Modifier
                .weight(1f)
                .testTag("b5g_stat_pata_twice"),
              value = "$pataTwiceCount",
              label = "Pata Twice",
              icon = Icons.Default.Check,
              iconTint = FacebookBlue,
              iconBadgeBackground = Color.White,
              containerColor = StatusPurple,
              contentColor = Color.White,
              onClick = { onNavigate(B5gScreen.Transactions(TransactionFilter.PATA_TWICE)) }
            )
            B5gStatCard(
              modifier = Modifier
                .weight(1f)
                .testTag("b5g_stat_unmatched"),
              value = "$unmatchedCount",
              label = "Unmatched",
              icon = Icons.Default.PriorityHigh,
              containerColor = Color(0xFF4B5563),
              contentColor = Color.White,
              onClick = { onNavigate(B5gScreen.Transactions(TransactionFilter.UNMATCHED)) }
            )
            B5gStatCard(
              modifier = Modifier.weight(1f),
              value = subscriptionLabel,
              label = "Subscription",
              icon = Icons.Default.CardMembership,
              containerColor = Color(0xFF0E7490),
              contentColor = Color.White,
              onClick = { onNavigate(B5gScreen.Subscription) }
            )
          }
        }
      }

      // Single combined Airtime Card matching screenshot
      item(key = "dashboard_airtime", contentType = "airtime") {
        Card(
          shape = RoundedCornerShape(16.dp),
          colors = CardDefaults.cardColors(containerColor = DarkSurface),
          modifier = Modifier.fillMaxWidth()
        ) {
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
          ) {
            // Airtime Used Today
            Column(
              modifier = Modifier.weight(1f),
              verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
              Text(
                text = "Airtime Used Today",
                style = MaterialTheme.typography.labelMedium,
                color = TextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
              )
              Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                  text = if (showAirtimeUsed) {
                    "Ksh ${String.format(Locale.US, "%,.2f", airtimeUsedToday)}"
                  } else {
                    "Ksh •••••"
                  },
                  style = MaterialTheme.typography.titleSmall,
                  fontWeight = FontWeight.Bold,
                  color = TextPrimary,
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis
                )
                IconButton(
                  onClick = { showAirtimeUsed = !showAirtimeUsed },
                  modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("b5g_toggle_airtime_used_eye")
                ) {
                  Icon(
                    imageVector = if (showAirtimeUsed) Icons.Default.Visibility else Icons.Default.VisibilityOff,
                    contentDescription = "Toggle Airtime Used Visibility",
                    tint = TextPrimary,
                    modifier = Modifier.size(18.dp)
                  )
                }
              }
            }

            // Airtime Balance
            Column(
              modifier = Modifier.weight(1f),
              verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
              Text(
                text = "Airtime Balance",
                style = MaterialTheme.typography.labelMedium,
                color = TextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
              )
              Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                  text = if (showAirtimeBalance) {
                    "Ksh ${String.format(Locale.US, "%,.2f", airtimeBalance)}"
                  } else {
                    "Ksh •••••"
                  },
                  style = MaterialTheme.typography.titleSmall,
                  fontWeight = FontWeight.Bold,
                  color = TextPrimary,
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis
                )
                IconButton(
                  onClick = { showAirtimeBalance = !showAirtimeBalance },
                  modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("b5g_toggle_airtime_balance_eye")
                ) {
                  Icon(
                    imageVector = if (showAirtimeBalance) Icons.Default.Visibility else Icons.Default.VisibilityOff,
                    contentDescription = "Toggle Airtime Balance Visibility",
                    tint = TextPrimary,
                    modifier = Modifier.size(18.dp)
                  )
                }
              }
            }

            // Refresh *144# button
            IconButton(
              onClick = { triggerBalanceCheckUssd() },
              modifier = Modifier
                .minimumInteractiveComponentSize()
                .testTag("b5g_refresh_airtime_button")
            ) {
              if (isRefreshingBalance) {
                CircularProgressIndicator(
                  color = PrimaryGreen,
                  strokeWidth = 2.dp,
                  modifier = Modifier.size(20.dp)
                )
              } else {
                Icon(
                  imageVector = Icons.Default.Refresh,
                  contentDescription = "Dial *144# to check Airtime Balance",
                  tint = TextPrimary,
                  modifier = Modifier.size(24.dp)
                )
              }
            }
          }
        }
      }

      // Weekly commission chart
      item(key = "dashboard_chart", contentType = "chart") {
        Card(
          shape = RoundedCornerShape(16.dp),
          colors = CardDefaults.cardColors(containerColor = DarkSurface),
          modifier = Modifier
            .fillMaxWidth()
            .clickable { onNavigate(B5gScreen.Analytics) }
            .testTag("b5g_commission_card_analytics")
        ) {
          Column(
            modifier = Modifier
              .fillMaxWidth()
              .padding(start = 14.dp, end = 8.dp, top = 4.dp, bottom = 10.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
          ) {
            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.SpaceBetween,
              verticalAlignment = Alignment.CenterVertically
            ) {
              Text(
                text = "This week's commission (Ksh. ${String.format(Locale.US, "%.2f", weeklyCommissionTotal)})",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = AccentTeal,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
              )
              Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                modifier = Modifier
                  .minimumInteractiveComponentSize()
                  .clip(RoundedCornerShape(8.dp))
                  .clickable { onNavigate(B5gScreen.Analytics) }
                  .padding(horizontal = 6.dp, vertical = 4.dp)
              ) {
                Text(
                  text = "Report",
                  style = MaterialTheme.typography.labelSmall,
                  fontWeight = FontWeight.Bold,
                  color = PrimaryGreen
                )
                Icon(
                  imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                  contentDescription = "Open full Analytics report",
                  tint = PrimaryGreen,
                  modifier = Modifier.size(14.dp)
                )
              }
              IconButton(
                onClick = {
                  val hasSmsPerm = ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.READ_SMS
                  ) == PackageManager.PERMISSION_GRANTED
                  if (hasSmsPerm) {
                    triggerCommissionSmsSync(showToast = true)
                  } else {
                    readSmsPermissionLauncher.launch(Manifest.permission.READ_SMS)
                  }
                },
                modifier = Modifier
                  .minimumInteractiveComponentSize()
                  .testTag("b5g_refresh_commission_button")
              ) {
                if (isSyncingCommission) {
                  CircularProgressIndicator(
                    color = AccentTeal,
                    strokeWidth = 2.dp,
                    modifier = Modifier.size(18.dp)
                  )
                } else {
                  Icon(
                    imageVector = Icons.Default.Sync,
                    contentDescription = "Fetch commission from Safaricom SMS",
                    tint = AccentTeal,
                    modifier = Modifier.size(20.dp)
                  )
                }
              }
            }
            WeeklyCommissionAreaChart(
              data = weeklyCommission,
              modifier = Modifier
                .fillMaxWidth()
                .padding(end = 8.dp)
                .height(96.dp)
            )
          }
        }
      }

      // Recent Transactions header
      item(key = "dashboard_recent_header", contentType = "header") {
        val allRecentSelected = visibleRecentIds.isNotEmpty() && visibleRecentIds.all { it in recentSelectedIds }
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .padding(top = 2.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
          ) {
            Text(
              text = if (recentSelectionMode || recentSelectedIds.isNotEmpty()) {
                "${recentSelectedIds.size} Selected"
              } else {
                "Recent Transactions"
              },
              style = MaterialTheme.typography.titleMedium,
              fontWeight = FontWeight.Bold,
              color = TextPrimary
            )
            if (recentSelectionMode || recentSelectedIds.isNotEmpty()) {
              Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
              ) {
                IconButton(
                  onClick = {
                    recentSelectedIds = if (allRecentSelected) emptySet() else visibleRecentIds
                  },
                  modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("b5g_recent_select_all_button")
                ) {
                  Icon(
                    imageVector = Icons.Default.CheckCircle,
                    contentDescription = "Select All Recent",
                    tint = PrimaryGreen
                  )
                }
                if (recentSelectedIds.isNotEmpty()) {
                  IconButton(
                    onClick = { showRecentBulkDeleteConfirm = true },
                    modifier = Modifier
                      .minimumInteractiveComponentSize()
                      .testTag("b5g_recent_delete_selected_button")
                  ) {
                    Icon(
                      imageVector = Icons.Default.Delete,
                      contentDescription = "Delete Selected Transactions",
                      tint = StatusRed
                    )
                  }
                }
                IconButton(
                  onClick = {
                    recentSelectionMode = false
                    recentSelectedIds = emptySet()
                  },
                  modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("b5g_recent_cancel_selection_button")
                ) {
                  Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = "Cancel Selection",
                    tint = TextSecondary
                  )
                }
              }
            } else {
              Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
              ) {
                IconButton(
                  onClick = { onNavigate(B5gScreen.Transactions(TransactionFilter.LIVE, initialSearchOpen = true)) },
                  modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("b5g_dashboard_search_tx_button")
                ) {
                  Icon(
                    imageVector = Icons.Default.Search,
                    contentDescription = "Search by M-PESA ref or phone",
                    tint = TextSecondary,
                    modifier = Modifier.size(20.dp)
                  )
                }
                Row(
                  verticalAlignment = Alignment.CenterVertically,
                  horizontalArrangement = Arrangement.spacedBy(4.dp),
                  modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .clip(RoundedCornerShape(8.dp))
                    .clickable { onNavigate(B5gScreen.Transactions(TransactionFilter.LIVE)) }
                    .padding(horizontal = 8.dp, vertical = 6.dp)
                    .testTag("b5g_view_all_transactions")
                ) {
                  Text(
                    text = "All",
                    style = MaterialTheme.typography.labelLarge,
                    color = TextSecondary,
                    fontWeight = FontWeight.Bold
                  )
                  Icon(
                    Icons.AutoMirrored.Filled.ArrowForward,
                    contentDescription = "View All Transactions",
                    tint = PrimaryGreen,
                    modifier = Modifier.size(18.dp)
                  )
                }
              }
            }
          }

          if (pendingExecutionCount > 0 && !recentSelectionMode && recentSelectedIds.isEmpty()) {
            Surface(
              shape = RoundedCornerShape(10.dp),
              color = StatusAmber.copy(alpha = 0.14f),
              modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .clickable { onNavigate(B5gScreen.Transactions(TransactionFilter.PENDING)) }
                .testTag("b5g_live_pending_queue_banner")
            ) {
              Row(
                modifier = Modifier
                  .fillMaxWidth()
                  .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
              ) {
                Row(
                  verticalAlignment = Alignment.CenterVertically,
                  horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                  CircularProgressIndicator(
                    color = StatusAmber,
                    strokeWidth = 2.dp,
                    modifier = Modifier.size(16.dp)
                  )
                  Text(
                    text = "Processing queue • $pendingExecutionCount pending",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = StatusAmber
                  )
                }
                Icon(
                  imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                  contentDescription = "View pending queue",
                  tint = StatusAmber,
                  modifier = Modifier.size(16.dp)
                )
              }
            }
          }

          if ((recentSelectionMode || recentSelectedIds.isNotEmpty()) && recentTransactions.isNotEmpty()) {
            Surface(
              shape = RoundedCornerShape(12.dp),
              color = DarkSurfaceVariant,
              modifier = Modifier.fillMaxWidth()
            ) {
              Row(
                modifier = Modifier
                  .fillMaxWidth()
                  .padding(horizontal = 8.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
              ) {
                Row(
                  verticalAlignment = Alignment.CenterVertically,
                  modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .clip(RoundedCornerShape(8.dp))
                    .clickable {
                      recentSelectedIds = if (allRecentSelected) emptySet() else visibleRecentIds
                    }
                    .padding(end = 8.dp)
                ) {
                  Checkbox(
                    checked = allRecentSelected,
                    onCheckedChange = { checked ->
                      recentSelectedIds = if (checked) visibleRecentIds else emptySet()
                    },
                    colors = CheckboxDefaults.colors(
                      checkedColor = PrimaryGreen,
                      checkmarkColor = DarkBackground
                    )
                  )
                  Text(
                    text = if (allRecentSelected) "Deselect All" else "Select All",
                    style = MaterialTheme.typography.labelMedium,
                    color = TextPrimary,
                    fontWeight = FontWeight.SemiBold
                  )
                }
                if (recentSelectedIds.isNotEmpty()) {
                  Button(
                    onClick = { showRecentBulkDeleteConfirm = true },
                    colors = ButtonDefaults.buttonColors(
                      containerColor = StatusRed,
                      contentColor = TextPrimary
                    ),
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    modifier = Modifier
                      .minimumInteractiveComponentSize()
                      .testTag("b5g_recent_delete_bar_button")
                  ) {
                    Icon(Icons.Default.Delete, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                      text = "Delete (${recentSelectedIds.size})",
                      style = MaterialTheme.typography.labelMedium,
                      fontWeight = FontWeight.Bold
                    )
                  }
                }
              }
            }
          }
        }
      }

      if (recentTransactions.isEmpty()) {
        item(key = "dashboard_empty_tx", contentType = "empty") {
          Box(
            modifier = Modifier
              .fillMaxWidth()
              .padding(vertical = 20.dp),
            contentAlignment = Alignment.Center
          ) {
            Text(
              text = "No transactions yet",
              style = MaterialTheme.typography.bodyMedium,
              color = TextSecondary
            )
          }
        }
      } else {
        items(
          items = recentTransactions,
          key = { it.id },
          contentType = { "tx_row" }
        ) { tx ->
          val showRowCheckbox = recentSelectionMode || recentSelectedIds.isNotEmpty()
          val isSelected = showRowCheckbox && tx.id in recentSelectedIds
          Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
          ) {
            if (showRowCheckbox) {
              Checkbox(
                checked = isSelected,
                onCheckedChange = { checked ->
                  recentSelectedIds = if (checked) recentSelectedIds + tx.id else recentSelectedIds - tx.id
                },
                colors = CheckboxDefaults.colors(
                  checkedColor = PrimaryGreen,
                  checkmarkColor = DarkBackground
                ),
                modifier = Modifier.testTag("b5g_recent_checkbox_${tx.id}")
              )
            }
            Box(modifier = Modifier.weight(1f)) {
              B5gTransactionRow(
                tx = tx,
                isPataTwiceOverride = tx.id in recentPataTwiceIds,
                nowMs = nowMs,
                onClick = {
                  if (showRowCheckbox) {
                    recentSelectedIds = if (tx.id in recentSelectedIds) recentSelectedIds - tx.id else recentSelectedIds + tx.id
                  } else {
                    onNavigate(B5gScreen.TransactionDetail(txId = tx.id, returnScreen = B5gScreen.Dashboard))
                  }
                },
                onLongClick = {
                  recentSelectionMode = true
                  recentSelectedIds = recentSelectedIds + tx.id
                }
              )
            }
          }
          HorizontalDivider(color = TxDividerColor)
        }
      }

      item(key = "dashboard_bottom_spacer", contentType = "spacer") {
        Spacer(modifier = Modifier.height(140.dp))
      }
    }
  }

  if (showRecentBulkDeleteConfirm && recentSelectedIds.isNotEmpty()) {
    val deleteCount = recentSelectedIds.size
    AlertDialog(
      onDismissRequest = { showRecentBulkDeleteConfirm = false },
      containerColor = DarkSurface,
      title = { Text("Delete Transactions", color = TextPrimary, fontWeight = FontWeight.Bold) },
      text = {
        Text(
          text = "Delete $deleteCount selected transaction(s)?",
          style = MaterialTheme.typography.bodyMedium,
          color = TextSecondary
        )
      },
      confirmButton = {
        Button(
          onClick = {
            showRecentBulkDeleteConfirm = false
            B5gRepository.deleteTransactions(recentSelectedIds)
            recentSelectedIds = emptySet()
            recentSelectionMode = false
            Toast.makeText(context, "Deleted $deleteCount transaction(s)", Toast.LENGTH_SHORT).show()
          },
          colors = ButtonDefaults.buttonColors(containerColor = StatusRed, contentColor = TextPrimary),
          modifier = Modifier.testTag("confirm_recent_bulk_delete_button")
        ) {
          Text("Delete", fontWeight = FontWeight.Bold)
        }
      },
      dismissButton = {
        TextButton(onClick = { showRecentBulkDeleteConfirm = false }) {
          Text("Cancel", color = TextSecondary)
        }
      }
    )
  }
}

@Composable
private fun B5gStatCard(
  modifier: Modifier = Modifier,
  value: String,
  label: String,
  icon: androidx.compose.ui.graphics.vector.ImageVector,
  containerColor: Color,
  contentColor: Color,
  iconTint: Color? = null,
  iconBadgeBackground: Color? = null,
  onClick: () -> Unit
) {
  Card(
    shape = RoundedCornerShape(12.dp),
    colors = CardDefaults.cardColors(containerColor = containerColor),
    modifier = modifier
      .height(62.dp)
      .clickable(onClick = onClick)
  ) {
    Column(
      modifier = Modifier
        .fillMaxSize()
        .padding(horizontal = 8.dp, vertical = 6.dp),
      verticalArrangement = Arrangement.Center,
      horizontalAlignment = Alignment.CenterHorizontally
    ) {
      Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp)
      ) {
        if (iconBadgeBackground != null) {
          Box(
            modifier = Modifier
              .size(20.dp)
              .clip(CircleShape)
              .background(iconBadgeBackground),
            contentAlignment = Alignment.Center
          ) {
            Icon(
              imageVector = icon,
              contentDescription = null,
              tint = iconTint ?: containerColor,
              modifier = Modifier.size(14.dp)
            )
          }
        } else {
          Icon(
            imageVector = icon,
            contentDescription = null,
            tint = iconTint ?: contentColor.copy(alpha = 0.92f),
            modifier = Modifier.size(16.dp)
          )
        }
        Text(
          text = value,
          style = MaterialTheme.typography.titleMedium,
          fontWeight = FontWeight.Bold,
          color = contentColor,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis
        )
      }
      Spacer(modifier = Modifier.height(2.dp))
      Text(
        text = label,
        style = MaterialTheme.typography.labelSmall,
        fontSize = 10.sp,
        fontWeight = FontWeight.SemiBold,
        color = contentColor.copy(alpha = 0.95f),
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        textAlign = TextAlign.Center
      )
    }
  }
}

@Composable
fun WeeklyCommissionAreaChart(
  data: List<DayCommission>,
  modifier: Modifier = Modifier
) {
  val safeData = remember(data) {
    if (data.size == 7) data else ChartFallbackDays
  }
  val maxVal = remember(safeData) {
    max(10.0, safeData.maxOf { it.amount })
  }
  val maxValLabel = remember(maxVal) { String.format(Locale.US, "%.2f", maxVal) }
  val midValLabel = remember(maxVal) { String.format(Locale.US, "%.2f", maxVal / 2.0) }

  Column(modifier = modifier) {
    Row(modifier = Modifier.weight(1f).fillMaxWidth()) {
      Column(
        modifier = Modifier
          .width(40.dp)
          .fillMaxHeight()
          .padding(bottom = 4.dp),
        verticalArrangement = Arrangement.SpaceBetween
      ) {
        Text(text = maxValLabel, fontSize = 9.sp, color = TextSecondary)
        Text(text = midValLabel, fontSize = 9.sp, color = TextSecondary)
        Text(text = "0.00", fontSize = 9.sp, color = TextSecondary)
      }
      Box(
        modifier = Modifier
          .weight(1f)
          .fillMaxHeight()
          .padding(top = 4.dp, bottom = 4.dp, end = 6.dp)
          .drawWithCache {
            val w = size.width
            val h = size.height
            if (w <= 0f || h <= 0f) {
              return@drawWithCache onDrawBehind { }
            }
            val gridColor = BorderColor.copy(alpha = 0.5f)
            val gridStrokePx = 1.dp.toPx()
            val dotRadiusPx = 3.dp.toPx()
            val topPadPx = 6.dp.toPx()
            val stepX = w / (safeData.size - 1).coerceAtLeast(1)
            val points = safeData.mapIndexed { idx, item ->
              val ratio = (item.amount / maxVal).toFloat().coerceIn(0f, 1f)
              Offset(
                x = idx * stepX,
                y = h - (ratio * (h - topPadPx))
              )
            }
            val linePath = Path().apply {
              moveTo(points.first().x, points.first().y)
              for (i in 0 until points.lastIndex) {
                val p0 = points[i]
                val p1 = points[i + 1]
                val midX = (p0.x + p1.x) / 2f
                cubicTo(midX, p0.y, midX, p1.y, p1.x, p1.y)
              }
            }
            val fillPath = Path().apply {
              addPath(linePath)
              lineTo(points.last().x, h)
              lineTo(points.first().x, h)
              close()
            }
            val fillBrush = Brush.verticalGradient(
              colors = listOf(
                PrimaryGreen.copy(alpha = 0.35f),
                PrimaryGreen.copy(alpha = 0.02f)
              )
            )
            val lineStroke = Stroke(
              width = 2.5.dp.toPx(),
              cap = StrokeCap.Round,
              join = StrokeJoin.Round
            )
            onDrawBehind {
              for (frac in ChartGridFractions) {
                val y = h * frac
                drawLine(
                  color = gridColor,
                  start = Offset(0f, y),
                  end = Offset(w, y),
                  strokeWidth = gridStrokePx
                )
              }
              drawPath(path = fillPath, brush = fillBrush)
              drawPath(path = linePath, color = PrimaryGreen, style = lineStroke)
              for (pt in points) {
                drawCircle(color = StatusAmber, radius = dotRadiusPx, center = pt)
              }
            }
          }
      )
    }
    Row(
      modifier = Modifier
        .fillMaxWidth()
        .padding(start = 40.dp, end = 6.dp),
      horizontalArrangement = Arrangement.SpaceBetween
    ) {
      safeData.forEach { item ->
        Text(text = item.dayLabel, fontSize = 11.sp, color = TextSecondary)
      }
    }
  }
}

enum class TransactionRowIconType {
  VERIFIED_SUCCESS,
  GREEN_TICK_PENDING,
  RED_ERROR,
  GREEN_DOUBLE_TICK_PATA_TWICE,
  GRAY_EXCLAMATION_UNMATCHED,
  SCHEDULED,
  SITELINK,
  QUEUED
}

fun resolveTransactionRowIconType(
  tx: ReceiverTransaction,
  pataTwicePhonesToday: Set<String>,
  todayStartMs: Long
): TransactionRowIconType {
  val normalizedPhone = B5gRepository.normalizeKenyanPhone(tx.customerPhone).ifBlank { tx.customerPhone.trim() }
  val isPataTwiceToday = tx.timestampMs >= todayStartMs &&
    normalizedPhone.isNotBlank() &&
    !normalizedPhone.contains("*") &&
    normalizedPhone in pataTwicePhonesToday &&
    tx.status != TransactionStatus.FAILED &&
    tx.status != TransactionStatus.ERROR &&
    tx.status != TransactionStatus.UNMATCHED &&
    tx.status != TransactionStatus.PENDING &&
    B5gRepository.isDataOfferForPataTwice(tx)
  return when {
    tx.status == TransactionStatus.FAILED || tx.status == TransactionStatus.ERROR ->
      TransactionRowIconType.RED_ERROR
    tx.status == TransactionStatus.UNMATCHED ->
      TransactionRowIconType.GRAY_EXCLAMATION_UNMATCHED
    isPataTwiceToday ->
      TransactionRowIconType.GREEN_DOUBLE_TICK_PATA_TWICE
    tx.status == TransactionStatus.SUCCESSFUL ->
      TransactionRowIconType.VERIFIED_SUCCESS
    tx.status == TransactionStatus.AWAITING_COMMISSION ->
      TransactionRowIconType.GREEN_TICK_PENDING
    tx.status == TransactionStatus.SCHEDULED ->
      TransactionRowIconType.SCHEDULED
    tx.status == TransactionStatus.SITELINK ->
      TransactionRowIconType.SITELINK
    else ->
      TransactionRowIconType.QUEUED
  }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun B5gTransactionRow(
  tx: ReceiverTransaction,
  pataTwicePhonesToday: Set<String> = emptySet(),
  todayStartMs: Long = 0L,
  isPataTwiceOverride: Boolean? = null,
  nowMs: Long = 0L,
  onClick: () -> Unit,
  onLongClick: (() -> Unit)? = null
) {
  val iconType = remember(
    tx.id,
    tx.status,
    tx.customerPhone,
    tx.offerName,
    tx.offerCategory,
    tx.timestampMs,
    pataTwicePhonesToday,
    todayStartMs,
    isPataTwiceOverride
  ) {
    if (isPataTwiceOverride != null) {
      when {
        tx.status == TransactionStatus.FAILED || tx.status == TransactionStatus.ERROR ->
          TransactionRowIconType.RED_ERROR
        tx.status == TransactionStatus.UNMATCHED ->
          TransactionRowIconType.GRAY_EXCLAMATION_UNMATCHED
        isPataTwiceOverride ->
          TransactionRowIconType.GREEN_DOUBLE_TICK_PATA_TWICE
        tx.status == TransactionStatus.SUCCESSFUL ->
          TransactionRowIconType.VERIFIED_SUCCESS
        tx.status == TransactionStatus.AWAITING_COMMISSION ->
          TransactionRowIconType.GREEN_TICK_PENDING
        tx.status == TransactionStatus.SCHEDULED ->
          TransactionRowIconType.SCHEDULED
        tx.status == TransactionStatus.SITELINK ->
          TransactionRowIconType.SITELINK
        else ->
          TransactionRowIconType.QUEUED
      }
    } else {
      resolveTransactionRowIconType(tx, pataTwicePhonesToday, todayStartMs)
    }
  }
  val (icon, iconColor) = when (iconType) {
    TransactionRowIconType.VERIFIED_SUCCESS -> Icons.Default.Verified to PrimaryGreen
    TransactionRowIconType.GREEN_TICK_PENDING -> Icons.Default.Check to PrimaryGreen
    TransactionRowIconType.RED_ERROR -> Icons.Default.Error to StatusRed
    TransactionRowIconType.GREEN_DOUBLE_TICK_PATA_TWICE -> Icons.Default.DoneAll to PrimaryGreen
    TransactionRowIconType.GRAY_EXCLAMATION_UNMATCHED -> Icons.Default.PriorityHigh to Color(0xFF9CA3AF)
    TransactionRowIconType.SCHEDULED -> Icons.Default.Event to AccentTeal
    TransactionRowIconType.SITELINK -> Icons.Default.Link to StatusBlue
    TransactionRowIconType.QUEUED -> Icons.Default.Schedule to StatusAmber
  }

  val isRunningNow = tx.status == TransactionStatus.PENDING &&
    (tx.ussdResponse.startsWith("Executing", ignoreCase = true) ||
      tx.ussdResponse.startsWith("Verifying", ignoreCase = true))
  val pendingLabel = remember(tx.status, tx.ussdResponse, isRunningNow) {
    if (tx.status != TransactionStatus.PENDING) return@remember null
    when {
      isRunningNow -> "Running..."
      tx.ussdResponse.startsWith("Paused", ignoreCase = true) -> "Paused"
      else -> {
        val posMatch = QUEUE_POS_REGEX.find(tx.ussdResponse)?.groupValues?.getOrNull(1)
        if (posMatch != null) "Pending #$posMatch" else "Pending"
      }
    }
  }
  val relativeTime = remember(tx.timestampMs, nowMs) {
    B5gRepository.formatRelativeTime(tx.timestampMs, if (nowMs > 0L) nowMs else System.currentTimeMillis())
  }
  val amountLabel = remember(tx.amount) { "Ksh. ${tx.amount.roundToInt()}" }

  Row(
    modifier = Modifier
      .fillMaxWidth()
      .combinedClickable(
        onClick = onClick,
        onLongClick = onLongClick
      )
      .padding(vertical = 10.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.SpaceBetween
  ) {
    Row(
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(14.dp),
      modifier = Modifier.weight(1f)
    ) {
      if (tx.status == TransactionStatus.PENDING) {
        Box(
          contentAlignment = Alignment.Center,
          modifier = Modifier
            .size(28.dp)
            .clip(CircleShape)
            .background(StatusAmber.copy(alpha = 0.16f))
            .testTag(if (isRunningNow) "tx_running_icon_${tx.id}" else "tx_pending_icon_${tx.id}")
        ) {
          if (isRunningNow) {
            CircularProgressIndicator(
              color = StatusAmber,
              strokeWidth = 2.dp,
              modifier = Modifier.size(16.dp)
            )
          } else {
            Icon(
              imageVector = Icons.Default.Schedule,
              contentDescription = "Pending in queue",
              tint = StatusAmber,
              modifier = Modifier.size(17.dp)
            )
          }
        }
      } else {
        Icon(
          imageVector = icon,
          contentDescription = tx.status.label,
          tint = iconColor,
          modifier = Modifier.size(20.dp)
        )
      }
      Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
          Text(
            text = tx.customerName.ifBlank { tx.customerPhone },
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold,
            color = TextPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false)
          )
          Icon(
            imageVector = Icons.Default.Verified,
            contentDescription = "Verified customer",
            tint = FacebookBlue,
            modifier = Modifier
              .size(16.dp)
              .testTag("tx_verified_badge_${tx.id}")
          )
        }
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
          Text(
            text = tx.offerName,
            style = MaterialTheme.typography.bodySmall,
            color = PrimaryGreen,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false)
          )
          if (pendingLabel != null) {
            Surface(
              shape = RoundedCornerShape(6.dp),
              color = StatusAmber.copy(alpha = 0.16f)
            ) {
              Text(
                text = pendingLabel,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                color = StatusAmber,
                modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp)
              )
            }
          }
        }
      }
    }

    Spacer(modifier = Modifier.width(8.dp))

    Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(2.dp)) {
      Text(
        text = relativeTime,
        style = MaterialTheme.typography.bodySmall,
        color = TextPrimary
      )
      Text(
        text = amountLabel,
        style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.Bold,
        color = PrimaryGreen
      )
    }
  }
}

@Composable
fun B5gTransactionDetailDialog(
  tx: ReceiverTransaction,
  onDismiss: () -> Unit,
  onRetry: () -> Unit,
  onDelete: (() -> Unit)? = null,
  onUpdated: ((ReceiverTransaction) -> Unit)? = null
) {
  val context = LocalContext.current
  var isEditing by remember(tx.id) { mutableStateOf(false) }
  var confirmDelete by remember(tx.id) { mutableStateOf(false) }

  var editName by remember(tx.id, tx.customerName) { mutableStateOf(tx.customerName) }
  var editPhone by remember(tx.id, tx.customerPhone) { mutableStateOf(tx.customerPhone) }
  var editOffer by remember(tx.id, tx.offerName) { mutableStateOf(tx.offerName) }
  var editUssd by remember(tx.id, tx.ussdCommand) { mutableStateOf(tx.ussdCommand) }
  var editAmount by remember(tx.id, tx.amount) { mutableStateOf(tx.amount.roundToInt().toString()) }

  if (confirmDelete) {
    AlertDialog(
      onDismissRequest = { confirmDelete = false },
      containerColor = DarkSurface,
      title = { Text("Delete Transaction?", color = TextPrimary, fontWeight = FontWeight.Bold) },
      text = {
        Text(
          "Delete ${tx.customerName.ifBlank { tx.customerPhone }} (Ksh. ${tx.amount.roundToInt()})?",
          color = TextSecondary
        )
      },
      confirmButton = {
        TextButton(
          onClick = {
            confirmDelete = false
            if (onDelete != null) {
              onDelete()
            } else {
              B5gRepository.deleteTransaction(tx.id)
              onDismiss()
            }
          }
        ) {
          Text("Delete", color = StatusRed, fontWeight = FontWeight.Bold)
        }
      },
      dismissButton = {
        TextButton(onClick = { confirmDelete = false }) {
          Text("Cancel", color = TextSecondary)
        }
      }
    )
    return
  }

  AlertDialog(
    onDismissRequest = onDismiss,
    containerColor = DarkSurface,
    title = {
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
      ) {
        Text(
          text = if (isEditing) "Edit Transaction" else tx.customerName.ifBlank { tx.customerPhone },
          color = TextPrimary,
          fontWeight = FontWeight.Bold,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
          modifier = Modifier.weight(1f)
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
          IconButton(
            onClick = { isEditing = !isEditing },
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .testTag("b5g_edit_tx_button")
          ) {
            Icon(
              imageVector = if (isEditing) Icons.Default.Visibility else Icons.Default.Edit,
              contentDescription = if (isEditing) "View Details" else "Edit Transaction",
              tint = PrimaryGreen,
              modifier = Modifier.size(20.dp)
            )
          }
          IconButton(
            onClick = { confirmDelete = true },
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .testTag("b5g_delete_tx_button")
          ) {
            Icon(
              imageVector = Icons.Default.DeleteOutline,
              contentDescription = "Delete Transaction",
              tint = StatusRed,
              modifier = Modifier.size(20.dp)
            )
          }
        }
      }
    },
    text = {
      if (isEditing) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
          OutlinedTextField(
            value = editName,
            onValueChange = { editName = it },
            singleLine = true,
            label = { Text("Customer Name") },
            colors = OutlinedTextFieldDefaults.colors(
              focusedBorderColor = PrimaryGreen,
              unfocusedBorderColor = BorderColor,
              focusedTextColor = TextPrimary,
              unfocusedTextColor = TextPrimary
            )
          )
          OutlinedTextField(
            value = editPhone,
            onValueChange = { editPhone = it },
            singleLine = true,
            label = { Text("Customer Phone") },
            colors = OutlinedTextFieldDefaults.colors(
              focusedBorderColor = PrimaryGreen,
              unfocusedBorderColor = BorderColor,
              focusedTextColor = TextPrimary,
              unfocusedTextColor = TextPrimary
            )
          )
          OutlinedTextField(
            value = editOffer,
            onValueChange = { editOffer = it },
            singleLine = true,
            label = { Text("Offer Name") },
            colors = OutlinedTextFieldDefaults.colors(
              focusedBorderColor = PrimaryGreen,
              unfocusedBorderColor = BorderColor,
              focusedTextColor = TextPrimary,
              unfocusedTextColor = TextPrimary
            )
          )
          OutlinedTextField(
            value = editUssd,
            onValueChange = { editUssd = it },
            singleLine = true,
            label = { Text("USSD Code") },
            colors = OutlinedTextFieldDefaults.colors(
              focusedBorderColor = PrimaryGreen,
              unfocusedBorderColor = BorderColor,
              focusedTextColor = TextPrimary,
              unfocusedTextColor = TextPrimary
            )
          )
          OutlinedTextField(
            value = editAmount,
            onValueChange = { editAmount = it },
            singleLine = true,
            label = { Text("Amount (KES)") },
            colors = OutlinedTextFieldDefaults.colors(
              focusedBorderColor = PrimaryGreen,
              unfocusedBorderColor = BorderColor,
              focusedTextColor = TextPrimary,
              unfocusedTextColor = TextPrimary
            )
          )
        }
      } else {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
          Text("Status: ${tx.status.label}", color = StatusAmber, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodySmall)
          Text("Phone: ${tx.customerPhone}", color = PrimaryGreen, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodySmall)
          Text("Offer: ${tx.offerName} (Ksh. ${tx.amount.roundToInt()})", color = TextPrimary, style = MaterialTheme.typography.bodySmall)
          if (tx.commissionEarned > 0.0) {
            Text("Commission: Ksh. ${String.format(Locale.US, "%.2f", tx.commissionEarned)}", color = PrimaryGreen, style = MaterialTheme.typography.bodySmall)
          }
          if (tx.txCode.isNotBlank()) {
            Text("M-PESA Code: ${tx.txCode}", color = TextSecondary, style = MaterialTheme.typography.bodySmall)
          }
          if (tx.ussdCommand.isNotBlank()) {
            Text("USSD: ${tx.ussdCommand}", color = AccentTeal, style = MaterialTheme.typography.bodySmall)
          }
          if (tx.ussdResponse.isNotBlank()) {
            Text("Result: ${tx.ussdResponse}", color = TextSecondary, style = MaterialTheme.typography.bodySmall)
          }
          if (tx.rawMessage.isNotBlank()) {
            HorizontalDivider(color = BorderColor, modifier = Modifier.padding(vertical = 4.dp))
            Text(tx.rawMessage, color = TextSecondary, style = MaterialTheme.typography.labelSmall)
          }
        }
      }
    },
    confirmButton = {
      if (isEditing) {
        TextButton(
          onClick = {
            val parsedAmount = editAmount.toDoubleOrNull() ?: tx.amount
            val cleanPhone = B5gRepository.normalizeKenyanPhone(editPhone).ifBlank { editPhone.trim() }
            val matchedOffer = B5gRepository.mergedOffers.value.find {
              kotlin.math.abs(it.triggerAmount - parsedAmount) < 0.01 && B5gRepository.isOfferEnabled(it.id)
            }
            val resolvedUssd = when {
              editUssd.isNotBlank() && !editUssd.contains("*") -> B5gEngine.substituteUssdPhone(editUssd, cleanPhone)
              matchedOffer != null && cleanPhone.isNotBlank() && !cleanPhone.contains("*") ->
                B5gEngine.substituteUssdPhone(matchedOffer.ussdCode, cleanPhone)
              else -> editUssd.trim()
            }
            val nextOffer = editOffer.trim().ifBlank { matchedOffer?.name ?: tx.offerName }
            B5gRepository.editTransaction(
              id = tx.id,
              customerName = editName,
              customerPhone = cleanPhone,
              offerName = nextOffer,
              ussdCommand = resolvedUssd,
              amount = parsedAmount
            )
            val updatedTx = B5gRepository.transactions.value.firstOrNull { it.id == tx.id }
            if (updatedTx != null) {
              onUpdated?.invoke(updatedTx)
            }
            Toast.makeText(context, "Transaction updated", Toast.LENGTH_SHORT).show()
            isEditing = false
          }
        ) {
          Text("Save", color = PrimaryGreen, fontWeight = FontWeight.Bold)
        }
      } else {
        TextButton(onClick = onRetry) {
          Text("Retry USSD", color = PrimaryGreen, fontWeight = FontWeight.Bold)
        }
      }
    },
    dismissButton = {
      TextButton(
        onClick = {
          if (isEditing) isEditing = false else onDismiss()
        }
      ) {
        Text(if (isEditing) "Cancel" else "Close", color = TextSecondary)
      }
    }
  )
}
