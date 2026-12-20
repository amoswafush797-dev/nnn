package com.b5g.data

import com.b5g.model.OfferCategory
import com.b5g.model.OfferItem
import com.b5g.model.ReceiverTransaction
import com.b5g.model.TransactionStatus
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.abs

enum class AnalyticsPeriod(val label: String, val shortLabel: String) {
  TODAY("Today", "Today"),
  LAST_7_DAYS("Last 7 Days", "7D"),
  LAST_30_DAYS("Last 30 Days", "30D"),
  ALL_TIME("All Time", "All")
}

enum class ProfitStatus(val label: String) {
  PROFIT("IN PROFIT"),
  BREAK_EVEN("BREAK-EVEN"),
  LOSS("AT LOSS")
}

enum class TrendMetric(val label: String) {
  COMMISSION("Commission"),
  NET_PROFIT("Net Profit"),
  CASH_VS_CREDIT("Rev vs Credit")
}

data class AnalyticsBucket(
  val label: String,
  val moneyReceived: Double,
  val fulfilledRevenue: Double,
  val creditUsed: Double,
  val effectiveCreditCost: Double,
  val commissionEarned: Double,
  val orderCount: Int
) {
  val netProfit: Double
    get() = (fulfilledRevenue + commissionEarned) - effectiveCreditCost
}

data class CategoryBreakdown(
  val category: OfferCategory,
  val label: String,
  val revenue: Double,
  val commission: Double,
  val orderCount: Int,
  val sharePercent: Double
)

data class StatusBreakdown(
  val statusGroupLabel: String,
  val count: Int,
  val amount: Double,
  val sharePercent: Double,
  val statusKey: String
)

data class OfferPerformance(
  val offerName: String,
  val category: OfferCategory,
  val orders: Int,
  val revenue: Double,
  val commission: Double
)

data class AnalyticsReport(
  val period: AnalyticsPeriod,
  val totalTransactions: Int,
  val fulfilledOrders: Int,
  val successfulVerifiedOrders: Int,
  val awaitingCommissionOrders: Int,
  val pendingOrders: Int,
  val failedOrders: Int,
  val unmatchedOrders: Int,
  val successRatePercent: Double,
  val creditAvailable: Double,
  val creditUsed: Double,
  val effectiveCreditCost: Double,
  val openingCreditPool: Double,
  val creditUtilizationPercent: Double,
  val airtimeDiscountPercent: Double,
  val commissionRatePercent: Double,
  val moneyReceivedTotal: Double,
  val fulfilledMoneyReceived: Double,
  val unfulfilledMoneyReceived: Double,
  val commissionEarned: Double,
  val commissionToday: Double,
  val estimatedPendingCommission: Double,
  val averageCommissionPerOrder: Double,
  val bestDayLabel: String,
  val bestDayCommission: Double,
  val netProfitLoss: Double,
  val cashVsCreditDiff: Double,
  val profitMarginPercent: Double,
  val profitStatus: ProfitStatus,
  val buckets: List<AnalyticsBucket>,
  val categoryBreakdown: List<CategoryBreakdown>,
  val statusBreakdown: List<StatusBreakdown>,
  val topOffers: List<OfferPerformance>,
  val avgOrderValue: Double,
  val uniqueCustomers: Int
)

object B5gAnalytics {

