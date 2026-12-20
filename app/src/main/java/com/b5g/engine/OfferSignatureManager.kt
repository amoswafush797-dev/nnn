package com.b5g.engine

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import com.b5g.data.B5gRepository
import com.b5g.model.OfferItem
import com.b5g.model.OfferSignature
import com.b5g.model.OfferSignatureStep
import com.b5g.service.B5gUssdAccessibilityBridge
import kotlinx.coroutines.delay
import java.util.Locale

object OfferSignatureManager {
  const val DEFAULT_TEACH_PHONE = "0722002100"

  data class SignatureInputSegment(
    val rawToken: String,
    val displayInput: String,
    val dialValue: String,
    val isPhoneInput: Boolean
  )

  data class UssdSignaturePlan(
    val rootBody: String,
    val segments: List<SignatureInputSegment>,
    val fullTeachUssd: String
  )

  sealed class VerificationResult {
    data class Verified(
      val ussdToExecute: String,
      val autoSwitchedOffer: OfferItem? = null,
      val usedAlternativeCode: Boolean = false,
      val alternativeReason: String = ""
    ) : VerificationResult()

    data class HarmfulChangeDetected(val reason: String) : VerificationResult()
  }

  fun isPhonePlaceholderToken(token: String): Boolean {
    val clean = token.trim()
    if (clean.isBlank()) return false
    return clean.equals("p", ignoreCase = true) ||
      clean.equals("n", ignoreCase = true) ||
      clean.equals("phone", ignoreCase = true) ||
      clean.equals("{{phone}}", ignoreCase = true) ||
      clean.equals("{{bh}}", ignoreCase = true) ||
      clean.equals("<phone>", ignoreCase = true) ||
      clean.equals("BH", ignoreCase = false) ||
      clean == DEFAULT_TEACH_PHONE ||
      Regex("^0[17][0-9]{8}$").matches(clean)
  }

  fun extractUssdSignaturePlan(
    rawUssd: String,
    testPhone: String = DEFAULT_TEACH_PHONE
  ): UssdSignaturePlan {
    val trimmed = rawUssd.trim()
    if (trimmed.isBlank()) {
      return UssdSignaturePlan(rootBody = "", segments = emptyList(), fullTeachUssd = "")
    }

    val multiTokens = trimmed
      .split(Regex("\\s*(?:->|;|\\||>|,|\\n)+\\s*"))
      .map { it.trim() }
      .filter { it.isNotBlank() }

    val rootBody: String
    val rawInputs: List<String>

    if (multiTokens.size > 1 && multiTokens.first().startsWith("*")) {
      rootBody = multiTokens.first().removeSuffix("#").trimEnd('*')
      rawInputs = multiTokens.drop(1).map { it.removeSuffix("#").trim('*') }.filter { it.isNotBlank() }
    } else {
      val single = multiTokens.firstOrNull().orEmpty()
      val stripped = single.removePrefix("*").removeSuffix("#")
      val parts = stripped.split("*").map { it.trim() }.filter { it.isNotBlank() }
      if (parts.isEmpty()) {
        return UssdSignaturePlan(rootBody = single, segments = emptyList(), fullTeachUssd = single)
      }
      rootBody = "*${parts.first()}"
      rawInputs = parts.drop(1)
    }

    val segments = rawInputs.map { token ->
      val isPhone = isPhonePlaceholderToken(token)
      val display = when {
        isPhone && (token.equals("n", ignoreCase = true) || token.equals("p", ignoreCase = true)) -> token.lowercase(Locale.ROOT)
        isPhone -> "n"
        else -> token
      }
      SignatureInputSegment(
        rawToken = token,
        displayInput = display,
        dialValue = if (isPhone) testPhone else token,
        isPhoneInput = isPhone
      )
    }

    val fullDial = if (segments.isEmpty()) {
      if (rootBody.endsWith("#")) rootBody else "$rootBody#"
    } else {
      "$rootBody*${segments.joinToString("*") { it.dialValue }}#"
    }

    return UssdSignaturePlan(
      rootBody = rootBody,
      segments = segments,
      fullTeachUssd = fullDial
    )
  }

