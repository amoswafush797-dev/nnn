package com.b5g.ui.screens

import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.TrendingDown
import androidx.compose.material.icons.automirrored.filled.TrendingFlat
import androidx.compose.material.icons.automirrored.filled.TrendingUp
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.b5g.data.AnalyticsPeriod
import com.b5g.data.AnalyticsReport
import com.b5g.data.B5gAnalytics
import com.b5g.data.B5gRepository
import com.b5g.data.OfferPerformance
import com.b5g.data.ProfitStatus
import com.b5g.data.TrendMetric
import com.b5g.engine.B5gEngine
import com.b5g.model.OfferCategory
import com.b5g.ui.components.AnalyticsDonutChart
import com.b5g.ui.components.AnalyticsLineTrendChart
import com.b5g.ui.components.DonutSlice
import com.b5g.ui.components.GroupedComparisonBarChart
import com.b5g.ui.components.HorizontalStatusBarChart
import com.b5g.ui.components.formatCompactKsh
import com.b5g.ui.components.formatKsh
import com.b5g.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun B5gAnalyticsScreen(
  onBack: () -> Unit
) {
  BackHandler(onBack = onBack)
  val context = LocalContext.current
  val scope = rememberCoroutineScope()

  val transactions by B5gRepository.transactions.collectAsState()
  val offers by B5gRepository.mergedOffers.collectAsState()
  val airtimeBalance by B5gRepository.airtimeBalance.collectAsState()
  val settings by B5gRepository.settings.collectAsState()
  val persistedAirtimeUsedToday by B5gRepository.airtimeUsedToday.collectAsState()

  var selectedPeriod by remember { mutableStateOf(AnalyticsPeriod.LAST_7_DAYS) }
  var selectedTrendMetric by remember { mutableStateOf(TrendMetric.COMMISSION) }
  var isRefreshingBalance by remember { mutableStateOf(false) }
  var isSyncingCommission by remember { mutableStateOf(false) }
  var showTuneCostsDialog by remember { mutableStateOf(false) }

  val report = remember(
    transactions,
    offers,
    airtimeBalance,
    persistedAirtimeUsedToday,
    selectedPeriod,
    settings.commissionRatePercent,
    settings.airtimeDiscountPercent
  ) {
    B5gAnalytics.computeReport(
      transactions = transactions,
      offers = offers,
      airtimeBalance = airtimeBalance,
      period = selectedPeriod,
      commissionRatePercent = settings.commissionRatePercent,
      airtimeDiscountPercent = settings.airtimeDiscountPercent,
      persistedSalesAirtimeUsedToday = persistedAirtimeUsedToday
    )
  }

  val callPermLauncher = rememberLauncherForActivityResult(
    contract = ActivityResultContracts.RequestMultiplePermissions()
  ) { }

  fun triggerCommissionSync() {
    if (isSyncingCommission) return
    val hasSms = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_SMS) == PackageManager.PERMISSION_GRANTED
    if (!hasSms) {
      Toast.makeText(context, "Allow SMS permission to sync Safaricom commission messages", Toast.LENGTH_SHORT).show()
      return
    }
    isSyncingCommission = true
    scope.launch {
      val summary = withContext(Dispatchers.IO) {
        B5gEngine.scanSafaricomCommissionInbox(context)
      }
      isSyncingCommission = false
      val msg = when {
        summary.updatedTransactions > 0 && summary.totalCommissionAdded > 0.0 ->
          "Updated ${summary.updatedTransactions} order(s) • +${formatKsh(summary.totalCommissionAdded)} commission"
        summary.updatedTransactions > 0 ->
          "Updated ${summary.updatedTransactions} order(s) from Safaricom SMS"
        else -> "Commission report is up to date"
      }
      Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
    }
  }

  val smsPermLauncher = rememberLauncherForActivityResult(
    contract = ActivityResultContracts.RequestPermission()
  ) { granted ->
    if (granted) triggerCommissionSync()
    else Toast.makeText(context, "SMS permission required to fetch commission SMS", Toast.LENGTH_SHORT).show()
  }

  @SuppressLint("MissingPermission")
  fun triggerBalanceRefresh() {
    val hasCall = ContextCompat.checkSelfPermission(context, Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED
    if (!hasCall) {
      callPermLauncher.launch(arrayOf(Manifest.permission.CALL_PHONE, Manifest.permission.READ_PHONE_STATE))
      Toast.makeText(context, "Allow Phone Call permission to check *144#", Toast.LENGTH_SHORT).show()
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
      Toast.makeText(context, if (ok) resp.ifBlank { "Airtime balance updated" } else resp, Toast.LENGTH_SHORT).show()
    }
  }

  Scaffold(
    topBar = {
      TopAppBar(
        title = {
          Column {
            Text(
              text = "Analytics",
              style = MaterialTheme.typography.titleLarge,
              fontWeight = FontWeight.Bold,
              color = TextPrimary
            )
            Text(
              text = "Credit, Profit & Commission Report",
              style = MaterialTheme.typography.labelSmall,
              color = TextSecondary
            )
          }
        },
        navigationIcon = {
          IconButton(
            onClick = onBack,
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .testTag("analytics_back_button")
          ) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = TextPrimary)
          }
        },
        actions = {
          IconButton(
            onClick = {
              val hasSms = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_SMS) == PackageManager.PERMISSION_GRANTED
              if (hasSms) triggerCommissionSync() else smsPermLauncher.launch(Manifest.permission.READ_SMS)
            },
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .testTag("analytics_sync_commission_button")
          ) {
            if (isSyncingCommission) {
              CircularProgressIndicator(
                color = AccentTeal,
                strokeWidth = 2.dp,
                modifier = Modifier.size(18.dp)
              )
            } else {
              Icon(Icons.Default.Sync, contentDescription = "Sync Safaricom Commission SMS", tint = AccentTeal)
            }
          }
          IconButton(
            onClick = { triggerBalanceRefresh() },
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .testTag("analytics_refresh_balance_button")
          ) {
            if (isRefreshingBalance) {
              CircularProgressIndicator(
                color = PrimaryGreen,
                strokeWidth = 2.dp,
                modifier = Modifier.size(18.dp)
              )
            } else {
              Icon(Icons.Default.AccountBalanceWallet, contentDescription = "Refresh *144# Airtime Balance", tint = PrimaryGreen)
            }
          }
        },
        colors = TopAppBarDefaults.topAppBarColors(containerColor = DarkBackground)
      )
    },
    containerColor = DarkBackground
  ) { padding ->
    BoxWithConstraints(
      modifier = Modifier
        .fillMaxSize()
        .padding(padding)
    ) {
      val isWide = maxWidth >= 640.dp
      LazyColumn(
        modifier = Modifier
          .fillMaxSize()
          .widthIn(max = 960.dp)
          .align(Alignment.TopCenter),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 36.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
      ) {
        // 1. Timeframe selector pills
        item(key = "analytics_period", contentType = "selector") {
          PeriodSelectorRow(
            selected = selectedPeriod,
            onSelect = { selectedPeriod = it }
          )
        }

        // 2. Profit / Loss & Credit Health Hero Card
        item(key = "analytics_hero", contentType = "hero") {
          ProfitLossHeroCard(
            report = report,
            onTuneCosts = { showTuneCostsDialog = true },
            onRefreshBalance = { triggerBalanceRefresh() }
          )
        }

        // 3. Key Credit & Money KPIs (2x2 grid or 4-across on wide screens)
        item(key = "analytics_kpis", contentType = "kpis") {
          CreditAndRevenueKpiGrid(report = report, isWide = isWide)
        }

        // 4. Grouped Bar Graph: Money Received vs Credit Used vs Commission
        item(key = "analytics_bar_chart", contentType = "chart") {
          AnalyticsCard(
            title = "Money Received vs Credit Used",
            subtitle = "Side-by-side cash, airtime cost & commission (${selectedPeriod.label})",
            icon = Icons.Default.BarChart,
            iconTint = PrimaryGreen
          ) {
            GroupedComparisonBarChart(buckets = report.buckets)
          }
        }

        // 5. Smooth Line / Area Graph with interactive metric switcher
        item(key = "analytics_line_chart", contentType = "chart") {
          val labels = remember(report.buckets) { report.buckets.map { it.label } }
          val commSeries = remember(report.buckets) { report.buckets.map { it.commissionEarned } }
          val profitSeries = remember(report.buckets) { report.buckets.map { it.netProfit } }
          val receivedSeries = remember(report.buckets) { report.buckets.map { it.moneyReceived } }
          val creditSeries = remember(report.buckets) { report.buckets.map { it.effectiveCreditCost } }
          AnalyticsCard(
            title = "Performance Trend",
            subtitle = "Tap points to inspect values over ${selectedPeriod.label.lowercase(Locale.ROOT)}",
            icon = Icons.AutoMirrored.Filled.TrendingUp,
            iconTint = AccentTeal
          ) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
              TrendMetricSelector(
                selected = selectedTrendMetric,
                onSelect = { selectedTrendMetric = it }
              )
              when (selectedTrendMetric) {
                TrendMetric.COMMISSION -> {
                  AnalyticsLineTrendChart(
                    labels = labels,
                    primarySeries = commSeries,
                    primaryColor = AccentTeal,
                    primaryLabel = "Commission",
                    allowNegative = false
                  )
                }
                TrendMetric.NET_PROFIT -> {
                  AnalyticsLineTrendChart(
                    labels = labels,
                    primarySeries = profitSeries,
                    primaryColor = if (report.netProfitLoss >= 0) PrimaryGreen else StatusRed,
                    primaryLabel = "Net P&L",
                    allowNegative = true
                  )
                }
                TrendMetric.CASH_VS_CREDIT -> {
                  AnalyticsLineTrendChart(
                    labels = labels,
                    primarySeries = receivedSeries,
                    primaryColor = PrimaryGreen,
                    primaryLabel = "Received",
                    secondarySeries = creditSeries,
                    secondaryColor = StatusOrange,
                    secondaryLabel = "Credit",
                    allowNegative = false
                  )
                }
              }
            }
          }
        }

        // 6. Pie / Donut Charts: Credit Allocation & Offer Categories
        if (isWide) {
          item(key = "analytics_pies_wide", contentType = "chart_pair") {
            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.spacedBy(14.dp)
            ) {
              CreditAllocationPieCard(
                report = report,
                modifier = Modifier.weight(1f)
              )
              OfferCategoryPieCard(
                report = report,
                modifier = Modifier.weight(1f)
              )
            }
          }
        } else {
          item(key = "analytics_pie_credit", contentType = "chart") { CreditAllocationPieCard(report = report) }
          item(key = "analytics_pie_category", contentType = "chart") { OfferCategoryPieCard(report = report) }
        }

        // 7. Commission Report Card
        item(key = "analytics_commission_report", contentType = "report") {
          CommissionReportCard(
            report = report,
            isSyncing = isSyncingCommission,
            onSyncClick = {
              val hasSms = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_SMS) == PackageManager.PERMISSION_GRANTED
              if (hasSms) triggerCommissionSync() else smsPermLauncher.launch(Manifest.permission.READ_SMS)
            }
          )
        }

        // 8. Transaction Outcomes Bar Chart
        item(key = "analytics_status_breakdown", contentType = "chart") {
          AnalyticsCard(
            title = "Order Status Breakdown",
            subtitle = "${report.totalTransactions} order(s) • ${String.format(Locale.US, "%.1f%%", report.successRatePercent)} fulfillment rate",
            icon = Icons.Default.DonutLarge,
            iconTint = StatusBlue
          ) {
            if (report.totalTransactions == 0) {
              EmptyInlineNotice("No orders recorded in this period yet.")
            } else {
              HorizontalStatusBarChart(items = report.statusBreakdown)
            }
          }
        }

        // 9. Top Performing Offers Leaderboard
        item(key = "analytics_top_offers", contentType = "leaderboard") {
          TopOffersCard(offers = report.topOffers)
        }
      }
    }
  }

  if (showTuneCostsDialog) {
    TuneProfitSettingsDialog(
      currentDiscountPercent = settings.airtimeDiscountPercent,
      currentCommissionRate = settings.commissionRatePercent,
      onDismiss = { showTuneCostsDialog = false },
      onSave = { discount, commRate ->
        B5gRepository.updateSettings(
          settings.copy(
            airtimeDiscountPercent = discount,
            commissionRatePercent = commRate
          )
        )
        showTuneCostsDialog = false
        Toast.makeText(context, "Profit & commission rates updated", Toast.LENGTH_SHORT).show()
      }
    )
  }
}

