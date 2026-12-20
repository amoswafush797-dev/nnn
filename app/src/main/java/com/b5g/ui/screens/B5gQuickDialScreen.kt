package com.b5g.ui.screens

import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Phone
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.b5g.data.B5gRepository
import com.b5g.engine.B5gEngine
import com.b5g.model.AutoReplyTrigger
import com.b5g.model.OfferItem
import com.b5g.model.ReceiverTransaction
import com.b5g.model.TransactionStatus
import com.b5g.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun B5gQuickDialScreen(onBack: () -> Unit) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val offers by B5gRepository.mergedOffers.collectAsStateWithLifecycle()
  val settings by B5gRepository.settings.collectAsStateWithLifecycle()

  var selectedOfferId by remember { mutableStateOf<String?>(null) }
  var isDialing by remember { mutableStateOf(false) }

  val selectedOffer = remember(offers, selectedOfferId) {
    offers.firstOrNull { it.id == selectedOfferId } ?: offers.firstOrNull()
  }
  val offerRows = remember(offers) { offers.chunked(3) }

  val permLauncher = rememberLauncherForActivityResult(
    contract = ActivityResultContracts.RequestMultiplePermissions()
  ) { }

  @SuppressLint("MissingPermission")
  fun runQuickUssd(
    ussdCode: String,
    linkedOffer: OfferItem,
    targetPhone: String
  ) {
    val cleanCode = ussdCode.trim()
    if (cleanCode.isBlank()) {
      Toast.makeText(context, "Invalid offer USSD code", Toast.LENGTH_SHORT).show()
      return
    }
    val blockedReason = B5gEngine.pendingBlockedReason(linkedOffer.triggerAmount)
    if (blockedReason != null) {
      B5gRepository.addTransaction(
        ReceiverTransaction(
          id = "qd_${UUID.randomUUID().toString().take(8)}",
          customerName = targetPhone,
          customerPhone = targetPhone,
          txCode = "QUICKDIAL",
          offerName = linkedOffer.name,
          ussdCommand = cleanCode,
          amount = linkedOffer.triggerAmount,
          status = TransactionStatus.PENDING,
          source = "Quick Dial",
          rawMessage = "GIFT",
          ussdResponse = blockedReason,
          offerCategory = linkedOffer.category
        )
      )
      val toastMsg = if (blockedReason == B5gEngine.PENDING_SUBSCRIPTION_REASON) {
        "No active subscription — added to Pending. It will run automatically when you subscribe."
      } else {
        "Airtime credit depleted — added to Pending. It will run when you top up or refresh balance."
      }
      Toast.makeText(context, toastMsg, Toast.LENGTH_LONG).show()
      return
    }
    if (ContextCompat.checkSelfPermission(context, Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED) {
      permLauncher.launch(arrayOf(Manifest.permission.CALL_PHONE, Manifest.permission.READ_PHONE_STATE))
      Toast.makeText(context, "Grant Phone Call permission to run Quick Dial", Toast.LENGTH_SHORT).show()
      return
    }

    isDialing = true
    scope.launch {
      val (ok, response) = B5gEngine.executeReceiverUssd(
        context = context,
        ussdCode = cleanCode,
        isAdvanced = linkedOffer.isAdvanced
      )
      isDialing = false

      val outcome = B5gEngine.classifyUssdResult(ok, response)
      val status = when (outcome) {
        B5gEngine.UssdOutcome.SUCCESS -> TransactionStatus.AWAITING_COMMISSION
        B5gEngine.UssdOutcome.ALREADY_RECOMMENDED,
        B5gEngine.UssdOutcome.FAILED -> TransactionStatus.FAILED
      }
      val replyTrigger = when (outcome) {
        B5gEngine.UssdOutcome.SUCCESS -> AutoReplyTrigger.SUCCESSFUL_TRANSACTION
        B5gEngine.UssdOutcome.ALREADY_RECOMMENDED -> AutoReplyTrigger.ALREADY_RECOMMENDED
        B5gEngine.UssdOutcome.FAILED -> AutoReplyTrigger.FAILED_TRANSACTION
      }
      if (outcome == B5gEngine.UssdOutcome.SUCCESS) {
        B5gRepository.deductAirtimeOnSuccess(linkedOffer.triggerAmount)
        B5gRepository.recordCustomer(targetPhone, targetPhone, linkedOffer.name)
      }
      val autoReplied = withContext(Dispatchers.IO) {
        B5gEngine.dispatchAutoReplyIfEnabled(
          context = context,
          trigger = replyTrigger,
          customerPhone = targetPhone,
          customerName = targetPhone,
          txCode = "QUICKDIAL",
          amount = linkedOffer.triggerAmount,
          offerName = linkedOffer.name,
          offerPrice = linkedOffer.triggerAmount
        )
      }
      B5gRepository.addTransaction(
        ReceiverTransaction(
          id = "qd_${UUID.randomUUID().toString().take(8)}",
          customerName = targetPhone,
          customerPhone = targetPhone,
          txCode = "QUICKDIAL",
          offerName = linkedOffer.name,
          ussdCommand = cleanCode,
          amount = linkedOffer.triggerAmount,
          status = status,
          source = "Quick Dial",
          rawMessage = "GIFT",
          ussdResponse = response.ifBlank { "Quick Dial executed" },
          autoReplySent = autoReplied,
          offerCategory = linkedOffer.category
        )
      )
    }
  }

  Scaffold(
    topBar = {
      TopAppBar(
        title = {
          Text("Quick Dial", color = TextPrimary, fontWeight = FontWeight.Bold)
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
        .padding(padding)
        .imePadding(),
      contentPadding = PaddingValues(16.dp),
      verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
      item(key = "quick_dial_header") {
        QuickDialPhoneInputCard(
          executionSim = settings.executionSim,
          isDialing = isDialing,
          hasSelectedOffer = selectedOffer != null,
          onDialPhone = { rawPhone ->
            val offer = selectedOffer ?: run {
              Toast.makeText(context, "Select an offer first", Toast.LENGTH_SHORT).show()
              return@QuickDialPhoneInputCard
            }
            val normalizedTarget = B5gRepository.normalizeKenyanPhone(rawPhone).ifBlank { rawPhone.trim() }
            if (normalizedTarget.length < 9) {
              Toast.makeText(context, "Enter a valid phone number", Toast.LENGTH_SHORT).show()
              return@QuickDialPhoneInputCard
            }
            val dialCode = B5gEngine.substituteUssdPhone(offer.ussdCode, normalizedTarget)
            runQuickUssd(dialCode, linkedOffer = offer, targetPhone = normalizedTarget)
          }
        )
      }

      if (offers.isEmpty()) {
        item(key = "quick_dial_empty") {
          Text(
            text = "No offers available",
            style = MaterialTheme.typography.bodySmall,
            color = TextSecondary,
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp)
          )
        }
      } else {
        items(
          items = offerRows,
          key = { row -> row.joinToString("_") { it.id } },
          contentType = { "offer_row" }
        ) { rowOffers ->
          Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
          ) {
            rowOffers.forEach { offer ->
              QuickDialOfferTile(
                offer = offer,
                active = selectedOffer?.id == offer.id,
                onClick = { selectedOfferId = offer.id },
                modifier = Modifier.weight(1f)
              )
            }
            repeat(3 - rowOffers.size) {
              Spacer(modifier = Modifier.weight(1f))
            }
          }
        }
      }

      item(key = "quick_dial_spacer") {
        Spacer(modifier = Modifier.height(24.dp))
      }
    }
  }
}