  fun parseUssdMenuOptions(response: String): Map<String, String> {
    val result = linkedMapOf<String, String>()
    if (response.isBlank()) return result
    val inlineMarkerRegex = Regex("(?<=^|\\s)([0-9]{1,2})\\s*[.):](?!\\d)\\s*")
    val singleLineRegex = Regex("^\\s*([0-9]{1,2})\\s*[.):\\-\\s]\\s*(.+?)\\s*$")

    for (rawLine in response.lines()) {
      val line = rawLine.trim()
      if (line.isBlank()) continue
      val inlineMatches = inlineMarkerRegex.findAll(line).toList()
      if (inlineMatches.size >= 2) {
        for (i in inlineMatches.indices) {
          val match = inlineMatches[i]
          val key = match.groupValues[1].trim()
          val labelStart = match.range.last + 1
          val labelEnd = if (i + 1 < inlineMatches.size) inlineMatches[i + 1].range.first else line.length
          val label = line.substring(labelStart, labelEnd).trim().trimEnd(',', ';').trim()
          if (key.isNotBlank() && label.isNotBlank() && !result.containsKey(key)) {
            result[key] = label
          }
        }
        continue
      }

      val match = singleLineRegex.find(line) ?: continue
      val key = match.groupValues[1].trim()
      val label = match.groupValues[2].trim()
      if (key.isNotBlank() && label.isNotBlank() && !result.containsKey(key)) {
        result[key] = label
      }
    }
    return result
  }

  fun extractKeywordsFromLabel(label: String): List<String> {
    val stopWords = setOf("the", "and", "for", "with", "via", "buy", "sell", "your", "you", "valid", "hrs", "hr")
    return label
      .lowercase(Locale.ROOT)
      .split(Regex("[^a-z0-9]+"))
      .map { it.trim() }
      .filter { it.length >= 2 && it !in stopWords }
      .distinct()
  }

  fun summarizeUssdLine(response: String): String {
    val lines = response.lines().map { it.trim() }.filter { it.isNotBlank() }
    val first = lines.firstOrNull().orEmpty()
    return if (first.length > 44) first.take(41) + "..." else first
  }

  fun labelsMatch(expectedStep: OfferSignatureStep, actualLabel: String): Boolean {
    val cleanActual = actualLabel.trim()
    if (cleanActual.isBlank()) return false
    if (cleanActual.equals(expectedStep.stepLabel, ignoreCase = true)) return true
    val actualLower = cleanActual.lowercase(Locale.ROOT)
    val expectedKeywords = expectedStep.expectedKeywords.ifEmpty {
      extractKeywordsFromLabel(expectedStep.stepLabel)
    }
    if (expectedKeywords.isEmpty()) {
      return actualLower.contains(expectedStep.stepLabel.lowercase(Locale.ROOT))
    }
    val hits = expectedKeywords.count { kw -> actualLower.contains(kw) }
    return if (expectedKeywords.size == 1) hits == 1 else hits >= (expectedKeywords.size + 1) / 2
  }

  fun rebuildUssdWithInputs(
    rawUssd: String,
    updatedMenuInputs: Map<Int, String>
  ): String {
    val trimmed = rawUssd.trim()
    val hasArrowFormat = trimmed.contains("->")
    val multiTokens = trimmed
      .split(Regex("\\s*(?:->|;|\\||>|,|\\n)+\\s*"))
      .map { it.trim() }
      .filter { it.isNotBlank() }

    if (multiTokens.size > 1 && multiTokens.first().startsWith("*")) {
      val root = multiTokens.first()
      val updatedInputs = multiTokens.drop(1).mapIndexed { idx, token ->
        updatedMenuInputs[idx] ?: token
      }
      val sep = if (hasArrowFormat) " -> " else ";"
      return (listOf(root) + updatedInputs).joinToString(sep)
    }

    val stripped = trimmed.removePrefix("*").removeSuffix("#")
    val parts = stripped.split("*").map { it.trim() }.filter { it.isNotBlank() }
    if (parts.size <= 1) return trimmed
    val root = parts.first()
    val updatedInputs = parts.drop(1).mapIndexed { idx, token ->
      updatedMenuInputs[idx] ?: token
    }
    return "*$root*${updatedInputs.joinToString("*")}#"
  }