@Composable
private fun PeriodSelectorRow(
  selected: AnalyticsPeriod,
  onSelect: (AnalyticsPeriod) -> Unit
) {
  Row(
    modifier = Modifier
      .fillMaxWidth()
      .clip(RoundedCornerShape(14.dp))
      .background(DarkSurface)
      .border(1.dp, BorderColor, RoundedCornerShape(14.dp))
      .padding(4.dp),
    horizontalArrangement = Arrangement.spacedBy(4.dp)
  ) {
    AnalyticsPeriod.entries.forEach { period ->
      val active = period == selected
      val tag = when (period) {
        AnalyticsPeriod.TODAY -> "analytics_period_today"
        AnalyticsPeriod.LAST_7_DAYS -> "analytics_period_7d"
        AnalyticsPeriod.LAST_30_DAYS -> "analytics_period_30d"
        AnalyticsPeriod.ALL_TIME -> "analytics_period_all"
      }
      Box(
        modifier = Modifier
          .weight(1f)
          .minimumInteractiveComponentSize()
          .heightIn(min = 40.dp)
          .clip(RoundedCornerShape(10.dp))
          .background(if (active) PrimaryGreen else Color.Transparent)
          .clickable { onSelect(period) }
          .testTag(tag),
        contentAlignment = Alignment.Center
      ) {
        Text(
          text = period.shortLabel,
          style = MaterialTheme.typography.labelMedium,
          fontWeight = FontWeight.Bold,
          color = if (active) DarkBackground else TextSecondary,
          maxLines = 1
        )
      }
    }
  }
}

