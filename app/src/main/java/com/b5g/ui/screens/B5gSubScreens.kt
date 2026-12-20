package com.b5g.ui.screens

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.b5g.data.AppUpdateChecker
import com.b5g.data.B5gRepository
import com.b5g.data.SubscriptionPlanDto
import com.b5g.engine.B5gEngine
import com.b5g.model.SavedCustomer
import com.b5g.ui.theme.*
import com.example.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun B5gCustomersBlacklistScreen(onBack: () -> Unit) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val customers by B5gRepository.customers.collectAsState()
  val settings by B5gRepository.settings.collectAsState()

  var selectedTab by remember { mutableIntStateOf(0) }
  var searchQuery by remember { mutableStateOf("") }
  var showAddBlacklistDialog by remember { mutableStateOf(false) }
  var newBlacklistPhone by remember { mutableStateOf("") }
  var customerToEdit by remember { mutableStateOf<SavedCustomer?>(null) }
  var editCustomerName by remember { mutableStateOf("") }
  var editCustomerPhone by remember { mutableStateOf("") }
  var customerPendingDelete by remember { mutableStateOf<SavedCustomer?>(null) }

  var selectionMode by remember { mutableStateOf(false) }
  var selectedCustomerPhones by remember { mutableStateOf<Set<String>>(emptySet()) }
  var customersToMessage by remember { mutableStateOf<List<SavedCustomer>>(emptyList()) }
  var smsMessageText by remember { mutableStateOf("Hello <firstName>, ") }
  var isSendingSms by remember { mutableStateOf(false) }
  var pendingSmsAfterPermission by remember { mutableStateOf<Pair<List<SavedCustomer>, String>?>(null) }

  val debouncedSearchQuery by produceState(initialValue = searchQuery, key1 = searchQuery) {
    if (searchQuery.isEmpty()) {
      value = ""
    } else {
      kotlinx.coroutines.delay(120L)
      value = searchQuery
    }
  }

  val filteredCustomers = remember(customers, debouncedSearchQuery) {
    val q = debouncedSearchQuery.trim()
    if (q.isBlank()) customers
    else customers.filter {
      it.name.contains(q, ignoreCase = true) || it.phone.contains(q, ignoreCase = true)
    }
  }

  val filteredBlacklist = remember(settings.blacklistedNumbers, debouncedSearchQuery) {
    val q = debouncedSearchQuery.trim()
    if (q.isBlank()) settings.blacklistedNumbers
    else settings.blacklistedNumbers.filter { it.contains(q, ignoreCase = true) }
  }

  val blacklistedRawSet = remember(settings.blacklistedNumbers) {
    settings.blacklistedNumbers.toHashSet()
  }
  val blacklistedNormSet = remember(settings.blacklistedNumbers) {
    settings.blacklistedNumbers.mapNotNullTo(HashSet()) { entry ->
      B5gRepository.normalizeKenyanPhone(entry).takeIf { it.isNotBlank() }
    }
  }

  fun dispatchCustomerSms(targets: List<SavedCustomer>, template: String) {
    if (targets.isEmpty() || template.isBlank() || isSendingSms) return
    isSendingSms = true
    scope.launch {
      val (sent, total) = withContext(Dispatchers.IO) {
        B5gEngine.sendBulkCustomerSms(context, targets, template)
      }
      isSendingSms = false
      customersToMessage = emptyList()
      selectionMode = false
      selectedCustomerPhones = emptySet()
      val feedback = if (sent > 0) {
        "Sent message to $sent of $total customer(s)"
      } else {
        "Could not send SMS. Check Send SMS permission and SIM."
      }
      Toast.makeText(context, feedback, Toast.LENGTH_LONG).show()
    }
  }

  val sendSmsPermissionLauncher = rememberLauncherForActivityResult(
    contract = ActivityResultContracts.RequestPermission()
  ) { granted ->
    val pending = pendingSmsAfterPermission
    pendingSmsAfterPermission = null
    if (granted && pending != null) {
      dispatchCustomerSms(pending.first, pending.second)
    } else if (!granted) {
      Toast.makeText(context, "Grant Send SMS permission to message customers", Toast.LENGTH_LONG).show()
    }
  }

  fun trySendCustomerSms(targets: List<SavedCustomer>, template: String) {
    if (template.isBlank()) {
      Toast.makeText(context, "Enter a message to send", Toast.LENGTH_SHORT).show()
      return
    }
    val hasSendSms = ContextCompat.checkSelfPermission(
      context,
      Manifest.permission.SEND_SMS
    ) == PackageManager.PERMISSION_GRANTED
    if (hasSendSms) {
      dispatchCustomerSms(targets, template)
    } else {
      pendingSmsAfterPermission = targets to template
      sendSmsPermissionLauncher.launch(Manifest.permission.SEND_SMS)
    }
  }

  Scaffold(
    topBar = {
      TopAppBar(
        title = {
          Text(
            text = if (selectedTab == 0 && selectionMode) {
              "${selectedCustomerPhones.size} Selected"
            } else {
              "Customers & BlackList"
            },
            color = TextPrimary,
            fontWeight = FontWeight.Bold
          )
        },
        navigationIcon = {
          IconButton(
            onClick = {
              if (selectedTab == 0 && selectionMode) {
                selectionMode = false
                selectedCustomerPhones = emptySet()
              } else {
                onBack()
              }
            },
            modifier = Modifier.minimumInteractiveComponentSize()
          ) {
            Icon(
              imageVector = if (selectedTab == 0 && selectionMode) Icons.Default.Close else Icons.AutoMirrored.Filled.ArrowBack,
              contentDescription = if (selectedTab == 0 && selectionMode) "Cancel Selection" else "Back",
              tint = TextPrimary
            )
          }
        },
        actions = {
          if (selectedTab == 0 && selectionMode) {
            IconButton(
              onClick = {
                val visiblePhones = filteredCustomers.map { it.phone }.toSet()
                selectedCustomerPhones = if (visiblePhones.isNotEmpty() && visiblePhones.all { it in selectedCustomerPhones }) {
                  emptySet()
                } else {
                  visiblePhones
                }
              },
              modifier = Modifier
                .minimumInteractiveComponentSize()
                .testTag("b5g_customers_select_all_button")
            ) {
              Icon(Icons.Default.CheckCircle, contentDescription = "Select All Customers", tint = PrimaryGreen)
            }
            IconButton(
              onClick = {
                val selected = customers.filter { it.phone in selectedCustomerPhones }
                if (selected.isNotEmpty()) {
                  smsMessageText = "Hello <firstName>, "
                  customersToMessage = selected
                }
              },
              enabled = selectedCustomerPhones.isNotEmpty(),
              modifier = Modifier
                .minimumInteractiveComponentSize()
                .testTag("b5g_customers_send_selected_button")
            ) {
              Icon(
                Icons.AutoMirrored.Filled.Send,
                contentDescription = "Message Selected Customers",
                tint = if (selectedCustomerPhones.isNotEmpty()) PrimaryGreen else TextSecondary
              )
            }
          } else if (selectedTab == 0 && filteredCustomers.isNotEmpty()) {
            IconButton(
              onClick = {
                selectionMode = true
                selectedCustomerPhones = emptySet()
              },
              modifier = Modifier
                .minimumInteractiveComponentSize()
                .testTag("b5g_customers_select_mode_button")
            ) {
              Icon(Icons.Default.Checklist, contentDescription = "Select Customers", tint = PrimaryGreen)
            }
          }
        },
        colors = TopAppBarDefaults.topAppBarColors(containerColor = DarkBackground)
      )
    },
    floatingActionButton = {
      if (selectedTab == 0 && selectedCustomerPhones.isNotEmpty()) {
        ExtendedFloatingActionButton(
          onClick = {
            val selected = customers.filter { it.phone in selectedCustomerPhones }
            if (selected.isNotEmpty()) {
              smsMessageText = "Hello <firstName>, "
              customersToMessage = selected
            }
          },
          containerColor = PrimaryGreen,
          contentColor = DarkBackground,
          icon = { Icon(Icons.AutoMirrored.Filled.Send, contentDescription = null) },
          text = { Text("Message (${selectedCustomerPhones.size})", fontWeight = FontWeight.Bold) },
          modifier = Modifier.testTag("b5g_send_customers_sms_fab")
        )
      } else if (selectedTab == 1) {
        FloatingActionButton(
          onClick = { showAddBlacklistDialog = true },
          containerColor = StatusRed,
          contentColor = Color.White,
          shape = RoundedCornerShape(16.dp),
          modifier = Modifier.size(56.dp)
        ) {
          Icon(Icons.Default.PersonAddDisabled, contentDescription = "Add to Blacklist")
        }
      }
    },
    containerColor = DarkBackground
  ) { padding ->
    Column(
      modifier = Modifier
        .fillMaxSize()
        .padding(padding)
        .padding(horizontal = 16.dp),
      verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
      TabRow(
        selectedTabIndex = selectedTab,
        containerColor = DarkSurface,
        contentColor = PrimaryGreen
      ) {
        Tab(
          selected = selectedTab == 0,
          onClick = { selectedTab = 0 },
          text = { Text("Customers (${customers.size})") }
        )
        Tab(
          selected = selectedTab == 1,
          onClick = {
            selectedTab = 1
            selectionMode = false
            selectedCustomerPhones = emptySet()
          },
          text = { Text("BlackList (${settings.blacklistedNumbers.size})") }
        )
      }

      OutlinedTextField(
        value = searchQuery,
        onValueChange = { searchQuery = it },
        placeholder = { Text("Search name or phone...") },
        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, tint = TextSecondary) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        colors = OutlinedTextFieldDefaults.colors(
          focusedBorderColor = PrimaryGreen,
          unfocusedBorderColor = BorderColor,
          focusedTextColor = TextPrimary,
          unfocusedTextColor = TextPrimary
        )
      )

      if (selectedTab == 0) {
        if (filteredCustomers.isEmpty()) {
          EmptyStateCard(
            icon = Icons.Default.People,
            title = "No saved customers yet",
            subtitle = "Customers are automatically recorded whenever their bundle purchase succeeds."
          )
        } else {
          LazyColumn(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            contentPadding = PaddingValues(bottom = 84.dp)
          ) {
            items(
              items = filteredCustomers,
              key = { it.phone },
              contentType = { "customer_card" }
            ) { customer ->
              val isBlacklisted = remember(customer.phone, blacklistedRawSet, blacklistedNormSet) {
                val raw = customer.phone.trim()
                if (raw in blacklistedRawSet) true
                else {
                  val norm = B5gRepository.normalizeKenyanPhone(raw)
                  norm.isNotBlank() && norm in blacklistedNormSet
                }
              }
              val isSelected = customer.phone in selectedCustomerPhones
              Card(
                shape = RoundedCornerShape(14.dp),
                colors = CardDefaults.cardColors(
                  containerColor = if (isSelected) PrimaryGreen.copy(alpha = 0.14f) else DarkSurface
                ),
                border = if (isSelected) BorderStroke(1.dp, PrimaryGreen) else null,
                modifier = Modifier
                  .fillMaxWidth()
                  .clip(RoundedCornerShape(14.dp))
                  .clickable(enabled = selectionMode) {
                    selectedCustomerPhones = if (isSelected) {
                      selectedCustomerPhones - customer.phone
                    } else {
                      selectedCustomerPhones + customer.phone
                    }
                  }
              ) {
                Row(
                  modifier = Modifier
                    .fillMaxWidth()
                    .padding(14.dp),
                  verticalAlignment = Alignment.CenterVertically,
                  horizontalArrangement = Arrangement.SpaceBetween
                ) {
                  if (selectionMode) {
                    Checkbox(
                      checked = isSelected,
                      onCheckedChange = { checked ->
                        selectedCustomerPhones = if (checked) {
                          selectedCustomerPhones + customer.phone
                        } else {
                          selectedCustomerPhones - customer.phone
                        }
                      },
                      colors = CheckboxDefaults.colors(
                        checkedColor = PrimaryGreen,
                        checkmarkColor = DarkBackground
                      ),
                      modifier = Modifier.testTag("b5g_select_customer_${customer.phone}")
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                  }
                  Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(
                      text = customer.name,
                      style = MaterialTheme.typography.titleSmall,
                      fontWeight = FontWeight.Bold,
                      color = TextPrimary,
                      maxLines = 1,
                      overflow = TextOverflow.Ellipsis
                    )
                    Text(
                      text = "${customer.phone} • Orders: ${customer.totalOrders}",
                      style = MaterialTheme.typography.bodySmall,
                      color = PrimaryGreen
                    )
                    if (customer.lastOffer.isNotBlank()) {
                      Text(
                        text = "Last: ${customer.lastOffer}",
                        style = MaterialTheme.typography.labelSmall,
                        color = TextSecondary
                      )
                    }
                  }
                  if (!selectionMode) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                      IconButton(
                        onClick = {
                          smsMessageText = "Hello <firstName>, "
                          customersToMessage = listOf(customer)
                        },
                        modifier = Modifier
                          .minimumInteractiveComponentSize()
                          .testTag("b5g_message_customer_${customer.phone}")
                      ) {
                        Icon(
                          Icons.Default.Sms,
                          contentDescription = "Message Customer",
                          tint = AccentTeal,
                          modifier = Modifier.size(18.dp)
                        )
                      }
                      IconButton(
                        onClick = {
                          customerToEdit = customer
                          editCustomerName = customer.name
                          editCustomerPhone = customer.phone
                        },
                        modifier = Modifier
                          .minimumInteractiveComponentSize()
                          .testTag("b5g_edit_customer_${customer.phone}")
                      ) {
                        Icon(
                          Icons.Default.Edit,
                          contentDescription = "Edit Customer",
                          tint = PrimaryGreen,
                          modifier = Modifier.size(18.dp)
                        )
                      }
                      IconButton(
                        onClick = { customerPendingDelete = customer },
                        modifier = Modifier
                          .minimumInteractiveComponentSize()
                          .testTag("b5g_delete_customer_${customer.phone}")
                      ) {
                        Icon(
                          Icons.Default.DeleteOutline,
                          contentDescription = "Delete Customer",
                          tint = StatusRed,
                          modifier = Modifier.size(18.dp)
                        )
                      }
                      TextButton(
                        onClick = {
                          if (isBlacklisted) {
                            B5gRepository.removeFromBlacklist(customer.phone)
                            Toast.makeText(context, "Removed from BlackList", Toast.LENGTH_SHORT).show()
                          } else {
                            B5gRepository.addToBlacklist(customer.phone)
                            Toast.makeText(context, "Added to BlackList", Toast.LENGTH_SHORT).show()
                          }
                        }
                      ) {
                        Text(
                          text = if (isBlacklisted) "Unblock" else "Block",
                          color = if (isBlacklisted) PrimaryGreen else StatusRed,
                          fontWeight = FontWeight.Bold
                        )
                      }
                    }
                  }
                }
              }
            }
          }
        }
      } else {
        if (filteredBlacklist.isEmpty()) {
          EmptyStateCard(
            icon = Icons.Default.Block,
            title = "BlackList is empty",
            subtitle = "Tap + below to add any customer number that should not receive automated offers."
          )
        } else {
          LazyColumn(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(10.dp)
          ) {
            items(
              items = filteredBlacklist,
              key = { it },
              contentType = { "blacklist_card" }
            ) { number ->
              Card(
                shape = RoundedCornerShape(14.dp),
                colors = CardDefaults.cardColors(containerColor = DarkSurface),
                modifier = Modifier.fillMaxWidth()
              ) {
                Row(
                  modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                  verticalAlignment = Alignment.CenterVertically,
                  horizontalArrangement = Arrangement.SpaceBetween
                ) {
                  Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                  ) {
                    Icon(Icons.Default.Block, contentDescription = null, tint = StatusRed)
                    Text(number, style = MaterialTheme.typography.titleSmall, color = TextPrimary, fontWeight = FontWeight.Bold)
                  }
                  IconButton(
                    onClick = {
                      B5gRepository.removeFromBlacklist(number)
                      Toast.makeText(context, "Unblocked $number", Toast.LENGTH_SHORT).show()
                    },
                    modifier = Modifier.minimumInteractiveComponentSize()
                  ) {
                    Icon(Icons.Default.DeleteOutline, contentDescription = "Unblock", tint = PrimaryGreen)
                  }
                }
              }
            }
          }
        }
      }
    }
  }

  if (showAddBlacklistDialog) {
    AlertDialog(
      onDismissRequest = { showAddBlacklistDialog = false },
      containerColor = DarkSurface,
      title = { Text("Add Number to BlackList", color = TextPrimary, fontWeight = FontWeight.Bold) },
      text = {
        OutlinedTextField(
          value = newBlacklistPhone,
          onValueChange = { newBlacklistPhone = it },
          singleLine = true,
          label = { Text("Phone Number") },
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
            if (newBlacklistPhone.isNotBlank()) {
              B5gRepository.addToBlacklist(newBlacklistPhone)
              newBlacklistPhone = ""
            }
            showAddBlacklistDialog = false
          }
        ) {
          Text("Block", color = StatusRed, fontWeight = FontWeight.Bold)
        }
      },
      dismissButton = {
        TextButton(onClick = { showAddBlacklistDialog = false }) {
          Text("Cancel", color = TextSecondary)
        }
      }
    )
  }

  customerToEdit?.let { editing ->
    AlertDialog(
      onDismissRequest = { customerToEdit = null },
      containerColor = DarkSurface,
      title = { Text("Edit Customer", color = TextPrimary, fontWeight = FontWeight.Bold) },
      text = {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
          OutlinedTextField(
            value = editCustomerName,
            onValueChange = { editCustomerName = it },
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
            value = editCustomerPhone,
            onValueChange = { editCustomerPhone = it },
            singleLine = true,
            label = { Text("Phone Number") },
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
            if (editCustomerPhone.isNotBlank()) {
              B5gRepository.updateCustomer(editing.phone, editCustomerName, editCustomerPhone)
              Toast.makeText(context, "Customer updated", Toast.LENGTH_SHORT).show()
              customerToEdit = null
            }
          }
        ) {
          Text("Save", color = PrimaryGreen, fontWeight = FontWeight.Bold)
        }
      },
      dismissButton = {
        TextButton(onClick = { customerToEdit = null }) {
          Text("Cancel", color = TextSecondary)
        }
      }
    )
  }

  customerPendingDelete?.let { target ->
    AlertDialog(
      onDismissRequest = { customerPendingDelete = null },
      containerColor = DarkSurface,
      title = { Text("Delete Customer?", color = TextPrimary, fontWeight = FontWeight.Bold) },
      text = { Text("Remove ${target.name} (${target.phone})?", color = TextSecondary) },
      confirmButton = {
        TextButton(
          onClick = {
            B5gRepository.deleteCustomer(target.phone)
            customerPendingDelete = null
            Toast.makeText(context, "Customer deleted", Toast.LENGTH_SHORT).show()
          }
        ) {
          Text("Delete", color = StatusRed, fontWeight = FontWeight.Bold)
        }
      },
      dismissButton = {
        TextButton(onClick = { customerPendingDelete = null }) {
          Text("Cancel", color = TextSecondary)
        }
      }
    )
  }

  if (customersToMessage.isNotEmpty()) {
    val recipientSummary = if (customersToMessage.size == 1) {
      val single = customersToMessage.first()
      "To: ${single.name} (${single.phone})"
    } else {
      val previewNames = customersToMessage.take(3).joinToString(", ") { it.name }
      val extra = (customersToMessage.size - 3).coerceAtLeast(0)
      "To: ${customersToMessage.size} customers ($previewNames" + if (extra > 0) " +$extra more)" else ")"
    }
    val placeholders = listOf("<firstName>", "<surname>", "<lastOffer>", "<phone>")
    AlertDialog(
      onDismissRequest = { if (!isSendingSms) customersToMessage = emptyList() },
      containerColor = DarkSurface,
      title = { Text("Send Customer SMS", color = TextPrimary, fontWeight = FontWeight.Bold) },
      text = {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
          Text(recipientSummary, style = MaterialTheme.typography.bodySmall, color = PrimaryGreen, fontWeight = FontWeight.Bold)
          Text("Sending via ${settings.autoReplySim}", style = MaterialTheme.typography.labelSmall, color = TextSecondary)
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
          ) {
            placeholders.forEach { token ->
              AssistChip(
                onClick = { smsMessageText = "$smsMessageText $token".trimStart() },
                label = { Text(token, color = PrimaryGreen) },
                colors = AssistChipDefaults.assistChipColors(containerColor = DarkSurfaceVariant),
                border = BorderStroke(1.dp, PrimaryGreen.copy(alpha = 0.4f)),
                modifier = Modifier.minimumInteractiveComponentSize()
              )
            }
          }
          OutlinedTextField(
            value = smsMessageText,
            onValueChange = { smsMessageText = it },
            label = { Text("Message") },
            minLines = 3,
            maxLines = 5,
            modifier = Modifier
              .fillMaxWidth()
              .testTag("b5g_customer_sms_input"),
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
          enabled = !isSendingSms && smsMessageText.isNotBlank(),
          onClick = { trySendCustomerSms(customersToMessage, smsMessageText) },
          modifier = Modifier.testTag("b5g_confirm_send_customer_sms_button")
        ) {
          if (isSendingSms) {
            CircularProgressIndicator(color = PrimaryGreen, strokeWidth = 2.dp, modifier = Modifier.size(16.dp))
            Spacer(modifier = Modifier.width(6.dp))
          }
          Text("Send SMS", color = PrimaryGreen, fontWeight = FontWeight.Bold)
        }
      },
      dismissButton = {
        TextButton(
          enabled = !isSendingSms,
          onClick = { customersToMessage = emptyList() }
        ) {
          Text("Cancel", color = TextSecondary)
        }
      }
    )
  }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun B5gAuthorizedSendersScreen(onBack: () -> Unit) {
  val context = LocalContext.current
  val settings by B5gRepository.settings.collectAsState()
  var newSender by remember { mutableStateOf("") }

  Scaffold(
    topBar = {
      TopAppBar(
        title = { Text("Authorized Senders", color = TextPrimary, fontWeight = FontWeight.Bold) },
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
    Column(
      modifier = Modifier
        .fillMaxSize()
        .padding(padding)
        .padding(16.dp),
      verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
      ) {
        OutlinedTextField(
          value = newSender,
          onValueChange = { newSender = it },
          label = { Text("Add Sender ID (e.g., KCB, MPESA)") },
          singleLine = true,
          modifier = Modifier.weight(1f),
          shape = RoundedCornerShape(12.dp),
          colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = PrimaryGreen,
            unfocusedBorderColor = BorderColor,
            focusedTextColor = TextPrimary,
            unfocusedTextColor = TextPrimary
          )
        )
        Button(
          onClick = {
            if (newSender.isNotBlank()) {
              B5gRepository.addAuthorizedSender(newSender)
              newSender = ""
              Toast.makeText(context, "Sender added", Toast.LENGTH_SHORT).show()
            }
          },
          colors = ButtonDefaults.buttonColors(containerColor = PrimaryGreen),
          shape = RoundedCornerShape(12.dp),
          modifier = Modifier.height(54.dp)
        ) {
          Text("Add", color = DarkBackground, fontWeight = FontWeight.Bold)
        }
      }

      LazyColumn(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(10.dp)
      ) {
        items(
          items = settings.authorizedSenders,
          key = { it },
          contentType = { "sender_card" }
        ) { sender ->
          Card(
            shape = RoundedCornerShape(14.dp),
            colors = CardDefaults.cardColors(containerColor = DarkSurface),
            modifier = Modifier.fillMaxWidth()
          ) {
            Row(
              modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.SpaceBetween
            ) {
              Text(sender, style = MaterialTheme.typography.titleSmall, color = TextPrimary, fontWeight = FontWeight.Bold)
              IconButton(
                onClick = { B5gRepository.removeAuthorizedSender(sender) },
                modifier = Modifier.minimumInteractiveComponentSize()
              ) {
                Icon(Icons.Default.DeleteOutline, contentDescription = "Remove Sender", tint = StatusRed)
              }
            }
          }
        }
      }
    }
  }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun B5gSubscriptionScreen(onBack: () -> Unit) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()

  val plans by B5gRepository.subscriptionPlans.collectAsState()
  val subStatus by B5gRepository.subscriptionStatus.collectAsState()
  val adminPhone by B5gRepository.adminSambazaPhone.collectAsState()
  val sambazaTemplate by B5gRepository.sambazaUssdTemplate.collectAsState()
  val tokens by B5gRepository.noExpiryTokens.collectAsState()
  val isFetching by B5gRepository.isFetchingPackages.collectAsState()
  val settings by B5gRepository.settings.collectAsState()

  var isProcessingSambaza by remember { mutableStateOf(false) }
  var pendingPlanForPermission by remember { mutableStateOf<SubscriptionPlanDto?>(null) }
  var resultDialogTitle by remember { mutableStateOf<String?>(null) }
  var resultDialogMessage by remember { mutableStateOf<String?>(null) }
  var resultDialogSuccess by remember { mutableStateOf(false) }

  LaunchedEffect(Unit) {
    B5gRepository.fetchSubscriptionPackages()
  }

  @SuppressLint("MissingPermission")
  fun executeAutomaticSambaza(plan: SubscriptionPlanDto) {
    if (isProcessingSambaza) return
    val ussd = sambazaTemplate
      .replace("{{amount}}", plan.airtimePrice.toString())
      .replace("{{admin_phone}}", adminPhone)

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      isProcessingSambaza = true
      scope.launch {
        val (ussdOk, resp) = B5gEngine.executeReceiverUssd(context, ussd)
        isProcessingSambaza = false
        val (success, detailMsg) = B5gRepository.isSambazaResponseSuccessful(ussdOk, resp)
        if (success) {
          val pendingSubCount = B5gRepository.transactions.value.count {
            B5gEngine.isPendingForSubscription(it)
          }
          B5gRepository.activateSubscriptionFromSambaza(plan)
          B5gRepository.addNoExpiryTokens(plan.durationDays * 25)
          val resumedNote = if (pendingSubCount > 0) {
            "\n\nRunning $pendingSubCount pending order(s) immediately."
          } else {
            ""
          }
          resultDialogSuccess = true
          resultDialogTitle = "Subscription Activated!"
          resultDialogMessage = "${plan.name} (${plan.durationDays} days) is now active.\n\nCarrier response: ${detailMsg.ifBlank { "Sambaza confirmed." }}$resumedNote"
        } else {
          resultDialogSuccess = false
          resultDialogTitle = "Sambaza Failed — Not Activated"
          resultDialogMessage = "Your subscription was NOT activated because the Sambaza transfer did not succeed (e.g. insufficient airtime).\n\nDetails: ${detailMsg.ifBlank { "USSD transfer failed" }}"
        }
      }
    } else {
      try {
        context.startActivity(B5gEngine.createUssdCallIntent(context, ussd))
        Toast.makeText(context, "Dialing Sambaza USSD automatically...", Toast.LENGTH_SHORT).show()
      } catch (e: Exception) {
        Toast.makeText(context, "Could not dial USSD: ${e.localizedMessage}", Toast.LENGTH_LONG).show()
      }
    }
  }

  val callPermissionLauncher = rememberLauncherForActivityResult(
    contract = ActivityResultContracts.RequestMultiplePermissions()
  ) { grants ->
    val callGranted = grants[Manifest.permission.CALL_PHONE] == true ||
      ContextCompat.checkSelfPermission(context, Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED
    val plan = pendingPlanForPermission
    pendingPlanForPermission = null
    if (callGranted && plan != null) {
      executeAutomaticSambaza(plan)
    } else if (!callGranted) {
      Toast.makeText(context, "Phone Call permission is required to dial Sambaza USSD automatically", Toast.LENGTH_LONG).show()
    }
  }

  fun onSubscribeClicked(plan: SubscriptionPlanDto) {
    val hasCallPerm = ContextCompat.checkSelfPermission(context, Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED
    val hasPhoneState = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED
    if (hasCallPerm && hasPhoneState) {
      executeAutomaticSambaza(plan)
    } else {
      pendingPlanForPermission = plan
      callPermissionLauncher.launch(arrayOf(Manifest.permission.CALL_PHONE, Manifest.permission.READ_PHONE_STATE))
    }
  }

  Scaffold(
    topBar = {
      TopAppBar(
        title = { Text("Subscription Plans", color = TextPrimary, fontWeight = FontWeight.Bold) },
        navigationIcon = {
          IconButton(onClick = onBack, modifier = Modifier.minimumInteractiveComponentSize()) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = TextPrimary)
          }
        },
        actions = {
          IconButton(
            onClick = {
              scope.launch {
                val ok = B5gRepository.fetchSubscriptionPackages()
                Toast.makeText(
                  context,
                  if (ok) "Packages & admin number updated" else "Could not reach server (check internet)",
                  Toast.LENGTH_SHORT
                ).show()
              }
            },
            enabled = !isFetching,
            modifier = Modifier.minimumInteractiveComponentSize()
          ) {
            if (isFetching) {
              CircularProgressIndicator(
                color = PrimaryGreen,
                strokeWidth = 2.dp,
                modifier = Modifier.size(18.dp)
              )
            } else {
              Icon(Icons.Default.Refresh, contentDescription = "Refresh Packages", tint = PrimaryGreen)
            }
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
      verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
      item(key = "sub_status_card", contentType = "status_card") {
        Card(
          shape = RoundedCornerShape(18.dp),
          colors = CardDefaults.cardColors(containerColor = DarkSurface),
          border = BorderStroke(1.dp, PrimaryGreen.copy(alpha = 0.45f)),
          modifier = Modifier.fillMaxWidth()
        ) {
          Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
          ) {
            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.SpaceBetween,
              verticalAlignment = Alignment.CenterVertically
            ) {
              Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(
                  if (subStatus.isActive) Icons.Default.Verified else Icons.Default.Info,
                  contentDescription = null,
                  tint = if (subStatus.isActive) PrimaryGreen else StatusAmber
                )
                Text(
                  text = if (subStatus.isActive) "${subStatus.planName} • Active" else "Subscription Inactive",
                  style = MaterialTheme.typography.titleSmall,
                  fontWeight = FontWeight.Bold,
                  color = TextPrimary
                )
              }
              Surface(
                shape = RoundedCornerShape(8.dp),
                color = if (subStatus.isActive) PrimaryGreen.copy(alpha = 0.2f) else StatusAmber.copy(alpha = 0.2f)
              ) {
                Text(
                  text = if (subStatus.isActive) "${subStatus.daysLeft}d left" else "Not Active",
                  modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                  style = MaterialTheme.typography.labelSmall,
                  color = if (subStatus.isActive) PrimaryGreen else StatusAmber,
                  fontWeight = FontWeight.Bold
                )
              }
            }
            Text(
              text = "Admin Sambaza Number: $adminPhone • No-Expiry Tokens: $tokens • USSD SIM: ${settings.executionSim.ifBlank { "SIM 1" }}",
              style = MaterialTheme.typography.bodySmall,
              color = PrimaryGreen,
              fontWeight = FontWeight.Bold
            )
            Text(
              text = "Tapping Pay via Sambaza automatically dials the USSD transfer. Your plan activates immediately only when Sambaza succeeds.",
              style = MaterialTheme.typography.bodySmall,
              color = TextSecondary
            )
          }
        }
      }

      items(
        items = plans,
        key = { it.id },
        contentType = { "plan_card" }
      ) { plan ->
        Card(
          shape = RoundedCornerShape(20.dp),
          colors = CardDefaults.cardColors(
            containerColor = if (plan.isPopular) DarkSurfaceVariant else DarkSurface
          ),
          border = if (plan.isPopular) BorderStroke(1.5.dp, PrimaryGreen) else BorderStroke(1.dp, BorderColor),
          modifier = Modifier.fillMaxWidth()
        ) {
          Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
          ) {
            Row(
              modifier = Modifier.fillMaxWidth(),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.SpaceBetween
            ) {
              Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                  text = plan.name,
                  style = MaterialTheme.typography.titleMedium,
                  fontWeight = FontWeight.Bold,
                  color = TextPrimary
                )
                Text(plan.description, style = MaterialTheme.typography.bodySmall, color = TextSecondary)
              }
              if (plan.isPopular) {
                Surface(
                  shape = RoundedCornerShape(8.dp),
                  color = PrimaryGreen
                ) {
                  Text(
                    text = "POPULAR",
                    style = MaterialTheme.typography.labelSmall,
                    color = DarkBackground,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                  )
                }
              }
            }

            HorizontalDivider(color = BorderColor)

            Row(
              modifier = Modifier.fillMaxWidth(),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.SpaceBetween
            ) {
              Column {
                Text(
                  text = "Price (${plan.durationDays}d)",
                  style = MaterialTheme.typography.labelSmall,
                  color = TextSecondary
                )
                Text(
                  text = "KES ${plan.airtimePrice}",
                  style = MaterialTheme.typography.titleLarge,
                  fontWeight = FontWeight.Bold,
                  color = PrimaryGreen
                )
              }

              Button(
                onClick = { onSubscribeClicked(plan) },
                enabled = !isProcessingSambaza,
                colors = ButtonDefaults.buttonColors(containerColor = PrimaryGreen),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                  .minimumInteractiveComponentSize()
                  .testTag("b5g_subscribe_plan_${plan.id}")
              ) {
                Icon(Icons.Default.Phone, contentDescription = null, tint = DarkBackground, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("PAY VIA SAMBAZA", color = DarkBackground, fontWeight = FontWeight.Bold)
              }
            }
          }
        }
      }

      item(key = "sub_bottom_spacer", contentType = "spacer") {
        Spacer(modifier = Modifier.height(24.dp))
      }
    }
  }

  if (isProcessingSambaza) {
    AlertDialog(
      onDismissRequest = {},
      containerColor = DarkSurface,
      title = { Text("Processing Sambaza", color = TextPrimary, fontWeight = FontWeight.Bold) },
      text = {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(16.dp)
        ) {
          CircularProgressIndicator(color = PrimaryGreen, modifier = Modifier.size(28.dp))
          Text(
            text = "Dialing Sambaza USSD to $adminPhone automatically. Please wait...",
            style = MaterialTheme.typography.bodyMedium,
            color = TextSecondary
          )
        }
      },
      confirmButton = {}
    )
  }

  if (resultDialogTitle != null && resultDialogMessage != null) {
    AlertDialog(
      onDismissRequest = {
        resultDialogTitle = null
        resultDialogMessage = null
      },
      containerColor = DarkSurface,
      title = {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          Icon(
            imageVector = if (resultDialogSuccess) Icons.Default.CheckCircle else Icons.Default.Error,
            contentDescription = null,
            tint = if (resultDialogSuccess) PrimaryGreen else StatusRed
          )
          Text(text = resultDialogTitle!!, color = TextPrimary, fontWeight = FontWeight.Bold)
        }
      },
      text = {
        Text(text = resultDialogMessage!!, color = TextSecondary, style = MaterialTheme.typography.bodyMedium)
      },
      confirmButton = {
        TextButton(
          onClick = {
            resultDialogTitle = null
            resultDialogMessage = null
          }
        ) {
          Text(
            "OK",
            color = if (resultDialogSuccess) PrimaryGreen else StatusRed,
            fontWeight = FontWeight.Bold
          )
        }
      }
    )
  }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun B5gUpdatesScreen(onBack: () -> Unit) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val availableUpdate by B5gRepository.availableUpdate.collectAsState()
  val isChecking by B5gRepository.isCheckingUpdates.collectAsState()
  val statusMessage by B5gRepository.updateStatusMessage.collectAsState()

  LaunchedEffect(Unit) {
    B5gRepository.checkForUpdates(manual = false)
  }

  Scaffold(
    topBar = {
      TopAppBar(
        title = { Text("Updates", color = TextPrimary, fontWeight = FontWeight.Bold) },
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
    Column(
      modifier = Modifier
        .fillMaxSize()
        .padding(padding)
        .verticalScroll(rememberScrollState())
        .padding(16.dp),
      verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
      Card(
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = DarkSurface),
        modifier = Modifier.fillMaxWidth()
      ) {
        Column(
          modifier = Modifier.padding(20.dp),
          verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
          ) {
            Box(
              modifier = Modifier
                .size(48.dp)
                .clip(CircleShape)
                .background(PrimaryGreen.copy(alpha = 0.16f)),
              contentAlignment = Alignment.Center
            ) {
              Icon(Icons.Default.SystemUpdate, contentDescription = null, tint = PrimaryGreen)
            }
            Column {
              Text(
                text = "B5G v${BuildConfig.VERSION_NAME} (Build ${BuildConfig.VERSION_CODE})",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = TextPrimary
              )
              val subText = when {
                isChecking -> "Checking updates..."
                availableUpdate != null -> "Version ${availableUpdate!!.versionName.ifBlank { availableUpdate!!.versionCode.toString() }} available"
                statusMessage != null -> statusMessage!!
                else -> "Receiver App • Up to date"
              }
              Text(
                text = subText,
                style = MaterialTheme.typography.bodySmall,
                color = if (availableUpdate != null) StatusAmber else PrimaryGreen,
                fontWeight = FontWeight.SemiBold
              )
            }
          }

          HorizontalDivider(color = BorderColor)

          if (availableUpdate != null) {
            val info = availableUpdate!!
            val nextLabel = info.versionName.ifBlank { info.versionCode.toString() }
            Text(
              text = "Version $nextLabel is available (your app is version ${BuildConfig.VERSION_NAME}). Updating preserves all app data, permissions, cache, and messages.",
              style = MaterialTheme.typography.bodyMedium,
              color = TextPrimary
            )
            if (info.releaseNotes.isNotBlank()) {
              Text(
                text = info.releaseNotes,
                style = MaterialTheme.typography.bodySmall,
                color = TextSecondary
              )
            }
            Button(
              onClick = {
                val opened = AppUpdateChecker.openUpdateDownload(context, info.downloadUrl)
                if (!opened) {
                  Toast.makeText(context, "No download link provided yet for v$nextLabel", Toast.LENGTH_SHORT).show()
                }
              },
              colors = ButtonDefaults.buttonColors(containerColor = PrimaryGreen, contentColor = DarkBackground),
              shape = RoundedCornerShape(12.dp),
              modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .testTag("b5g_updates_screen_download_button")
            ) {
              Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(18.dp))
              Spacer(modifier = Modifier.width(8.dp))
              Text("UPDATE TO v$nextLabel", fontWeight = FontWeight.Bold)
            }
          } else {
            Text(
              text = "• Independent B5G receiver package compatible with B5G-Connect Host Hotspot (Port 8080).\n" +
                "• Automatic offer-package sync and unmasked customer phone number fulfillment.\n" +
                "• App data, permissions, cache, and messages are preserved across updates.",
              style = MaterialTheme.typography.bodyMedium,
              color = TextSecondary
            )
          }

          OutlinedButton(
            onClick = {
              scope.launch {
                val found = B5gRepository.checkForUpdates(manual = true)
                if (found == null) {
                  Toast.makeText(
                    context,
                    B5gRepository.updateStatusMessage.value ?: "You are on the latest version",
                    Toast.LENGTH_SHORT
                  ).show()
                }
              }
            },
            enabled = !isChecking,
            border = BorderStroke(1.dp, PrimaryGreen),
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier
              .fillMaxWidth()
              .height(48.dp)
              .testTag("b5g_check_updates_button")
          ) {
            if (isChecking) {
              CircularProgressIndicator(color = PrimaryGreen, strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
              Spacer(modifier = Modifier.width(8.dp))
              Text("CHECKING...", color = PrimaryGreen, fontWeight = FontWeight.Bold)
            } else {
              Text("CHECK FOR UPDATES", color = PrimaryGreen, fontWeight = FontWeight.Bold)
            }
          }
        }
      }
    }
  }
}

@Composable
private fun EmptyStateCard(
  icon: androidx.compose.ui.graphics.vector.ImageVector,
  title: String,
  subtitle: String
) {
  Card(
    shape = RoundedCornerShape(16.dp),
    colors = CardDefaults.cardColors(containerColor = DarkSurface),
    modifier = Modifier.fillMaxWidth()
  ) {
    Column(
      modifier = Modifier
        .fillMaxWidth()
        .padding(24.dp),
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
      Icon(icon, contentDescription = null, tint = PrimaryGreen, modifier = Modifier.size(34.dp))
      Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = TextPrimary)
      Text(subtitle, style = MaterialTheme.typography.bodySmall, color = TextSecondary)
    }
  }
}