  fun evaluateMenuStepChange(
    expectedStep: OfferSignatureStep,
    menuResponse: String
  ): Pair<Boolean, String?> {
    if (expectedStep.isPhoneInput) return true to null
    val options = parseUssdMenuOptions(menuResponse)
    if (options.isEmpty()) {
      // Response is not a numbered menu (e.g. single-shot shortcut or prompt) -> allow
      return true to null
    }
    val currentOption = options[expectedStep.inputToken]
    if (currentOption != null && labelsMatch(expectedStep, currentOption)) {
      return true to null
    }
    // Check if the desired option moved to a different number
    val relocatedEntry = options.entries.firstOrNull { (_, label) ->
      labelsMatch(expectedStep, label)
    }
    return false to relocatedEntry?.key
  }

  fun isFinalResponseHarmfulMismatch(
    offer: OfferItem,
    finalResponse: String
  ): String? {
    val sig = offer.signature ?: return null
    if (!sig.enabled) return null
    val lower = finalResponse.lowercase(Locale.ROOT)
    val explicitHarmIndicators = listOf(
      "menu has changed",
      "invalid option",
      "invalid choice",
      "wrong selection",
      "service not available",
      "wrong product"
    )
    val matchedHarm = explicitHarmIndicators.firstOrNull { lower.contains(it) }
    if (matchedHarm != null) {
      return "Harmful USSD change detected ($matchedHarm): $finalResponse"
    }

    // If Safaricom returned a numbered menu instead of completing the purchase, input structure shifted.
    val trailingMenu = parseUssdMenuOptions(finalResponse)
    if (trailingMenu.size >= 2 && sig.steps.isNotEmpty()) {
      return "Harmful USSD change detected: USSD stopped at an unexpected menu instead of completing offer."
    }

    // If taught step labels or final sample mentioned a specific Sh/KES price, verify the execution response matches it
    val priceSourceText = (listOf(sig.finalResponseSample) + sig.steps.map { it.stepLabel }).joinToString(" ")
    val taughtSamplePrices = Regex("(?:sh|ksh|kes)\\.?\\s*([0-9]+)", RegexOption.IGNORE_CASE)
      .findAll(priceSourceText)
      .mapNotNull { it.groupValues[1].toIntOrNull() }
      .toSet()
    if (taughtSamplePrices.isNotEmpty() && !lower.contains("balance") && !lower.contains("insufficient") && !lower.contains("already")) {
      val mentionedPrices = Regex("(?:sh|ksh|kes)\\.?\\s*([0-9]+)", RegexOption.IGNORE_CASE)
        .findAll(finalResponse)
        .mapNotNull { it.groupValues[1].toIntOrNull() }
        .toList()
      if (mentionedPrices.isNotEmpty() && mentionedPrices.none { it in taughtSamplePrices }) {
        return "Harmful USSD change detected: expected ${taughtSamplePrices.joinToString("/")} KES offer, carrier returned '${summarizeUssdLine(finalResponse)}'."
      }
    }
    return null
  }

  private fun isFatalCapabilityError(response: String): Boolean {
    return response.contains("permission not granted", ignoreCase = true) ||
      response.contains("Requires Android 8.0+", ignoreCase = true) ||
      response.contains("Telephony unavailable", ignoreCase = true)
  }