@Composable
private fun ProfitLossHeroCard(
  report: AnalyticsReport,
  onTuneCosts: () -> Unit,
  onRefreshBalance: () -> Unit
) {
  val (statusColor, statusIcon) = when (report.profitStatus) {
    ProfitStatus.PROFIT -> PrimaryGreen to Icons.AutoMirrored.Filled.TrendingUp
    ProfitStatus.BREAK_EVEN -> StatusAmber to Icons.AutoMirrored.Filled.TrendingFlat
    ProfitStatus.LOSS -> StatusRed to Icons.AutoMirrored.Filled.TrendingDown
  }

  val utilFraction = (report.creditUtilizationPercent / 100.0).toFloat().coerceIn(0f, 1f)
  val animatedUtil by animateFloatAsState(
    targetValue = utilFraction,
    animationSpec = tween(durationMillis = 650, easing = FastOutSlowInEasing),
    label = "utilBar"
  )

  Card(
    shape = RoundedCornerShape(20.dp),
    colors = CardDefaults.cardColors(containerColor = DarkSurface),
    modifier = Modifier
      .fillMaxWidth()
      .border(1.dp, statusColor.copy(alpha = 0.35f), RoundedCornerShape(20.dp))
  ) {
    Column(
      modifier = Modifier
        .fillMaxWidth()
        .drawWithCache {
          val glowBrush = Brush.radialGradient(
            colors = listOf(statusColor.copy(alpha = 0.22f), Color.Transparent),
            center = Offset(size.width * 0.9f, size.height * 0.12f),
            radius = size.width * 0.72f
          )
          onDrawBehind {
            drawRect(brush = glowBrush)
          }
        }
        .padding(18.dp),
      verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
      ) {
        Surface(
          shape = RoundedCornerShape(20.dp),
          color = statusColor.copy(alpha = 0.18f),
          modifier = Modifier.testTag("analytics_profit_badge")
        ) {
          Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
          ) {
            Icon(
              imageVector = statusIcon,
              contentDescription = null,
              tint = statusColor,
              modifier = Modifier.size(16.dp)
            )
            Text(
              text = report.profitStatus.label,
              style = MaterialTheme.typography.labelSmall,
              fontWeight = FontWeight.ExtraBold,
              color = statusColor,
              letterSpacing = 0.6.sp
            )
          }
        }

        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(4.dp),
          modifier = Modifier
            .minimumInteractiveComponentSize()
            .clip(RoundedCornerShape(10.dp))
            .background(DarkSurfaceVariant.copy(alpha = 0.75f))
            .clickable(onClick = onTuneCosts)
            .padding(horizontal = 10.dp, vertical = 6.dp)
            .testTag("analytics_tune_costs_button")
        ) {
          Icon(
            imageVector = Icons.Default.Tune,
            contentDescription = "Adjust credit discount and commission rate",
            tint = TextPrimary,
            modifier = Modifier.size(15.dp)
          )
          Text(
            text = if (report.airtimeDiscountPercent > 0.0) {
              "${String.format(Locale.US, "%.1f", report.airtimeDiscountPercent)}% Disc"
            } else {
              "Rates"
            },
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            color = TextPrimary
          )
        }
      }

      Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(
          text = "Net Profit / Loss (${report.period.label})",
          style = MaterialTheme.typography.labelMedium,
          color = TextSecondary
        )
        Row(
          verticalAlignment = Alignment.Bottom,
          horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
          Text(
            text = formatKsh(report.netProfitLoss, showSign = true),
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.ExtraBold,
            color = TextPrimary,
            modifier = Modifier.testTag("analytics_net_profit_value")
          )
          Text(
            text = "${String.format(Locale.US, "%+.1f", report.profitMarginPercent)}% margin",
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Bold,
            color = statusColor,
            modifier = Modifier.padding(bottom = 5.dp)
          )
        }
      }

      // Formula comparison row: Cash Received vs Credit Cost + Commission
      Surface(
        shape = RoundedCornerShape(12.dp),
        color = DarkBackground.copy(alpha = 0.55f),
        modifier = Modifier.fillMaxWidth()
      ) {
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 10.dp),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically
        ) {
          FormulaMiniItem(label = "Fulfilled Cash", value = "Ksh ${formatCompactKsh(report.fulfilledMoneyReceived)}", color = PrimaryGreen)
          Text("+", color = TextSecondary, fontWeight = FontWeight.Bold)
          FormulaMiniItem(label = "Commission", value = "Ksh ${formatCompactKsh(report.commissionEarned)}", color = AccentTeal)
          Text("−", color = TextSecondary, fontWeight = FontWeight.Bold)
          FormulaMiniItem(label = "Credit Cost", value = "Ksh ${formatCompactKsh(report.effectiveCreditCost)}", color = StatusOrange)
        }
      }

      // Cash vs Credit surplus note if unfulfilled money received exists
      if (report.unfulfilledMoneyReceived > 0.01) {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
          Icon(
            imageVector = Icons.Default.Info,
            contentDescription = null,
            tint = StatusAmber,
            modifier = Modifier.size(15.dp)
          )
          Text(
            text = "Total M-Pesa received exceeds credit used by ${formatKsh(report.cashVsCreditDiff)} (${formatKsh(report.unfulfilledMoneyReceived)} pending/failed).",
            style = MaterialTheme.typography.labelSmall,
            color = StatusAmber
          )
        }
      }

      // Credit utilization progress bar
      Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically
        ) {
          Text(
            text = "Credit Utilization (${String.format(Locale.US, "%.0f%%", report.creditUtilizationPercent)})",
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            color = TextSecondary
          )
          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .clickable(onClick = onRefreshBalance)
          ) {
            Text(
              text = "Avail: ${formatKsh(report.creditAvailable)}",
              style = MaterialTheme.typography.labelSmall,
              fontWeight = FontWeight.Bold,
              color = PrimaryGreen
            )
            Icon(
              imageVector = Icons.Default.Refresh,
              contentDescription = "Refresh airtime balance",
              tint = PrimaryGreen,
              modifier = Modifier.size(13.dp)
            )
          }
        }
        Box(
          modifier = Modifier
            .fillMaxWidth()
            .height(9.dp)
            .clip(RoundedCornerShape(5.dp))
            .background(DarkSurfaceVariant)
        ) {
          if (animatedUtil > 0f) {
            Box(
              modifier = Modifier
                .fillMaxWidth(animatedUtil.coerceAtLeast(0.03f))
                .fillMaxHeight()
                .clip(RoundedCornerShape(5.dp))
                .background(
                  Brush.horizontalGradient(listOf(StatusOrange, StatusAmber))
                )
            )
          }
        }
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceBetween
        ) {
          Text(
            text = "Used: ${formatKsh(report.creditUsed)}",
            style = MaterialTheme.typography.labelSmall,
            fontSize = 10.sp,
            color = StatusOrange
          )
          Text(
            text = "Total Pool: ${formatKsh(report.openingCreditPool)}",
            style = MaterialTheme.typography.labelSmall,
            fontSize = 10.sp,
            color = TextSecondary
          )
        }
      }
    }
  }
}

