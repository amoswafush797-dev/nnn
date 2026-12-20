package com.b5g.ui.components

import android.Manifest
import android.content.pm.PackageManager
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccessibilityNew
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Dialpad
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.b5g.engine.OfferSignatureManager
import com.b5g.model.OfferSignature
import com.b5g.model.OfferSignatureStep
import com.b5g.service.B5gUssdAccessibilityBridge
import com.b5g.ui.theme.BorderColor
import com.b5g.ui.theme.DarkBackground
import com.b5g.ui.theme.DarkSurface
import com.b5g.ui.theme.DarkSurfaceVariant
import com.b5g.ui.theme.PrimaryGreen
import com.b5g.ui.theme.StatusAmber
import com.b5g.ui.theme.StatusRed
import com.b5g.ui.theme.TextPrimary
import com.b5g.ui.theme.TextSecondary
import kotlinx.coroutines.launch

@Composable
fun OfferSignatureCard(
  ussdCode: String = "",
  signature: OfferSignature,
  onSignatureChange: (OfferSignature) -> Unit,
  onSaveSignatureClick: ((OfferSignature) -> Unit)? = null,
  ussdCodeProvider: (() -> String)? = null,
  modifier: Modifier = Modifier
) {
  val context = LocalContext.current
  val lifecycleOwner = LocalLifecycleOwner.current
  val scope = rememberCoroutineScope()
  val latestSignature by rememberUpdatedState(signature)
  val latestOnSignatureChange by rememberUpdatedState(onSignatureChange)
  val latestUssdCodeProvider by rememberUpdatedState(ussdCodeProvider)

  var isAccessibilityActive by remember {
    mutableStateOf(B5gUssdAccessibilityBridge.isAccessibilityEnabled(context))
  }
  DisposableEffect(lifecycleOwner) {
    val observer = LifecycleEventObserver { _, event ->
      if (event == Lifecycle.Event.ON_RESUME) {
        isAccessibilityActive = B5gUssdAccessibilityBridge.isAccessibilityEnabled(context)
      }
    }
    lifecycleOwner.lifecycle.addObserver(observer)
    onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
  }

  var isTeaching by remember { mutableStateOf(false) }
  var teachStepCurrent by remember { mutableIntStateOf(0) }
  var teachStepTotal by remember { mutableIntStateOf(0) }
  var teachDialingCode by remember { mutableStateOf("") }
  var liveTaughtSteps by remember { mutableStateOf<List<OfferSignatureStep>>(emptyList()) }
  var showEditDialog by remember { mutableStateOf(false) }

  fun startTeachingFlow() {
    val activeUssdCode = latestUssdCodeProvider?.invoke() ?: ussdCode
    if (activeUssdCode.isBlank()) {
      Toast.makeText(context, "Enter a USSD code before teaching signature", Toast.LENGTH_SHORT).show()
      return
    }
    scope.launch {
      isTeaching = true
      teachStepCurrent = 0
      teachStepTotal = 0
      teachDialingCode = ""
      liveTaughtSteps = emptyList()
      val (taught, message) = OfferSignatureManager.teachOfferSignature(
        context = context,
        rawUssdCode = activeUssdCode,
        existingAutoSwitch = latestSignature.autoSwitchOnChange,
        existingAlternativeUssdCode = latestSignature.alternativeUssdCode,
        onProgress = { cur, total, code ->
          teachStepCurrent = cur
          teachStepTotal = total
          teachDialingCode = code
        },
        onStepLearned = { _, stepsSoFar ->
          liveTaughtSteps = stepsSoFar
          latestOnSignatureChange(
            latestSignature.copy(
              enabled = true,
              testPhone = OfferSignatureManager.DEFAULT_TEACH_PHONE,
              steps = stepsSoFar,
              taughtAtMs = System.currentTimeMillis()
            )
          )
        }
      )
      isTeaching = false
      if (taught != null) {
        latestOnSignatureChange(taught)
      }
      Toast.makeText(context, message, Toast.LENGTH_LONG).show()
    }
  }

  val permissionLauncher = rememberLauncherForActivityResult(
    contract = ActivityResultContracts.RequestMultiplePermissions()
  ) { grants ->
    val callGranted = grants[Manifest.permission.CALL_PHONE] == true ||
      ContextCompat.checkSelfPermission(context, Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED
    if (callGranted) {
      startTeachingFlow()
    } else {
      Toast.makeText(context, "Phone Call permission is required to teach USSD signature", Toast.LENGTH_LONG).show()
    }
  }

  fun onTeachClicked() {
    val hasCall = ContextCompat.checkSelfPermission(context, Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED
    val hasPhoneState = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED
    if (hasCall && hasPhoneState) {
      startTeachingFlow()
    } else {
      permissionLauncher.launch(
        arrayOf(Manifest.permission.CALL_PHONE, Manifest.permission.READ_PHONE_STATE)
      )
    }
  }

  Card(
    shape = RoundedCornerShape(16.dp),
    colors = CardDefaults.cardColors(containerColor = DarkSurface),
    modifier = modifier.fillMaxWidth()
  ) {
    Column(
      modifier = Modifier.padding(16.dp),
      verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
      // Header + Enable / Disable checkbox
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .minimumInteractiveComponentSize()
          .clip(RoundedCornerShape(10.dp))
          .clickable { onSignatureChange(signature.copy(enabled = !signature.enabled)) },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
      ) {
        Row(
          modifier = Modifier.weight(1f),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
          Icon(
            imageVector = Icons.Default.VerifiedUser,
            contentDescription = "Offer Signature",
            tint = if (signature.enabled) PrimaryGreen else StatusAmber,
            modifier = Modifier.size(22.dp)
          )
          Column {
            Text(
              text = "Offer Signature",
              style = MaterialTheme.typography.titleMedium,
              color = TextPrimary,
              fontWeight = FontWeight.Bold
            )
            Text(
              text = "Detect harmful USSD changes",
              style = MaterialTheme.typography.bodySmall,
              color = TextSecondary
            )
          }
        }
        Checkbox(
          checked = signature.enabled,
          onCheckedChange = { enabled ->
            onSignatureChange(signature.copy(enabled = enabled))
          },
          modifier = Modifier.testTag("offer_signature_enable_switch"),
          colors = CheckboxDefaults.colors(
            checkedColor = PrimaryGreen,
            checkmarkColor = DarkBackground,
            uncheckedColor = TextSecondary
          )
        )
      }

      if (signature.enabled) {
        // Auto switch checkbox
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .minimumInteractiveComponentSize()
            .clip(RoundedCornerShape(10.dp))
            .clickable { onSignatureChange(signature.copy(autoSwitchOnChange = !signature.autoSwitchOnChange)) },
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.SpaceBetween
        ) {
          Column(
            modifier = Modifier
              .weight(1f)
              .padding(end = 12.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
          ) {
            Text(
              text = "Auto switch",
              style = MaterialTheme.typography.bodyLarge,
              color = TextPrimary,
              fontWeight = FontWeight.Bold
            )
            Text(
              text = "When USSD process changes, run your alternative code below (or auto-detect the relocated option if blank)",
              style = MaterialTheme.typography.bodySmall,
              color = TextSecondary
            )
          }
          Checkbox(
            checked = signature.autoSwitchOnChange,
            onCheckedChange = { autoSwitch ->
              onSignatureChange(signature.copy(autoSwitchOnChange = autoSwitch))
            },
            modifier = Modifier.testTag("offer_signature_autoswitch"),
            colors = CheckboxDefaults.colors(
              checkedColor = PrimaryGreen,
              checkmarkColor = DarkBackground,
              uncheckedColor = TextSecondary
            )
          )
        }

        if (signature.autoSwitchOnChange) {
          OutlinedTextField(
            value = signature.alternativeUssdCode,
            onValueChange = { altCode ->
              onSignatureChange(signature.copy(alternativeUssdCode = altCode))
            },
            label = { Text("Alternative USSD Code") },
            placeholder = { Text("e.g. *180*5*3*n*1#") },
            supportingText = {
              Text(
                text = "Runs automatically if signature detects a USSD change. Use n, p, or BH for customer phone.",
                style = MaterialTheme.typography.labelSmall,
                color = TextSecondary
              )
            },
            singleLine = true,
            maxLines = 1,
            keyboardOptions = KeyboardOptions(
              keyboardType = KeyboardType.Ascii,
              autoCorrectEnabled = false,
              imeAction = ImeAction.Done
            ),
            leadingIcon = {
              Icon(
                imageVector = Icons.Default.Dialpad,
                contentDescription = null,
                tint = PrimaryGreen,
                modifier = Modifier.size(18.dp)
              )
            },
            colors = OutlinedTextFieldDefaults.colors(
              focusedBorderColor = PrimaryGreen,
              unfocusedBorderColor = BorderColor,
              focusedTextColor = TextPrimary,
              unfocusedTextColor = TextPrimary,
              focusedLabelColor = PrimaryGreen,
              unfocusedLabelColor = TextSecondary,
              cursorColor = PrimaryGreen
            ),
            modifier = Modifier
              .fillMaxWidth()
              .testTag("offer_signature_alt_ussd_input")
          )
        }

        if (!isAccessibilityActive) {
          Surface(
            shape = RoundedCornerShape(12.dp),
            color = StatusAmber.copy(alpha = 0.14f),
            border = BorderStroke(1.dp, StatusAmber.copy(alpha = 0.45f)),
            modifier = Modifier.fillMaxWidth()
          ) {
            Column(
              modifier = Modifier.padding(12.dp),
              verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
              Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
              ) {
                Icon(
                  imageVector = Icons.Default.AccessibilityNew,
                  contentDescription = null,
                  tint = StatusAmber,
                  modifier = Modifier.size(18.dp)
                )
                Text(
                  text = "Enable B5G USSD Reader",
                  style = MaterialTheme.typography.labelLarge,
                  color = StatusAmber,
                  fontWeight = FontWeight.Bold
                )
              }
              Text(
                text = "Turn on Accessibility so B5G can dial real USSD menus, step through them live, and cancel before purchasing.",
                style = MaterialTheme.typography.bodySmall,
                color = TextSecondary
              )
              OutlinedButton(
                onClick = { B5gUssdAccessibilityBridge.openAccessibilitySettings(context) },
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, StatusAmber),
                modifier = Modifier
                  .fillMaxWidth()
                  .heightIn(min = 48.dp)
                  .testTag("enable_ussd_accessibility_button")
              ) {
                Text("Open Accessibility Settings", color = StatusAmber, fontWeight = FontWeight.Bold)
              }
            }
          }
        }

        // Step | Input bordered container matching screenshot
        Surface(
          shape = RoundedCornerShape(14.dp),
          color = DarkSurfaceVariant.copy(alpha = 0.45f),
          border = BorderStroke(1.dp, BorderColor),
          modifier = Modifier.fillMaxWidth()
        ) {
          Column(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
          ) {
            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.SpaceBetween
            ) {
              Text(
                text = "Step",
                style = MaterialTheme.typography.bodyMedium,
                color = TextSecondary,
                fontWeight = FontWeight.SemiBold
              )
              Text(
                text = "Input",
                style = MaterialTheme.typography.bodyMedium,
                color = TextSecondary,
                fontWeight = FontWeight.SemiBold
              )
            }
            HorizontalDivider(color = BorderColor.copy(alpha = 0.7f))

            if (signature.steps.isEmpty()) {
              Text(
                text = "No signature steps taught yet. Tap Teach below to dial the USSD code with ${OfferSignatureManager.DEFAULT_TEACH_PHONE} and record each menu step.",
                style = MaterialTheme.typography.bodySmall,
                color = TextSecondary
              )
            } else {
              signature.steps.forEach { step ->
                Row(
                  modifier = Modifier.fillMaxWidth(),
                  horizontalArrangement = Arrangement.SpaceBetween,
                  verticalAlignment = Alignment.CenterVertically
                ) {
                  Text(
                    text = step.stepLabel,
                    style = MaterialTheme.typography.bodyMedium,
                    color = TextPrimary,
                    fontWeight = FontWeight.Medium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                      .weight(1f)
                      .padding(end = 12.dp)
                  )
                  Text(
                    text = step.inputToken,
                    style = MaterialTheme.typography.bodyMedium,
                    color = TextPrimary,
                    fontWeight = FontWeight.Bold
                  )
                }
              }
            }

            if (signature.finalResponseSample.isNotBlank()) {
              HorizontalDivider(color = BorderColor.copy(alpha = 0.45f))
              Text(
                text = "Last captured response: ${signature.finalResponseSample}",
                style = MaterialTheme.typography.labelSmall,
                color = TextSecondary,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis
              )
            }
          }
        }

        // Centered "Click to Edit Signature" pill
        BoxCenter {
          Surface(
            shape = RoundedCornerShape(50),
            color = DarkSurfaceVariant,
            border = BorderStroke(1.dp, BorderColor),
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .clip(RoundedCornerShape(50))
              .clickable { showEditDialog = true }
              .testTag("edit_signature_button")
          ) {
            Row(
              modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
              Icon(
                imageVector = Icons.Default.VerifiedUser,
                contentDescription = null,
                tint = StatusAmber,
                modifier = Modifier.size(18.dp)
              )
              Text(
                text = "Click to Edit Signature",
                style = MaterialTheme.typography.labelLarge,
                color = TextPrimary,
                fontWeight = FontWeight.Bold
              )
            }
          }
        }

        // Teach Signature button (dials code replacing p / phone with 0722002100)
        OutlinedButton(
          onClick = { onTeachClicked() },
          shape = RoundedCornerShape(14.dp),
          border = BorderStroke(1.dp, PrimaryGreen),
          colors = ButtonDefaults.outlinedButtonColors(contentColor = PrimaryGreen),
          modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .testTag("teach_signature_button")
        ) {
          Icon(
            imageVector = Icons.Default.Dialpad,
            contentDescription = null,
            tint = PrimaryGreen,
            modifier = Modifier.size(18.dp)
          )
          Spacer(modifier = Modifier.width(8.dp))
          Text(
            text = if (signature.steps.isEmpty()) {
              "Teach Signature (${OfferSignatureManager.DEFAULT_TEACH_PHONE})"
            } else {
              "Re-Teach (${OfferSignatureManager.DEFAULT_TEACH_PHONE})"
            },
            fontWeight = FontWeight.Bold,
            fontSize = 14.sp
          )
        }

        if (onSaveSignatureClick != null) {
          Button(
            onClick = { onSaveSignatureClick(signature) },
            shape = RoundedCornerShape(14.dp),
            colors = ButtonDefaults.buttonColors(containerColor = PrimaryGreen),
            modifier = Modifier
              .fillMaxWidth()
              .heightIn(min = 48.dp)
              .testTag("save_signature_button")
          ) {
            Icon(Icons.Default.Check, contentDescription = null, tint = DarkBackground, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.width(8.dp))
            Text(
              text = "Save Signature",
              color = DarkBackground,
              fontWeight = FontWeight.Bold,
              fontSize = 15.sp
            )
          }
        }
      } else if (onSaveSignatureClick != null && signature.steps.isNotEmpty()) {
        Button(
          onClick = { onSaveSignatureClick(signature) },
          shape = RoundedCornerShape(14.dp),
          colors = ButtonDefaults.buttonColors(containerColor = DarkSurfaceVariant),
          modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .testTag("save_signature_button")
        ) {
          Icon(Icons.Default.Check, contentDescription = null, tint = PrimaryGreen, modifier = Modifier.size(18.dp))
          Spacer(modifier = Modifier.width(8.dp))
          Text(
            text = "Save Signature Settings",
            color = TextPrimary,
            fontWeight = FontWeight.Bold
          )
        }
      }
    }
  }

  if (isTeaching) {
    AlertDialog(
      onDismissRequest = {},
      containerColor = DarkSurface,
      title = {
        Text("Teaching Offer Signature", color = TextPrimary, fontWeight = FontWeight.Bold)
      },
      text = {
        Column(
          horizontalAlignment = Alignment.CenterHorizontally,
          verticalArrangement = Arrangement.spacedBy(10.dp),
          modifier = Modifier.fillMaxWidth()
        ) {
          Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.fillMaxWidth()
          ) {
            CircularProgressIndicator(
              color = PrimaryGreen,
              strokeWidth = 2.5.dp,
              modifier = Modifier.size(24.dp)
            )
            Column(modifier = Modifier.weight(1f)) {
              Text(
                text = if (teachStepTotal > 0) {
                  "Dialing step $teachStepCurrent of $teachStepTotal..."
                } else {
                  "Dialing USSD with ${OfferSignatureManager.DEFAULT_TEACH_PHONE}..."
                },
                style = MaterialTheme.typography.bodyMedium,
                color = TextPrimary,
                fontWeight = FontWeight.SemiBold
              )
              if (teachDialingCode.isNotBlank()) {
                Text(
                  text = teachDialingCode,
                  style = MaterialTheme.typography.bodySmall,
                  color = PrimaryGreen,
                  fontWeight = FontWeight.Bold
                )
              }
            }
          }

          if (liveTaughtSteps.isNotEmpty()) {
            Surface(
              shape = RoundedCornerShape(12.dp),
              color = DarkSurfaceVariant.copy(alpha = 0.55f),
              border = BorderStroke(1.dp, BorderColor),
              modifier = Modifier.fillMaxWidth()
            ) {
              LazyColumn(
                modifier = Modifier
                  .padding(horizontal = 12.dp, vertical = 10.dp)
                  .heightIn(max = 220.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
              ) {
                item(key = "teach_header", contentType = "header") {
                  Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                      modifier = Modifier.fillMaxWidth(),
                      horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                      Text("Step", style = MaterialTheme.typography.labelMedium, color = TextSecondary, fontWeight = FontWeight.SemiBold)
                      Text("Input", style = MaterialTheme.typography.labelMedium, color = TextSecondary, fontWeight = FontWeight.SemiBold)
                    }
                    HorizontalDivider(color = BorderColor.copy(alpha = 0.7f))
                  }
                }
                itemsIndexed(
                  items = liveTaughtSteps,
                  key = { idx, step -> "${idx}_${step.stepIndex}_${step.inputToken}" },
                  contentType = { _, _ -> "step_row" }
                ) { _, step ->
                  Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                  ) {
                    Text(
                      text = step.stepLabel,
                      style = MaterialTheme.typography.bodySmall,
                      color = TextPrimary,
                      fontWeight = FontWeight.Medium,
                      maxLines = 2,
                      overflow = TextOverflow.Ellipsis,
                      modifier = Modifier
                        .weight(1f)
                        .padding(end = 10.dp)
                    )
                    Text(
                      text = step.inputToken,
                      style = MaterialTheme.typography.bodySmall,
                      color = PrimaryGreen,
                      fontWeight = FontWeight.Bold
                    )
                  }
                }
              }
            }
          }
        }
      },
      confirmButton = {}
    )
  }

  if (showEditDialog) {
    EditSignatureStepsDialog(
      initialSteps = signature.steps,
      onDismiss = { showEditDialog = false },
      onSave = { updatedSteps ->
        onSignatureChange(signature.copy(enabled = true, steps = updatedSteps))
        showEditDialog = false
      }
    )
  }
}

