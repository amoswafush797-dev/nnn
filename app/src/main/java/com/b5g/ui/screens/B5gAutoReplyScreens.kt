package com.b5g.ui.screens

import android.Manifest
import android.content.pm.PackageManager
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
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.b5g.data.B5gRepository
import com.b5g.model.AutoReplyRule
import com.b5g.model.AutoReplyTrigger
import com.b5g.model.B5gScreen
import com.b5g.ui.theme.*
import java.util.UUID
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun B5gAutoReplyListScreen(
  onBack: () -> Unit,
  onNavigate: (B5gScreen) -> Unit
) {
  val context = LocalContext.current
  val rules by B5gRepository.autoReplyRules.collectAsState()
  val settings by B5gRepository.settings.collectAsState()
  var rulePendingDelete by remember { mutableStateOf<AutoReplyRule?>(null) }

  val sendSmsLauncher = rememberLauncherForActivityResult(
    contract = ActivityResultContracts.RequestPermission()
  ) { granted ->
    if (!granted) {
      Toast.makeText(context, "Grant Send SMS permission so AutoReply can message customers", Toast.LENGTH_LONG).show()
    }
  }

  Scaffold(
    topBar = {
      TopAppBar(
        title = {
          Text(
            "AutoReply Messages",
            style = MaterialTheme.typography.titleMedium,
            color = TextPrimary,
            fontWeight = FontWeight.Bold
          )
        },
        navigationIcon = {
          IconButton(onClick = onBack, modifier = Modifier.minimumInteractiveComponentSize()) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = TextPrimary)
          }
        },
        colors = TopAppBarDefaults.topAppBarColors(containerColor = DarkBackground)
      )
    },
    floatingActionButton = {
      FloatingActionButton(
        onClick = { onNavigate(B5gScreen.CreateAutoReply(null)) },
        containerColor = PrimaryGreen,
        contentColor = DarkBackground,
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier
          .size(56.dp)
          .testTag("b5g_add_autoreply_fab")
      ) {
        Icon(Icons.Default.Add, contentDescription = "Create AutoReply Rule", modifier = Modifier.size(28.dp))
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
      item(key = "autoreply_info", contentType = "banner") {
        Surface(
          shape = RoundedCornerShape(12.dp),
          color = PrimaryGreen.copy(alpha = 0.12f),
          border = BorderStroke(1.dp, PrimaryGreen.copy(alpha = 0.35f)),
          modifier = Modifier
            .fillMaxWidth()
            .padding(top = 4.dp)
        ) {
          Row(
            modifier = Modifier.padding(10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
          ) {
            Icon(Icons.Default.MarkChatRead, contentDescription = null, tint = PrimaryGreen, modifier = Modifier.size(18.dp))
            Text(
              text = "Toggle any rule to automatically send SMS confirmations or alerts on ${settings.autoReplySim}.",
              style = MaterialTheme.typography.bodySmall,
              fontSize = 12.sp,
              lineHeight = 16.sp,
              color = TextPrimary
            )
          }
        }
      }

      if (!settings.engageBotEnabled) {
        item(key = "autoreply_engagebot_warn", contentType = "banner") {
          Surface(
            shape = RoundedCornerShape(12.dp),
            color = StatusAmber.copy(alpha = 0.14f),
            border = BorderStroke(1.dp, StatusAmber.copy(alpha = 0.45f)),
            modifier = Modifier.fillMaxWidth()
          ) {
            Row(
              modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.SpaceBetween
            ) {
              Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
              ) {
                Icon(Icons.Default.WarningAmber, contentDescription = null, tint = StatusAmber, modifier = Modifier.size(16.dp))
                Text(
                  text = "EngageBot is OFF in Settings. Enable it to send AutoReplies.",
                  style = MaterialTheme.typography.bodySmall,
                  fontSize = 12.sp,
                  lineHeight = 16.sp,
                  color = TextPrimary
                )
              }
              Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                  .minimumInteractiveComponentSize()
                  .clip(RoundedCornerShape(8.dp))
                  .clickable {
                    B5gRepository.updateSettings(settings.copy(engageBotEnabled = true))
                    Toast.makeText(context, "EngageBot enabled", Toast.LENGTH_SHORT).show()
                  }
                  .padding(start = 4.dp)
              ) {
                Checkbox(
                  checked = settings.engageBotEnabled,
                  onCheckedChange = { checked ->
                    B5gRepository.updateSettings(settings.copy(engageBotEnabled = checked))
                    Toast.makeText(context, if (checked) "EngageBot enabled" else "EngageBot disabled", Toast.LENGTH_SHORT).show()
                  },
                  colors = CheckboxDefaults.colors(
                    checkedColor = PrimaryGreen,
                    uncheckedColor = StatusAmber,
                    checkmarkColor = DarkBackground
                  ),
                  modifier = Modifier.testTag("b5g_engagebot_enable_checkbox")
                )
              }
            }
          }
        }
      }

      items(
        items = rules,
        key = { it.id },
        contentType = { "autoreply_card" }
      ) { rule ->
        Card(
          shape = RoundedCornerShape(14.dp),
          colors = CardDefaults.cardColors(containerColor = DarkSurface),
          modifier = Modifier
            .fillMaxWidth()
            .clickable { onNavigate(B5gScreen.CreateAutoReply(rule)) }
        ) {
          Column(
            modifier = Modifier
              .fillMaxWidth()
              .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
          ) {
            Row(
              modifier = Modifier.fillMaxWidth(),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.SpaceBetween
            ) {
              Column(modifier = Modifier.weight(1f)) {
                Text(
                  text = rule.name,
                  style = MaterialTheme.typography.bodyMedium,
                  fontSize = 14.sp,
                  fontWeight = FontWeight.Bold,
                  color = PrimaryGreen,
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis
                )
                val triggerText = remember(rule.triggers) {
                  if (rule.triggers.isEmpty()) "All Transactions"
                  else rule.triggers.joinToString(" • ") { it.label }
                }
                Text(
                  text = triggerText,
                  style = MaterialTheme.typography.labelSmall,
                  fontSize = 11.sp,
                  color = TextSecondary,
                  maxLines = 1,
                  overflow = TextOverflow.Ellipsis
                )
              }

              Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(
                  onClick = { onNavigate(B5gScreen.CreateAutoReply(rule)) },
                  modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("b5g_edit_autoreply_${rule.id}")
                ) {
                  Icon(
                    Icons.Default.Edit,
                    contentDescription = "Edit Rule",
                    tint = PrimaryGreen,
                    modifier = Modifier.size(18.dp)
                  )
                }
                IconButton(
                  onClick = { rulePendingDelete = rule },
                  modifier = Modifier
                    .minimumInteractiveComponentSize()
                    .testTag("b5g_delete_autoreply_${rule.id}")
                ) {
                  Icon(
                    Icons.Default.DeleteOutline,
                    contentDescription = "Delete Rule",
                    tint = StatusRed,
                    modifier = Modifier.size(18.dp)
                  )
                }
                Checkbox(
                  checked = rule.isActive,
                  onCheckedChange = { checked ->
                    B5gRepository.toggleAutoReplyRule(rule.id, checked)
                    if (checked && !settings.engageBotEnabled) {
                      B5gRepository.updateSettings(settings.copy(engageBotEnabled = true))
                      Toast.makeText(context, "Rule & EngageBot enabled", Toast.LENGTH_SHORT).show()
                    }
                    if (checked && ContextCompat.checkSelfPermission(context, Manifest.permission.SEND_SMS) != PackageManager.PERMISSION_GRANTED) {
                      sendSmsLauncher.launch(Manifest.permission.SEND_SMS)
                    }
                  },
                  colors = CheckboxDefaults.colors(
                    checkedColor = PrimaryGreen,
                    uncheckedColor = TextSecondary,
                    checkmarkColor = DarkBackground
                  ),
                  modifier = Modifier.testTag("b5g_toggle_autoreply_${rule.id}")
                )
              }
            }

            Surface(
              shape = RoundedCornerShape(10.dp),
              color = DarkSurfaceVariant,
              modifier = Modifier.fillMaxWidth()
            ) {
              Text(
                text = rule.replyMessage,
                style = MaterialTheme.typography.bodySmall,
                fontSize = 12.sp,
                lineHeight = 16.sp,
                color = TextPrimary,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(10.dp)
              )
            }

            if (rule.specificAmounts.isNotEmpty()) {
              val amountsText = remember(rule.specificAmounts) {
                "Amounts: ${rule.specificAmounts.joinToString(", ") { "Ksh. $it" }}"
              }
              Text(
                text = amountsText,
                style = MaterialTheme.typography.labelSmall,
                fontSize = 11.sp,
                color = AccentTeal
              )
            }
          }
        }
      }

      item(key = "autoreply_bottom_spacer", contentType = "spacer") { Spacer(modifier = Modifier.height(80.dp)) }
    }
  }

  rulePendingDelete?.let { rule ->
    AlertDialog(
      onDismissRequest = { rulePendingDelete = null },
      containerColor = DarkSurface,
      title = { Text("Delete AutoReply?", color = TextPrimary, fontWeight = FontWeight.Bold) },
      text = { Text("Remove \"${rule.name}\"?", color = TextSecondary) },
      confirmButton = {
        TextButton(
          onClick = {
            B5gRepository.deleteAutoReplyRule(rule.id)
            rulePendingDelete = null
            Toast.makeText(context, "Rule deleted", Toast.LENGTH_SHORT).show()
          }
        ) {
          Text("Delete", color = StatusRed, fontWeight = FontWeight.Bold)
        }
      },
      dismissButton = {
        TextButton(onClick = { rulePendingDelete = null }) {
          Text("Cancel", color = TextSecondary)
        }
      }
    )
  }
}