@Composable
private fun FormulaMiniItem(label: String, value: String, color: Color) {
  Column(horizontalAlignment = Alignment.CenterHorizontally) {
    Text(text = label, style = MaterialTheme.typography.labelSmall, fontSize = 10.sp, color = TextSecondary)
    Text(text = value, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, color = color)
  }
}

@Composable
private fun CreditAndRevenueKpiGrid(report: AnalyticsReport, isWide: Boolean) {
  val items = listOf(
    Triple("Credit Available", formatKsh(report.creditAvailable), Icons.Default.AccountBalanceWallet to PrimaryGreen),
    Triple("Credit Used", formatKsh(report.creditUsed), Icons.Default.DataUsage to StatusOrange),
    Triple("Money Received", formatKsh(report.moneyReceivedTotal), Icons.Default.Payments to StatusBlue),
    Triple("Commission", formatKsh(report.commissionEarned), Icons.Default.Stars to AccentTeal)
  )
  val subtitles = listOf(
    "Live balance (*144#)",
    if (report.airtimeDiscountPercent > 0.0) "Cost ${formatKsh(report.effectiveCreditCost)}" else "${report.fulfilledOrders} fulfilled order(s)",
    "${report.totalTransactions} payment(s) • Avg Ksh ${formatCompactKsh(report.avgOrderValue)}",
    "Est. +${formatKsh(report.estimatedPendingCommission)} pending"
  )

  if (isWide) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
      items.forEachIndexed { idx, (label, value, iconPair) ->
        KpiMetricCard(
          label = label,
          value = value,
          subtitle = subtitles[idx],
          icon = iconPair.first,
          accent = iconPair.second,
          modifier = Modifier.weight(1f)
        )
      }
    }
  } else {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
      Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        KpiMetricCard(items[0].first, items[0].second, subtitles[0], items[0].third.first, items[0].third.second, Modifier.weight(1f))
        KpiMetricCard(items[1].first, items[1].second, subtitles[1], items[1].third.first, items[1].third.second, Modifier.weight(1f))
      }
      Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        KpiMetricCard(items[2].first, items[2].second, subtitles[2], items[2].third.first, items[2].third.second, Modifier.weight(1f))
        KpiMetricCard(items[3].first, items[3].second, subtitles[3], items[3].third.first, items[3].third.second, Modifier.weight(1f))
      }
    }
  }
}

