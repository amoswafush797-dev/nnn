package com.b5g.ui.screens

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.b5g.data.B5gRepository
import com.b5g.data.B5gRepository.CustomerPurchaseFilter
import com.b5g.engine.B5gEngine
import com.b5g.model.ReceiverTransaction
import com.b5g.model.TransactionStatus
import com.b5g.ui.theme.*
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

private val DetailBorderColor = BorderColor.copy(alpha = 0.6f)
private val DetailCardBorder = BorderStroke(1.dp, DetailBorderColor)
private val DetailCardShape = RoundedCornerShape(16.dp)
private val DetailCardTopShape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp)
private val DetailCardBottomShape = RoundedCornerShape(bottomStart = 16.dp, bottomEnd = 16.dp)
private val UnmatchedGray = Color(0xFF9CA3AF)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun B5gTransactionDetailScreen(
  txId: String,
  onBack: () -> Unit,
  onOpenTransaction: (String) -> Unit
) {
  val context = LocalContext.current
  val clipboardManager = LocalClipboardManager.current
  val transactions by B5gRepository.transactions.collectAsState()
  val settings by B5gRepository.settings.collectAsState()

  val tx = remember(transactions, txId) {
    transactions.firstOrNull { it.id == txId }
  }

  var purchaseFilter by remember(txId) { mutableStateOf(CustomerPurchaseFilter.TODAY) }
  var showDeleteConfirm by remember(txId) { mutableStateOf(false) }
  var showEditDialog by remember(txId) { mutableStateOf(false) }

  if (tx == null) {
    Scaffold(
      topBar = {
        TopAppBar(
          title = { Text("Transaction", color = TextPrimary, fontWeight = FontWeight.Bold) },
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
      Box(
        modifier = Modifier
          .fillMaxSize()
          .padding(padding)
          .padding(24.dp),
        contentAlignment = Alignment.Center
      ) {
        Text("Transaction not found", color = TextSecondary, style = MaterialTheme.typography.bodyLarge)
      }
    }
    return
  }

  val isBlacklisted = remember(settings.blacklistedNumbers, tx.customerPhone) {
    tx.customerPhone.isNotBlank() && B5gRepository.isBlacklisted(tx.customerPhone)
  }

  val customerStats = remember(tx, transactions, purchaseFilter) {
    B5gRepository.computeCustomerPurchaseStats(
      currentTx = tx,
      allTransactions = transactions,
      filter = purchaseFilter
    )
  }

  val (statusPillLabel, statusAccentColor, bannerTitle) = remember(tx.status) {
    when (tx.status) {
      TransactionStatus.SUCCESSFUL -> Triple("completed", PrimaryGreen, "SUCCESS")
      TransactionStatus.AWAITING_COMMISSION -> Triple("success pending", StatusAmber, "SUCCESS PENDING")
      TransactionStatus.FAILED, TransactionStatus.ERROR -> Triple("failed", StatusRed, "FAILED")
      TransactionStatus.PENDING -> Triple("pending", StatusAmber, "PENDING")
      TransactionStatus.UNMATCHED -> Triple("unmatched", UnmatchedGray, "UNMATCHED")
      TransactionStatus.SCHEDULED -> Triple("scheduled", AccentTeal, "SCHEDULED")
      TransactionStatus.SITELINK -> Triple("sitelink", StatusBlue, "SITELINK")
    }
  }

  val isGift = remember(tx) { B5gRepository.isGiftTransaction(tx) }

  val bannerMessage = remember(tx) {
    if (tx.status == TransactionStatus.SUCCESSFUL) {
      return@remember tx.safaricomConfirmationMessage.ifBlank {
        "Waiting for Safaricom confirmation message."
      }
    }
    val base = tx.ussdResponse.ifBlank {
      when (tx.status) {
        TransactionStatus.SUCCESSFUL -> "Waiting for Safaricom confirmation message."
        TransactionStatus.AWAITING_COMMISSION -> "USSD completed — waiting for Safaricom confirmation message."
        TransactionStatus.FAILED, TransactionStatus.ERROR -> "Bundle execution failed. Tap retry or check airtime/USSD."
        TransactionStatus.UNMATCHED -> "No offer matched KSh ${tx.amount.roundToInt()}."
        TransactionStatus.PENDING -> "Transaction queued for USSD execution."
        TransactionStatus.SCHEDULED -> "Transaction scheduled for later execution."
        TransactionStatus.SITELINK -> "Queued via B5G Portal / SiteLink."
      }
    }
    if (tx.commissionEarned > 0.0) {
      "$base\nCommission earned: KSh ${String.format(Locale.US, "%.2f", tx.commissionEarned)}"
    } else {
      base
    }
  }

  val displayPhone = tx.customerPhone.ifBlank { "Unknown" }
  val displayTxId = tx.txCode.ifBlank { tx.id }
  val mpesaFormat = remember(tx) { B5gRepository.detectMpesaFormat(tx) }
  val formattedAmount = remember(tx.amount) { "KSh ${tx.amount.roundToInt()}" }
  val relativeTimeText = remember(tx.timestampMs) { B5gRepository.formatRelativeTime(tx.timestampMs) }
  val formattedDateTime = remember(tx.timestampMs) { B5gRepository.formatTransactionDateTime(tx.timestampMs) }
  val statusBgColor = remember(statusAccentColor) { statusAccentColor.copy(alpha = 0.14f) }
  val statusBorderColor = remember(statusAccentColor) { statusAccentColor.copy(alpha = 0.7f) }
  val bannerBgColor = remember(statusAccentColor) { statusAccentColor.copy(alpha = 0.22f) }
  val bannerBorderColor = remember(statusAccentColor) { statusAccentColor.copy(alpha = 0.45f) }

  Scaffold(
    topBar = {
      TopAppBar(
        title = {
          Text(
            text = "Transaction",
            color = TextPrimary,
            fontWeight = FontWeight.Bold
          )
        },
        navigationIcon = {
          IconButton(
            onClick = onBack,
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .testTag("tx_detail_back_button")
          ) {
            Icon(
              imageVector = Icons.AutoMirrored.Filled.ArrowBack,
              contentDescription = "Back",
              tint = TextPrimary
            )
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
      contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
      verticalArrangement = Arrangement.Top
    ) {
      // 1. Top Amount & Status Header Card
      item(key = "detail_header", contentType = "card") {
        Card(
          shape = DetailCardShape,
          colors = CardDefaults.cardColors(containerColor = DarkSurface),
          border = DetailCardBorder,
          modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 12.dp)
        ) {
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .padding(18.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
          ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
              Text(
                text = formattedAmount,
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                color = TextPrimary,
                modifier = Modifier.testTag("tx_detail_amount")
              )
              Text(
                text = relativeTimeText,
                style = MaterialTheme.typography.bodySmall,
                color = TextSecondary
              )
            }
            Surface(
              shape = RoundedCornerShape(20.dp),
              color = statusBgColor,
              border = BorderStroke(1.dp, statusBorderColor)
            ) {
              Text(
                text = statusPillLabel,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = statusAccentColor,
                modifier = Modifier
                  .padding(horizontal = 12.dp, vertical = 6.dp)
                  .testTag("tx_detail_status_pill")
              )
            }
          }
        }
      }

      // 2. CUSTOMER Card
      item(key = "detail_customer", contentType = "card") {
        Card(
          shape = DetailCardShape,
          colors = CardDefaults.cardColors(containerColor = DarkSurface),
          border = DetailCardBorder,
          modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 12.dp)
        ) {
          Column(
            modifier = Modifier
              .fillMaxWidth()
              .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
          ) {
            Text(
              text = "CUSTOMER",
              style = MaterialTheme.typography.labelSmall,
              fontWeight = FontWeight.Bold,
              letterSpacing = 0.8.sp,
              color = TextSecondary
            )

            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.SpaceBetween,
              verticalAlignment = Alignment.CenterVertically
            ) {
              Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("Phone", style = MaterialTheme.typography.labelSmall, color = TextSecondary)
                Text(
                  text = displayPhone,
                  style = MaterialTheme.typography.bodyLarge,
                  fontWeight = FontWeight.SemiBold,
                  color = TextPrimary,
                  modifier = Modifier.testTag("tx_detail_phone")
                )
              }
              if (tx.customerPhone.isNotBlank()) {
                IconButton(
                  onClick = {
                    clipboardManager.setText(AnnotatedString(tx.customerPhone))
                    Toast.makeText(context, "Phone number copied", Toast.LENGTH_SHORT).show()
                  },
                  modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("tx_detail_copy_phone")
                ) {
                  Icon(
                    imageVector = Icons.Default.ContentCopy,
                    contentDescription = "Copy Phone Number",
                    tint = TextSecondary,
                    modifier = Modifier.size(18.dp)
                  )
                }
              }
            }

            HorizontalDivider(color = DetailBorderColor)

            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.SpaceBetween,
              verticalAlignment = Alignment.CenterVertically
            ) {
              Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("Transaction ID", style = MaterialTheme.typography.labelSmall, color = TextSecondary)
                Text(
                  text = displayTxId,
                  style = MaterialTheme.typography.bodyLarge,
                  fontWeight = FontWeight.SemiBold,
                  color = TextPrimary,
                  modifier = Modifier.testTag("tx_detail_tx_code")
                )
              }
              IconButton(
                onClick = {
                  clipboardManager.setText(AnnotatedString(displayTxId))
                  Toast.makeText(context, "Transaction ID copied", Toast.LENGTH_SHORT).show()
                },
                modifier = Modifier
                  .minimumInteractiveComponentSize()
                  .testTag("tx_detail_copy_tx_id")
              ) {
                Icon(
                  imageVector = Icons.Default.ContentCopy,
                  contentDescription = "Copy Transaction ID",
                  tint = TextSecondary,
                  modifier = Modifier.size(18.dp)
                )
              }
            }

            HorizontalDivider(color = DetailBorderColor)

            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
              Text("Date", style = MaterialTheme.typography.labelSmall, color = TextSecondary)
              Text(
                text = formattedDateTime,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = TextPrimary
              )
            }
          }
        }
      }

      // 3. EXECUTION Card
      item(key = "detail_execution", contentType = "card") {
        Card(
          shape = DetailCardShape,
          colors = CardDefaults.cardColors(containerColor = DarkSurface),
          border = DetailCardBorder,
          modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 12.dp)
        ) {
          Column(
            modifier = Modifier
              .fillMaxWidth()
              .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
          ) {
            Text(
              text = "EXECUTION",
              style = MaterialTheme.typography.labelSmall,
              fontWeight = FontWeight.Bold,
              letterSpacing = 0.8.sp,
              color = TextSecondary
            )

            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
              Text("USSD code", style = MaterialTheme.typography.labelSmall, color = TextSecondary)
              Text(
                text = tx.ussdCommand.ifBlank { "N/A" },
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = TextPrimary
              )
            }

            HorizontalDivider(color = DetailBorderColor)

            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
              Text("M-Pesa format", style = MaterialTheme.typography.labelSmall, color = TextSecondary)
              Text(
                text = mpesaFormat,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = TextPrimary
              )
            }
          }
        }
      }

      // 4. M-PESA MESSAGE Card
      item(key = "detail_mpesa_message", contentType = "card") {
        Card(
          shape = DetailCardShape,
          colors = CardDefaults.cardColors(containerColor = DarkSurface),
          border = DetailCardBorder,
          modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 12.dp)
        ) {
          Column(
            modifier = Modifier
              .fillMaxWidth()
              .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
          ) {
            Text(
              text = "M-PESA MESSAGE",
              style = MaterialTheme.typography.labelSmall,
              fontWeight = FontWeight.Bold,
              letterSpacing = 0.8.sp,
              color = TextSecondary
            )
            Text(
              text = if (isGift) {
                "GIFT"
              } else {
                tx.rawMessage.ifBlank { "No raw M-Pesa message recorded for this transaction." }
              },
              style = if (isGift) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyMedium,
              fontWeight = if (isGift) FontWeight.Bold else FontWeight.Normal,
              color = if (isGift) PrimaryGreen else TextPrimary,
              lineHeight = 20.sp,
              modifier = Modifier.testTag("tx_detail_mpesa_message")
            )
          }
        }
      }

      // 5. Status / USSD Notification Banner Card
      item(key = "detail_status_banner", contentType = "card") {
        Card(
          shape = DetailCardShape,
          colors = CardDefaults.cardColors(containerColor = bannerBgColor),
          border = BorderStroke(1.dp, bannerBorderColor),
          modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 12.dp)
        ) {
          Column(
            modifier = Modifier
              .fillMaxWidth()
              .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
          ) {
            Text(
              text = bannerTitle,
              style = MaterialTheme.typography.labelSmall,
              fontWeight = FontWeight.Bold,
              letterSpacing = 0.8.sp,
              color = statusAccentColor
            )
            Text(
              text = bannerMessage,
              style = MaterialTheme.typography.bodyMedium,
              color = TextPrimary
            )
            Text(
              text = relativeTimeText,
              style = MaterialTheme.typography.labelSmall,
              color = TextSecondary
            )
          }
        }
      }

      // 6. CUSTOMER PURCHASES Card Header
      item(key = "detail_purchases_header", contentType = "purchases_header") {
        Card(
          shape = if (customerStats.filteredPurchases.isEmpty()) DetailCardShape else DetailCardTopShape,
          colors = CardDefaults.cardColors(containerColor = DarkSurface),
          border = DetailCardBorder,
          modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = if (customerStats.filteredPurchases.isEmpty()) 12.dp else 0.dp)
        ) {
          Column(
            modifier = Modifier
              .fillMaxWidth()
              .padding(
                start = 16.dp,
                end = 16.dp,
                top = 16.dp,
                bottom = if (customerStats.filteredPurchases.isEmpty()) 16.dp else 10.dp
              ),
            verticalArrangement = Arrangement.spacedBy(12.dp)
          ) {
            Text(
              text = "CUSTOMER PURCHASES",
              style = MaterialTheme.typography.labelSmall,
              fontWeight = FontWeight.Bold,
              letterSpacing = 0.8.sp,
              color = TextSecondary
            )

            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
              Text(
                text = tx.customerName.ifBlank { displayPhone },
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = TextPrimary
              )
              Text(
                text = "$displayPhone • ${customerStats.totalBoughtAllTime} bought in all • last ${customerStats.lastPurchaseRelative}",
                style = MaterialTheme.typography.bodySmall,
                color = TextSecondary
              )
            }

            Row(
              modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
              horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
              CustomerPurchaseFilter.entries.forEach { filterOption ->
                val selected = purchaseFilter == filterOption
                Surface(
                  shape = RoundedCornerShape(20.dp),
                  color = if (selected) TextPrimary else DarkSurfaceVariant,
                  border = if (selected) null else BorderStroke(1.dp, BorderColor),
                  modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .clip(RoundedCornerShape(20.dp))
                    .clickable { purchaseFilter = filterOption }
                ) {
                  Box(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                    contentAlignment = Alignment.Center
                  ) {
                    Text(
                      text = filterOption.label,
                      style = MaterialTheme.typography.labelMedium,
                      fontWeight = FontWeight.Bold,
                      color = if (selected) DarkBackground else TextPrimary
                    )
                  }
                }
              }
            }

            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
              PurchaseStatBox(
                modifier = Modifier.weight(1f),
                label = "Bought",
                value = "${customerStats.boughtCount}"
              )
              PurchaseStatBox(
                modifier = Modifier.weight(1f),
                label = "Spent",
                value = "KSh ${customerStats.spentTotal.roundToInt()}"
              )
              PurchaseStatBox(
                modifier = Modifier.weight(1f),
                label = "Failed",
                value = "${customerStats.failedCount}"
              )
            }

            customerStats.buysMostLabel?.let { topOffer ->
              Text(
                text = "Buys most: $topOffer",
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Bold,
                color = TextPrimary
              )
            }

            if (customerStats.filteredPurchases.isEmpty()) {
              Text(
                text = "No purchases in this period.",
                style = MaterialTheme.typography.bodySmall,
                color = TextSecondary
              )
            }
          }
        }
      }

      // Virtualized Customer Purchase Rows
      if (customerStats.filteredPurchases.isNotEmpty()) {
        val lastIdx = customerStats.filteredPurchases.lastIndex
        itemsIndexed(
          items = customerStats.filteredPurchases,
          key = { _, item -> "purchase_${item.id}" },
          contentType = { _, _ -> "purchase_row" }
        ) { index, item ->
          val isLast = index == lastIdx
          val (itemPillLabel, itemPillColor) = remember(item.status) {
            when (item.status) {
              TransactionStatus.SUCCESSFUL -> "completed" to PrimaryGreen
              TransactionStatus.AWAITING_COMMISSION -> "pending" to StatusAmber
              TransactionStatus.FAILED, TransactionStatus.ERROR -> "failed" to StatusRed
              TransactionStatus.UNMATCHED -> "unmatched" to UnmatchedGray
              else -> item.status.label.lowercase(Locale.ROOT) to TextSecondary
            }
          }
          val itemSubLabel = remember(item.amount, item.timestampMs) {
            "KSh ${item.amount.roundToInt()} • ${B5gRepository.formatTransactionDateTime(item.timestampMs)}"
          }
          val rowPillBg = remember(itemPillColor) { itemPillColor.copy(alpha = 0.14f) }
          val rowPillBorder = remember(itemPillColor) { itemPillColor.copy(alpha = 0.7f) }

          Surface(
            shape = if (isLast) DetailCardBottomShape else RoundedCornerShape(0.dp),
            color = DarkSurface,
            modifier = Modifier
              .fillMaxWidth()
              .padding(bottom = if (isLast) 12.dp else 0.dp)
          ) {
            Column(modifier = Modifier.fillMaxWidth()) {
              Row(
                modifier = Modifier
                  .fillMaxWidth()
                  .clickable(enabled = item.id != tx.id) { onOpenTransaction(item.id) }
                  .padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
              ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                  Text(
                    text = item.offerName.ifBlank { "Offer" },
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                  )
                  Text(
                    text = itemSubLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = TextSecondary
                  )
                }
                Spacer(modifier = Modifier.width(8.dp))
                Surface(
                  shape = RoundedCornerShape(14.dp),
                  color = rowPillBg,
                  border = BorderStroke(1.dp, rowPillBorder)
                ) {
                  Text(
                    text = itemPillLabel,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = itemPillColor,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                  )
                }
              }
              if (!isLast) {
                HorizontalDivider(
                  color = DetailBorderColor,
                  modifier = Modifier.padding(horizontal = 16.dp)
                )
              } else {
                Spacer(modifier = Modifier.height(6.dp))
              }
            }
          }
        }
      }

      // 7. Icon Action Bar (Delete, Edit, Retry)
      item(key = "detail_action_bar", contentType = "actions") {
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .padding(top = 4.dp, bottom = 12.dp),
          horizontalArrangement = Arrangement.SpaceEvenly,
          verticalAlignment = Alignment.CenterVertically
        ) {
          IconButton(
            onClick = { showDeleteConfirm = true },
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .testTag("tx_detail_delete_button")
          ) {
            Icon(
              imageVector = Icons.Default.Delete,
              contentDescription = "Delete Transaction",
              tint = TextPrimary,
              modifier = Modifier.size(22.dp)
            )
          }
          IconButton(
            onClick = { showEditDialog = true },
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .testTag("tx_detail_edit_button")
          ) {
            Icon(
              imageVector = Icons.Default.Edit,
              contentDescription = "Edit Transaction",
              tint = TextPrimary,
              modifier = Modifier.size(22.dp)
            )
          }
          IconButton(
            onClick = {
              val blockedReason = B5gEngine.pendingBlockedReason(tx.amount)
              B5gEngine.retryTransaction(context, tx)
              val msg = when (blockedReason) {
                null -> "Retrying USSD for ${tx.customerName}"
                B5gEngine.PENDING_SUBSCRIPTION_REASON -> "No active subscription — kept in Pending until you subscribe"
                else -> "Airtime credit depleted — kept in Pending until you top up or refresh balance"
              }
              Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
            },
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .testTag("tx_detail_retry_button")
          ) {
            Icon(
              imageVector = Icons.Default.Refresh,
              contentDescription = "Retry Transaction",
              tint = PrimaryGreen,
              modifier = Modifier.size(24.dp)
            )
          }
        }
      }

      // 8. Mark Complete & Mark Failed Row
      item(key = "detail_status_buttons", contentType = "buttons") {
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 12.dp),
          horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
          OutlinedButton(
            onClick = {
              B5gRepository.updateTransaction(
                id = tx.id,
                status = TransactionStatus.SUCCESSFUL,
                ussdResponse = tx.ussdResponse.ifBlank { "Marked complete manually" }
              )
              Toast.makeText(context, "Marked complete", Toast.LENGTH_SHORT).show()
            },
            shape = RoundedCornerShape(24.dp),
            border = BorderStroke(1.dp, BorderColor),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = TextPrimary),
            modifier = Modifier
              .weight(1f)
              .height(48.dp)
              .testTag("tx_detail_mark_complete_button")
          ) {
            Text("Mark complete", fontWeight = FontWeight.SemiBold)
          }

          OutlinedButton(
            onClick = {
              B5gRepository.updateTransaction(
                id = tx.id,
                status = TransactionStatus.FAILED,
                ussdResponse = tx.ussdResponse.ifBlank { "Marked failed manually" }
              )
              Toast.makeText(context, "Marked failed", Toast.LENGTH_SHORT).show()
            },
            shape = RoundedCornerShape(24.dp),
            border = BorderStroke(1.dp, BorderColor),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = TextPrimary),
            modifier = Modifier
              .weight(1f)
              .height(48.dp)
              .testTag("tx_detail_mark_failed_button")
          ) {
            Text("Mark failed", fontWeight = FontWeight.SemiBold)
          }
        }
      }

      // 9. Block / Unblock Number Pill Button
      if (tx.customerPhone.isNotBlank()) {
        item(key = "detail_block_button", contentType = "buttons") {
          OutlinedButton(
            onClick = {
              if (isBlacklisted) {
                B5gRepository.removeFromBlacklist(tx.customerPhone)
                Toast.makeText(context, "Unblocked ${tx.customerPhone}", Toast.LENGTH_SHORT).show()
              } else {
                B5gRepository.addToBlacklist(tx.customerPhone)
                Toast.makeText(context, "Blocked ${tx.customerPhone}", Toast.LENGTH_SHORT).show()
              }
            },
            shape = RoundedCornerShape(24.dp),
            border = BorderStroke(1.dp, if (isBlacklisted) PrimaryGreen else TextPrimary.copy(alpha = 0.7f)),
            colors = ButtonDefaults.outlinedButtonColors(
              contentColor = if (isBlacklisted) PrimaryGreen else TextPrimary
            ),
            modifier = Modifier
              .fillMaxWidth()
              .padding(bottom = 12.dp)
              .height(48.dp)
              .testTag("tx_detail_block_button")
          ) {
            Icon(
              imageVector = Icons.Default.Block,
              contentDescription = null,
              tint = if (isBlacklisted) PrimaryGreen else TextPrimary,
              modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
              text = if (isBlacklisted) "Unblock number" else "Block number",
              fontWeight = FontWeight.Bold
            )
          }
        }
      }

      item(key = "detail_bottom_spacer", contentType = "spacer") {
        Spacer(modifier = Modifier.height(24.dp))
      }
    }
  }

  if (showDeleteConfirm) {
    AlertDialog(
      onDismissRequest = { showDeleteConfirm = false },
      containerColor = DarkSurface,
      title = { Text("Delete Transaction?", color = TextPrimary, fontWeight = FontWeight.Bold) },
      text = {
        Text(
          text = "Delete ${tx.customerName.ifBlank { tx.customerPhone }} (KSh ${tx.amount.roundToInt()})?",
          color = TextSecondary
        )
      },
      confirmButton = {
        TextButton(
          onClick = {
            showDeleteConfirm = false
            B5gRepository.deleteTransaction(tx.id)
            Toast.makeText(context, "Transaction deleted", Toast.LENGTH_SHORT).show()
            onBack()
          }
        ) {
          Text("Delete", color = StatusRed, fontWeight = FontWeight.Bold)
        }
      },
      dismissButton = {
        TextButton(onClick = { showDeleteConfirm = false }) {
          Text("Cancel", color = TextSecondary)
        }
      }
    )
  }

  if (showEditDialog) {
    B5gEditTransactionDialog(
      tx = tx,
      onDismiss = { showEditDialog = false }
    )
  }
}