private val AUTO_REPLY_SPLIT_REGEX = Regex("[,\\s;]+")
private val AUTO_REPLY_PREFIX_REGEX = Regex("^(ksh\\.?|kes\\.?|sh\\.?)", RegexOption.IGNORE_CASE)
private val AutoReplyPlaceholders = listOf(
  "<firstName>",
  "<surname>",
  "<mpesaCode>",
  "<amount>",
  "<offerName>",
  "<offerPrice>"
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun B5gCreateAutoReplyScreen(
  ruleToEdit: AutoReplyRule?,
  onBack: () -> Unit
) {
  val context = LocalContext.current
  val isEditing = ruleToEdit != null

  var name by remember(ruleToEdit) { mutableStateOf(ruleToEdit?.name ?: "") }
  var selectedTriggers by remember(ruleToEdit) {
    mutableStateOf(ruleToEdit?.triggers?.toSet() ?: setOf(AutoReplyTrigger.SUCCESSFUL_TRANSACTION))
  }
  var amountsText by remember(ruleToEdit) {
    mutableStateOf(ruleToEdit?.specificAmounts?.joinToString(", ") ?: "")
  }
  var replyMessage by remember(ruleToEdit) {
    mutableStateOf(
      ruleToEdit?.replyMessage
        ?: "Hello <firstName>, thank you for purchasing <offerName> at Ksh. <offerPrice>. Ref: <mpesaCode>."
    )
  }
  var isActive by remember(ruleToEdit) { mutableStateOf(ruleToEdit?.isActive ?: true) }

  val sendSmsLauncher = rememberLauncherForActivityResult(
    contract = ActivityResultContracts.RequestPermission()
  ) { granted ->
    if (!granted) {
      Toast.makeText(context, "Grant Send SMS permission for AutoReply to send messages", Toast.LENGTH_LONG).show()
    }
  }

  Scaffold(
    topBar = {
      TopAppBar(
        title = {
          Text(
            text = if (isEditing) "Edit AutoReply" else "Create AutoReply",
            style = MaterialTheme.typography.titleMedium,
            color = TextPrimary,
            fontWeight = FontWeight.Bold
          )
        },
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
      item(key = "autoreply_name_card", contentType = "card") {
        Card(
          shape = RoundedCornerShape(16.dp),
          colors = CardDefaults.cardColors(containerColor = DarkSurface),
          modifier = Modifier.fillMaxWidth()
        ) {
          Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
          ) {
            OutlinedTextField(
              value = name,
              onValueChange = { name = it },
              label = { Text("Rule Name", fontSize = 12.sp) },
              placeholder = { Text("e.g., Successful Purchase Greeting", fontSize = 13.sp) },
              textStyle = TextStyle(fontSize = 13.sp),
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

            Row(
              modifier = Modifier.fillMaxWidth(),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.SpaceBetween
            ) {
              Text(
                "Enable Rule Immediately",
                style = MaterialTheme.typography.bodySmall,
                fontSize = 13.sp,
                color = TextPrimary
              )
              Checkbox(
                checked = isActive,
                onCheckedChange = { isActive = it },
                colors = CheckboxDefaults.colors(
                  checkedColor = PrimaryGreen,
                  uncheckedColor = TextSecondary,
                  checkmarkColor = DarkBackground
                ),
                modifier = Modifier.testTag("b5g_autoreply_enable_immediately_checkbox")
              )
            }
          }
        }
      }

      item(key = "autoreply_triggers_card", contentType = "card") {
        Card(
          shape = RoundedCornerShape(16.dp),
          colors = CardDefaults.cardColors(containerColor = DarkSurface),
          modifier = Modifier.fillMaxWidth()
        ) {
          Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
          ) {
            Text(
              text = "Triggers",
              style = MaterialTheme.typography.bodyMedium,
              fontSize = 14.sp,
              color = PrimaryGreen,
              fontWeight = FontWeight.Bold
            )
            Text(
              text = "Select specific triggers or leave all unchecked for All Transactions",
              style = MaterialTheme.typography.labelSmall,
              fontSize = 11.sp,
              color = TextSecondary
            )
            AutoReplyTrigger.entries.forEach { trigger ->
              val checked = trigger in selectedTriggers
              Row(
                modifier = Modifier
                  .fillMaxWidth()
                  .minimumInteractiveComponentSize()
                  .clip(RoundedCornerShape(10.dp))
                  .clickable {
                    selectedTriggers = if (checked) {
                      selectedTriggers - trigger
                    } else {
                      selectedTriggers + trigger
                    }
                  }
                  .padding(vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
              ) {
                Text(
                  trigger.label,
                  style = MaterialTheme.typography.bodySmall,
                  fontSize = 13.sp,
                  color = TextPrimary
                )
                Checkbox(
                  checked = checked,
                  onCheckedChange = { isChecked ->
                    selectedTriggers = if (isChecked) selectedTriggers + trigger else selectedTriggers - trigger
                  },
                  colors = CheckboxDefaults.colors(checkedColor = PrimaryGreen)
                )
              }
            }
          }
        }
      }

      item(key = "autoreply_message_card", contentType = "card") {
        Card(
          shape = RoundedCornerShape(16.dp),
          colors = CardDefaults.cardColors(containerColor = DarkSurface),
          modifier = Modifier.fillMaxWidth()
        ) {
          Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
          ) {
            OutlinedTextField(
              value = amountsText,
              onValueChange = { amountsText = it },
              label = { Text("Specific Amounts (Optional, comma-separated)", fontSize = 12.sp) },
              placeholder = { Text("e.g., 19, 20, 50", fontSize = 13.sp) },
              supportingText = {
                Text(
                  text = "Sends auto-reply and skips USSD even if an offer matches this amount.",
                  fontSize = 11.sp,
                  color = AccentTeal
                )
              },
              textStyle = TextStyle(fontSize = 13.sp),
              singleLine = true,
              modifier = Modifier
                .fillMaxWidth()
                .testTag("b5g_autoreply_amounts_input"),
              shape = RoundedCornerShape(12.dp),
              colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = PrimaryGreen,
                unfocusedBorderColor = BorderColor,
                focusedTextColor = TextPrimary,
                unfocusedTextColor = TextPrimary
              )
            )

            Text(
              text = "Insert Dynamic Placeholder",
              style = MaterialTheme.typography.labelSmall,
              fontSize = 11.sp,
              color = TextSecondary
            )
            Row(
              modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
              horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
              AutoReplyPlaceholders.forEach { token ->
                AssistChip(
                  onClick = { replyMessage = "$replyMessage $token".trimStart() },
                  label = { Text(token, color = PrimaryGreen, fontSize = 11.sp) },
                  colors = AssistChipDefaults.assistChipColors(containerColor = DarkSurfaceVariant),
                  border = BorderStroke(1.dp, PrimaryGreen.copy(alpha = 0.4f)),
                  modifier = Modifier.minimumInteractiveComponentSize()
                )
              }
            }

            OutlinedTextField(
              value = replyMessage,
              onValueChange = { replyMessage = it },
              label = { Text("Auto-Reply SMS Message", fontSize = 12.sp) },
              textStyle = TextStyle(fontSize = 13.sp, lineHeight = 18.sp),
              minLines = 4,
              maxLines = 6,
              modifier = Modifier.fillMaxWidth(),
              shape = RoundedCornerShape(12.dp),
              colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = PrimaryGreen,
                unfocusedBorderColor = BorderColor,
                focusedTextColor = TextPrimary,
                unfocusedTextColor = TextPrimary
              )
            )
          }
        }
      }

      item(key = "autoreply_save_button", contentType = "button") {
        Button(
          onClick = {
            if (name.isBlank() || replyMessage.isBlank()) {
              Toast.makeText(context, "Enter a rule name and reply message", Toast.LENGTH_SHORT).show()
              return@Button
            }
            val parsedAmounts = amountsText
              .split(AUTO_REPLY_SPLIT_REGEX)
              .mapNotNull { token ->
                val cleaned = token
                  .trim()
                  .replace(AUTO_REPLY_PREFIX_REGEX, "")
                  .replace(",", "")
                  .trim()
                cleaned.toDoubleOrNull()?.roundToInt()
              }
              .filter { it > 0 }
              .distinct()
            val savedRule = AutoReplyRule(
              id = ruleToEdit?.id ?: "ar_${UUID.randomUUID().toString().take(8)}",
              name = name.trim(),
              triggers = selectedTriggers.toList(),
              specificAmounts = parsedAmounts,
              isActive = isActive,
              replyMessage = replyMessage.trim()
            )
            B5gRepository.saveAutoReplyRule(savedRule)
            val autoEnabledBot = isActive && !B5gRepository.settings.value.engageBotEnabled
            if (autoEnabledBot) {
              B5gRepository.updateSettings(B5gRepository.settings.value.copy(engageBotEnabled = true))
            }
            if (isActive && ContextCompat.checkSelfPermission(context, Manifest.permission.SEND_SMS) != PackageManager.PERMISSION_GRANTED) {
              sendSmsLauncher.launch(Manifest.permission.SEND_SMS)
            }
            Toast.makeText(
              context,
              if (autoEnabledBot) "AutoReply saved & EngageBot enabled" else "AutoReply saved",
              Toast.LENGTH_SHORT
            ).show()
            onBack()
          },
          colors = ButtonDefaults.buttonColors(containerColor = PrimaryGreen),
          shape = RoundedCornerShape(16.dp),
          modifier = Modifier
            .fillMaxWidth()
            .height(54.dp)
            .testTag("b5g_save_autoreply_button")
        ) {
          Icon(Icons.Default.Check, contentDescription = null, tint = DarkBackground)
          Spacer(modifier = Modifier.width(8.dp))
          Text(
            text = if (isEditing) "UPDATE AUTOREPLY" else "SAVE AUTOREPLY",
            color = DarkBackground,
            fontWeight = FontWeight.Bold
          )
        }
      }

      item(key = "autoreply_create_bottom_spacer", contentType = "spacer") {
        Spacer(modifier = Modifier.height(24.dp))
      }
    }
  }
}