@Composable
private fun KpiMetricCard(
  label: String,
  value: String,
  subtitle: String,
  icon: ImageVector,
  accent: Color,
  modifier: Modifier = Modifier
) {
  Card(
    shape = RoundedCornerShape(16.dp),
    colors = CardDefaults.cardColors(containerColor = DarkSurface),
    modifier = modifier.border(1.dp, BorderColor, RoundedCornerShape(16.dp))
  ) {
    Column(
      modifier = Modifier
        .fillMaxWidth()
        .padding(14.dp),
      verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
      ) {
        Text(
          text = label,
          style = MaterialTheme.typography.labelSmall,
          color = TextSecondary,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
          modifier = Modifier.weight(1f)
        )
        Box(
          modifier = Modifier
            .size(28.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(accent.copy(alpha = 0.16f)),
          contentAlignment = Alignment.Center
        ) {
          Icon(imageVector = icon, contentDescription = null, tint = accent, modifier = Modifier.size(16.dp))
        }
      }
      Text(
        text = value,
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.Bold,
        color = TextPrimary,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis
      )
      Text(
        text = subtitle,
        style = MaterialTheme.typography.labelSmall,
        fontSize = 10.sp,
        color = TextSecondary,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis
      )
    }
  }
}

@Composable
private fun TrendMetricSelector(
  selected: TrendMetric,
  onSelect: (TrendMetric) -> Unit
) {
  Row(
    modifier = Modifier.fillMaxWidth(),
    horizontalArrangement = Arrangement.spacedBy(8.dp)
  ) {
    TrendMetric.entries.forEach { metric ->
      val active = metric == selected
      Surface(
        shape = RoundedCornerShape(20.dp),
        color = if (active) AccentTeal.copy(alpha = 0.22f) else DarkSurfaceVariant,
        modifier = Modifier
          .minimumInteractiveComponentSize()
          .heightIn(min = 36.dp)
          .clip(RoundedCornerShape(20.dp))
          .clickable { onSelect(metric) }
          .border(
            width = 1.dp,
            color = if (active) AccentTeal else Color.Transparent,
            shape = RoundedCornerShape(20.dp)
          )
      ) {
        Box(
          modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
          contentAlignment = Alignment.Center
        ) {
          Text(
            text = metric.label,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            color = if (active) AccentTeal else TextSecondary,
            maxLines = 1
          )
        }
      }
    }
  }
}