  fun computeReport(
    transactions: List<ReceiverTransaction>,
    offers: List<OfferItem>,
    airtimeBalance: Double,
    period: AnalyticsPeriod,
    commissionRatePercent: Double = 6.0,
    airtimeDiscountPercent: Double = 0.0,
    nowMs: Long = System.currentTimeMillis(),
    persistedSalesAirtimeUsedToday: Double = 0.0
  ): AnalyticsReport {
    val todayStart = B5gRepository.startOfDayMs(nowMs)
    val startMs = when (period) {
      AnalyticsPeriod.TODAY -> todayStart
      AnalyticsPeriod.LAST_7_DAYS -> todayStart - 6L * 86_400_000L
      AnalyticsPeriod.LAST_30_DAYS -> todayStart - 29L * 86_400_000L
      AnalyticsPeriod.ALL_TIME -> 0L
    }

    val safeDiscount = airtimeDiscountPercent.coerceIn(0.0, 99.0)
    val safeRate = commissionRatePercent.coerceIn(0.0, 100.0)
    val costMultiplier = 1.0 - (safeDiscount / 100.0)

    val filtered = transactions.filter { tx ->
      period == AnalyticsPeriod.ALL_TIME || tx.timestampMs >= startMs
    }

    // Separate real customer payment records from synthetic standalone commission entries
    val customerTxs = filtered.filter { tx ->
      !tx.source.equals("Safaricom SMS", ignoreCase = true) || tx.amount > 0.0
    }

    val fulfilledTxs = customerTxs.filter {
      it.status == TransactionStatus.SUCCESSFUL || it.status == TransactionStatus.AWAITING_COMMISSION
    }
    val verifiedSuccessTxs = customerTxs.filter { it.status == TransactionStatus.SUCCESSFUL }
    val awaitingTxs = customerTxs.filter { it.status == TransactionStatus.AWAITING_COMMISSION }
    val pendingTxs = customerTxs.filter {
      it.status == TransactionStatus.PENDING ||
        it.status == TransactionStatus.SCHEDULED ||
        it.status == TransactionStatus.SITELINK
    }
    val failedTxs = customerTxs.filter {
      it.status == TransactionStatus.FAILED || it.status == TransactionStatus.ERROR
    }
    val unmatchedTxs = customerTxs.filter { it.status == TransactionStatus.UNMATCHED }

    val moneyReceivedTotal = customerTxs.sumOf { it.amount.coerceAtLeast(0.0) }
    val fulfilledMoneyReceived = fulfilledTxs.sumOf { it.amount.coerceAtLeast(0.0) }
    val unfulfilledMoneyReceived = (moneyReceivedTotal - fulfilledMoneyReceived).coerceAtLeast(0.0)

    val todayFulfilledFromTxs = B5gRepository.calculateAirtimeUsedToday(transactions, nowMs)
    val deletedTodaySalesDelta = (persistedSalesAirtimeUsedToday - todayFulfilledFromTxs).coerceAtLeast(0.0)
    val creditUsed = fulfilledMoneyReceived + deletedTodaySalesDelta
    val effectiveCreditCost = creditUsed * costMultiplier
    val creditAvailable = airtimeBalance.coerceAtLeast(0.0)
    val openingCreditPool = creditAvailable + creditUsed
    val creditUtilizationPercent = if (openingCreditPool > 0.0) {
      ((creditUsed / openingCreditPool) * 100.0).coerceIn(0.0, 100.0)
    } else {
      0.0
    }

    // Include any standalone commission entries for accurate Safaricom commission totals
    val commissionEarned = filtered
      .filter { it.status == TransactionStatus.SUCCESSFUL && it.commissionEarned > 0.0 }
      .sumOf { it.commissionEarned }

    val commissionToday = transactions
      .filter {
        it.timestampMs >= todayStart &&
          it.status == TransactionStatus.SUCCESSFUL &&
          it.commissionEarned > 0.0
      }
      .sumOf { it.commissionEarned }

    val awaitingAmount = awaitingTxs.sumOf { it.amount.coerceAtLeast(0.0) }
    val estimatedPendingCommission = awaitingAmount * (safeRate / 100.0)

    val verifiedWithCommCount = filtered.count {
      it.status == TransactionStatus.SUCCESSFUL && it.commissionEarned > 0.0
    }
    val avgCommission = if (verifiedWithCommCount > 0) {
      commissionEarned / verifiedWithCommCount
    } else {
      0.0
    }

    // Profit / Loss calculation comparing revenue + commission earned against effective airtime cost
    val netProfitLoss = (fulfilledMoneyReceived + commissionEarned) - effectiveCreditCost
    val cashVsCreditDiff = moneyReceivedTotal - effectiveCreditCost
    val baseRevenue = if (fulfilledMoneyReceived > 0.0) fulfilledMoneyReceived else moneyReceivedTotal
    val profitMarginPercent = if (baseRevenue > 0.0) {
      (netProfitLoss / baseRevenue) * 100.0
    } else {
      0.0
    }
    val profitStatus = when {
      netProfitLoss > 0.01 -> ProfitStatus.PROFIT
      netProfitLoss < -0.01 -> ProfitStatus.LOSS
      else -> ProfitStatus.BREAK_EVEN
    }

    val successRatePercent = if (customerTxs.isNotEmpty()) {
      (fulfilledTxs.size.toDouble() / customerTxs.size.toDouble()) * 100.0
    } else {
      0.0
    }

    val avgOrderValue = if (fulfilledTxs.isNotEmpty()) {
      fulfilledMoneyReceived / fulfilledTxs.size
    } else {
      0.0
    }

    val uniqueCustomers = customerTxs
      .map { B5gRepository.normalizeKenyanPhone(it.customerPhone).ifBlank { it.customerPhone.trim() } }
      .filter { it.isNotBlank() && !it.contains("*") }
      .toSet()
      .size

    // Best day commission within the period
    val dayFmt = SimpleDateFormat("EEE d MMM", Locale.US)
    val dayKeyFmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)
    val bestDayEntry = filtered
      .filter { it.status == TransactionStatus.SUCCESSFUL && it.commissionEarned > 0.0 }
      .groupBy { dayKeyFmt.format(Date(it.timestampMs)) }
      .mapValues { (_, list) ->
        val sampleTs = list.first().timestampMs
        dayFmt.format(Date(sampleTs)) to list.sumOf { it.commissionEarned }
      }
      .values
      .maxByOrNull { it.second }