@Composable
private fun QuickDialPhoneInputCard(
  executionSim: String,
  isDialing: Boolean,
  hasSelectedOffer: Boolean,
  onDialPhone: (String) -> Unit
) {
  var customerPhone by remember { mutableStateOf("") }
  val latestOnDial by rememberUpdatedState(onDialPhone)
  val fieldColors = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = PrimaryGreen,
    unfocusedBorderColor = BorderColor,
    focusedTextColor = TextPrimary,
    unfocusedTextColor = TextPrimary,
    cursorColor = PrimaryGreen
  )

  Card(
    shape = RoundedCornerShape(16.dp),
    colors = CardDefaults.cardColors(containerColor = DarkSurface),
    modifier = Modifier
      .fillMaxWidth()
      .padding(bottom = 6.dp)
  ) {
    Column(
      modifier = Modifier.padding(16.dp),
      verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
      Text(
        text = "USSD SIM: ${executionSim.ifBlank { "SIM 1" }}",
        style = MaterialTheme.typography.labelSmall,
        color = PrimaryGreen,
        fontWeight = FontWeight.Bold
      )
      OutlinedTextField(
        value = customerPhone,
        onValueChange = { customerPhone = it },
        label = { Text("Customer Phone Number") },
        singleLine = true,
        maxLines = 1,
        keyboardOptions = KeyboardOptions(
          keyboardType = KeyboardType.Phone,
          autoCorrectEnabled = false,
          imeAction = androidx.compose.ui.text.input.ImeAction.Done
        ),
        keyboardActions = androidx.compose.foundation.text.KeyboardActions(
          onDone = {
            if (!isDialing && hasSelectedOffer) {
              latestOnDial(customerPhone)
            }
          }
        ),
        leadingIcon = { Icon(Icons.Default.Phone, contentDescription = null, tint = PrimaryGreen) },
        trailingIcon = {
          Box(
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .padding(end = 4.dp)
              .testTag("b5g_quick_dial_offer_button"),
            contentAlignment = Alignment.Center
          ) {
            Surface(
              shape = RoundedCornerShape(10.dp),
              color = if (!isDialing && hasSelectedOffer) PrimaryGreen else PrimaryGreen.copy(alpha = 0.45f),
              modifier = Modifier
                .minimumInteractiveComponentSize()
                .clip(RoundedCornerShape(10.dp))
                .clickable(enabled = !isDialing && hasSelectedOffer) {
                  latestOnDial(customerPhone)
                }
            ) {
              Box(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                contentAlignment = Alignment.Center
              ) {
                if (isDialing) {
                  CircularProgressIndicator(
                    color = DarkBackground,
                    strokeWidth = 2.dp,
                    modifier = Modifier.size(20.dp)
                  )
                } else {
                  Icon(
                    imageVector = Icons.Default.Call,
                    contentDescription = "Dial Offer USSD",
                    tint = DarkBackground,
                    modifier = Modifier.size(20.dp)
                  )
                }
              }
            }
          }
        },
        modifier = Modifier
          .fillMaxWidth()
          .testTag("b5g_quick_dial_phone_input"),
        shape = RoundedCornerShape(12.dp),
        colors = fieldColors
      )
    }
  }
}

@Composable
private fun QuickDialOfferTile(
  offer: OfferItem,
  active: Boolean,
  onClick: () -> Unit,
  modifier: Modifier = Modifier
) {
  Surface(
    shape = RoundedCornerShape(10.dp),
    color = if (active) PrimaryGreen.copy(alpha = 0.22f) else DarkSurfaceVariant,
    border = BorderStroke(1.dp, if (active) PrimaryGreen else BorderColor),
    modifier = modifier
      .minimumInteractiveComponentSize()
      .clip(RoundedCornerShape(10.dp))
      .clickable(onClick = onClick)
  ) {
    Column(
      modifier = Modifier
        .fillMaxWidth()
        .padding(horizontal = 6.dp, vertical = 8.dp),
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
      Text(
        text = offer.name,
        fontSize = 11.sp,
        fontWeight = FontWeight.Bold,
        color = if (active) PrimaryGreen else TextPrimary,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        textAlign = TextAlign.Center
      )
      Text(
        text = "Ksh ${offer.triggerAmount.roundToInt()}",
        fontSize = 10.sp,
        fontWeight = FontWeight.SemiBold,
        color = AccentTeal,
        maxLines = 1,
        textAlign = TextAlign.Center
      )
    }
  }
}