@Composable
private fun CreditAllocationPieCard(
  report: AnalyticsReport,
  modifier: Modifier = Modifier
) {
  val slices = remember(report) {
    listOf(
      DonutSlice(
        label = "Available Credit",
        value = report.creditAvailable,
        color = PrimaryGreen,
        subtitle = "Remaining airtime"
      ),
      DonutSlice(
        label = "Used Credit",
        value = report.creditUsed,
        color = StatusOrange,
        subtitle = "${report.fulfilledOrders} fulfilled order(s)"
      ),
      DonutSlice(
        label = "Unfulfilled Cash",
        value = report.unfulfilledMoneyReceived,
        color = StatusAmber,
        subtitle = "${report.pendingOrders + report.failedOrders + report.unmatchedOrders} pending/failed"
      )
    )
  }

  AnalyticsCard(
    title = "Credit Distribution",
    subtitle = "Available vs used credit & unfulfilled orders",
    icon = Icons.Default.PieChart,
    iconTint = StatusOrange,
    modifier = modifier
  ) {
    AnalyticsDonutChart(
      slices = slices,
      centerTitle = "Credit Pool",
      centerValue = "Ksh ${formatCompactKsh(report.openingCreditPool)}",
      emptyMessage = "Check your *144# balance or complete an order to visualize credit distribution."
    )
  }
}

@Composable
private fun OfferCategoryPieCard(
  report: AnalyticsReport,
  modifier: Modifier = Modifier
) {
  val slices = remember(report) {
    report.categoryBreakdown.map { item ->
      val color = when (item.category) {
        OfferCategory.DATA -> PrimaryGreen
        OfferCategory.MINUTES -> StatusBlue
        OfferCategory.SMS -> StatusPurple
        OfferCategory.TUNUKIWA -> StatusOrange
        OfferCategory.ALL -> AccentTeal
      }
      DonutSlice(
        label = item.label,
        value = item.revenue,
        color = color,
        subtitle = "${item.orderCount} order(s) • Comm ${formatKsh(item.commission)}"
      )
    }
  }

  AnalyticsCard(
    title = "Sales by Category",
    subtitle = "Revenue share across Data, Minutes, SMS & Tunukiwa",
    icon = Icons.Default.Category,
    iconTint = StatusPurple,
    modifier = modifier
  ) {
    AnalyticsDonutChart(
      slices = slices,
      centerTitle = "Fulfilled Sales",
      centerValue = "Ksh ${formatCompactKsh(report.fulfilledMoneyReceived)}",
      emptyMessage = "No fulfilled category sales in this period yet."
    )
  }
}

