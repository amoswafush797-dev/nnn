package com.b5g.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.b5g.data.B5gRepository
import com.b5g.engine.B5gEngine
import com.b5g.model.DateFilter
import com.b5g.model.ReceiverTransaction
import com.b5g.model.TransactionFilter
import com.b5g.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun B5gTransactionsScreen(
  initialFilter: TransactionFilter = TransactionFilter.LIVE,
  initialSearchOpen: Boolean = false,
  onOpenTransaction: (ReceiverTransaction) -> Unit,
  onBack: () -> Unit
) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val transactions by B5gRepository.transactions.collectAsState()
  val mergedOffers by B5gRepository.mergedOffers.collectAsState()

  var selectedStatus by remember(initialFilter) { mutableStateOf(initialFilter) }
  var selectedDate by remember { mutableStateOf(DateFilter.LAST_30_DAYS) }
  var isSearching by remember(initialSearchOpen) { mutableStateOf(initialSearchOpen) }
  var searchQuery by remember { mutableStateOf("") }
  var selectionMode by remember { mutableStateOf(false) }
  var selectedIds by remember { mutableStateOf<Set<String>>(emptySet()) }
  var showBulkDeleteConfirm by remember { mutableStateOf(false) }
  var isSyncingSms by remember { mutableStateOf(false) }

  fun syncSafaricomSms(showToast: Boolean) {
    if (isSyncingSms) return
    val hasSmsPerm = ContextCompat.checkSelfPermission(
      context,
      Manifest.permission.READ_SMS
    ) == PackageManager.PERMISSION_GRANTED
    if (!hasSmsPerm) return
    isSyncingSms = true
    scope.launch {
      val summary = withContext(Dispatchers.IO) {
        B5gEngine.scanSafaricomCommissionInbox(context)
      }
      isSyncingSms = false
      if (showToast) {
        val msg = when {
          summary.updatedTransactions > 0 && summary.totalCommissionAdded > 0.0 ->
            "Updated ${summary.updatedTransactions} transaction(s) • +Ksh ${String.format(Locale.US, "%.2f", summary.totalCommissionAdded)} commission"
          summary.updatedTransactions > 0 ->
            "Updated ${summary.updatedTransactions} transaction(s) from Safaricom SMS"
          else -> "All Safaricom SMS already synced"
        }
        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
      }
    }
  }

  val readSmsPermLauncher = rememberLauncherForActivityResult(
    contract = ActivityResultContracts.RequestPermission()
  ) { granted ->
    if (granted) {
      syncSafaricomSms(showToast = true)
    } else {
      Toast.makeText(context, "Allow SMS permission to fetch Safaricom confirmations", Toast.LENGTH_SHORT).show()
    }
  }

  LaunchedEffect(Unit) {
    syncSafaricomSms(showToast = false)
  }

  LaunchedEffect(transactions) {
    if (selectedIds.isNotEmpty()) {
      val validIds = transactions.mapTo(HashSet(transactions.size)) { it.id }
      selectedIds = selectedIds.intersect(validIds)
    }
  }

  val nowMs = remember(transactions) { System.currentTimeMillis() }
  val todayStartMs = remember(nowMs) { B5gRepository.startOfDayMs(nowMs) }
  val pataTwicePhonesToday = remember(transactions, mergedOffers, nowMs) {
    B5gRepository.pataTwicePhonesToday(transactions, nowMs = nowMs, offers = mergedOffers)
  }
  val debouncedSearchQuery by produceState(initialValue = searchQuery, key1 = searchQuery) {
    if (searchQuery.isEmpty()) {
      value = ""
    } else {
      kotlinx.coroutines.delay(120L)
      value = searchQuery
    }
  }
  val filteredTransactions = remember(transactions, mergedOffers, selectedStatus, selectedDate, debouncedSearchQuery, nowMs) {
    B5gRepository.filterTransactions(
      transactions = transactions,
      statusFilter = selectedStatus,
      dateFilter = selectedDate,
      query = debouncedSearchQuery,
      nowMs = nowMs
    )
  }
  val pataTwiceTxIds = remember(filteredTransactions, pataTwicePhonesToday, todayStartMs, mergedOffers) {
    if (pataTwicePhonesToday.isEmpty()) {
      emptySet()
    } else {
      buildSet {
        for (tx in filteredTransactions) {
          if (tx.timestampMs >= todayStartMs &&
            tx.status != com.b5g.model.TransactionStatus.FAILED &&
            tx.status != com.b5g.model.TransactionStatus.ERROR &&
            tx.status != com.b5g.model.TransactionStatus.UNMATCHED &&
            tx.status != com.b5g.model.TransactionStatus.PENDING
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

  val isFailedOrRetryTab = selectedStatus == TransactionFilter.FAILED ||
    selectedStatus == TransactionFilter.ERROR ||
    selectedStatus == TransactionFilter.UNMATCHED
  val showCheckboxes = selectionMode || (isFailedOrRetryTab && filteredTransactions.isNotEmpty())
  val visibleIds = remember(filteredTransactions, showCheckboxes) {
    if (!showCheckboxes) emptySet() else filteredTransactions.mapTo(HashSet(filteredTransactions.size)) { it.id }
  }
  val allVisibleSelected = remember(visibleIds, selectedIds) {
    visibleIds.isNotEmpty() && visibleIds.all { it in selectedIds }
  }
  val selectedTransactions = remember(filteredTransactions, selectedIds) {
    if (selectedIds.isEmpty()) emptyList() else filteredTransactions.filter { it.id in selectedIds }
  }
  val selectedRetryable = remember(selectedTransactions) {
    if (selectedTransactions.isEmpty()) emptyList() else selectedTransactions.filter { B5gEngine.isRetryableTransaction(it) }
  }
  val visibleRetryable = remember(filteredTransactions, showCheckboxes, selectedIds) {
    if (!showCheckboxes || selectedIds.isNotEmpty()) emptyList()
    else filteredTransactions.filter { B5gEngine.isRetryableTransaction(it) }
  }

  BackHandler(enabled = selectionMode || selectedIds.isNotEmpty()) {
    selectionMode = false
    selectedIds = emptySet()
  }

  Scaffold(
    topBar = {
      TopAppBar(
        title = {
          if (selectionMode || selectedIds.isNotEmpty()) {
            Text("${selectedIds.size} Selected", color = TextPrimary, fontWeight = FontWeight.Bold)
          } else if (isSearching) {
            TextField(
              value = searchQuery,
              onValueChange = { searchQuery = it },
              placeholder = { Text("Search M-PESA ref, phone, name...", color = TextSecondary) },
              singleLine = true,
              colors = TextFieldDefaults.colors(
                focusedContainerColor = Color.Transparent,
                unfocusedContainerColor = Color.Transparent,
                focusedTextColor = TextPrimary,
                unfocusedTextColor = TextPrimary,
                cursorColor = PrimaryGreen
              ),
              modifier = Modifier.fillMaxWidth()
            )
          } else {
            Text("Transactions", color = TextPrimary, fontWeight = FontWeight.Bold)
          }
        },
        navigationIcon = {
          IconButton(
            onClick = {
              if (selectionMode || selectedIds.isNotEmpty()) {
                selectionMode = false
                selectedIds = emptySet()
              } else {
                onBack()
              }
            },
            modifier = Modifier.minimumInteractiveComponentSize()
          ) {
            Icon(
              imageVector = if (selectionMode || selectedIds.isNotEmpty()) Icons.Default.Close else Icons.AutoMirrored.Filled.ArrowBack,
              contentDescription = if (selectionMode || selectedIds.isNotEmpty()) "Cancel Selection" else "Back",
              tint = TextPrimary
            )
          }
        },
        actions = {
          if (selectionMode || selectedIds.isNotEmpty()) {
            IconButton(
              onClick = {
                selectedIds = if (allVisibleSelected) {
                  emptySet()
                } else {
                  visibleIds
                }
              },
              modifier = Modifier
                .minimumInteractiveComponentSize()
                .testTag("transactions_select_all_icon")
            ) {
              Icon(Icons.Default.CheckCircle, contentDescription = "Select All", tint = PrimaryGreen)
            }
            if (selectedRetryable.isNotEmpty()) {
              IconButton(
                onClick = {
                  val blockedReason = B5gEngine.pendingBlockedReason(selectedRetryable.minOfOrNull { it.amount } ?: 0.0)
                  val count = B5gEngine.retryTransactions(context, selectedRetryable)
                  selectedIds = emptySet()
                  selectionMode = false
                  val msg = when (blockedReason) {
                    null -> "Retrying $count transaction(s)..."
                    B5gEngine.PENDING_SUBSCRIPTION_REASON -> "No active subscription — $count order(s) kept in Pending"
                    else -> "Airtime credit depleted — $count order(s) kept in Pending"
                  }
                  Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                },
                modifier = Modifier
                  .minimumInteractiveComponentSize()
                  .testTag("transactions_topbar_retry_selected_button")
              ) {
                Icon(Icons.Default.Refresh, contentDescription = "Retry Selected", tint = PrimaryGreen)
              }
            }
            IconButton(
              onClick = {
                if (selectedIds.isNotEmpty()) {
                  showBulkDeleteConfirm = true
                }
              },
              modifier = Modifier
                .minimumInteractiveComponentSize()
                .testTag("transactions_topbar_delete_selected_button")
            ) {
              Icon(Icons.Default.Delete, contentDescription = "Delete Selected", tint = StatusRed)
            }
          } else {
            IconButton(
              onClick = {
                val hasSmsPerm = ContextCompat.checkSelfPermission(
                  context,
                  Manifest.permission.READ_SMS
                ) == PackageManager.PERMISSION_GRANTED
                if (hasSmsPerm) {
                  syncSafaricomSms(showToast = true)
                } else {
                  readSmsPermLauncher.launch(Manifest.permission.READ_SMS)
                }
              },
              modifier = Modifier
                .minimumInteractiveComponentSize()
                .testTag("transactions_sync_sms_button")
            ) {
              if (isSyncingSms) {
                CircularProgressIndicator(
                  color = AccentTeal,
                  strokeWidth = 2.dp,
                  modifier = Modifier.size(18.dp)
                )
              } else {
                Icon(
                  imageVector = Icons.Default.Sync,
                  contentDescription = "Sync Safaricom Confirmation SMS",
                  tint = AccentTeal
                )
              }
            }
            IconButton(
              onClick = {
                isSearching = !isSearching
                if (!isSearching) searchQuery = ""
              },
              modifier = Modifier
                .minimumInteractiveComponentSize()
                .testTag("transactions_search_button")
            ) {
              Icon(
                imageVector = if (isSearching) Icons.Default.Close else Icons.Default.Search,
                contentDescription = "Search Transactions",
                tint = TextPrimary
              )
            }
            if (filteredTransactions.isNotEmpty()) {
              IconButton(
                onClick = {
                  selectionMode = true
                  selectedIds = emptySet()
                },
                modifier = Modifier
                  .minimumInteractiveComponentSize()
                  .testTag("transactions_select_mode_button")
              ) {
                Icon(Icons.Default.Checklist, contentDescription = "Select Transactions", tint = TextPrimary)
              }
            }
          }
        },
        colors = TopAppBarDefaults.topAppBarColors(containerColor = DarkBackground)
      )
    },
    bottomBar = {
      if (selectedIds.isNotEmpty()) {
        Surface(
          color = DarkSurfaceVariant,
          tonalElevation = 8.dp,
          modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
        ) {
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
          ) {
            Text(
              text = "${selectedIds.size} selected",
              style = MaterialTheme.typography.titleSmall,
              fontWeight = FontWeight.Bold,
              color = TextPrimary
            )

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
              if (selectedRetryable.isNotEmpty()) {
                Button(
                  onClick = {
                    val count = B5gEngine.retryTransactions(context, selectedRetryable)
                    selectedIds = emptySet()
                    selectionMode = false
                    Toast.makeText(context, "Retrying $count failed transaction(s)...", Toast.LENGTH_SHORT).show()
                  },
                  colors = ButtonDefaults.buttonColors(
                    containerColor = PrimaryGreen,
                    contentColor = DarkBackground
                  ),
                  shape = RoundedCornerShape(10.dp),
                  contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                  modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("transactions_retry_selected_button")
                ) {
                  Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                  Spacer(modifier = Modifier.width(4.dp))
                  Text(
                    text = "Retry (${selectedRetryable.size})",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold
                  )
                }
              }

              Button(
                onClick = { showBulkDeleteConfirm = true },
                colors = ButtonDefaults.buttonColors(
                  containerColor = StatusRed,
                  contentColor = TextPrimary
                ),
                shape = RoundedCornerShape(10.dp),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                modifier = Modifier
                  .minimumInteractiveComponentSize()
                  .testTag("transactions_delete_selected_button")
              ) {
                Icon(Icons.Default.Delete, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                  text = "Delete (${selectedIds.size})",
                  style = MaterialTheme.typography.labelMedium,
                  fontWeight = FontWeight.Bold
                )
              }
            }
          }
        }
      }
    },
    containerColor = DarkBackground
  ) { padding ->
    Column(
      modifier = Modifier
        .fillMaxSize()
        .padding(padding)
    ) {
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .horizontalScroll(rememberScrollState())
          .padding(horizontal = 16.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
      ) {
        TransactionFilter.entries.forEach { filter ->
          val selected = selectedStatus == filter
          Surface(
            shape = RoundedCornerShape(10.dp),
            color = if (selected) PrimaryGreen else Color.Transparent,
            border = if (selected) null else BorderStroke(1.dp, BorderColor),
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .clip(RoundedCornerShape(10.dp))
              .clickable {
                selectedStatus = filter
                selectedIds = emptySet()
                selectionMode = false
              }
              .testTag("tx_filter_${filter.name.lowercase()}")
          ) {
            Row(
              modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
              if (filter == TransactionFilter.LIVE && selected) {
                Icon(Icons.Default.Check, contentDescription = null, tint = DarkBackground, modifier = Modifier.size(14.dp))
              }
              Text(
                text = filter.label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
                color = if (selected) DarkBackground else TextPrimary
              )
            }
          }
        }
      }

      Row(
        modifier = Modifier
          .fillMaxWidth()
          .horizontalScroll(rememberScrollState())
          .padding(horizontal = 16.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
      ) {
        DateFilter.entries.forEach { dateFilter ->
          val selected = selectedDate == dateFilter
          Surface(
            shape = RoundedCornerShape(10.dp),
            color = if (selected) DarkSurfaceVariant else Color.Transparent,
            border = BorderStroke(1.dp, if (selected) PrimaryGreen else BorderColor),
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .clip(RoundedCornerShape(10.dp))
              .clickable { selectedDate = dateFilter }
          ) {
            Box(
              modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
              contentAlignment = Alignment.Center
            ) {
              Text(
                text = dateFilter.label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                color = if (selected) PrimaryGreen else TextPrimary
              )
            }
          }
        }
      }

      if (showCheckboxes && filteredTransactions.isNotEmpty()) {
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically
        ) {
          Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .clip(RoundedCornerShape(8.dp))
              .clickable {
                selectedIds = if (allVisibleSelected) emptySet() else visibleIds
              }
              .padding(end = 8.dp)
              .testTag("transactions_select_all_row")
          ) {
            Checkbox(
              checked = allVisibleSelected,
              onCheckedChange = { checked ->
                selectedIds = if (checked) visibleIds else emptySet()
              },
              colors = CheckboxDefaults.colors(checkedColor = PrimaryGreen)
            )
            Text(
              text = if (allVisibleSelected) "Deselect All (${filteredTransactions.size})" else "Select All (${filteredTransactions.size})",
              style = MaterialTheme.typography.labelLarge,
              color = TextPrimary,
              fontWeight = FontWeight.SemiBold
            )
          }

          if (visibleRetryable.isNotEmpty() && selectedIds.isEmpty()) {
            OutlinedButton(
              onClick = {
                val blockedReason = B5gEngine.pendingBlockedReason(visibleRetryable.minOfOrNull { it.amount } ?: 0.0)
                val count = B5gEngine.retryTransactions(context, visibleRetryable)
                val msg = when (blockedReason) {
                  null -> "Retrying all $count failed transaction(s)..."
                  B5gEngine.PENDING_SUBSCRIPTION_REASON -> "No active subscription — $count order(s) kept in Pending"
                  else -> "Airtime credit depleted — $count order(s) kept in Pending"
                }
                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
              },
              shape = RoundedCornerShape(10.dp),
              border = BorderStroke(1.dp, PrimaryGreen),
              contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
              modifier = Modifier
                .minimumInteractiveComponentSize()
                .testTag("transactions_retry_all_failed_button")
            ) {
              Icon(Icons.Default.Refresh, contentDescription = null, tint = PrimaryGreen, modifier = Modifier.size(16.dp))
              Spacer(modifier = Modifier.width(4.dp))
              Text(
                text = "Retry All (${visibleRetryable.size})",
                color = PrimaryGreen,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold
              )
            }
          }
        }
      }

      if (filteredTransactions.isEmpty()) {
        Box(
          modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
          contentAlignment = Alignment.Center
        ) {
          Text(
            text = "No transactions matching this filter yet.",
            style = MaterialTheme.typography.bodyMedium,
            color = TextSecondary
          )
        }
      } else {
        LazyColumn(
          modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp)
        ) {
          items(
            items = filteredTransactions,
            key = { it.id },
            contentType = { "tx_row" }
          ) { tx ->
            Row(
              modifier = Modifier.fillMaxWidth(),
              verticalAlignment = Alignment.CenterVertically
            ) {
              if (showCheckboxes) {
                Checkbox(
                  checked = tx.id in selectedIds,
                  onCheckedChange = { checked ->
                    selectedIds = if (checked) selectedIds + tx.id else selectedIds - tx.id
                  },
                  modifier = Modifier.testTag("tx_checkbox_${tx.id}"),
                  colors = CheckboxDefaults.colors(checkedColor = PrimaryGreen)
                )
              }
              Box(modifier = Modifier.weight(1f)) {
                B5gTransactionRow(
                  tx = tx,
                  isPataTwiceOverride = tx.id in pataTwiceTxIds,
                  nowMs = nowMs,
                  onClick = {
                    if (selectionMode || selectedIds.isNotEmpty()) {
                      selectedIds = if (tx.id in selectedIds) selectedIds - tx.id else selectedIds + tx.id
                    } else {
                      onOpenTransaction(tx)
                    }
                  },
                  onLongClick = {
                    selectionMode = true
                    selectedIds = selectedIds + tx.id
                  }
                )
              }
            }
            HorizontalDivider(color = TxDividerColor)
          }
          item(key = "tx_bottom_spacer", contentType = "spacer") { Spacer(modifier = Modifier.height(24.dp)) }
        }
      }
    }
  }

  if (showBulkDeleteConfirm && selectedIds.isNotEmpty()) {
    val deleteCount = selectedIds.size
    AlertDialog(
      onDismissRequest = { showBulkDeleteConfirm = false },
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
            showBulkDeleteConfirm = false
            B5gRepository.deleteTransactions(selectedIds)
            selectedIds = emptySet()
            selectionMode = false
            Toast.makeText(context, "Deleted $deleteCount transaction(s)", Toast.LENGTH_SHORT).show()
          },
          colors = ButtonDefaults.buttonColors(containerColor = StatusRed, contentColor = TextPrimary),
          modifier = Modifier.testTag("confirm_bulk_delete_transactions_button")
        ) {
          Text("Delete", fontWeight = FontWeight.Bold)
        }
      },
      dismissButton = {
        TextButton(onClick = { showBulkDeleteConfirm = false }) {
          Text("Cancel", color = TextSecondary)
        }
      }
    )
  }
}