    val buckets = buildBuckets(
      period = period,
      transactions = filtered,
      costMultiplier = costMultiplier,
      nowMs = nowMs
    )

    val categoryBreakdown = buildCategoryBreakdown(fulfilledTxs, offers, fulfilledMoneyReceived)
    val statusBreakdown = buildStatusBreakdown(
      customerTxs = customerTxs,
      verifiedSuccess = verifiedSuccessTxs,
      awaiting = awaitingTxs,
      failed = failedTxs,
      pending = pendingTxs,
      unmatched = unmatchedTxs
    )
    val topOffers = buildTopOffers(fulfilledTxs, offers)

    return AnalyticsReport(
      period = period,
      totalTransactions = customerTxs.size,
      fulfilledOrders = fulfilledTxs.size,
      successfulVerifiedOrders = verifiedSuccessTxs.size,
      awaitingCommissionOrders = awaitingTxs.size,
      pendingOrders = pendingTxs.size,
      failedOrders = failedTxs.size,
      unmatchedOrders = unmatchedTxs.size,
      successRatePercent = successRatePercent,
      creditAvailable = creditAvailable,
      creditUsed = creditUsed,
      effectiveCreditCost = effectiveCreditCost,
      openingCreditPool = openingCreditPool,
      creditUtilizationPercent = creditUtilizationPercent,
      airtimeDiscountPercent = safeDiscount,
      commissionRatePercent = safeRate,
      moneyReceivedTotal = moneyReceivedTotal,
      fulfilledMoneyReceived = fulfilledMoneyReceived,
      unfulfilledMoneyReceived = unfulfilledMoneyReceived,
      commissionEarned = commissionEarned,
      commissionToday = commissionToday,
      estimatedPendingCommission = estimatedPendingCommission,
      averageCommissionPerOrder = avgCommission,
      bestDayLabel = bestDayEntry?.first ?: "—",
      bestDayCommission = bestDayEntry?.second ?: 0.0,
      netProfitLoss = netProfitLoss,
      cashVsCreditDiff = cashVsCreditDiff,
      profitMarginPercent = profitMarginPercent,
      profitStatus = profitStatus,
      buckets = buckets,
      categoryBreakdown = categoryBreakdown,
      statusBreakdown = statusBreakdown,
      topOffers = topOffers,
      avgOrderValue = avgOrderValue,
      uniqueCustomers = uniqueCustomers
    )
  }

  private fun buildBuckets(
    period: AnalyticsPeriod,
    transactions: List<ReceiverTransaction>,
    costMultiplier: Double,
    nowMs: Long
  ): List<AnalyticsBucket> {
    val todayStart = B5gRepository.startOfDayMs(nowMs)
    val cal = Calendar.getInstance()

    fun summarizeBucket(label: String, list: List<ReceiverTransaction>): AnalyticsBucket {
      val customerList = list.filter { !it.source.equals("Safaricom SMS", ignoreCase = true) || it.amount > 0.0 }
      val fulfilled = customerList.filter {
        it.status == TransactionStatus.SUCCESSFUL || it.status == TransactionStatus.AWAITING_COMMISSION
      }
      val received = customerList.sumOf { it.amount.coerceAtLeast(0.0) }
      val fulfilledRev = fulfilled.sumOf { it.amount.coerceAtLeast(0.0) }
      val comm = list
        .filter { it.status == TransactionStatus.SUCCESSFUL && it.commissionEarned > 0.0 }
        .sumOf { it.commissionEarned }
      return AnalyticsBucket(
        label = label,
        moneyReceived = received,
        fulfilledRevenue = fulfilledRev,
        creditUsed = fulfilledRev,
        effectiveCreditCost = fulfilledRev * costMultiplier,
        commissionEarned = comm,
        orderCount = fulfilled.size
      )
    }

    return when (period) {
      AnalyticsPeriod.TODAY -> {
        val slots = listOf(
          0..3 to "12am",
          4..7 to "4am",
          8..11 to "8am",
          12..15 to "12pm",
          16..19 to "4pm",
          20..23 to "8pm"
        )
        slots.map { (range, label) ->
          val items = transactions.filter { tx ->
            if (tx.timestampMs < todayStart) return@filter false
            cal.timeInMillis = tx.timestampMs
            cal.get(Calendar.HOUR_OF_DAY) in range
          }
          summarizeBucket(label, items)
        }
      }
      AnalyticsPeriod.LAST_7_DAYS -> {
        val fmt = SimpleDateFormat("EEE", Locale.US)
        (6 downTo 0).map { daysAgo ->
          val dayStart = todayStart - daysAgo * 86_400_000L
          val dayEnd = dayStart + 86_400_000L
          val items = transactions.filter { it.timestampMs in dayStart until dayEnd }
          summarizeBucket(fmt.format(Date(dayStart)), items)
        }
      }
      AnalyticsPeriod.LAST_30_DAYS -> {
        val weekRanges = (4 downTo 0).map { weeksAgo ->
          val bucketEnd = todayStart + 86_400_000L - weeksAgo * 6L * 86_400_000L
          val bucketStart = bucketEnd - 6L * 86_400_000L
          val lbl = "W${5 - weeksAgo}"
          lbl to (bucketStart until bucketEnd)
        }
        weekRanges.map { (lbl, range) ->
          val items = transactions.filter { it.timestampMs in range }
          summarizeBucket(lbl, items)
        }
      }
      AnalyticsPeriod.ALL_TIME -> {
        val monthFmt = SimpleDateFormat("MMM", Locale.US)
        val nowCal = Calendar.getInstance().apply {
          timeInMillis = nowMs
          set(Calendar.DAY_OF_MONTH, 1)
          set(Calendar.HOUR_OF_DAY, 0)
          set(Calendar.MINUTE, 0)
          set(Calendar.SECOND, 0)
          set(Calendar.MILLISECOND, 0)
        }
        (5 downTo 0).map { monthsAgo ->
          val startCal = (nowCal.clone() as Calendar).apply { add(Calendar.MONTH, -monthsAgo) }
          val endCal = (startCal.clone() as Calendar).apply { add(Calendar.MONTH, 1) }
          val start = startCal.timeInMillis
          val end = endCal.timeInMillis
          val items = transactions.filter { it.timestampMs in start until end }
          summarizeBucket(monthFmt.format(Date(start)), items)
        }
      }
    }
  }

  fun resolveOfferCategory(tx: ReceiverTransaction, offers: List<OfferItem>): OfferCategory {
    tx.offerCategory?.let { if (it != OfferCategory.ALL) return it }
    val cleanName = tx.offerName.trim()
    if (cleanName.isNotBlank()) {
      val exact = offers.filter { it.name.trim().equals(cleanName, ignoreCase = true) }
      if (exact.isNotEmpty()) {
        val amountMatch = exact.firstOrNull { abs(it.triggerAmount - tx.amount) < 0.01 }
        return (amountMatch ?: exact.first()).category
      }
    }
    val lower = cleanName.lowercase(Locale.ROOT)
    return when {
      lower.contains("tunukiwa") -> OfferCategory.TUNUKIWA
      Regex("\\b(sms|texts?|messages?)\\b").containsMatchIn(lower) -> OfferCategory.SMS
      Regex("\\b(mins?|minutes?|voice|talktime|flex)\\b").containsMatchIn(lower) -> OfferCategory.MINUTES
      else -> OfferCategory.DATA
    }
  }

  private fun categoryLabel(category: OfferCategory): String = when (category) {
    OfferCategory.DATA -> "Data"
    OfferCategory.MINUTES -> "Minutes"
    OfferCategory.SMS -> "SMS"
    OfferCategory.TUNUKIWA -> "Tunukiwa"
    OfferCategory.ALL -> "Other"
  }

  private fun buildCategoryBreakdown(
    fulfilledTxs: List<ReceiverTransaction>,
    offers: List<OfferItem>,
    totalRevenue: Double
  ): List<CategoryBreakdown> {
    if (fulfilledTxs.isEmpty()) return emptyList()
    val grouped = fulfilledTxs.groupBy { resolveOfferCategory(it, offers) }
    val order = listOf(OfferCategory.DATA, OfferCategory.MINUTES, OfferCategory.SMS, OfferCategory.TUNUKIWA)
    return order.mapNotNull { cat ->
      val list = grouped[cat] ?: return@mapNotNull null
      val rev = list.sumOf { it.amount.coerceAtLeast(0.0) }
      val comm = list.filter { it.status == TransactionStatus.SUCCESSFUL }.sumOf { it.commissionEarned }
      val pct = if (totalRevenue > 0.0) (rev / totalRevenue) * 100.0 else 0.0
      CategoryBreakdown(
        category = cat,
        label = categoryLabel(cat),
        revenue = rev,
        commission = comm,
        orderCount = list.size,
        sharePercent = pct
      )
    }.sortedByDescending { it.revenue }
  }

  private fun buildStatusBreakdown(
    customerTxs: List<ReceiverTransaction>,
    verifiedSuccess: List<ReceiverTransaction>,
    awaiting: List<ReceiverTransaction>,
    failed: List<ReceiverTransaction>,
    pending: List<ReceiverTransaction>,
    unmatched: List<ReceiverTransaction>
  ): List<StatusBreakdown> {
    val total = customerTxs.size.coerceAtLeast(1).toDouble()
    return listOf(
      StatusBreakdown(
        statusGroupLabel = "Verified Success",
        count = verifiedSuccess.size,
        amount = verifiedSuccess.sumOf { it.amount.coerceAtLeast(0.0) },
        sharePercent = (verifiedSuccess.size / total) * 100.0,
        statusKey = "success"
      ),
      StatusBreakdown(
        statusGroupLabel = "Awaiting Commission",
        count = awaiting.size,
        amount = awaiting.sumOf { it.amount.coerceAtLeast(0.0) },
        sharePercent = (awaiting.size / total) * 100.0,
        statusKey = "awaiting"
      ),
      StatusBreakdown(
        statusGroupLabel = "Failed / Error",
        count = failed.size,
        amount = failed.sumOf { it.amount.coerceAtLeast(0.0) },
        sharePercent = (failed.size / total) * 100.0,
        statusKey = "failed"
      ),
      StatusBreakdown(
        statusGroupLabel = "Pending / Queued",
        count = pending.size,
        amount = pending.sumOf { it.amount.coerceAtLeast(0.0) },
        sharePercent = (pending.size / total) * 100.0,
        statusKey = "pending"
      ),
      StatusBreakdown(
        statusGroupLabel = "Unmatched",
        count = unmatched.size,
        amount = unmatched.sumOf { it.amount.coerceAtLeast(0.0) },
        sharePercent = (unmatched.size / total) * 100.0,
        statusKey = "unmatched"
      )
    )
  }

  private fun buildTopOffers(
    fulfilledTxs: List<ReceiverTransaction>,
    offers: List<OfferItem>
  ): List<OfferPerformance> {
    if (fulfilledTxs.isEmpty()) return emptyList()
    return fulfilledTxs
      .filter { it.offerName.isNotBlank() }
      .groupBy { it.offerName.trim() }
      .map { (name, list) ->
        OfferPerformance(
          offerName = name,
          category = resolveOfferCategory(list.first(), offers),
          orders = list.size,
          revenue = list.sumOf { it.amount.coerceAtLeast(0.0) },
          commission = list.filter { it.status == TransactionStatus.SUCCESSFUL }.sumOf { it.commissionEarned }
        )
      }
      .sortedWith(compareByDescending<OfferPerformance> { it.revenue }.thenByDescending { it.orders })
      .take(5)
  }
}