@Composable
private fun CommissionReportCard(
  report: AnalyticsReport,
  isSyncing: Boolean,
  onSyncClick: () -> Unit
) {
  AnalyticsCard(
    title = "Commission Report",
    subtitle = "Verified Safaricom commission SMS summary",
    icon = Icons.Default.WorkspacePremium,
    iconTint = AccentTeal,
    trailing = {
      TextButton(
        onClick = onSyncClick,
        modifier = Modifier
          .minimumInteractiveComponentSize()
          .testTag("analytics_commission_sync_text_button")
      ) {
        if (isSyncing) {
          CircularProgressIndicator(color = AccentTeal, strokeWidth = 2.dp, modifier = Modifier.size(16.dp))
        } else {
          Icon(Icons.Default.Sync, contentDescription = null, tint = AccentTeal, modifier = Modifier.size(16.dp))
          Spacer(modifier = Modifier.width(4.dp))
          Text("Sync SMS", color = AccentTeal, fontWeight = FontWeight.Bold, fontSize = 12.sp)
        }
      }
    }
  ) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp)
      ) {
        MiniStatTile("Verified Total", formatKsh(report.commissionEarned), AccentTeal, Modifier.weight(1f))
        MiniStatTile("Today", formatKsh(report.commissionToday), PrimaryGreen, Modifier.weight(1f))
      }
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp)
      ) {
        MiniStatTile(
          "Est. Pending (${report.awaitingCommissionOrders})",
          formatKsh(report.estimatedPendingCommission),
          StatusAmber,
          Modifier.weight(1f)
        )
        MiniStatTile(
          "Best Day",
          if (report.bestDayCommission > 0.0) "${report.bestDayLabel} (${formatCompactKsh(report.bestDayCommission)})" else "—",
          StatusBlue,
          Modifier.weight(1f)
        )
      }
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp)
      ) {
        MiniStatTile("Avg / Order", formatKsh(report.averageCommissionPerOrder), TextPrimary, Modifier.weight(1f))
        MiniStatTile("Unique Buyers", "${report.uniqueCustomers}", StatusPurple, Modifier.weight(1f))
      }
    }
  }
}

@Composable
private fun MiniStatTile(
  label: String,
  value: String,
  accent: Color,
  modifier: Modifier = Modifier
) {
  Column(
    modifier = modifier
      .clip(RoundedCornerShape(12.dp))
      .background(DarkSurfaceVariant.copy(alpha = 0.65f))
      .padding(horizontal = 12.dp, vertical = 10.dp),
    verticalArrangement = Arrangement.spacedBy(2.dp)
  ) {
    Text(
      text = label,
      style = MaterialTheme.typography.labelSmall,
      fontSize = 10.sp,
      color = TextSecondary,
      maxLines = 1,
      overflow = TextOverflow.Ellipsis
    )
    Text(
      text = value,
      style = MaterialTheme.typography.titleSmall,
      fontWeight = FontWeight.Bold,
      color = accent,
      maxLines = 1,
      overflow = TextOverflow.Ellipsis
    )
  }
}

@Composable
private fun TopOffersCard(offers: List<OfferPerformance>) {
  AnalyticsCard(
    title = "Top Performing Offers",
    subtitle = "Ranked by fulfilled revenue and Safaricom commission",
    icon = Icons.Default.EmojiEvents,
    iconTint = StatusAmber
  ) {
    if (offers.isEmpty()) {
      EmptyInlineNotice("Complete orders to rank your top selling bundles.")
    } else {
      val maxRev = offers.maxOf { it.revenue }.coerceAtLeast(1.0)
      Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        offers.forEachIndexed { idx, offer ->
          val barRatio = (offer.revenue / maxRev).toFloat().coerceIn(0.04f, 1f)
          val catColor = when (offer.category) {
            OfferCategory.DATA -> PrimaryGreen
            OfferCategory.MINUTES -> StatusBlue
            OfferCategory.SMS -> StatusPurple
            OfferCategory.TUNUKIWA -> StatusOrange
            OfferCategory.ALL -> AccentTeal
          }
          Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(
              modifier = Modifier.fillMaxWidth(),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.SpaceBetween
            ) {
              Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.weight(1f)
              ) {
                Box(
                  modifier = Modifier
                    .size(22.dp)
                    .clip(CircleShape)
                    .background(catColor.copy(alpha = 0.2f)),
                  contentAlignment = Alignment.Center
                ) {
                  Text(
                    text = "${idx + 1}",
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    color = catColor
                  )
                }
                Column(modifier = Modifier.weight(1f)) {
                  Text(
                    text = offer.offerName,
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Bold,
                    color = TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                  )
                  Text(
                    text = "${offer.orders} order(s) • Comm ${formatKsh(offer.commission)}",
                    style = MaterialTheme.typography.labelSmall,
                    fontSize = 10.sp,
                    color = TextSecondary
                  )
                }
              }
              Text(
                text = formatKsh(offer.revenue),
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.Bold,
                color = PrimaryGreen
              )
            }
            Box(
              modifier = Modifier
                .fillMaxWidth()
                .height(5.dp)
                .clip(RoundedCornerShape(3.dp))
                .background(DarkSurfaceVariant)
            ) {
              Box(
                modifier = Modifier
                  .fillMaxWidth(barRatio)
                  .fillMaxHeight()
                  .clip(RoundedCornerShape(3.dp))
                  .background(catColor)
              )
            }
          }
        }
      }
    }
  }
}

