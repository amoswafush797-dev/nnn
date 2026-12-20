package com.b5g

import android.content.ContextWrapper
import com.b5g.data.B5gRepository
import com.b5g.engine.B5gEngine
import com.b5g.engine.OfferSignatureManager
import com.b5g.model.AutoReplyRule
import com.b5g.model.AutoReplyTrigger
import com.b5g.model.DateFilter
import com.b5g.model.OfferCategory
import com.b5g.model.OfferItem
import com.b5g.model.OfferSignature
import com.b5g.model.OfferSignatureStep
import com.b5g.model.ReceiverTransaction
import com.b5g.model.TransactionFilter
import com.b5g.model.TransactionStatus
import com.b5g.network.HotspotBridgeClient
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class B5gUnitTest {

  @Test
  fun parseWifiQrPayload_extractsSsidPassAndHostIp() {
    val creds = HotspotBridgeClient.parseWifiQrPayload("WIFI:T:WPA;S:B5G-Connect_5G;P:secret123;H:192.168.43.1;;")
    assertNotNull(creds)
    assertEquals("B5G-Connect_5G", creds?.ssid)
    assertEquals("secret123", creds?.password)
    assertEquals("192.168.43.1", creds?.hostIp)
  }

  @Test
  fun substituteUssdPhone_replacesTokens() {
    assertEquals("*180*5*2*0712345678*1#", B5gEngine.substituteUssdPhone("*180*5*2*BH*1#", "0712345678"))
    assertEquals("*544*1*0712345678#", B5gEngine.substituteUssdPhone("*544*1*p#", "0712345678"))
  }

  @Test
  fun classifyUssdResult_handlesSuccessAlreadyAndFailure() {
    assertEquals(B5gEngine.UssdOutcome.SUCCESS, B5gEngine.classifyUssdResult(true, "You have purchased 1GB for 0712345678"))
    assertEquals(B5gEngine.UssdOutcome.ALREADY_RECOMMENDED, B5gEngine.classifyUssdResult(true, "Customer already has an active bundle"))
    assertEquals(B5gEngine.UssdOutcome.FAILED, B5gEngine.classifyUssdResult(true, "Insufficient airtime balance"))
    assertEquals(B5gEngine.UssdOutcome.FAILED, B5gEngine.classifyUssdResult(false, "Timeout"))
  }

  @Test
  fun parseAirtimeBalanceFromUssd_parsesKshValue() {
    assertEquals(185.5, B5gEngine.parseAirtimeBalanceFromUssd("Your airtime balance is Ksh 185.50. Thank you.") ?: 0.0, 0.01)
    assertEquals(185.5, B5gEngine.parseAirtimeBalanceFromUssd("Your airtime balance is Sh 185.50. Bonga Points: 42.") ?: 0.0, 0.01)
    assertEquals(185.5, B5gEngine.parseAirtimeBalanceFromUssd("Balance:\nOkoa Airtime: Ksh 0.00\nMain Airtime: 185.50\nData: 500MB") ?: 0.0, 0.01)
    assertEquals(185.5, B5gEngine.parseAirtimeBalanceFromUssd("Airtime Bal: 185.50 Ksh") ?: 0.0, 0.01)
    assertEquals(185.5, B5gEngine.parseAirtimeBalanceFromUssd("Bal: 185.50/=") ?: 0.0, 0.01)
    assertEquals(1250.75, B5gEngine.parseAirtimeBalanceFromUssd("Bonga Points: 500, Data Bal: 250MB, Airtime Bal: 1,250.75") ?: 0.0, 0.01)
    assertNull(B5gEngine.parseAirtimeBalanceFromUssd("Service unavailable"))
    assertNull(B5gEngine.parseAirtimeBalanceFromUssd("USSD error code -1"))
  }

  @Test
  fun findMatchingAutoReplyRule_respectsActiveAndAmounts() {
    val rules = listOf(
      AutoReplyRule("1", "Inactive", listOf(AutoReplyTrigger.SUCCESSFUL_TRANSACTION), emptyList(), false, "A"),
      AutoReplyRule("2", "TwentyOnly", listOf(AutoReplyTrigger.SUCCESSFUL_TRANSACTION), listOf(20), true, "B"),
      AutoReplyRule("3", "AnySuccess", listOf(AutoReplyTrigger.SUCCESSFUL_TRANSACTION), emptyList(), true, "C")
    )
    assertEquals("2", B5gEngine.findMatchingAutoReplyRule(rules, AutoReplyTrigger.SUCCESSFUL_TRANSACTION, 20.0)?.id)
    assertEquals("3", B5gEngine.findMatchingAutoReplyRule(rules, AutoReplyTrigger.SUCCESSFUL_TRANSACTION, 50.0)?.id)
  }

  @Test
  fun formatAutoReplyMessage_replacesAllPlaceholdersWithTitleCaseName() {
    val msg = B5gRepository.formatAutoReplyMessage(
      template = "Hi <firstName> <surname>, <offerName> (<offerPrice>) ref <mpesaCode> paid <amount>.",
      customerName = "JOYCE BUSULA KIMUMA",
      mpesaCode = "UB28K19X",
      amount = 20.0,
      offerName = "250MBs - 24 Hrs",
      offerPrice = 20.0
    )
    assertEquals("Hi Joyce Kimuma, 250MBs - 24 Hrs (20) ref UB28K19X paid 20.", msg)
  }

  @Test
  fun parseMpesaPayment_extractsUnmaskedSenderAmountAndTxCode() {
    val parsed = B5gRepository.parseMpesaPayment(
      sender = "MPESA",
      body = "UC17X8M2QP Confirmed. You have received Ksh20.00 from JOHN KAMAU 0712345678 on 16/12/26 at 8:15 AM."
    )
    assertNotNull(parsed)
    assertEquals("UC17X8M2QP", parsed?.txCode)
    assertEquals(20.0, parsed?.amount ?: 0.0, 0.01)
    assertEquals("JOHN KAMAU", parsed?.senderName)
    assertEquals("0712345678", parsed?.phone)
    assertEquals(false, parsed?.isMasked)

    // Safaricom commission messages must never parse as incoming M-Pesa payment transactions
    assertNull(
      B5gRepository.parseMpesaPayment(
        sender = "Safaricom",
        body = "Your airtime balance is Ksh 450.00 after receiving Ksh 4.25 commission for selling Bingwa bundle to 0712345678."
      )
    )
    assertNull(
      B5gRepository.parseMpesaPayment(
        sender = "22122",
        body = "Dear Partner, you have received Ksh 2.50 commission for selling bundle to 0712345678."
      )
    )
  }

  @Test
  fun analyticsAndFilters_calculateTotalsAndFilterCorrectly() {
    val now = Calendar.getInstance().apply {
      set(Calendar.HOUR_OF_DAY, 12)
      set(Calendar.MINUTE, 0)
    }.timeInMillis

    val txs = listOf(
      ReceiverTransaction("1", "Alice", "0711111111", "TX1", "250MBs - 24 Hrs", "*180#", 20.0, 1.2, TransactionStatus.SUCCESSFUL, timestampMs = now),
      ReceiverTransaction("2", "Bob", "0722222222", "TX2", "1GB - 1Hr", "*180#", 19.0, 0.0, TransactionStatus.FAILED, timestampMs = now)
    )

    assertEquals(20.0, B5gRepository.calculateAirtimeUsedToday(txs, now), 0.01)
    val filtered = B5gRepository.filterTransactions(txs, TransactionFilter.SUCCESSFUL, DateFilter.TODAY, "Alice", now)
    assertEquals(1, filtered.size)
    assertEquals("1", filtered.first().id)

    val weekly = B5gRepository.calculateWeeklyCommission(txs, now)
    assertTrue(weekly.sumOf { it.amount } >= 1.2)
  }

  @Test
  fun safaricomCommissionSms_promotesAwaitingCommissionToSuccessful() {
    val parsed = B5gRepository.parseSafaricomCommissionSms(
      sender = "Safaricom",
      body = "Congratulations! You have earned Ksh 2.40 commission for selling 250MBs to 0712345678."
    )
    assertNotNull(parsed)
    assertEquals(2.40, parsed?.commissionAmount ?: 0.0, 0.01)
    assertEquals("0712345678", parsed?.customerPhone)

    B5gRepository.addTransaction(
      ReceiverTransaction(
        id = "await_1",
        customerName = "John",
        customerPhone = "0712345678",
        txCode = "TXAWAIT1",
        offerName = "250MBs - 24 Hrs",
        ussdCommand = "*180*5*2*0712345678*1#",
        amount = 20.0,
        status = TransactionStatus.AWAITING_COMMISSION
      )
    )
    val updated = B5gEngine.applySafaricomCommissionSms(parsed!!)
    assertNotNull(updated)
    assertEquals(TransactionStatus.SUCCESSFUL, updated?.status)
    assertEquals(2.40, updated?.commissionEarned ?: 0.0, 0.01)
  }

  @Test
  fun pataTwice_countsRepeatBuyersTodayOnDataOnlyAndExcludesSmsMinutesTunukiwa() {
    val now = Calendar.getInstance().apply {
      set(Calendar.HOUR_OF_DAY, 11)
      set(Calendar.MINUTE, 0)
    }.timeInMillis

    val txs = listOf(
      // Joyce bought 2 Data bundles -> counted as 1 Pata Twice
      ReceiverTransaction("1", "Joyce", "0711111111", "T1", "250MBs", "*180#", 20.0, status = TransactionStatus.SUCCESSFUL, timestampMs = now, offerCategory = OfferCategory.DATA),
      ReceiverTransaction("2", "Joyce", "0711111111", "T2", "1GB", "*180#", 19.0, status = TransactionStatus.AWAITING_COMMISSION, timestampMs = now + 60_000, offerCategory = OfferCategory.DATA),
      // Joyce also bought an SMS bundle -> must NOT appear in PATA_TWICE filter
      ReceiverTransaction("2b", "Joyce", "0711111111", "T2B", "50 SMS", "*180#", 10.0, status = TransactionStatus.SUCCESSFUL, timestampMs = now + 90_000, offerCategory = OfferCategory.SMS),
      // Bob bought 1 Data -> not twice
      ReceiverTransaction("3", "Bob", "0722222222", "T3", "250MBs", "*180#", 20.0, status = TransactionStatus.SUCCESSFUL, timestampMs = now, offerCategory = OfferCategory.DATA),
      // Alice bought 2 SMS -> must NOT count
      ReceiverTransaction("4", "Alice", "0733333333", "T4", "100 SMS", "*180#", 15.0, status = TransactionStatus.SUCCESSFUL, timestampMs = now, offerCategory = OfferCategory.SMS),
      ReceiverTransaction("5", "Alice", "0733333333", "T5", "200 SMS", "*180#", 25.0, status = TransactionStatus.SUCCESSFUL, timestampMs = now + 30_000, offerCategory = OfferCategory.SMS),
      // Carl bought 2 Minutes -> must NOT count
      ReceiverTransaction("6", "Carl", "0744444444", "T6", "40 Mins", "*180#", 20.0, status = TransactionStatus.SUCCESSFUL, timestampMs = now, offerCategory = OfferCategory.MINUTES),
      ReceiverTransaction("7", "Carl", "0744444444", "T7", "60 Mins", "*180#", 30.0, status = TransactionStatus.SUCCESSFUL, timestampMs = now + 30_000, offerCategory = OfferCategory.MINUTES),
      // Dan bought 2 Tunukiwa -> must NOT count
      ReceiverTransaction("8", "Dan", "0755555555", "T8", "Tunukiwa 250MB", "*444#", 20.0, status = TransactionStatus.SUCCESSFUL, timestampMs = now, offerCategory = OfferCategory.TUNUKIWA),
      ReceiverTransaction("9", "Dan", "0755555555", "T9", "Tunukiwa 1GB", "*444#", 50.0, status = TransactionStatus.SUCCESSFUL, timestampMs = now + 30_000, offerCategory = OfferCategory.TUNUKIWA),
      // Eve bought 1 Data + 1 Minutes -> must NOT count
      ReceiverTransaction("10", "Eve", "0766666666", "T10", "250MBs", "*180#", 20.0, status = TransactionStatus.SUCCESSFUL, timestampMs = now, offerCategory = OfferCategory.DATA),
      ReceiverTransaction("11", "Eve", "0766666666", "T11", "40 Mins", "*180#", 20.0, status = TransactionStatus.SUCCESSFUL, timestampMs = now + 30_000, offerCategory = OfferCategory.MINUTES)
    )

    assertEquals(1, B5gRepository.calculatePataTwiceCount(txs, now))
    assertEquals(setOf("0711111111"), B5gRepository.pataTwicePhonesToday(txs, now))
    val pataTwiceList = B5gRepository.filterTransactions(txs, TransactionFilter.PATA_TWICE, DateFilter.TODAY, "", now)
    assertEquals(listOf("1", "2"), pataTwiceList.map { it.id })

    // Legacy transactions without offerCategory rely on mergedOffers or offer name inference
    val legacyTxs = listOf(
      ReceiverTransaction("l1", "UserA", "0777777777", "L1", "250MBs - 24 Hrs", "*180#", 20.0, status = TransactionStatus.SUCCESSFUL, timestampMs = now),
      ReceiverTransaction("l2", "UserA", "0777777777", "L2", "1GB - 1Hr", "*180#", 19.0, status = TransactionStatus.SUCCESSFUL, timestampMs = now + 10_000),
      ReceiverTransaction("l3", "UserB", "0788888888", "L3", "Tunukiwa 250MB", "*444#", 20.0, status = TransactionStatus.SUCCESSFUL, timestampMs = now),
      ReceiverTransaction("l4", "UserB", "0788888888", "L4", "Tunukiwa 1GB", "*444#", 50.0, status = TransactionStatus.SUCCESSFUL, timestampMs = now + 10_000),
      ReceiverTransaction("l5", "UserC", "0799999999", "L5", "350 flex mins", "*444#", 18.0, status = TransactionStatus.SUCCESSFUL, timestampMs = now),
      ReceiverTransaction("l6", "UserC", "0799999999", "L6", "350 flex mins", "*444#", 18.0, status = TransactionStatus.SUCCESSFUL, timestampMs = now + 10_000)
    )
    assertEquals(setOf("0777777777"), B5gRepository.pataTwicePhonesToday(legacyTxs, now))
  }

  @Test
  fun resolveTransactionRowIconType_matchesRequiredStatusIcons() {
    val now = Calendar.getInstance().apply {
      set(Calendar.HOUR_OF_DAY, 11)
      set(Calendar.MINUTE, 30)
    }.timeInMillis
    val todayStart = B5gRepository.startOfDayMs(now)

    val txSuccess = ReceiverTransaction("s1", "Alice", "0711111111", "T1", "250MB", "*180#", 20.0, 1.2, TransactionStatus.SUCCESSFUL, timestampMs = now, offerCategory = OfferCategory.DATA)
    val txPending = ReceiverTransaction("s2", "Bob", "0722222222", "T2", "250MB", "*180#", 20.0, 0.0, TransactionStatus.AWAITING_COMMISSION, timestampMs = now, offerCategory = OfferCategory.DATA)
    val txFailed = ReceiverTransaction("s3", "Carl", "0711111111", "T3", "250MB", "*180#", 20.0, 0.0, TransactionStatus.FAILED, timestampMs = now, offerCategory = OfferCategory.DATA)
    val txUnmatched = ReceiverTransaction("s4", "Dan", "0733***444", "T4", "Unmatched", "", 15.0, 0.0, TransactionStatus.UNMATCHED, timestampMs = now)
    val txPata1 = ReceiverTransaction("s5", "Eve", "0744444444", "T5", "250MB", "*180#", 20.0, 1.2, TransactionStatus.SUCCESSFUL, timestampMs = now, offerCategory = OfferCategory.DATA)
    val txPata2 = ReceiverTransaction("s6", "Eve", "0744444444", "T6", "1GB", "*180#", 19.0, 0.0, TransactionStatus.AWAITING_COMMISSION, timestampMs = now + 60_000, offerCategory = OfferCategory.DATA)
    val txEveSms = ReceiverTransaction("s7", "Eve", "0744444444", "T7", "50 SMS", "*180#", 10.0, 0.5, TransactionStatus.SUCCESSFUL, timestampMs = now + 90_000, offerCategory = OfferCategory.SMS)
    val txEveMins = ReceiverTransaction("s8", "Eve", "0744444444", "T8", "50 Mins", "*180#", 20.0, 0.5, TransactionStatus.SUCCESSFUL, timestampMs = now + 120_000, offerCategory = OfferCategory.MINUTES)
    val txEveTunukiwa = ReceiverTransaction("s9", "Eve", "0744444444", "T9", "Tunukiwa 250MB", "*444#", 20.0, 0.5, TransactionStatus.SUCCESSFUL, timestampMs = now + 150_000, offerCategory = OfferCategory.TUNUKIWA)

    val all = listOf(txSuccess, txPending, txFailed, txUnmatched, txPata1, txPata2, txEveSms, txEveMins, txEveTunukiwa)
    val pataTwicePhones = B5gRepository.pataTwicePhonesToday(all, now)
    assertEquals(setOf("0744444444"), pataTwicePhones)

    assertEquals(
      com.b5g.ui.screens.TransactionRowIconType.VERIFIED_SUCCESS,
      com.b5g.ui.screens.resolveTransactionRowIconType(txSuccess, pataTwicePhones, todayStart)
    )
    assertEquals(
      com.b5g.ui.screens.TransactionRowIconType.GREEN_TICK_PENDING,
      com.b5g.ui.screens.resolveTransactionRowIconType(txPending, pataTwicePhones, todayStart)
    )
    assertEquals(
      com.b5g.ui.screens.TransactionRowIconType.RED_ERROR,
      com.b5g.ui.screens.resolveTransactionRowIconType(txFailed, pataTwicePhones, todayStart)
    )
    assertEquals(
      com.b5g.ui.screens.TransactionRowIconType.GRAY_EXCLAMATION_UNMATCHED,
      com.b5g.ui.screens.resolveTransactionRowIconType(txUnmatched, pataTwicePhones, todayStart)
    )
    assertEquals(
      com.b5g.ui.screens.TransactionRowIconType.GREEN_DOUBLE_TICK_PATA_TWICE,
      com.b5g.ui.screens.resolveTransactionRowIconType(txPata1, pataTwicePhones, todayStart)
    )
    assertEquals(
      com.b5g.ui.screens.TransactionRowIconType.GREEN_DOUBLE_TICK_PATA_TWICE,
      com.b5g.ui.screens.resolveTransactionRowIconType(txPata2, pataTwicePhones, todayStart)
    )
    // Same buyer's SMS, Minutes, and Tunukiwa rows must NOT show the Pata Twice double tick
    assertEquals(
      com.b5g.ui.screens.TransactionRowIconType.VERIFIED_SUCCESS,
      com.b5g.ui.screens.resolveTransactionRowIconType(txEveSms, pataTwicePhones, todayStart)
    )
    assertEquals(
      com.b5g.ui.screens.TransactionRowIconType.VERIFIED_SUCCESS,
      com.b5g.ui.screens.resolveTransactionRowIconType(txEveMins, pataTwicePhones, todayStart)
    )
    assertEquals(
      com.b5g.ui.screens.TransactionRowIconType.VERIFIED_SUCCESS,
      com.b5g.ui.screens.resolveTransactionRowIconType(txEveTunukiwa, pataTwicePhones, todayStart)
    )
  }

  @Test
  fun safaricomFulfillmentConfirmationSms_promotesAndAcceptsSubsequentCommission() {
    val parsedConfirm = B5gRepository.parseSafaricomCommissionSms(
      sender = "Safaricom",
      body = "You have successfully purchased 250MB Bingwa bundle for 0788123456."
    )
    assertNotNull(parsedConfirm)
    assertEquals("0788123456", parsedConfirm?.customerPhone)

    B5gRepository.addTransaction(
      ReceiverTransaction(
        id = "await_confirm_1",
        customerName = "Mary",
        customerPhone = "0788123456",
        txCode = "TXCONF1",
        offerName = "250MBs - 24 Hrs",
        ussdCommand = "*180*5*2*0788123456*1#",
        amount = 20.0,
        status = TransactionStatus.AWAITING_COMMISSION
      )
    )
    val promoted = B5gEngine.applySafaricomCommissionSms(parsedConfirm!!)
    assertEquals(TransactionStatus.SUCCESSFUL, promoted?.status)

    val parsedCommission = B5gRepository.parseSafaricomCommissionSms(
      sender = "Safaricom",
      body = "You have earned commission Ksh 1.80 for 0788123456."
    )
    assertNotNull(parsedCommission)
    val credited = B5gEngine.applySafaricomCommissionSms(parsedCommission!!)
    assertEquals(TransactionStatus.SUCCESSFUL, credited?.status)
    assertEquals(1.80, credited?.commissionEarned ?: 0.0, 0.01)
  }

  @Test
  fun dashboardTopbarGreeting_usesTimeOfDayAndLoggedInUser() {
    assertEquals("Good morning,", com.b5g.ui.screens.greetingForHour(8))
    assertEquals("Good afternoon,", com.b5g.ui.screens.greetingForHour(13))
    assertEquals("Good evening,", com.b5g.ui.screens.greetingForHour(19))

    val user = com.b5g.data.UserDto(
      id = 1,
      fullName = "Amos Wafush",
      phone = "0712345678",
      planName = "Weekly Pro",
      subscriptionExpiresAt = "",
      subscriptionExpiresEpochMs = 0L,
      status = "active"
    )
    assertEquals("Amos Wafush", com.b5g.ui.screens.resolveLoggedInDisplayName(user))
    assertEquals("0712345678", com.b5g.ui.screens.resolveLoggedInDisplayName(user.copy(fullName = "  ")))
    assertEquals("User", com.b5g.ui.screens.resolveLoggedInDisplayName(null))
  }

  @Test
  fun findMatchingAutoReplyRule_supportsAllTransactionsAndPrioritizesCustomSpecificRules() {
    val rules = listOf(
      AutoReplyRule("preset_failed_request", "Preset Failed", listOf(AutoReplyTrigger.FAILED_TRANSACTION), emptyList(), true, "Preset"),
      AutoReplyRule("ar_all", "All Transactions", emptyList(), emptyList(), true, "CatchAll"),
      AutoReplyRule("ar_custom_20", "Custom 20", listOf(AutoReplyTrigger.SUCCESSFUL_TRANSACTION), listOf(20), true, "Custom20"),
      AutoReplyRule("ar_custom_failed", "Custom Failed", listOf(AutoReplyTrigger.FAILED_TRANSACTION), emptyList(), true, "CustomFailed")
    )
    assertEquals("ar_custom_20", B5gEngine.findMatchingAutoReplyRule(rules, AutoReplyTrigger.SUCCESSFUL_TRANSACTION, 20.0)?.id)
    assertEquals("ar_all", B5gEngine.findMatchingAutoReplyRule(rules, AutoReplyTrigger.SUCCESSFUL_TRANSACTION, 50.0)?.id)
    assertEquals("ar_custom_failed", B5gEngine.findMatchingAutoReplyRule(rules, AutoReplyTrigger.FAILED_TRANSACTION, 50.0)?.id)
  }

  @Test
  fun formatCustomerSmsMessage_replacesCustomerPlaceholders() {
    val customer = com.b5g.model.SavedCustomer(
      phone = "0712345678",
      name = "MARY WANJIKU",
      totalOrders = 3,
      lastOffer = "1GB - 1Hr"
    )
    val msg = B5gRepository.formatCustomerSmsMessage(
      template = "Hi <firstName> <surname>, thanks for buying <lastOffer> on <phone>!",
      customer = customer
    )
    assertEquals("Hi Mary Wanjiku, thanks for buying 1GB - 1Hr on 0712345678!", msg)
  }

  @Test
  fun sambazaAndB5gPortalSettings_workAsExpected() {
    assertTrue(B5gRepository.isSambazaResponseSuccessful(true, "You have successfully transferred Ksh 250 to 0790873635").first)
    assertTrue(!B5gRepository.isSambazaResponseSuccessful(true, "Sorry, insufficient airtime balance to complete Sambaza.").first)

    val settings = com.b5g.model.B5gSettings(b5gPortalEnabled = true)
    assertTrue(settings.b5gPortalEnabled)

    val now = Calendar.getInstance().apply {
      set(Calendar.HOUR_OF_DAY, 10)
      set(Calendar.MINUTE, 0)
    }.timeInMillis
    val txs = listOf(
      ReceiverTransaction("p1", "Jane", "0712345678", "TXP1", "250MB", "*180#", 20.0, 0.0, TransactionStatus.SUCCESSFUL, source = "B5G Portal", timestampMs = now)
    )
    val portalFiltered = B5gRepository.filterTransactions(txs, TransactionFilter.SITELINK, DateFilter.TODAY, "", now)
    assertEquals(1, portalFiltered.size)
  }

  @Test
  fun updatesPhpParser_targetsReceiverOnlyAndComparesVersions() {
    val forwarderOnlyJson = """
      {"success":true,"app_type":"forwarder","version_code":2,"version_name":"2.0","download_url":"https://nethub.world/bingwa/forwarder-v2.apk"}
    """.trimIndent()
    assertNull(
      com.b5g.data.AppUpdateChecker.parseUpdateResponse(
        rawJson = forwarderOnlyJson,
        expectedApp = "receiver",
        currentVersionCode = 1,
        currentVersionName = "1.0"
      )
    )

    val multiAppJson = """
      {
        "success": true,
        "updates": [
          {"app_type": "forwarder", "version_code": 3, "version_name": "3.0", "download_url": "/bingwa/fwd.apk"},
          {"app_type": "receiver", "version_code": 2, "version_name": "2.0", "download_url": "downloads/b5g-v2.apk", "release_notes": "Faster USSD & details page"}
        ]
      }
    """.trimIndent()
    val parsedReceiver = com.b5g.data.AppUpdateChecker.parseUpdateResponse(
      rawJson = multiAppJson,
      expectedApp = "receiver",
      currentVersionCode = 1,
      currentVersionName = "1.0"
    )
    assertNotNull(parsedReceiver)
    assertEquals(2, parsedReceiver?.versionCode)
    assertEquals("2.0", parsedReceiver?.versionName)
    assertEquals("https://nethub.world/bingwa/api/downloads/b5g-v2.apk", parsedReceiver?.downloadUrl)

    assertNull(
      com.b5g.data.AppUpdateChecker.parseUpdateResponse(
        rawJson = multiAppJson,
        expectedApp = "receiver",
        currentVersionCode = 2,
        currentVersionName = "2.0"
      )
    )
  }

  @Test
  fun transactionSearch_matchesMpesaRefAndNormalizedPhone() {
    val now = System.currentTimeMillis()
    val txs = listOf(
      ReceiverTransaction("1", "Abdullahi Moga", "0711690686", "ULH7370VEN", "350 flex mins", "*444#", 18.0, 1.0, TransactionStatus.SUCCESSFUL, timestampMs = now),
      ReceiverTransaction("2", "Jane Wanjiku", "0722987654", "UKM9911ABC", "1GB - 1Hr", "*180#", 19.0, 0.0, TransactionStatus.FAILED, timestampMs = now)
    )
    assertEquals(1, B5gRepository.filterTransactions(txs, TransactionFilter.ALL, DateFilter.TODAY, "ulh7370ven", now).size)
    assertEquals(1, B5gRepository.filterTransactions(txs, TransactionFilter.ALL, DateFilter.TODAY, "254711690686", now).size)
    assertEquals(1, B5gRepository.filterTransactions(txs, TransactionFilter.ALL, DateFilter.TODAY, "+254722987654", now).size)
    assertEquals(1, B5gRepository.filterTransactions(txs, TransactionFilter.ALL, DateFilter.TODAY, "0711690686", now).size)
  }

  @Test
  fun customerPurchaseStats_computesCountsSpentMostBoughtAndMpesaFormat() {
    val now = Calendar.getInstance().apply {
      set(Calendar.HOUR_OF_DAY, 14)
      set(Calendar.MINUTE, 0)
    }.timeInMillis
    val twoDaysAgo = now - 2 * 86_400_000L

    val currentTx = ReceiverTransaction(
      id = "t1",
      customerName = "Abdullahi Moga",
      customerPhone = "0711690686",
      txCode = "ULH7370VEN",
      offerName = "350 flex mins",
      ussdCommand = "*444*1#",
      amount = 18.0,
      status = TransactionStatus.SUCCESSFUL,
      rawMessage = "ULH7370VEN Confirmed. on 17/12/26 at 2:34 PM KSH18.00 received from 254711690686 abdullahi. New Business balance is KSH30,711.56. Till.",
      timestampMs = now
    )
    val olderSuccess = currentTx.copy(id = "t2", txCode = "TX2", amount = 20.0, offerName = "350 flex mins", timestampMs = twoDaysAgo)
    val todayFail = currentTx.copy(id = "t3", txCode = "TX3", amount = 19.0, offerName = "1GB", status = TransactionStatus.FAILED, timestampMs = now - 60_000L)

    assertEquals("Till", B5gRepository.detectMpesaFormat(currentTx))

    val todayStats = B5gRepository.computeCustomerPurchaseStats(
      currentTx = currentTx,
      allTransactions = listOf(currentTx, olderSuccess, todayFail),
      filter = B5gRepository.CustomerPurchaseFilter.TODAY,
      nowMs = now
    )
    assertEquals(2, todayStats.totalBoughtAllTime)
    assertEquals(1, todayStats.boughtCount)
    assertEquals(18.0, todayStats.spentTotal, 0.01)
    assertEquals(1, todayStats.failedCount)
    assertEquals("350 flex mins (1x)", todayStats.buysMostLabel)

    val allTimeStats = B5gRepository.computeCustomerPurchaseStats(
      currentTx = currentTx,
      allTransactions = listOf(currentTx, olderSuccess, todayFail),
      filter = B5gRepository.CustomerPurchaseFilter.ALL_TIME,
      nowMs = now
    )
    assertEquals(2, allTimeStats.boughtCount)
    assertEquals(38.0, allTimeStats.spentTotal, 0.01)
    assertEquals("350 flex mins (2x)", allTimeStats.buysMostLabel)
  }

  @Test
  fun resolveExecutionSimSlot_andFontOptions_workCorrectly() {
    assertEquals(1, B5gEngine.resolveExecutionSimSlot("SIM 1"))
    assertEquals(2, B5gEngine.resolveExecutionSimSlot("Safaricom (Slot 2)"))
    assertNull(B5gEngine.resolveExecutionSimSlot("System Default"))
    assertNull(B5gEngine.resolveExecutionSimSlot(""))

    assertEquals("System", com.b5g.model.B5gSettings().appFont)
    assertEquals(6, com.b5g.ui.theme.AppFontOptions.size)
    assertEquals(
      androidx.compose.ui.text.font.FontFamily.Default,
      com.b5g.ui.theme.resolveAppFontFamily("System")
    )
    assertEquals(
      com.b5g.ui.theme.PoppinsFontFamily,
      com.b5g.ui.theme.resolveAppFontFamily("Poppins")
    )
  }

  @Test
  fun offerSignature_teachesStepsWith0722002100AndHandlesHarmfulChangeOrAutoSwitch() = runBlocking {
    val plan = OfferSignatureManager.extractUssdSignaturePlan("*180*5*2*p*2*1#")
    assertEquals("*180*5*2*0722002100*2*1#", plan.fullTeachUssd)
    assertEquals(5, plan.segments.size)
    assertEquals("p", plan.segments[2].displayInput)
    assertTrue(plan.segments[2].isPhoneInput)

    val dummyContext = ContextWrapper(null)
    val previousExecutor = B5gEngine.testUssdExecutor
    try {
      B5gEngine.testUssdExecutor = { code ->
        when (code) {
          "*180#" -> true to "1. Buy Data\n5. Bingwa Sokoni"
          "*180*5#" -> true to "1. My Account\n2. Sell Data Bundles"
          "*180*5*2#" -> true to "Enter customer phone number:"
          "*180*5*2*0722002100#" -> true to "1. Sh10=100MB\n2. Sh20=250MB,24hr"
          "*180*5*2*0722002100*2#" -> true to "1. Airtime\n2. M-Pesa"
          "*180*5*2*0722002100*2*1#" -> true to "You have purchased Sh20=250MB,24hr for 0722002100."
          else -> false to "Unexpected code $code"
        }
      }

      val streamedCounts = mutableListOf<Int>()
      val (taught, _) = OfferSignatureManager.teachOfferSignature(
        context = dummyContext,
        rawUssdCode = "*180*5*2*p*2*1#",
        existingAutoSwitch = false,
        onStepLearned = { _, stepsSoFar ->
          streamedCounts.add(stepsSoFar.size)
        }
      )
      assertNotNull(taught)
      assertEquals(listOf(1, 2, 3, 4, 5), streamedCounts)
      assertEquals(5, taught!!.steps.size)
      assertEquals("Bingwa Sokoni", taught.steps[0].stepLabel)
      assertEquals("5", taught.steps[0].inputToken)
      assertEquals("Sell Data Bundles", taught.steps[1].stepLabel)
      assertEquals("2", taught.steps[1].inputToken)
      assertEquals("Typed input", taught.steps[2].stepLabel)
      assertEquals("p", taught.steps[2].inputToken)
      assertEquals("Sh20=250MB,24hr", taught.steps[3].stepLabel)
      assertEquals("2", taught.steps[3].inputToken)
      assertEquals("Airtime", taught.steps[4].stepLabel)
      assertEquals("1", taught.steps[4].inputToken)

      val decimalParsed = OfferSignatureManager.parseUssdMenuOptions("1. 1.5GB @ Sh100\n2. Sh20=250MB,24hr")
      assertEquals("1.5GB @ Sh100", decimalParsed["1"])
      assertEquals("Sh20=250MB,24hr", decimalParsed["2"])

      val inlineParsed = OfferSignatureManager.parseUssdMenuOptions("1:Airtime 2:M-Pesa")
      assertEquals("Airtime", inlineParsed["1"])
      assertEquals("M-Pesa", inlineParsed["2"])

      // Now simulate Safaricom shifting option 2 -> option 3 on step 4
      B5gEngine.testUssdExecutor = { code ->
        when (code) {
          "*180#" -> true to "1. Buy Data\n5. Bingwa Sokoni"
          "*180*5#" -> true to "1. My Account\n2. Sell Data Bundles"
          "*180*5*2*0711111111#" -> true to "1. Sh10=100MB\n2. Sh50=1GB,24hr\n3. Sh20=250MB,24hr"
          "*180*5*2*0711111111*3#" -> true to "1. Airtime\n2. M-Pesa"
          else -> false to "Unexpected $code"
        }
      }

      val strictOffer = OfferItem(
        id = "sig_test_1",
        name = "250MB 24hr",
        category = OfferCategory.DATA,
        triggerAmount = 20.0,
        ussdCode = "*180*5*2*p*2*1#",
        signature = taught.copy(enabled = true, autoSwitchOnChange = false)
      )
      val strictResult = OfferSignatureManager.verifyOfferBeforeExecution(dummyContext, strictOffer, "0711111111")
      assertTrue(strictResult is OfferSignatureManager.VerificationResult.HarmfulChangeDetected)

      val autoOffer = strictOffer.copy(signature = taught.copy(enabled = true, autoSwitchOnChange = true))
      val autoResult = OfferSignatureManager.verifyOfferBeforeExecution(dummyContext, autoOffer, "0711111111")
      assertTrue(autoResult is OfferSignatureManager.VerificationResult.Verified)
      val verified = autoResult as OfferSignatureManager.VerificationResult.Verified
      assertEquals("*180*5*2*0711111111*3*1#", verified.ussdToExecute)
      assertEquals("*180*5*2*p*3*1#", verified.autoSwitchedOffer?.ussdCode)

      val mismatch = OfferSignatureManager.isFinalResponseHarmfulMismatch(
        strictOffer,
        "You have purchased Sh50=1GB for 0711111111."
      )
      assertNotNull(mismatch)
    } finally {
      B5gEngine.testUssdExecutor = previousExecutor
    }
  }

  @Test
  fun lowAirtimeAlarm_triggersAtConfiguredThresholdAndRespectsToggle() {
    val defaultSettings = com.b5g.model.B5gSettings()
    assertEquals(false, defaultSettings.lowAirtimeAlarmEnabled)
    assertEquals(50.0, defaultSettings.lowAirtimeThreshold, 0.01)

    assertTrue(!com.b5g.engine.B5gAlarmManager.shouldTriggerLowAirtimeAlarm(false, 50.0, 20.0, false))
    assertTrue(!com.b5g.engine.B5gAlarmManager.shouldTriggerLowAirtimeAlarm(true, 50.0, 75.0, false))
    assertTrue(com.b5g.engine.B5gAlarmManager.shouldTriggerLowAirtimeAlarm(true, 50.0, 50.0, false))
    assertTrue(com.b5g.engine.B5gAlarmManager.shouldTriggerLowAirtimeAlarm(true, 50.0, 15.0, false))
    assertTrue(!com.b5g.engine.B5gAlarmManager.shouldTriggerLowAirtimeAlarm(true, 50.0, 15.0, true))

    val enabledSettings = defaultSettings.copy(lowAirtimeAlarmEnabled = true, lowAirtimeThreshold = 100.0)
    com.b5g.engine.B5gAlarmManager.stopAlarm(null)
    com.b5g.engine.B5gAlarmManager.onAirtimeBalanceUpdated(null, 150.0, enabledSettings, fromRealMeasurement = true)
    assertNull(com.b5g.engine.B5gAlarmManager.activeAlarmMessage.value)

    com.b5g.engine.B5gAlarmManager.onAirtimeBalanceUpdated(null, 80.0, enabledSettings, fromRealMeasurement = true)
    assertNotNull(com.b5g.engine.B5gAlarmManager.activeAlarmMessage.value)

    com.b5g.engine.B5gAlarmManager.onAlarmSettingsChanged(null, enabledSettings.copy(lowAirtimeAlarmEnabled = false), 80.0)
    assertNull(com.b5g.engine.B5gAlarmManager.activeAlarmMessage.value)
  }

  @Test
  fun bulkRetryAndDelete_identifiesRetryableFailedTransactionsAndDeletesBulk() {
    val txFailed = ReceiverTransaction("bulk_f1", "Alice", "0711111111", "BF1", "250MB", "*180#", 20.0, status = TransactionStatus.FAILED)
    val txError = ReceiverTransaction("bulk_e1", "Bob", "0722222222", "BE1", "1GB", "*180#", 19.0, status = TransactionStatus.ERROR)
    val txUnmatched = ReceiverTransaction("bulk_u1", "Carl", "0733333333", "BU1", "Unmatched", "", 15.0, status = TransactionStatus.UNMATCHED)
    val txSuccess = ReceiverTransaction("bulk_s1", "Dan", "0744444444", "BS1", "250MB", "*180#", 20.0, status = TransactionStatus.SUCCESSFUL)

    assertTrue(B5gEngine.isRetryableTransaction(txFailed))
    assertTrue(B5gEngine.isRetryableTransaction(txError))
    assertTrue(B5gEngine.isRetryableTransaction(txUnmatched))
    assertTrue(!B5gEngine.isRetryableTransaction(txSuccess))

    B5gRepository.addTransaction(txFailed)
    B5gRepository.addTransaction(txError)
    B5gRepository.addTransaction(txSuccess)

    B5gRepository.deleteTransactions(setOf("bulk_f1", "bulk_e1"))
    val remainingIds = B5gRepository.transactions.value.map { it.id }.toSet()
    assertTrue("bulk_f1" !in remainingIds)
    assertTrue("bulk_e1" !in remainingIds)
    assertTrue("bulk_s1" in remainingIds)
    B5gRepository.deleteTransaction("bulk_s1")
  }

  @Test
  fun hotspotQrAndNonJsonResponse_handleAllFormatsAndHtmlSafely() {
    val wifiWithHost = HotspotBridgeClient.parseWifiQrPayload(
      "WIFI:T:WPA;S:MyHotspot;P:pass\\;123;H:192.168.149.1;PORT:8080;IPS:192.168.149.1,192.168.1.50;;"
    )
    assertNotNull(wifiWithHost)
    assertEquals("MyHotspot", wifiWithHost?.ssid)
    assertEquals("pass;123", wifiWithHost?.password)
    assertEquals("192.168.149.1", wifiWithHost?.hostIp)
    assertEquals(8080, wifiWithHost?.port)
    assertEquals(listOf("192.168.149.1", "192.168.1.50"), wifiWithHost?.candidateIps)

    val b5gUri = HotspotBridgeClient.parseWifiQrPayload(
      "B5G://connect?host=192.168.43.1&port=8080&ips=192.168.43.1,192.168.0.22"
    )
    assertNotNull(b5gUri)
    assertEquals("192.168.43.1", b5gUri?.hostIp)
    assertEquals(8080, b5gUri?.port)
    assertEquals(listOf("192.168.43.1", "192.168.0.22"), b5gUri?.candidateIps)

    val plainIpPort = HotspotBridgeClient.parseWifiQrPayload("http://192.168.1.45:8080")
    assertNotNull(plainIpPort)
    assertEquals("192.168.1.45", plainIpPort?.hostIp)
    assertEquals(8080, plainIpPort?.port)

    assertEquals("192.168.149.1", HotspotBridgeClient.inferSubnetGatewayIp("192.168.149.72"))
    assertNull(HotspotBridgeClient.inferSubnetGatewayIp("192.168.149.1"))

    val htmlReg = HotspotBridgeClient.parseRegisterResponseJson("<html><body>Router Login</body></html>")
    assertTrue(!htmlReg.ok)
    assertTrue(!htmlReg.message.contains("cannot be converted to JSONObject"))
    assertTrue(htmlReg.message.contains("Non-B5G", ignoreCase = true))

    val htmlPoll = HotspotBridgeClient.parsePollResponseJson("<html>Router</html>")
    assertTrue(!htmlPoll.ok)
    assertTrue(!htmlPoll.error.contains("cannot be converted to JSONObject"))
  }

  @Test
  fun parseAdvancedUssdSequences_splitsArrowStarAndMultiStepCommands() {
    val arrowSeq = B5gEngine.parseAdvancedUssdSequences("*180# -> 1 -> 2 -> 0712345678")
    assertEquals(1, arrowSeq.size)
    assertEquals("*180#", arrowSeq.first().rootDialCode)
    assertEquals(listOf("1", "2", "0712345678"), arrowSeq.first().inputs)

    val starSeq = B5gEngine.parseAdvancedUssdSequences("*180*5*2*0712345678*1#")
    assertEquals(1, starSeq.size)
    assertEquals("*180#", starSeq.first().rootDialCode)
    assertEquals(listOf("5", "2", "0712345678", "1"), starSeq.first().inputs)

    val chainedSeq = B5gEngine.parseAdvancedUssdSequences("*180*5*2*0712345678#;*180*1#")
    assertEquals(2, chainedSeq.size)
    assertEquals("*180#", chainedSeq[0].rootDialCode)
    assertEquals(listOf("5", "2", "0712345678"), chainedSeq[0].inputs)
    assertEquals("*180#", chainedSeq[1].rootDialCode)
    assertEquals(listOf("1"), chainedSeq[1].inputs)
  }

  @Test
  fun executeReceiverUssd_advancedVsStandardMode_drivesMultiStepVsSingleShot() = runBlocking {
    val dummyContext = ContextWrapper(null)
    val prevUssd = B5gEngine.testUssdExecutor
    val prevInteractive = B5gEngine.testInteractiveUssdExecutor
    try {
      B5gEngine.testUssdExecutor = null
      var recordedRoot = ""
      var recordedInputs: List<String> = emptyList()
      B5gEngine.testInteractiveUssdExecutor = { rootDial, inputs, _, _ ->
        recordedRoot = rootDial
        recordedInputs = inputs
        true to "Bundle purchased successfully"
      }

      val (advOk, _) = B5gEngine.executeReceiverUssd(
        context = dummyContext,
        ussdCode = "*180*5*2*0712345678*1#",
        isAdvanced = true
      )
      assertTrue(advOk)
      assertEquals("*180#", recordedRoot)
      assertEquals(listOf("5", "2", "0712345678", "1"), recordedInputs)

      val (stdOk, _) = B5gEngine.executeReceiverUssd(
        context = dummyContext,
        ussdCode = "*180# -> 5 -> 2 -> 0712345678 -> 1",
        isAdvanced = false
      )
      assertTrue(stdOk)
      assertEquals("*180*5*2*0712345678*1#", recordedRoot)
      assertTrue(recordedInputs.isEmpty())
    } finally {
      B5gEngine.testUssdExecutor = prevUssd
      B5gEngine.testInteractiveUssdExecutor = prevInteractive
    }
  }

  @Test
  fun safaricomConfirmationSms_parsesAllCarrierFormatsAndPromotesFailedTransactions() {
    // 1. Real Safaricom shortcodes ("180", "144", "22345", "SAFARICOM") and wording ("bought", "mins", "Flex", 9-digit phone)
    val c180 = B5gRepository.parseSafaricomCommissionSms(
      sender = "180",
      body = "You have successfully bought 250MB for 0712345678 valid for 24hrs."
    )
    assertNotNull(c180)
    assertEquals("0712345678", c180?.customerPhone)

    val c9DigitMins = B5gRepository.parseSafaricomCommissionSms(
      sender = "22345",
      body = "Dear customer, you have successfully bought 350mins for 712345678. Valid till midnight."
    )
    assertNotNull(c9DigitMins)
    assertEquals("0712345678", c9DigitMins?.customerPhone)

    val cMultiPhoneFlex = B5gRepository.parseSafaricomCommissionSms(
      sender = "Safaricom",
      body = "Dear 0700999888, you have successfully bought Sh20 Flex for 0788555444."
    )
    assertNotNull(cMultiPhoneFlex)
    assertEquals("0788555444", cMultiPhoneFlex?.customerPhone)
    assertTrue(cMultiPhoneFlex!!.candidatePhones.contains("0788555444"))

    // 2. Outgoing M-Pesa P2P transfer must NOT falsely trigger fulfillment confirmation
    assertNull(
      B5gRepository.parseSafaricomCommissionSms(
        sender = "MPESA",
        body = "UC17X8M2QP Confirmed. Ksh20.00 sent to JOHN KAMAU 0712345678 on 16/12/26 at 8:15 AM. New M-PESA balance is Ksh500.00."
      )
    )

    // 3. Confirmation SMS must not be misclassified as incoming M-Pesa payment
    assertNull(
      B5gRepository.parseMpesaPayment(
        sender = "180",
        body = "Your request has been received. You have successfully bought Ksh20 bundle for 0712345678."
      )
    )

    // 4. Promotes a FAILED USSD-timeout transaction to SUCCESSFUL, while keeping blacklisted FAILED untouched
    val now = System.currentTimeMillis()
    B5gRepository.addTransaction(
      ReceiverTransaction(
        id = "fail_timeout_1",
        customerName = "Grace",
        customerPhone = "0788555444",
        txCode = "TXFAIL1",
        offerName = "Sh20 Flex",
        ussdCommand = "*180#",
        amount = 20.0,
        status = TransactionStatus.FAILED,
        ussdResponse = "USSD popup timeout",
        timestampMs = now - 5_000L
      )
    )
    B5gRepository.addTransaction(
      ReceiverTransaction(
        id = "fail_blacklist_1",
        customerName = "Blocked",
        customerPhone = "0712345678",
        txCode = "TXBLK1",
        offerName = "250MB",
        ussdCommand = "*180#",
        amount = 20.0,
        status = TransactionStatus.FAILED,
        ussdResponse = "Customer blacklisted",
        timestampMs = now - 5_000L
      )
    )

    val promoted = B5gEngine.applySafaricomCommissionSms(cMultiPhoneFlex, smsTimestampMs = now)
    assertNotNull(promoted)
    assertEquals(TransactionStatus.SUCCESSFUL, promoted?.status)

    val untouchedBlacklist = B5gEngine.applySafaricomCommissionSms(c180!!, smsTimestampMs = now)
    assertNull(untouchedBlacklist)

    B5gRepository.deleteTransactions(setOf("fail_timeout_1", "fail_blacklist_1"))
  }

  @Test
  fun parseAirtimeBalanceFromUssd_ignoresNonAirtimeZeroBalancesAndMenus() {
    assertNull(B5gEngine.parseAirtimeBalanceFromUssd("Your Okoa Airtime balance is Ksh 0.00"))
    assertNull(B5gEngine.parseAirtimeBalanceFromUssd("Bonus Airtime: Ksh 0.00"))
    assertNull(B5gEngine.parseAirtimeBalanceFromUssd("Data balance: 0.00 MB"))
    assertNull(B5gEngine.parseAirtimeBalanceFromUssd("Pay with:\n1. Airtime\n2. M-Pesa"))
    assertNull(B5gEngine.parseAirtimeBalanceFromUssd("Pay with:\n1. Airtime\n0. Cancel"))
    assertEquals(
      340.25,
      B5gEngine.parseAirtimeBalanceFromUssd("Main Account: Ksh 340.25. Okoa Airtime: Ksh 0.00") ?: 0.0,
      0.01
    )
  }

  @Test
  fun safaricomConfirmationSms_supportsAll07_7_01_1_andMaskedFormats() {
    val samples = listOf(
      "0712345678" to "0712345678",
      "712345678" to "0712345678",
      "712 345 678" to "0712345678",
      "0112345678" to "0112345678",
      "112345678" to "0112345678",
      "112 345 678" to "0112345678",
      "+254712345678" to "0712345678",
      "254112345678" to "0112345678",
      "0712***678" to "0712***678",
      "712***678" to "712***678",
      "0112***678" to "0112***678",
      "112***678" to "112***678",
      "07******89" to "07******89",
      "7******89" to "7******89",
      "01******89" to "01******89",
      "1******89" to "1******89",
      "07********" to "07********",
      "7********" to "7********",
      "01********" to "01********",
      "1********" to "1********",
      "2547******89" to "2547******89",
      "+2541******89" to "+2541******89"
    )

    for ((rawPhone, expectedToken) in samples) {
      val parsed = B5gRepository.parseSafaricomCommissionSms(
        sender = "Safaricom",
        body = "You have successfully bought 250MB bundle for $rawPhone valid for 24hrs."
      )
      assertNotNull("Expected parse for $rawPhone", parsed)
      assertEquals("Token mismatch for $rawPhone", expectedToken, parsed?.customerPhone)
    }

    // Masked patterns without leading 0 or +254 match full normalized numbers
    assertTrue(B5gEngine.matchMaskedPattern("712***678", "0712345678"))
    assertTrue(B5gEngine.matchMaskedPattern("112***678", "0112345678"))
    assertTrue(B5gEngine.matchMaskedPattern("7******78", "0712345678"))
    assertTrue(B5gEngine.matchMaskedPattern("1******78", "0112345678"))
    assertTrue(B5gEngine.matchMaskedPattern("07******78", "0712345678"))
    assertTrue(B5gEngine.matchMaskedPattern("01******78", "0112345678"))
    assertTrue(!B5gEngine.matchMaskedPattern("7******78", "0112345678"))
    assertTrue(!B5gEngine.matchMaskedPattern("1******78", "0712345678"))

    // Verify 7******78, 1******78, and prefix-only 01******** promote open transactions cleanly
    val now = System.currentTimeMillis()
    B5gRepository.addTransaction(
      ReceiverTransaction("fmt_7mask", "T1", "0712345678", "F1", "250MB", "*180#", 20.0, status = TransactionStatus.AWAITING_COMMISSION, timestampMs = now - 4_000L)
    )
    B5gRepository.addTransaction(
      ReceiverTransaction("fmt_1mask", "T2", "0112345678", "F2", "250MB", "*180#", 20.0, status = TransactionStatus.AWAITING_COMMISSION, timestampMs = now - 3_000L)
    )
    try {
      val parsed7 = B5gRepository.parseSafaricomCommissionSms(
        sender = "180",
        body = "You have successfully bought 250MB bundle for 7******78."
      )!!
      val updated7 = B5gEngine.applySafaricomCommissionSms(parsed7, smsTimestampMs = now)
      assertEquals("fmt_7mask", updated7?.id)
      assertEquals(TransactionStatus.SUCCESSFUL, updated7?.status)

      val parsed1Broad = B5gRepository.parseSafaricomCommissionSms(
        sender = "Safaricom",
        body = "You have successfully bought 250MB bundle for 1********."
      )!!
      val updated1 = B5gEngine.applySafaricomCommissionSms(parsed1Broad, smsTimestampMs = now + 1_000L)
      assertEquals("fmt_1mask", updated1?.id)
      assertEquals(TransactionStatus.SUCCESSFUL, updated1?.status)
    } finally {
      B5gRepository.deleteTransactions(setOf("fmt_7mask", "fmt_1mask"))
    }
  }

  @Test
  fun b5gAnalytics_computesCreditProfitLossCommissionAndBreakdownsAccurately() {
    val now = Calendar.getInstance().apply {
      set(Calendar.HOUR_OF_DAY, 14)
      set(Calendar.MINUTE, 0)
      set(Calendar.SECOND, 0)
      set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    val emptyReport = com.b5g.data.B5gAnalytics.computeReport(
      transactions = emptyList(),
      offers = emptyList(),
      airtimeBalance = 500.0,
      period = com.b5g.data.AnalyticsPeriod.LAST_7_DAYS,
      nowMs = now
    )
    assertEquals(500.0, emptyReport.creditAvailable, 0.01)
    assertEquals(0.0, emptyReport.creditUsed, 0.01)
    assertEquals(0.0, emptyReport.netProfitLoss, 0.01)
    assertEquals(com.b5g.data.ProfitStatus.BREAK_EVEN, emptyReport.profitStatus)
    assertEquals(7, emptyReport.buckets.size)

    val txs = listOf(
      ReceiverTransaction("a1", "Alice", "0711111111", "T1", "250MBs - 24 Hrs", "*180#", 100.0, 6.0, TransactionStatus.SUCCESSFUL, timestampMs = now, offerCategory = OfferCategory.DATA),
      ReceiverTransaction("a2", "Bob", "0722222222", "T2", "50 Mins", "*180#", 50.0, 3.0, TransactionStatus.SUCCESSFUL, timestampMs = now - 86_400_000L, offerCategory = OfferCategory.MINUTES),
      ReceiverTransaction("a3", "Carol", "0733333333", "T3", "50 SMS", "*180#", 20.0, 0.0, TransactionStatus.AWAITING_COMMISSION, timestampMs = now, offerCategory = OfferCategory.SMS),
      ReceiverTransaction("a4", "Dan", "0744444444", "T4", "Tunukiwa 1GB", "*444#", 30.0, 0.0, TransactionStatus.FAILED, timestampMs = now, offerCategory = OfferCategory.TUNUKIWA)
    )

    val report = com.b5g.data.B5gAnalytics.computeReport(
      transactions = txs,
      offers = emptyList(),
      airtimeBalance = 330.0,
      period = com.b5g.data.AnalyticsPeriod.LAST_7_DAYS,
      commissionRatePercent = 6.0,
      airtimeDiscountPercent = 0.0,
      nowMs = now
    )
    assertEquals(4, report.totalTransactions)
    assertEquals(3, report.fulfilledOrders)
    assertEquals(330.0, report.creditAvailable, 0.01)
    assertEquals(170.0, report.creditUsed, 0.01)
    assertEquals(500.0, report.openingCreditPool, 0.01)
    assertEquals(34.0, report.creditUtilizationPercent, 0.01)
    assertEquals(200.0, report.moneyReceivedTotal, 0.01)
    assertEquals(170.0, report.fulfilledMoneyReceived, 0.01)
    assertEquals(30.0, report.unfulfilledMoneyReceived, 0.01)
    assertEquals(9.0, report.commissionEarned, 0.01)
    assertEquals(6.0, report.commissionToday, 0.01)
    assertEquals(1.2, report.estimatedPendingCommission, 0.01)
    assertEquals(9.0, report.netProfitLoss, 0.01)
    assertEquals(com.b5g.data.ProfitStatus.PROFIT, report.profitStatus)
    assertEquals(3, report.categoryBreakdown.size)
    assertEquals("250MBs - 24 Hrs", report.topOffers.first().offerName)

    // With a 5% airtime discount, effective credit cost drops by Ksh 8.50 (170 * 0.05) -> net profit increases to 17.50
    val discounted = com.b5g.data.B5gAnalytics.computeReport(
      transactions = txs,
      offers = emptyList(),
      airtimeBalance = 330.0,
      period = com.b5g.data.AnalyticsPeriod.LAST_7_DAYS,
      commissionRatePercent = 6.0,
      airtimeDiscountPercent = 5.0,
      nowMs = now
    )
    assertEquals(161.5, discounted.effectiveCreditCost, 0.01)
    assertEquals(17.5, discounted.netProfitLoss, 0.01)
  }
}