@Composable
private fun BoxCenter(content: @Composable () -> Unit) {
  Row(
    modifier = Modifier.fillMaxWidth(),
    horizontalArrangement = Arrangement.Center
  ) {
    content()
  }
}

@Composable
private fun EditSignatureStepsDialog(
  initialSteps: List<OfferSignatureStep>,
  onDismiss: () -> Unit,
  onSave: (List<OfferSignatureStep>) -> Unit
) {
  val editableSteps = remember {
    mutableStateListOf<OfferSignatureStep>().apply {
      addAll(initialSteps)
    }
  }

  AlertDialog(
    onDismissRequest = onDismiss,
    containerColor = DarkSurface,
    title = {
      Text("Edit Offer Signature", color = TextPrimary, fontWeight = FontWeight.Bold)
    },
    text = {
      LazyColumn(
        modifier = Modifier
          .fillMaxWidth()
          .heightIn(max = 380.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
      ) {
        item(key = "edit_sig_desc", contentType = "header") {
          Text(
            text = "Customize expected USSD step labels and input tokens.",
            style = MaterialTheme.typography.bodySmall,
            color = TextSecondary
          )
        }
        itemsIndexed(
          items = editableSteps,
          key = { idx, step -> "${idx}_${step.stepIndex}" },
          contentType = { _, _ -> "edit_step" }
        ) { index, step ->
          Surface(
            shape = RoundedCornerShape(12.dp),
            color = DarkSurfaceVariant,
            modifier = Modifier.fillMaxWidth()
          ) {
            Column(
              modifier = Modifier.padding(10.dp),
              verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
              Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
              ) {
                Text(
                  text = "Step ${index + 1}",
                  style = MaterialTheme.typography.labelMedium,
                  color = PrimaryGreen,
                  fontWeight = FontWeight.Bold
                )
                IconButton(
                  onClick = { editableSteps.removeAt(index) },
                  modifier = Modifier.minimumInteractiveComponentSize()
                ) {
                  Icon(
                    imageVector = Icons.Default.DeleteOutline,
                    contentDescription = "Remove Step",
                    tint = StatusRed,
                    modifier = Modifier.size(18.dp)
                  )
                }
              }
              Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
              ) {
                OutlinedTextField(
                  value = step.stepLabel,
                  onValueChange = { newLabel ->
                    val isPhone = OfferSignatureManager.isPhonePlaceholderToken(step.inputToken) ||
                      newLabel.equals("Typed input", ignoreCase = true)
                    editableSteps[index] = step.copy(
                      stepIndex = index,
                      stepLabel = newLabel,
                      isPhoneInput = isPhone,
                      expectedKeywords = if (isPhone) emptyList() else OfferSignatureManager.extractKeywordsFromLabel(newLabel)
                    )
                  },
                  label = { Text("Step", color = TextSecondary) },
                  singleLine = true,
                  modifier = Modifier.weight(1.7f),
                  colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = PrimaryGreen,
                    unfocusedBorderColor = BorderColor,
                    focusedTextColor = TextPrimary,
                    unfocusedTextColor = TextPrimary
                  )
                )
                OutlinedTextField(
                  value = step.inputToken,
                  onValueChange = { newInput ->
                    val isPhone = OfferSignatureManager.isPhonePlaceholderToken(newInput)
                    editableSteps[index] = step.copy(
                      stepIndex = index,
                      inputToken = newInput,
                      isPhoneInput = isPhone,
                      expectedKeywords = if (isPhone) emptyList() else OfferSignatureManager.extractKeywordsFromLabel(step.stepLabel)
                    )
                  },
                  label = { Text("Input", color = TextSecondary) },
                  singleLine = true,
                  modifier = Modifier.weight(0.9f),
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
        }

        item(key = "edit_sig_add_step", contentType = "button") {
          OutlinedButton(
            onClick = {
              editableSteps.add(
                OfferSignatureStep(
                  stepIndex = editableSteps.size,
                  stepLabel = "Menu Option",
                  inputToken = "1",
                  isPhoneInput = false,
                  expectedKeywords = listOf("menu", "option")
                )
              )
            },
            shape = RoundedCornerShape(12.dp),
            border = BorderStroke(1.dp, PrimaryGreen),
            modifier = Modifier
              .fillMaxWidth()
              .heightIn(min = 48.dp)
          ) {
            Icon(Icons.Default.Add, contentDescription = null, tint = PrimaryGreen, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.width(6.dp))
            Text("Add Step", color = PrimaryGreen, fontWeight = FontWeight.Bold)
          }
        }
      }
    },
    confirmButton = {
      Button(
        onClick = {
          val normalized = editableSteps.mapIndexed { idx, s ->
            val trimmedLabel = s.stepLabel.trim().ifBlank { "Step ${idx + 1}" }
            val trimmedInput = s.inputToken.trim()
            val isPhone = OfferSignatureManager.isPhonePlaceholderToken(trimmedInput) ||
              trimmedLabel.equals("Typed input", ignoreCase = true)
            s.copy(
              stepIndex = idx,
              stepLabel = trimmedLabel,
              inputToken = trimmedInput,
              isPhoneInput = isPhone,
              expectedKeywords = if (isPhone) emptyList() else OfferSignatureManager.extractKeywordsFromLabel(trimmedLabel)
            )
          }
          onSave(normalized)
        },
        colors = ButtonDefaults.buttonColors(containerColor = PrimaryGreen)
      ) {
        Text("Apply", color = DarkBackground, fontWeight = FontWeight.Bold)
      }
    },
    dismissButton = {
      TextButton(onClick = onDismiss) {
        Text("Cancel", color = TextSecondary)
      }
    }
  )
}