@Composable
private fun AnalyticsCard(
  title: String,
  subtitle: String,
  icon: ImageVector,
  iconTint: Color,
  modifier: Modifier = Modifier,
  trailing: (@Composable () -> Unit)? = null,
  content: @Composable () -> Unit
) {
  Card(
    shape = RoundedCornerShape(18.dp),
    colors = CardDefaults.cardColors(containerColor = DarkSurface),
    modifier = modifier
      .fillMaxWidth()
      .border(1.dp, BorderColor, RoundedCornerShape(18.dp))
  ) {
    Column(
      modifier = Modifier
        .fillMaxWidth()
        .padding(16.dp),
      verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
      ) {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(10.dp),
          modifier = Modifier.weight(1f)
        ) {
          Box(
            modifier = Modifier
              .size(34.dp)
              .clip(RoundedCornerShape(10.dp))
              .background(iconTint.copy(alpha = 0.16f)),
            contentAlignment = Alignment.Center
          ) {
            Icon(imageVector = icon, contentDescription = null, tint = iconTint, modifier = Modifier.size(19.dp))
          }
          Column {
            Text(
              text = title,
              style = MaterialTheme.typography.titleSmall,
              fontWeight = FontWeight.Bold,
              color = TextPrimary,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis
            )
            Text(
              text = subtitle,
              style = MaterialTheme.typography.labelSmall,
              color = TextSecondary,
              maxLines = 1,
              overflow = TextOverflow.Ellipsis
            )
          }
        }
        trailing?.invoke()
      }
      content()
    }
  }
}

@Composable
private fun EmptyInlineNotice(message: String) {
  Box(
    modifier = Modifier
      .fillMaxWidth()
      .clip(RoundedCornerShape(12.dp))
      .background(DarkSurfaceVariant.copy(alpha = 0.45f))
      .padding(vertical = 22.dp, horizontal = 16.dp),
    contentAlignment = Alignment.Center
  ) {
    Text(
      text = message,
      style = MaterialTheme.typography.bodySmall,
      color = TextSecondary
    )
  }
}

@Composable
private fun TuneProfitSettingsDialog(
  currentDiscountPercent: Double,
  currentCommissionRate: Double,
  onDismiss: () -> Unit,
  onSave: (discountPercent: Double, commissionRate: Double) -> Unit
) {
  var discountText by remember { mutableStateOf(if (currentDiscountPercent == 0.0) "0" else currentDiscountPercent.toString()) }
  var rateText by remember { mutableStateOf(currentCommissionRate.toString()) }

  AlertDialog(
    onDismissRequest = onDismiss,
    containerColor = DarkSurface,
    title = {
      Text("Profit & Commission Rates", color = TextPrimary, fontWeight = FontWeight.Bold)
    },
    text = {
      Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
          text = "Set your airtime purchase discount (if you buy credit below face value) and estimated commission rate for awaiting orders.",
          style = MaterialTheme.typography.bodySmall,
          color = TextSecondary
        )
        OutlinedTextField(
          value = discountText,
          onValueChange = { discountText = it },
          label = { Text("Airtime Purchase Discount (%)") },
          placeholder = { Text("0 for face value, e.g. 5") },
          singleLine = true,
          keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
          colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = PrimaryGreen,
            unfocusedBorderColor = BorderColor,
            focusedTextColor = TextPrimary,
            unfocusedTextColor = TextPrimary,
            focusedLabelColor = PrimaryGreen,
            unfocusedLabelColor = TextSecondary
          ),
          modifier = Modifier
            .fillMaxWidth()
            .testTag("analytics_discount_input")
        )
        OutlinedTextField(
          value = rateText,
          onValueChange = { rateText = it },
          label = { Text("Estimated Commission Rate (%)") },
          placeholder = { Text("e.g. 6.0") },
          singleLine = true,
          keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
          colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = AccentTeal,
            unfocusedBorderColor = BorderColor,
            focusedTextColor = TextPrimary,
            unfocusedTextColor = TextPrimary,
            focusedLabelColor = AccentTeal,
            unfocusedLabelColor = TextSecondary
          ),
          modifier = Modifier
            .fillMaxWidth()
            .testTag("analytics_commission_rate_input")
        )
      }
    },
    confirmButton = {
      Button(
        onClick = {
          val disc = discountText.toDoubleOrNull()?.coerceIn(0.0, 99.0) ?: currentDiscountPercent
          val rate = rateText.toDoubleOrNull()?.coerceIn(0.0, 100.0) ?: currentCommissionRate
          onSave(disc, rate)
        },
        colors = ButtonDefaults.buttonColors(containerColor = PrimaryGreen, contentColor = DarkBackground),
        modifier = Modifier.testTag("analytics_save_rates_button")
      ) {
        Text("Save", fontWeight = FontWeight.Bold)
      }
    },
    dismissButton = {
      TextButton(onClick = onDismiss) {
        Text("Cancel", color = TextSecondary)
      }
    }
  )
}