  suspend fun teachOfferSignature(
    context: Context,
    rawUssdCode: String,
    existingAutoSwitch: Boolean = false,
    existingAlternativeUssdCode: String = "",
    onProgress: (currentStep: Int, totalSteps: Int, dialingCode: String) -> Unit = { _, _, _ -> },
    onStepLearned: (step: OfferSignatureStep, stepsSoFar: List<OfferSignatureStep>) -> Unit = { _, _ -> }
  ): Pair<OfferSignature?, String> {
    val plan = extractUssdSignaturePlan(rawUssdCode, DEFAULT_TEACH_PHONE)
    if (plan.fullTeachUssd.isBlank()) {
      return null to "Enter a valid USSD code before teaching signature"
    }

    if (plan.segments.isEmpty()) {
      return null to "Enter a multi-step USSD code (e.g. *180*5*2*n*2*1#) so teaching can stop before the final step"
    }

    val steps = mutableListOf<OfferSignatureStep>()
    val totalProbes = plan.segments.size
    val rootDial = if (plan.rootBody.endsWith("#")) plan.rootBody else "${plan.rootBody}#"

    val useInteractiveAccessibility = B5gEngine.testUssdExecutor == null

    if (useInteractiveAccessibility) {
      val hasAcc = B5gEngine.testInteractiveUssdExecutor != null ||
        B5gUssdAccessibilityBridge.isAccessibilityEnabled(context)
      if (B5gEngine.testInteractiveUssdExecutor == null &&
        ContextCompat.checkSelfPermission(context, Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED
      ) {
        return null to "Phone Call permission not granted"
      }
      if (!hasAcc) {
        if (B5gEngine.dialRawUssdDirectly(context, rootDial)) {
          return null to "Dialed $rootDial. Enable B5G USSD Reader in Accessibility Settings so signature teaching can read USSD menus automatically."
        }
        return null to "Enable B5G USSD Reader in Accessibility Settings to teach offer signature."
      }
      val inputsToSubmit = plan.segments.dropLast(1).map { it.dialValue }
      onProgress(1, totalProbes, rootDial)
      val (ok, interactiveMsg) = B5gEngine.executeInteractiveUssdViaAccessibility(
        context = context,
        rootDialCode = rootDial,
        inputs = inputsToSubmit,
        dismissAfterLast = true,
        onPopupStep = { stepIdx, popupText ->
          val segment = plan.segments.getOrNull(stepIdx) ?: return@executeInteractiveUssdViaAccessibility
          val learnedStep = if (segment.isPhoneInput) {
            OfferSignatureStep(
              stepIndex = stepIdx,
              stepLabel = "Typed input",
              inputToken = segment.displayInput,
              isPhoneInput = true,
              expectedKeywords = emptyList(),
              rawResponseSnippet = "Customer phone ($DEFAULT_TEACH_PHONE)"
            )
          } else {
            val options = parseUssdMenuOptions(popupText)
            val label = options[segment.dialValue]
              ?: summarizeUssdLine(popupText).ifBlank { "Option ${segment.displayInput}" }
            OfferSignatureStep(
              stepIndex = stepIdx,
              stepLabel = label,
              inputToken = segment.displayInput,
              isPhoneInput = false,
              expectedKeywords = extractKeywordsFromLabel(label),
              rawResponseSnippet = popupText.take(180)
            )
          }
          steps.add(learnedStep)
          onStepLearned(learnedStep, steps.toList())
          val nextSeg = plan.segments.getOrNull(stepIdx + 1)
          if (nextSeg != null) {
            onProgress(stepIdx + 2, totalProbes, "Sending option ${nextSeg.dialValue}")
          }
        }
      )
      if (!ok) {
        return null to interactiveMsg
      }
      val signature = OfferSignature(
        enabled = true,
        autoSwitchOnChange = existingAutoSwitch,
        alternativeUssdCode = existingAlternativeUssdCode.trim(),
        testPhone = DEFAULT_TEACH_PHONE,
        steps = steps,
        finalResponseSample = "",
        taughtAtMs = System.currentTimeMillis()
      )
      return signature to "Taught ${steps.size} step(s) from real USSD ($DEFAULT_TEACH_PHONE)"
    }

    for ((idx, segment) in plan.segments.withIndex()) {
      if (segment.isPhoneInput) {
        onProgress(idx + 1, totalProbes, "Phone placeholder (${segment.displayInput})")
        val phoneStep = OfferSignatureStep(
          stepIndex = idx,
          stepLabel = "Typed input",
          inputToken = segment.displayInput,
          isPhoneInput = true,
          expectedKeywords = emptyList(),
          rawResponseSnippet = "Customer phone ($DEFAULT_TEACH_PHONE)"
        )
        steps.add(phoneStep)
        onStepLearned(phoneStep, steps.toList())
        continue
      }

      val prefixInputs = plan.segments.take(idx).map { it.dialValue }
      val probeCode = if (prefixInputs.isEmpty()) {
        rootDial
      } else {
        "${plan.rootBody}*${prefixInputs.joinToString("*")}#"
      }
      onProgress(idx + 1, totalProbes, probeCode)
      val (ok, resp) = B5gEngine.executeReceiverUssd(context, probeCode)
      if (!ok) {
        if (isFatalCapabilityError(resp)) {
          return null to resp
        }
        return null to "Real USSD step ${idx + 1} failed ($probeCode): $resp"
      }
      val options = parseUssdMenuOptions(resp)
      val label = options[segment.dialValue]
        ?: summarizeUssdLine(resp).ifBlank { "Option ${segment.displayInput}" }
      val keywords = extractKeywordsFromLabel(label)
      val learnedStep = OfferSignatureStep(
        stepIndex = idx,
        stepLabel = label,
        inputToken = segment.displayInput,
        isPhoneInput = false,
        expectedKeywords = keywords,
        rawResponseSnippet = resp.take(180)
      )
      steps.add(learnedStep)
      onStepLearned(learnedStep, steps.toList())
    }

    val signature = OfferSignature(
      enabled = true,
      autoSwitchOnChange = existingAutoSwitch,
      alternativeUssdCode = existingAlternativeUssdCode.trim(),
      testPhone = DEFAULT_TEACH_PHONE,
      steps = steps,
      finalResponseSample = "",
      taughtAtMs = System.currentTimeMillis()
    )
    return signature to "Taught ${steps.size} step(s) from real USSD ($DEFAULT_TEACH_PHONE)"
  }

  suspend fun verifyOfferBeforeExecution(
    context: Context,
    offer: OfferItem,
    customerPhone: String
  ): VerificationResult {
    val sig = offer.signature
    if (sig == null || !sig.enabled || sig.steps.isEmpty()) {
      return VerificationResult.Verified(B5gEngine.substituteUssdPhone(offer.ussdCode, customerPhone))
    }

    val plan = extractUssdSignaturePlan(offer.ussdCode, customerPhone)
    if (plan.segments.isEmpty()) {
      return VerificationResult.Verified(B5gEngine.substituteUssdPhone(offer.ussdCode, customerPhone))
    }

    val remappedInputs = mutableMapOf<Int, String>()
    var currentOffer = offer
    val currentSteps = sig.steps.toMutableList()
    var anySwitched = false

    val altTemplate = sig.alternativeUssdCode.trim()
    var altSwitchResult: VerificationResult.Verified? = null

    if (B5gEngine.testUssdExecutor != null) {
      for (idx in plan.segments.indices) {
        val expectedStep = currentSteps.getOrNull(idx) ?: continue
        if (expectedStep.isPhoneInput) continue
        if (expectedStep.expectedKeywords.isEmpty()) continue

        val prefixDialValues = plan.segments.take(idx).mapIndexed { pIdx, seg ->
          remappedInputs[pIdx] ?: seg.dialValue
        }
        val probeCode = if (prefixDialValues.isEmpty()) {
          if (plan.rootBody.endsWith("#")) plan.rootBody else "${plan.rootBody}#"
        } else {
          "${plan.rootBody}*${prefixDialValues.joinToString("*")}#"
        }

        val (ok, resp) = B5gEngine.executeReceiverUssd(context, probeCode)
        if (!ok) continue

        val (matches, relocatedKey) = evaluateMenuStepChange(expectedStep, resp)
        if (!matches) {
          val actualLabel = parseUssdMenuOptions(resp)[expectedStep.inputToken] ?: summarizeUssdLine(resp)
          if (sig.autoSwitchOnChange && altTemplate.isNotBlank()) {
            return VerificationResult.Verified(
              ussdToExecute = B5gEngine.substituteUssdPhone(altTemplate, customerPhone),
              usedAlternativeCode = true,
              alternativeReason = "Signature changed at step ${idx + 1} (expected '${expectedStep.stepLabel}', got '$actualLabel') — switched to alternative code"
            )
          } else if (sig.autoSwitchOnChange && relocatedKey != null) {
            remappedInputs[idx] = relocatedKey
            currentSteps[idx] = expectedStep.copy(inputToken = relocatedKey)
            anySwitched = true
          } else {
            return VerificationResult.HarmfulChangeDetected(
              "Harmful USSD change at step ${idx + 1}: expected '${expectedStep.stepLabel}', got '$actualLabel'"
            )
          }
        }
      }
    } else if (B5gEngine.testInteractiveUssdExecutor != null) {
      val rootDial = if (plan.rootBody.endsWith("#")) plan.rootBody else "${plan.rootBody}#"
      val inputsToSubmit = plan.segments.dropLast(1).map { it.dialValue }
      var harmfulFailure: VerificationResult.HarmfulChangeDetected? = null
      B5gEngine.executeInteractiveUssdViaAccessibility(
        context = context,
        rootDialCode = rootDial,
        inputs = inputsToSubmit,
        dismissAfterLast = true,
        onPopupStep = { idx, resp ->
          if (harmfulFailure != null || altSwitchResult != null) return@executeInteractiveUssdViaAccessibility
          val expectedStep = currentSteps.getOrNull(idx) ?: return@executeInteractiveUssdViaAccessibility
          if (expectedStep.isPhoneInput || expectedStep.expectedKeywords.isEmpty()) {
            return@executeInteractiveUssdViaAccessibility
          }
          val (matches, relocatedKey) = evaluateMenuStepChange(expectedStep, resp)
          if (!matches) {
            val actualLabel = parseUssdMenuOptions(resp)[expectedStep.inputToken] ?: summarizeUssdLine(resp)
            if (sig.autoSwitchOnChange && altTemplate.isNotBlank()) {
              altSwitchResult = VerificationResult.Verified(
                ussdToExecute = B5gEngine.substituteUssdPhone(altTemplate, customerPhone),
                usedAlternativeCode = true,
                alternativeReason = "Signature changed at step ${idx + 1} (expected '${expectedStep.stepLabel}', got '$actualLabel') — switched to alternative code"
              )
            } else if (sig.autoSwitchOnChange && relocatedKey != null) {
              remappedInputs[idx] = relocatedKey
              currentSteps[idx] = expectedStep.copy(inputToken = relocatedKey)
              anySwitched = true
            } else {
              harmfulFailure = VerificationResult.HarmfulChangeDetected(
                "Harmful USSD change at step ${idx + 1}: expected '${expectedStep.stepLabel}', got '$actualLabel'"
              )
            }
          }
        }
      )
      altSwitchResult?.let { return it }
      harmfulFailure?.let { return it }
    } else {
      val appCtx = context.applicationContext
      if (ContextCompat.checkSelfPermission(appCtx, Manifest.permission.CALL_PHONE) != PackageManager.PERMISSION_GRANTED) {
        return VerificationResult.HarmfulChangeDetected("Phone Call permission not granted")
      }
      if (!B5gUssdAccessibilityBridge.isAccessibilityEnabled(appCtx)) {
        return VerificationResult.HarmfulChangeDetected(
          "Enable B5G USSD Reader in Accessibility Settings to verify offer signature."
        )
      }
      val rootDial = if (plan.rootBody.endsWith("#")) plan.rootBody else "${plan.rootBody}#"
      val session = B5gUssdAccessibilityBridge.beginInteractiveSession()
      try {
        appCtx.startActivity(B5gEngine.createUssdCallIntent(appCtx, rootDial))
        var currentPopup = B5gUssdAccessibilityBridge.awaitNextPopup(
          session = session,
          timeoutMs = 15_000L,
          preferInputField = plan.segments.size > 1
        )
        if (currentPopup != null) {
          for (idx in plan.segments.indices) {
            val expectedStep = currentSteps.getOrNull(idx)
            var nextInput = remappedInputs[idx] ?: plan.segments[idx].dialValue
            if (expectedStep != null && !expectedStep.isPhoneInput && expectedStep.expectedKeywords.isNotEmpty()) {
              val (matches, relocatedKey) = evaluateMenuStepChange(expectedStep, currentPopup!!.text)
              if (!matches) {
                val actualLabel = parseUssdMenuOptions(currentPopup.text)[expectedStep.inputToken]
                  ?: summarizeUssdLine(currentPopup.text)
                if (sig.autoSwitchOnChange && altTemplate.isNotBlank()) {
                  B5gUssdAccessibilityBridge.dismissCurrentPopupWithRetry()
                  return VerificationResult.Verified(
                    ussdToExecute = B5gEngine.substituteUssdPhone(altTemplate, customerPhone),
                    usedAlternativeCode = true,
                    alternativeReason = "Signature changed at step ${idx + 1} (expected '${expectedStep.stepLabel}', got '$actualLabel') — switched to alternative code"
                  )
                } else if (sig.autoSwitchOnChange && relocatedKey != null) {
                  remappedInputs[idx] = relocatedKey
                  currentSteps[idx] = expectedStep.copy(inputToken = relocatedKey)
                  anySwitched = true
                  nextInput = relocatedKey
                } else {
                  B5gUssdAccessibilityBridge.dismissCurrentPopupWithRetry()
                  return VerificationResult.HarmfulChangeDetected(
                    "Harmful USSD change at step ${idx + 1}: expected '${expectedStep.stepLabel}', got '$actualLabel'"
                  )
                }
              }
            }
            if (idx == plan.segments.size - 1) {
              B5gUssdAccessibilityBridge.dismissCurrentPopupWithRetry()
              break
            }
            session.drainPendingEvents()
            val submitStartMs = System.currentTimeMillis()
            val submitted = B5gUssdAccessibilityBridge.submitInputOnCurrentPopup(nextInput)
            if (!submitted) {
              B5gUssdAccessibilityBridge.dismissCurrentPopupWithRetry()
              break
            }
            currentPopup = B5gUssdAccessibilityBridge.awaitNextPopup(
              session = session,
              timeoutMs = 15_000L,
              previousText = currentPopup?.text,
              preferInputField = idx < plan.segments.size - 2,
              minTimestampMs = submitStartMs
            ) ?: run {
              B5gUssdAccessibilityBridge.dismissCurrentPopupWithRetry()
              break
            }
          }
        }
      } finally {
        B5gUssdAccessibilityBridge.endInteractiveSession(session)
        B5gUssdAccessibilityBridge.awaitNoActivePopup()
      }
    }

    val finalUssdTemplate = if (anySwitched) {
      rebuildUssdWithInputs(offer.ussdCode, remappedInputs)
    } else {
      offer.ussdCode
    }
    if (anySwitched) {
      currentOffer = offer.copy(
        ussdCode = finalUssdTemplate,
        signature = sig.copy(steps = currentSteps)
      )
      B5gRepository.addOrUpdateLocalOffer(currentOffer)
    }

    return VerificationResult.Verified(
      ussdToExecute = B5gEngine.substituteUssdPhone(finalUssdTemplate, customerPhone),
      autoSwitchedOffer = if (anySwitched) currentOffer else null
    )
  }
}