@Composable
private fun PurchaseStatBox(
  modifier: Modifier = Modifier,
  label: String,
  value: String
) {
  Card(
    shape = RoundedCornerShape(12.dp),
    colors = CardDefaults.cardColors(containerColor = DarkSurfaceVariant),
    modifier = modifier
  ) {
    Column(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = 12.dp, vertical = 10.dp),
      verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
      Text(text = label, style = MaterialTheme.typography.labelSmall, color = TextSecondary)
      Text(
        text = value,
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.Bold,
        color = TextPrimary,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis
      )
    }
  }
}

@Composable
private fun B5gEditTransactionDialog(
  tx: ReceiverTransaction,
  onDismiss: () -> Unit
) {
  val context = LocalContext.current
  var editName by remember(tx.id, tx.customerName) { mutableStateOf(tx.customerName) }
  var editPhone by remember(tx.id, tx.customerPhone) { mutableStateOf(tx.customerPhone) }
  var editOffer by remember(tx.id, tx.offerName) { mutableStateOf(tx.offerName) }
  var editUssd by remember(tx.id, tx.ussdCommand) { mutableStateOf(tx.ussdCommand) }
  var editAmount by remember(tx.id, tx.amount) { mutableStateOf(tx.amount.roundToInt().toString()) }

  AlertDialog(
    onDismissRequest = onDismiss,
    containerColor = DarkSurface,
    title = { Text("Edit Transaction", color = TextPrimary, fontWeight = FontWeight.Bold) },
    text = {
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
    },
    confirmButton = {
      TextButton(
        onClick = {
          val parsedAmount = editAmount.toDoubleOrNull() ?: tx.amount
          val cleanPhone = B5gRepository.normalizeKenyanPhone(editPhone).ifBlank { editPhone.trim() }
          val matchedOffer = B5gRepository.mergedOffers.value.find {
            abs(it.triggerAmount - parsedAmount) < 0.01 && B5gRepository.isOfferEnabled(it.id)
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
          Toast.makeText(context, "Transaction updated", Toast.LENGTH_SHORT).show()
          onDismiss()
        }
      ) {
        Text("Save", color = PrimaryGreen, fontWeight = FontWeight.Bold)
      }
    },
    dismissButton = {
      TextButton(onClick = onDismiss) {
        Text("Cancel", color = TextSecondary)
      }
    }
  )
}
