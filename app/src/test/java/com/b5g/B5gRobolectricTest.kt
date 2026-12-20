package com.b5g

import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.b5g.data.B5gRepository
import com.b5g.model.AuthState
import com.b5g.model.OfferCategory
import com.b5g.network.HotspotBridgeClient
import com.b5g.receiver.B5gBootReceiver
import com.example.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class B5gRobolectricTest {

  @Test
  fun appNameResource_isB5G() {
    val ctx = ApplicationProvider.getApplicationContext<Context>()
    assertEquals("B5G", ctx.getString(R.string.app_name))
  }

  @Test
  fun repositoryInit_setsDeviceIdAndPresetAutoReplyRules() {
    val ctx = ApplicationProvider.getApplicationContext<Context>()
    B5gRepository.init(ctx)
    assertTrue(B5gRepository.deviceId.startsWith("b5g-"))
    assertEquals(5, B5gRepository.autoReplyRules.value.size)
  }

  @Test
  fun authSession_persistsAcrossHotspotLoginAndClearsOnLogout() {
    val ctx = ApplicationProvider.getApplicationContext<Context>()
    B5gRepository.init(ctx)
    val sp = ctx.getSharedPreferences("b5g_app_prefs", Context.MODE_PRIVATE)

    B5gRepository.enterViaHotspot()
    assertEquals(AuthState.LOGGED_IN, B5gRepository.authState.value)
    assertTrue(sp.getBoolean("b5g_is_logged_in", false))

    B5gRepository.logout()
    assertEquals(AuthState.LOGGED_OUT, B5gRepository.authState.value)
    assertFalse(sp.getBoolean("b5g_is_logged_in", false))
  }

  @Test
  fun bootReceiver_handlesBootAndKeepAliveSafely() {
    val ctx = ApplicationProvider.getApplicationContext<Context>()
    B5gRepository.init(ctx)
    B5gRepository.enterViaHotspot()

    val receiver = B5gBootReceiver()
    receiver.onReceive(ctx, Intent(Intent.ACTION_BOOT_COMPLETED))
    receiver.onReceive(ctx, Intent(B5gBootReceiver.ACTION_KEEP_ALIVE))
    receiver.onReceive(ctx, Intent(Intent.ACTION_USER_PRESENT))
    assertEquals(AuthState.LOGGED_IN, B5gRepository.authState.value)
  }

  @Test
  fun processIncomingDirectSmsAwait_appliesCommissionSynchronously() {
    val ctx = ApplicationProvider.getApplicationContext<Context>()
    B5gRepository.init(ctx)
    B5gRepository.addTransaction(
      com.b5g.model.ReceiverTransaction(
        id = "await_sync_1",
        customerName = "Grace",
        customerPhone = "0719888777",
        txCode = "TXSYNC1",
        offerName = "250MBs - 24 Hrs",
        ussdCommand = "*180*5*2*0719888777*1#",
        amount = 20.0,
        status = com.b5g.model.TransactionStatus.AWAITING_COMMISSION
      )
    )
    com.b5g.engine.B5gEngine.processIncomingDirectSmsAwait(
      context = ctx,
      sender = "Safaricom",
      body = "Congratulations! You have earned Ksh 3.50 commission for selling 250MBs to 0719888777.",
      timestampMs = System.currentTimeMillis(),
      subscriptionId = -1
    )
    val updated = B5gRepository.transactions.value.firstOrNull { it.id == "await_sync_1" }
    assertEquals(com.b5g.model.TransactionStatus.SUCCESSFUL, updated?.status)
    assertEquals(3.50, updated?.commissionEarned ?: 0.0, 0.01)
  }

  @Test
  fun hotspotPayloadSync_parsesOffersAndFullForwardedMessage() {
    val registerJson = """
      {
        "ok": true,
        "deviceId": "b5g-test-1",
        "routing": "All Offers",
        "offersVersion": 4,
        "offers": [
          {"id": "o1", "name": "250MBs - 24 Hrs", "category": "DATA", "triggerAmount": 20.0, "ussdCode": "*180*5*2*BH*1#"}
        ]
      }
    """.trimIndent()
    val reg = HotspotBridgeClient.parseRegisterResponseJson(registerJson)
    assertTrue(reg.ok)
    assertEquals(4L, reg.offersVersion)
    assertEquals(1, reg.offers.size)
    assertEquals(OfferCategory.DATA, reg.offers.first().category)

    val pollJson = """
      {
        "ok": true,
        "removed": false,
        "offersVersion": 4,
        "offersUpdated": false,
        "commands": [
          {
            "id": "cmd_1",
            "txCode": "UB28K19X",
            "offerName": "250MBs - 24 Hrs",
            "ussdCommand": "*180*5*2*0712345678*1#",
            "customerPhone": "0712345678",
            "amount": 20.0,
            "sender": "JOYCE KIMUMA",
            "timestampMs": 1734000000000,
            "fullMessage": "UB28K19X Confirmed. Ksh20.00 received from JOYCE KIMUMA 0712345678"
          }
        ]
      }
    """.trimIndent()
    val poll = HotspotBridgeClient.parsePollResponseJson(pollJson)
    assertTrue(poll.ok)
    assertEquals(1, poll.commands.size)
    assertEquals("0712345678", poll.commands.first().customerPhone)
    assertTrue(poll.commands.first().fullMessage.contains("0712345678"))
  }

  @Test
  fun maskedUnmatchedTransaction_resolvesViaPleaseCallMeReverseCallTextAndCall() {
    val ctx = ApplicationProvider.getApplicationContext<Context>()
    B5gRepository.init(ctx)
    val now = System.currentTimeMillis()

    B5gRepository.addOrUpdateLocalOffer(
      com.b5g.model.OfferItem(
        id = "offer_20",
        name = "250MBs - 24 Hrs",
        category = OfferCategory.DATA,
        triggerAmount = 20.0,
        ussdCode = "*180*5*2*BH*1#"
      )
    )

    B5gRepository.addTransaction(
      com.b5g.model.ReceiverTransaction(
        id = "rx_masked_pattern",
        customerName = "JANE WANJIKU",
        customerPhone = "0712***678",
        txCode = "RXMASK1",
        offerName = "250MBs - 24 Hrs",
        ussdCommand = "",
        amount = 20.0,
        status = com.b5g.model.TransactionStatus.UNMATCHED,
        rawMessage = "RXMASK1 Confirmed. You have received Ksh20.00 from JANE WANJIKU 0712***678 on 16/12/26 at 10:30 AM.",
        timestampMs = now - 5_000L
      )
    )
    B5gRepository.addTransaction(
      com.b5g.model.ReceiverTransaction(
        id = "rx_masked_unrelated",
        customerName = "ALICE",
        customerPhone = "0799***111",
        txCode = "RXMASK2",
        offerName = "250MBs - 24 Hrs",
        ussdCommand = "",
        amount = 20.0,
        status = com.b5g.model.TransactionStatus.UNMATCHED,
        rawMessage = "RXMASK2 Confirmed. You have received Ksh20.00 from ALICE 0799***111 on 16/12/26 at 10:30 AM.",
        timestampMs = now - 4_000L
      )
    )
    B5gRepository.addTransaction(
      com.b5g.model.ReceiverTransaction(
        id = "rx_masked_no_phone",
        customerName = "PETER KAMAU",
        customerPhone = "",
        txCode = "RXMASK3",
        offerName = "250MBs - 24 Hrs",
        ussdCommand = "",
        amount = 20.0,
        status = com.b5g.model.TransactionStatus.UNMATCHED,
        rawMessage = "RXMASK3 Confirmed. You have received Ksh20.00 from PETER KAMAU on 16/12/26 at 10:31 AM.",
        timestampMs = now - 2_000L
      )
    )

    // 1. Please Call Me SMS matches 0712***678 -> completes message and queues USSD
    com.b5g.engine.B5gEngine.processIncomingDirectSmsAwait(
      context = ctx,
      sender = "PleaseCallMe",
      body = "Please call me. 0712345678",
      timestampMs = now,
      subscriptionId = -1
    )
    val updatedPattern = B5gRepository.transactions.value.first { it.id == "rx_masked_pattern" }
    assertEquals("0712345678", updatedPattern.customerPhone)
    assertTrue(updatedPattern.rawMessage.contains("0712345678"))
    assertEquals("*180*5*2*0712345678*1#", updatedPattern.ussdCommand)
    assertTrue(updatedPattern.status != com.b5g.model.TransactionStatus.UNMATCHED)

    // 2. Unrelated masked pattern remains UNMATCHED
    val untouched = B5gRepository.transactions.value.first { it.id == "rx_masked_unrelated" }
    assertEquals(com.b5g.model.TransactionStatus.UNMATCHED, untouched.status)
    assertEquals("0799***111", untouched.customerPhone)

    // 3. Incoming phone call matches recent unnumbered masked payment -> completes message and queues USSD
    val callResolved = com.b5g.engine.B5gEngine.processIncomingCallAwait(
      context = ctx,
      incomingNumber = "+254733555444",
      timestampMs = now + 1_000L
    )
    assertEquals(1, callResolved)
    val updatedUnnumbered = B5gRepository.transactions.value.first { it.id == "rx_masked_no_phone" }
    assertEquals("0733555444", updatedUnnumbered.customerPhone)
    assertTrue(updatedUnnumbered.rawMessage.contains("PETER KAMAU 0733555444"))
    assertEquals("*180*5*2*0733555444*1#", updatedUnnumbered.ussdCommand)
    assertTrue(updatedUnnumbered.status != com.b5g.model.TransactionStatus.UNMATCHED)
  }

  @Test
  fun editAndDelete_transactionsCustomersOffersAndPresetAutoReplyRules_workAndPersist() {
    val ctx = ApplicationProvider.getApplicationContext<Context>()
    B5gRepository.init(ctx)

    // 1. Transactions: edit and batch delete
    B5gRepository.addTransaction(
      com.b5g.model.ReceiverTransaction(
        id = "tx_edit_1",
        customerName = "Alice",
        customerPhone = "0712000111",
        txCode = "TXE1",
        offerName = "250MBs",
        ussdCommand = "*180*5*2*0712000111*1#",
        amount = 20.0,
        status = com.b5g.model.TransactionStatus.SUCCESSFUL
      )
    )
    B5gRepository.addTransaction(
      com.b5g.model.ReceiverTransaction(
        id = "tx_del_2",
        customerName = "Bob",
        customerPhone = "0712000222",
        txCode = "TXE2",
        offerName = "1GB",
        ussdCommand = "*180*5*2*0712000222*2#",
        amount = 50.0,
        status = com.b5g.model.TransactionStatus.FAILED
      )
    )
    B5gRepository.editTransaction(
      id = "tx_edit_1",
      customerName = "Alice Updated",
      customerPhone = "+254712000999",
      offerName = "500MBs",
      ussdCommand = "*180*5*2*0712000999*3#",
      amount = 35.0
    )
    val editedTx = B5gRepository.transactions.value.first { it.id == "tx_edit_1" }
    assertEquals("Alice Updated", editedTx.customerName)
    assertEquals("0712000999", editedTx.customerPhone)
    assertEquals("500MBs", editedTx.offerName)
    assertEquals(35.0, editedTx.amount, 0.01)

    B5gRepository.deleteTransactions(setOf("tx_del_2"))
    assertFalse(B5gRepository.transactions.value.any { it.id == "tx_del_2" })

    // 2. Customers: record, update, delete
    B5gRepository.recordCustomer("0711222333", "Charlie", "250MBs")
    B5gRepository.updateCustomer("0711222333", "Charlie K", "+254711222444")
    val editedCust = B5gRepository.customers.value.first { it.phone == "0711222444" }
    assertEquals("Charlie K", editedCust.name)
    B5gRepository.deleteCustomer("0711222444")
    assertFalse(B5gRepository.customers.value.any { it.phone == "0711222444" })

    // 3. Offers: synced offer edit & delete survive subsequent updateSyncedOffers
    val hostOffers = listOf(
      com.b5g.model.OfferItem("sync_1", "Host Offer A", OfferCategory.DATA, 20.0, "*180*1*BH#"),
      com.b5g.model.OfferItem("sync_2", "Host Offer B", OfferCategory.MINUTES, 50.0, "*180*2*BH#")
    )
    B5gRepository.updateSyncedOffers(hostOffers, version = 1L)
    B5gRepository.addOrUpdateLocalOffer(
      com.b5g.model.OfferItem("sync_1", "Host Offer A Edited", OfferCategory.DATA, 25.0, "*180*1*BH#")
    )
    B5gRepository.deleteOffer("sync_2")
    B5gRepository.updateSyncedOffers(hostOffers, version = 2L)

    val merged = B5gRepository.mergedOffers.value
    assertEquals("Host Offer A Edited", merged.first { it.id == "sync_1" }.name)
    assertFalse(merged.any { it.id == "sync_2" })

    // 4. AutoReply: preset rules can also be deleted
    B5gRepository.deleteAutoReplyRule("preset_failed_request")
    assertFalse(B5gRepository.autoReplyRules.value.any { it.id == "preset_failed_request" })
  }

  @Test
  fun hotspotPayloadSync_parsesMaskedQueriesFromRegisterAndPoll() {
    val regJson = """
      {
        "ok": true,
        "deviceId": "b5g-rx-1",
        "routing": "All Offers",
        "offersVersion": 2,
        "offers": [],
        "maskedQueries": [
          {"id": "m1", "maskedPhone": "0712***678", "senderName": "LUCY MUTHONI", "txCode": "TX111", "timestampMs": 1734000000000}
        ]
      }
    """.trimIndent()
    val reg = HotspotBridgeClient.parseRegisterResponseJson(regJson)
    assertEquals(1, reg.maskedQueries.size)
    assertEquals("m1", reg.maskedQueries.first().id)
    assertEquals("0712***678", reg.maskedQueries.first().maskedPhone)
    assertEquals("LUCY MUTHONI", reg.maskedQueries.first().senderName)

    val pollJson = """
      {
        "ok": true,
        "offersVersion": 2,
        "offersUpdated": false,
        "commands": [],
        "maskedQueries": [
          {"id": "m2", "maskedPhone": "", "senderName": "JOHN DOE", "txCode": "TX222", "timestampMs": 1734000010000}
        ]
      }
    """.trimIndent()
    val poll = HotspotBridgeClient.parsePollResponseJson(pollJson)
    assertEquals(1, poll.maskedQueries.size)
    assertEquals("m2", poll.maskedQueries.first().id)
    assertEquals("JOHN DOE", poll.maskedQueries.first().senderName)
  }

  @Test
  fun safaricomCommissionParsingAndUpdate_handlesVariantsDeduplicationAndWeeklyTotal() {
    val ctx = ApplicationProvider.getApplicationContext<Context>()
    B5gRepository.init(ctx)
    val now = System.currentTimeMillis()

    // 1. Disambiguates commission vs airtime balance and extracts masked phone
    val parsedMasked = B5gRepository.parseSafaricomCommissionSms(
      sender = "Safaricom",
      body = "Your airtime balance is Ksh 450.00 after receiving Ksh. 4.25 commission for selling Bingwa bundle to 0712***678."
    )
    assertEquals(4.25, parsedMasked?.commissionAmount ?: 0.0, 0.01)
    assertEquals("0712***678", parsedMasked?.customerPhone)

    // 2. Supports /= format
    val parsedSlashEq = B5gRepository.parseSafaricomCommissionSms(
      sender = "22122",
      body = "Bingwa Sokoni: Dear Partner, you have earned 2.50/= commission for +254733111222."
    )
    assertEquals(2.50, parsedSlashEq?.commissionAmount ?: 0.0, 0.01)
    assertEquals("0733111222", parsedSlashEq?.customerPhone)

    // 3. Matches AWAITING_COMMISSION by masked phone, promotes to SUCCESSFUL, deduplicates repeats
    B5gRepository.addTransaction(
      com.b5g.model.ReceiverTransaction(
        id = "comm_masked_await",
        customerName = "Jane",
        customerPhone = "0712345678",
        txCode = "CM1",
        offerName = "250MBs",
        ussdCommand = "*180*5*2*0712345678*1#",
        amount = 20.0,
        status = com.b5g.model.TransactionStatus.AWAITING_COMMISSION,
        timestampMs = now - 5_000L
      )
    )
    com.b5g.engine.B5gEngine.processIncomingDirectSmsAwait(
      context = ctx,
      sender = "Safaricom",
      body = "Your airtime balance is Ksh 450.00 after receiving Ksh. 4.25 commission for selling Bingwa bundle to 0712***678.",
      timestampMs = now,
      subscriptionId = -1
    )
    val promoted = B5gRepository.transactions.value.first { it.id == "comm_masked_await" }
    assertEquals(com.b5g.model.TransactionStatus.SUCCESSFUL, promoted.status)
    assertEquals(4.25, promoted.commissionEarned, 0.01)

    // Duplicate delivery at same timestamp is ignored
    val dupResult = com.b5g.engine.B5gEngine.applySafaricomCommissionSms(
      parsed = parsedMasked!!,
      smsTimestampMs = now,
      allowStandaloneRecord = true
    )
    assertEquals(null, dupResult)

    // 4. Unmatched Safaricom commission SMS must NOT be fetched/saved as a transaction
    val txCountBefore = B5gRepository.transactions.value.size
    val airtimeBefore = B5gRepository.calculateAirtimeUsedToday(B5gRepository.transactions.value, now)
    com.b5g.engine.B5gEngine.processIncomingDirectSmsAwait(
      context = ctx,
      sender = "Safaricom",
      body = "Bingwa Sokoni: Dear Partner, you have earned 2.50/= commission for +254733111222.",
      timestampMs = now + 2_000L,
      subscriptionId = -1
    )
    assertEquals(txCountBefore, B5gRepository.transactions.value.size)
    assertFalse(B5gRepository.transactions.value.any { it.offerName == "Safaricom Commission" })
    val airtimeAfter = B5gRepository.calculateAirtimeUsedToday(B5gRepository.transactions.value, now + 2_000L)
    assertEquals(airtimeBefore, airtimeAfter, 0.01)

    val weeklyTotal = B5gRepository.calculateWeeklyCommission(B5gRepository.transactions.value, now + 2_000L).sumOf { it.amount }
    assertTrue(weeklyTotal >= 4.25)
  }

  @Test
  fun turboUssdSubstitutionAndMultiStepParsing_collapsesMenuAndChainsCommands() {
    assertEquals(
      "*180*5*2*0712345678*1#",
      com.b5g.engine.B5gEngine.substituteUssdPhone("*180*5*2*BH*1#", "0712345678")
    )
    assertEquals(
      "*180*5*2*0712345678*1#",
      com.b5g.engine.B5gEngine.substituteUssdPhone("*180*5*2*p*1#", "0712345678")
    )
    assertEquals(
      "*180# -> 5 -> 2 -> 0712345678 -> 1",
      com.b5g.engine.B5gEngine.substituteUssdPhone("*180# -> 5 -> 2 -> {{phone}} -> 1", "0712345678")
    )

    // Single USSD unchanged
    assertEquals(
      listOf("*180*5*2*0712345678*1#"),
      com.b5g.engine.B5gEngine.parseUssdExecutionSteps("*180*5*2*0712345678*1#")
    )

    // Multi-step menu sequence collapses into single instant direct USSD
    val menuCollapsed = com.b5g.engine.B5gEngine.parseUssdExecutionSteps(
      com.b5g.engine.B5gEngine.substituteUssdPhone("*180# -> 5 -> 2 -> p -> 1", "0712345678")
    )
    assertEquals(listOf("*180*5*2*0712345678*1#"), menuCollapsed)

    val semicolonCollapsed = com.b5g.engine.B5gEngine.parseUssdExecutionSteps("*544#;1;0712345678;1")
    assertEquals(listOf("*544*1*0712345678*1#"), semicolonCollapsed)

    // Distinct full USSD steps stay ordered for zero-delay sequential execution
    val multiCodes = com.b5g.engine.B5gEngine.parseUssdExecutionSteps("*180*5*2*0712345678#;*180*1#")
    assertEquals(listOf("*180*5*2*0712345678#", "*180*1#"), multiCodes)
  }

  @Test
  fun directSmsAndQueuedMultiMessage_matchesExactAmountAndWaitsPendingUntilFirstUssdFinishes() =
    kotlinx.coroutines.runBlocking {
      val ctx = ApplicationProvider.getApplicationContext<Context>()
      B5gRepository.init(ctx)
      activatePaidSubscriptionForTest()

      // Clear any previous offers/settings interference
      B5gRepository.addOrUpdateLocalOffer(
        com.b5g.model.OfferItem("o_20", "250MBs - 24 Hrs", OfferCategory.DATA, 20.0, "*180*5*2*BH*1#")
      )
      B5gRepository.addOrUpdateLocalOffer(
        com.b5g.model.OfferItem("o_50", "50 Mins", OfferCategory.MINUTES, 50.0, "*180*5*3*p*2#")
      )
      B5gRepository.addOrUpdateLocalOffer(
        com.b5g.model.OfferItem("o_500", "Big Bundle", OfferCategory.DATA, 500.0, "*180*9*BH#")
      )

      // Verify received amount wins over balance amount in message text
      val parsedReceivedFirst = B5gRepository.parseMpesaPayment(
        sender = "MPESA",
        body = "Your M-PESA balance is Ksh500.00. UB88Q11 Confirmed. You have received Ksh50.00 from MARY NJERI 0722111222."
      )
      assertEquals(50.0, parsedReceivedFirst?.amount ?: 0.0, 0.01)

      val firstStarted = kotlinx.coroutines.CompletableDeferred<Unit>()
      val releaseFirst = kotlinx.coroutines.CompletableDeferred<Unit>()
      val executedCodes = java.util.Collections.synchronizedList(mutableListOf<String>())

      com.b5g.engine.B5gEngine.testUssdExecutor = { code ->
        executedCodes.add(code)
        if (code == "*180*5*2*0711111111*1#") {
          firstStarted.complete(Unit)
          releaseFirst.await()
        }
        true to "Bundle activated"
      }

      try {
        // 1. Direct SMS #1 (Ksh 20 -> o_20) starts immediately and holds USSD #1 open
        com.b5g.engine.B5gEngine.processIncomingDirectSmsAwait(
          context = ctx,
          sender = "MPESA",
          body = "TXQ11111 Confirmed. You have received Ksh20.00 from ALICE 0711111111 on 17/12/26.",
          timestampMs = System.currentTimeMillis(),
          subscriptionId = -1
        )
        firstStarted.await()

        // 2. While USSD #1 is STILL executing, Direct SMS #2 (Ksh 50) arrives -> must wait in PENDING!
        com.b5g.engine.B5gEngine.processIncomingDirectSmsAwait(
          context = ctx,
          sender = "MPESA",
          body = "Balance Ksh500.00. TXQ22222 Confirmed. You have received Ksh50.00 from BOB 0722222222 on 17/12/26.",
          timestampMs = System.currentTimeMillis(),
          subscriptionId = -1
        )

        // Small yield to confirm USSD #2 does NOT preempt active USSD #1
        kotlinx.coroutines.delay(150)
        assertEquals(listOf("*180*5*2*0711111111*1#"), executedCodes.toList())
        val tx2WhileWaiting = B5gRepository.transactions.value.first { it.txCode == "TXQ22222" }
        assertEquals(com.b5g.model.TransactionStatus.PENDING, tx2WhileWaiting.status)
        assertEquals("50 Mins", tx2WhileWaiting.offerName)
        assertTrue(tx2WhileWaiting.ussdResponse.contains("waiting", ignoreCase = true))

        // 3. Finish USSD #1 -> USSD #2 must immediately execute next
        releaseFirst.complete(Unit)
        val deadline = System.currentTimeMillis() + 5_000L
        while (executedCodes.size < 2 && System.currentTimeMillis() < deadline) {
          kotlinx.coroutines.delay(25)
        }
        assertEquals(
          listOf("*180*5*2*0711111111*1#", "*180*5*3*0722222222*2#"),
          executedCodes.toList()
        )
        while (System.currentTimeMillis() < deadline) {
          val tx1 = B5gRepository.transactions.value.first { it.txCode == "TXQ11111" }
          val tx2 = B5gRepository.transactions.value.first { it.txCode == "TXQ22222" }
          if (tx1.status != com.b5g.model.TransactionStatus.PENDING &&
            tx2.status != com.b5g.model.TransactionStatus.PENDING
          ) {
            break
          }
          kotlinx.coroutines.delay(25)
        }
        val tx1Done = B5gRepository.transactions.value.first { it.txCode == "TXQ11111" }
        val tx2Done = B5gRepository.transactions.value.first { it.txCode == "TXQ22222" }
        assertEquals(com.b5g.model.TransactionStatus.AWAITING_COMMISSION, tx1Done.status)
        assertEquals(com.b5g.model.TransactionStatus.AWAITING_COMMISSION, tx2Done.status)
      } finally {
        com.b5g.engine.B5gEngine.testUssdExecutor = null
      }
    }

  @Test
  fun receivingApp_dialsUssdWhenScreenLockedAndHandlesServiceLifecycle() = kotlinx.coroutines.runBlocking {
    val ctx = ApplicationProvider.getApplicationContext<Context>()
    clearTestSubscription(ctx)
    activatePaidSubscriptionForTest()
    B5gRepository.enterViaHotspot()
    B5gRepository.addOrUpdateLocalOffer(
      com.b5g.model.OfferItem(
        id = "locked_offer_20",
        name = "250MB Locked Test",
        category = OfferCategory.DATA,
        triggerAmount = 20.0,
        ussdCode = "*180*5*2*BH*1#"
      )
    )

    val pm = ctx.getSystemService(Context.POWER_SERVICE) as android.os.PowerManager
    org.robolectric.Shadows.shadowOf(pm).setIsInteractive(false)

    val controller = org.robolectric.Robolectric.buildService(com.b5g.service.B5gReceiverService::class.java)
      .create()
      .startCommand(0, 1)

    val dialedWhenLocked = mutableListOf<String>()
    com.b5g.engine.B5gEngine.testUssdExecutor = { code ->
      dialedWhenLocked.add(code)
      true to "You have purchased 250MB."
    }
    try {
      com.b5g.engine.B5gEngine.processIncomingDirectSmsAwait(
        context = ctx,
        sender = "MPESA",
        body = "ULOCK9999 Confirmed. You have received Ksh20.00 from LOCKED USER 0712888999 on 17/12/26 at 06:55 AM.",
        timestampMs = System.currentTimeMillis(),
        subscriptionId = -1
      )
      val deadline = System.currentTimeMillis() + 5_000L
      while (dialedWhenLocked.isEmpty() && System.currentTimeMillis() < deadline) {
        kotlinx.coroutines.delay(25)
      }
      assertEquals(listOf("*180*5*2*0712888999*1#"), dialedWhenLocked)
      while (System.currentTimeMillis() < deadline) {
        val tx = B5gRepository.transactions.value.firstOrNull { it.txCode == "ULOCK9999" }
        if (tx != null && tx.status != com.b5g.model.TransactionStatus.PENDING) break
        kotlinx.coroutines.delay(25)
      }
      val doneTx = B5gRepository.transactions.value.first { it.txCode == "ULOCK9999" }
      assertEquals(com.b5g.model.TransactionStatus.AWAITING_COMMISSION, doneTx.status)
    } finally {
      com.b5g.engine.B5gEngine.testUssdExecutor = null
      org.robolectric.Shadows.shadowOf(pm).setIsInteractive(true)
      controller.destroy()
    }
  }

  @Test
  fun receivingApp_ignoresPreInstallSmsAndNeverCreatesCommissionTransactionsFromInbox() {
    val ctx = ApplicationProvider.getApplicationContext<Context>()
    B5gRepository.init(ctx)
    val installTs = B5gRepository.installTimestampMs
    assertTrue(installTs > 0L)

    // Grant READ_SMS in Robolectric and seed SMS inbox with:
    // 1) Old pre-install M-PESA payment (must NOT be fetched)
    // 2) Old pre-install Safaricom commission (must NOT be fetched)
    // 3) Post-install Safaricom commission with no matching transaction (must NOT create transaction)
    val app = ctx.applicationContext as android.app.Application
    org.robolectric.Shadows.shadowOf(app).grantPermissions(android.Manifest.permission.READ_SMS)
    val resolver = ctx.contentResolver
    resolver.insert(
      android.provider.Telephony.Sms.Inbox.CONTENT_URI,
      android.content.ContentValues().apply {
        put(android.provider.Telephony.Sms.ADDRESS, "MPESA")
        put(android.provider.Telephony.Sms.BODY, "UOLD111111 Confirmed. You have received Ksh20.00 from OLD USER 0712000111 on 01/12/26 at 8:00 AM.")
        put(android.provider.Telephony.Sms.DATE, installTs - 60_000L)
      }
    )
    resolver.insert(
      android.provider.Telephony.Sms.Inbox.CONTENT_URI,
      android.content.ContentValues().apply {
        put(android.provider.Telephony.Sms.ADDRESS, "Safaricom")
        put(android.provider.Telephony.Sms.BODY, "Congratulations! You have earned Ksh 3.00 commission for selling 250MBs to 0712000111.")
        put(android.provider.Telephony.Sms.DATE, installTs - 30_000L)
      }
    )
    resolver.insert(
      android.provider.Telephony.Sms.Inbox.CONTENT_URI,
      android.content.ContentValues().apply {
        put(android.provider.Telephony.Sms.ADDRESS, "Safaricom")
        put(android.provider.Telephony.Sms.BODY, "Your airtime balance is Ksh 300.00 after receiving Ksh 2.40 commission for selling Bingwa bundle to 0799888777.")
        put(android.provider.Telephony.Sms.DATE, System.currentTimeMillis() + 5_000L)
      }
    )

    val countBefore = B5gRepository.transactions.value.size
    com.b5g.engine.B5gEngine.scanIncomingPaymentInbox(ctx)
    com.b5g.engine.B5gEngine.scanSafaricomCommissionInbox(ctx)

    // Pre-install direct SMS call must also be ignored
    com.b5g.engine.B5gEngine.processIncomingDirectSmsAwait(
      context = ctx,
      sender = "MPESA",
      body = "UOLD222222 Confirmed. You have received Ksh20.00 from OLD TWO 0712000222 on 01/12/26 at 8:05 AM.",
      timestampMs = installTs - 10_000L,
      subscriptionId = -1
    )

    val after = B5gRepository.transactions.value
    assertEquals(countBefore, after.size)
    assertFalse(after.any { it.txCode == "UOLD111111" || it.txCode == "UOLD222222" })
    assertFalse(after.any { it.offerName == "Safaricom Commission" || it.customerPhone == "0799888777" })
  }

  @Test
  fun receivingApp_refreshAirtimeBalance_updatesHomeStateFlowAcrossCarrierFormats() =
    kotlinx.coroutines.runBlocking {
      val ctx = ApplicationProvider.getApplicationContext<Context>()
      B5gRepository.init(ctx)
      B5gRepository.updateAirtimeBalance(0.0)
      assertEquals(0.0, B5gRepository.airtimeBalance.value, 0.01)

      val previousExec = com.b5g.engine.B5gEngine.testUssdExecutor
      try {
        com.b5g.engine.B5gEngine.testUssdExecutor = { code ->
          assertEquals("*144#", code)
          true to "Your Balance:\nOkoa Airtime: Ksh 0.00\nAirtime: 245.50 Sh\nData: 500MB"
        }
        val (ok, resp) = com.b5g.engine.B5gEngine.refreshAirtimeBalance(ctx)
        assertTrue(ok)
        assertTrue(resp.contains("245.50"))
        assertEquals(245.50, B5gRepository.airtimeBalance.value, 0.01)

        // Carrier SMS from 144 also updates balance
        com.b5g.engine.B5gEngine.processIncomingDirectSmsAwait(
          context = ctx,
          sender = "144",
          body = "Dear Customer, your balance is 312.75/=. Bonga points: 90.",
          timestampMs = System.currentTimeMillis() + 1_000L,
          subscriptionId = -1
        )
        assertEquals(312.75, B5gRepository.airtimeBalance.value, 0.01)
      } finally {
        com.b5g.engine.B5gEngine.testUssdExecutor = previousExec
      }
    }

  @Test
  fun receivingApp_ussdPopupAccessibility_updatesAirtimeBalanceAndRejectsNonAirtimePopups() {
    val ctx = ApplicationProvider.getApplicationContext<Context>()
    B5gRepository.init(ctx)
    B5gRepository.updateAirtimeBalance(0.0)

    // Non-airtime (M-PESA) balance popup should be ignored
    val ignoredMpesa = com.b5g.engine.B5gEngine.onUssdPopupTextObserved(
      context = ctx,
      popupText = "Your M-PESA balance is Ksh 5,400.00 on 17/12/26."
    )
    assertFalse(ignoredMpesa)
    assertEquals(0.0, B5gRepository.airtimeBalance.value, 0.01)

    // Carrier error popup should be ignored even when forceBalanceCheck is true
    val ignoredErr = com.b5g.engine.B5gEngine.onUssdPopupTextObserved(
      context = ctx,
      popupText = "Connection problem or invalid MMI code.",
      forceBalanceCheck = true
    )
    assertFalse(ignoredErr)

    // Valid carrier airtime popup updates Home airtime balance immediately
    val captured = com.b5g.engine.B5gEngine.onUssdPopupTextObserved(
      context = ctx,
      popupText = "Your airtime balance is Sh 195.40.\nData balance: 420MB."
    )
    assertTrue(captured)
    assertEquals(195.40, B5gRepository.airtimeBalance.value, 0.01)

    // Follow-up Okoa/Bonus/Data/Bundle USSD popups or 144 SMS must NOT reset saved balance to 0.0
    assertFalse(
      com.b5g.engine.B5gEngine.onUssdPopupTextObserved(
        context = ctx,
        popupText = "Your Okoa Airtime balance is Ksh 0.00"
      )
    )
    assertFalse(
      com.b5g.engine.B5gEngine.onUssdPopupTextObserved(
        context = ctx,
        popupText = "You have successfully bought 250MB using Airtime. New bonus balance: Ksh 0.00"
      )
    )
    com.b5g.engine.B5gEngine.processIncomingDirectSmsAwait(
      context = ctx,
      sender = "144",
      body = "Dear customer, your Okoa Jahazi debt is Ksh 0.00. Bonga points: 0.",
      timestampMs = System.currentTimeMillis() + 2_000L,
      subscriptionId = -1
    )
    assertEquals(195.40, B5gRepository.airtimeBalance.value, 0.01)

    // Successful purchases continue deducting from the saved airtime balance
    B5gRepository.deductAirtimeOnSuccess(20.0)
    assertEquals(175.40, B5gRepository.airtimeBalance.value, 0.01)
    B5gRepository.deductAirtimeOnSuccess(19.0)
    assertEquals(156.40, B5gRepository.airtimeBalance.value, 0.01)
  }

  @Test
  fun receivingApp_accessibilityUssd_teachesSignatureAndExecutesWithoutPurchasingDuringTeach() =
    kotlinx.coroutines.runBlocking {
      val ctx = ApplicationProvider.getApplicationContext<Context>()
      B5gRepository.init(ctx)
      val prevUssd = com.b5g.engine.B5gEngine.testUssdExecutor
      val prevInteractive = com.b5g.engine.B5gEngine.testInteractiveUssdExecutor
      val prevOverride = com.b5g.service.B5gUssdAccessibilityBridge.testAccessibilityEnabledOverride
      try {
        com.b5g.engine.B5gEngine.testUssdExecutor = null
        com.b5g.service.B5gUssdAccessibilityBridge.testAccessibilityEnabledOverride = true

        var capturedRoot = ""
        var capturedInputs: List<String> = emptyList()
        var capturedDismissAfterLast = false

        val menus = listOf(
          "1. Tunukiwa\n5. Bingwa Sokoni",
          "1. Buy Bundles\n2. Sell Data Bundles",
          "Enter customer phone number:",
          "1. Sh10=100MB\n2. Sh20=250MB,24hr",
          "Pay with:\n1. Airtime\n2. M-PESA"
        )

        com.b5g.engine.B5gEngine.testInteractiveUssdExecutor = { rootDial, inputs, dismissAfterLast, onPopupStep ->
          capturedRoot = rootDial
          capturedInputs = inputs
          capturedDismissAfterLast = dismissAfterLast
          menus.forEachIndexed { idx, text ->
            onPopupStep?.invoke(idx, text)
          }
          true to menus.last()
        }

        val (signature, msg) = com.b5g.engine.OfferSignatureManager.teachOfferSignature(
          context = ctx,
          rawUssdCode = "*180*5*2*n*2*1#",
          existingAutoSwitch = true
        )
        assertTrue(msg, signature != null)
        assertEquals("*180#", capturedRoot)
        // Must submit only the first 4 inputs (stopping before final payment selection '1') and dismiss cleanly
        assertEquals(listOf("5", "2", "0722002100", "2"), capturedInputs)
        assertTrue(capturedDismissAfterLast)
        assertEquals(5, signature!!.steps.size)
        assertEquals("Bingwa Sokoni", signature.steps[0].stepLabel)
        assertEquals("Sell Data Bundles", signature.steps[1].stepLabel)
        assertEquals("Typed input", signature.steps[2].stepLabel)
        assertTrue(signature.steps[2].isPhoneInput)
        assertEquals("Sh20=250MB,24hr", signature.steps[3].stepLabel)
        assertEquals("Airtime", signature.steps[4].stepLabel)

        // Direct execution also uses Accessibility dialer when enabled
        var execRoot = ""
        com.b5g.engine.B5gEngine.testInteractiveUssdExecutor = { rootDial, inputs, dismissAfterLast, _ ->
          execRoot = rootDial
          assertTrue(inputs.isEmpty())
          assertTrue(dismissAfterLast)
          true to "You have successfully bought 250MB for 0722002100."
        }
        val (execOk, execResp) = com.b5g.engine.B5gEngine.executeReceiverUssd(ctx, "*180*5*2*0722002100*2*1#")
        assertTrue(execOk)
        assertEquals("*180*5*2*0722002100*2*1#", execRoot)
        assertTrue(execResp.contains("successfully", ignoreCase = true))
      } finally {
        com.b5g.engine.B5gEngine.testUssdExecutor = prevUssd
        com.b5g.engine.B5gEngine.testInteractiveUssdExecutor = prevInteractive
        com.b5g.service.B5gUssdAccessibilityBridge.testAccessibilityEnabledOverride = prevOverride
      }
    }

  @Test
  fun receivingApp_toggleOfferEnabled_persistsEnableAndDisableCheckboxes() {
    val ctx = ApplicationProvider.getApplicationContext<Context>()
    B5gRepository.init(ctx)
    val testOfferId = "offer_checkbox_test_20"
    B5gRepository.toggleOfferEnabled(testOfferId, false)
    assertFalse(B5gRepository.isOfferEnabled(testOfferId))
    B5gRepository.toggleOfferEnabled(testOfferId, true)
    assertTrue(B5gRepository.isOfferEnabled(testOfferId))
  }

  @Test
  fun receivingApp_advancedOffer_executesMultiStepInteractiveUssdOnIncomingSms() =
    kotlinx.coroutines.runBlocking {
      val ctx = ApplicationProvider.getApplicationContext<Context>()
      B5gRepository.init(ctx)
      activatePaidSubscriptionForTest()
      B5gRepository.addOrUpdateLocalOffer(
        com.b5g.model.OfferItem(
          id = "adv_offer_25",
          name = "Advanced 250MB",
          category = OfferCategory.DATA,
          triggerAmount = 25.0,
          ussdCode = "*180# -> 5 -> 2 -> p -> 1",
          isAdvanced = true
        )
      )

      val prevUssd = com.b5g.engine.B5gEngine.testUssdExecutor
      val prevInteractive = com.b5g.engine.B5gEngine.testInteractiveUssdExecutor
      val prevOverride = com.b5g.service.B5gUssdAccessibilityBridge.testAccessibilityEnabledOverride
      try {
        com.b5g.engine.B5gEngine.testUssdExecutor = null
        com.b5g.service.B5gUssdAccessibilityBridge.testAccessibilityEnabledOverride = true

        val doneSignal = kotlinx.coroutines.CompletableDeferred<Pair<String, List<String>>>()
        com.b5g.engine.B5gEngine.testInteractiveUssdExecutor = { rootDial, inputs, _, _ ->
          if (!doneSignal.isCompleted) {
            doneSignal.complete(rootDial to inputs)
          }
          true to "You have purchased 250MB for 0712345678."
        }

        com.b5g.engine.B5gEngine.processIncomingDirectSmsAwait(
          context = ctx,
          sender = "MPESA",
          body = "UADV25252 Confirmed. You have received Ksh25.00 from ADV USER 0789112233 on 17/12/26 at 08:00 AM.",
          timestampMs = System.currentTimeMillis(),
          subscriptionId = -1
        )

        val (dialedRoot, dialedInputs) = kotlinx.coroutines.withTimeout(5_000L) { doneSignal.await() }
        assertEquals("*180#", dialedRoot)
        assertEquals(listOf("5", "2", "0789112233", "1"), dialedInputs)

        val deadline = System.currentTimeMillis() + 5_000L
        while (System.currentTimeMillis() < deadline) {
          val tx = B5gRepository.transactions.value.firstOrNull { it.txCode == "UADV25252" }
          if (tx != null && tx.status != com.b5g.model.TransactionStatus.PENDING) break
          kotlinx.coroutines.delay(25)
        }
        val finalTx = B5gRepository.transactions.value.first { it.txCode == "UADV25252" }
        assertEquals(com.b5g.model.TransactionStatus.AWAITING_COMMISSION, finalTx.status)
      } finally {
        B5gRepository.transactions.value.firstOrNull { it.txCode == "UADV25252" }?.let {
          B5gRepository.deleteTransaction(it.id)
        }
        B5gRepository.deleteOffer("adv_offer_25")
        com.b5g.engine.B5gEngine.testUssdExecutor = prevUssd
        com.b5g.engine.B5gEngine.testInteractiveUssdExecutor = prevInteractive
        com.b5g.service.B5gUssdAccessibilityBridge.testAccessibilityEnabledOverride = prevOverride
      }
    }

  @Test
  fun receivingApp_accessibilityBridge_drainsStaleEventsAndSettlesPreferInputField() =
    kotlinx.coroutines.runBlocking {
      val session = com.b5g.service.B5gUssdAccessibilityBridge.beginInteractiveSession()
      try {
        val now = System.currentTimeMillis()
        session.events.trySend(
          com.b5g.service.B5gUssdAccessibilityBridge.PopupSnapshot(
            text = "Pre-submit old menu",
            hasInputField = true,
            packageName = "com.android.phone",
            timestampMs = now - 500L
          )
        )
        session.drainPendingEvents()

        val submitStart = now
        session.events.trySend(
          com.b5g.service.B5gUssdAccessibilityBridge.PopupSnapshot(
            text = "Stale timestamp snapshot",
            hasInputField = true,
            packageName = "com.android.phone",
            timestampMs = submitStart - 10L
          )
        )
        session.events.trySend(
          com.b5g.service.B5gUssdAccessibilityBridge.PopupSnapshot(
            text = "Step 2 transitional frame",
            hasInputField = false,
            packageName = "com.android.phone",
            timestampMs = submitStart + 20L
          )
        )
        session.events.trySend(
          com.b5g.service.B5gUssdAccessibilityBridge.PopupSnapshot(
            text = "1. Buy Data\n2. Sell Data Bundles",
            hasInputField = true,
            packageName = "com.android.phone",
            timestampMs = submitStart + 60L
          )
        )

        val resolved = com.b5g.service.B5gUssdAccessibilityBridge.awaitNextPopup(
          session = session,
          timeoutMs = 3_000L,
          previousText = "1. Tunukiwa\n5. Bingwa Sokoni",
          preferInputField = true,
          minTimestampMs = submitStart
        )
        assertTrue(resolved != null)
        assertTrue(resolved!!.hasInputField)
        assertEquals("1. Buy Data\n2. Sell Data Bundles", resolved.text)
      } finally {
        com.b5g.service.B5gUssdAccessibilityBridge.endInteractiveSession(session)
      }
    }

  @Test
  fun receivingApp_executeReceiverUssd_requiresAccessibilityAndNeverUsesTelephonyFallback() =
    kotlinx.coroutines.runBlocking {
      val ctx = ApplicationProvider.getApplicationContext<Context>()
      B5gRepository.init(ctx)
      val prevUssd = com.b5g.engine.B5gEngine.testUssdExecutor
      val prevInteractive = com.b5g.engine.B5gEngine.testInteractiveUssdExecutor
      val prevOverride = com.b5g.service.B5gUssdAccessibilityBridge.testAccessibilityEnabledOverride
      try {
        com.b5g.engine.B5gEngine.testUssdExecutor = null
        com.b5g.engine.B5gEngine.testInteractiveUssdExecutor = null
        com.b5g.service.B5gUssdAccessibilityBridge.testAccessibilityEnabledOverride = false

        val (ok, msg) = com.b5g.engine.B5gEngine.executeReceiverUssd(ctx, "*180*1#", isAdvanced = true)
        assertFalse(ok)
        assertTrue("Expected Accessibility prompt, got: $msg", msg.contains("Enable B5G USSD Reader", ignoreCase = true))
      } finally {
        com.b5g.engine.B5gEngine.testUssdExecutor = prevUssd
        com.b5g.engine.B5gEngine.testInteractiveUssdExecutor = prevInteractive
        com.b5g.service.B5gUssdAccessibilityBridge.testAccessibilityEnabledOverride = prevOverride
      }
    }

  @Test
  fun receivingApp_accessibilityBridge_respondsWithoutDelayWhenPopupHasInputOrNoActiveDialog() =
    kotlinx.coroutines.runBlocking {
      val session = com.b5g.service.B5gUssdAccessibilityBridge.beginInteractiveSession()
      try {
        val now = System.currentTimeMillis()
        session.events.trySend(
          com.b5g.service.B5gUssdAccessibilityBridge.PopupSnapshot(
            text = "1. Tunukiwa\n5. Bingwa Sokoni",
            hasInputField = true,
            packageName = "com.android.phone",
            timestampMs = now
          )
        )
        val t0 = System.currentTimeMillis()
        val snap = com.b5g.service.B5gUssdAccessibilityBridge.awaitNextPopup(
          session = session,
          timeoutMs = 2_000L,
          preferInputField = true,
          minTimestampMs = now
        )
        val elapsedImmediate = System.currentTimeMillis() - t0
        assertTrue(snap != null)
        assertTrue("Expected immediate return, took ${elapsedImmediate}ms", elapsedImmediate < 100L)

        // When no popup is closing/active, awaitNoActivePopup must return immediately (0ms)
        val t1 = System.currentTimeMillis()
        com.b5g.service.B5gUssdAccessibilityBridge.awaitNoActivePopup()
        val elapsedClose = System.currentTimeMillis() - t1
        assertTrue("Expected zero-wait on awaitNoActivePopup, took ${elapsedClose}ms", elapsedClose < 50L)
      } finally {
        com.b5g.service.B5gUssdAccessibilityBridge.endInteractiveSession(session)
      }
    }

  @Test
  fun receivingApp_inboxScanFetchesSafaricomPurchaseConfirmationsAndUpdatesTransactions() {
    val ctx = ApplicationProvider.getApplicationContext<Context>()
    B5gRepository.init(ctx)
    val app = ctx.applicationContext as android.app.Application
    org.robolectric.Shadows.shadowOf(app).grantPermissions(android.Manifest.permission.READ_SMS)

    val rows = mutableListOf<android.content.ContentValues>()
    val fakeSmsProvider = object : android.content.ContentProvider() {
      override fun onCreate() = true
      override fun getType(uri: android.net.Uri) = "vnd.android.cursor.dir/sms"
      override fun insert(uri: android.net.Uri, values: android.content.ContentValues?): android.net.Uri? {
        if (values != null) {
          val copy = android.content.ContentValues(values)
          if (!copy.containsKey(android.provider.Telephony.Sms._ID)) {
            copy.put(android.provider.Telephony.Sms._ID, (rows.size + 1).toLong())
          }
          rows.add(copy)
          return android.net.Uri.withAppendedPath(uri, rows.size.toString())
        }
        return null
      }
      override fun query(
        uri: android.net.Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
      ): android.database.Cursor {
        val cols = projection ?: arrayOf(
          android.provider.Telephony.Sms._ID,
          android.provider.Telephony.Sms.ADDRESS,
          android.provider.Telephony.Sms.BODY,
          android.provider.Telephony.Sms.DATE
        )
        val minDate = if (selection?.contains(">=") == true && !selectionArgs.isNullOrEmpty()) {
          selectionArgs[0].toLongOrNull() ?: 0L
        } else 0L
        val cursor = android.database.MatrixCursor(cols)
        rows.filter { (it.getAsLong(android.provider.Telephony.Sms.DATE) ?: 0L) >= minDate }.forEach { row ->
          val values = cols.map { col ->
            when (col) {
              android.provider.Telephony.Sms._ID -> row.getAsLong(col) ?: 0L
              android.provider.Telephony.Sms.DATE -> row.getAsLong(col) ?: 0L
              else -> row.getAsString(col)
            }
          }.toTypedArray()
          cursor.addRow(values)
        }
        return cursor
      }
      override fun update(uri: android.net.Uri, values: android.content.ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
      override fun delete(uri: android.net.Uri, selection: String?, selectionArgs: Array<out String>?) = 0
    }
    org.robolectric.shadows.ShadowContentResolver.registerProviderInternal("sms", fakeSmsProvider)

    val now = System.currentTimeMillis()
    B5gRepository.addTransaction(
      com.b5g.model.ReceiverTransaction(
        id = "inbox_conf_await",
        customerName = "Alice",
        customerPhone = "0712345001",
        txCode = "TXINB1",
        offerName = "250MB",
        ussdCommand = "*180#",
        amount = 20.0,
        status = com.b5g.model.TransactionStatus.AWAITING_COMMISSION,
        timestampMs = now
      )
    )
    B5gRepository.addTransaction(
      com.b5g.model.ReceiverTransaction(
        id = "inbox_conf_failed",
        customerName = "Brian",
        customerPhone = "0788222333",
        txCode = "TXINB2",
        offerName = "350mins",
        ussdCommand = "*180#",
        amount = 18.0,
        status = com.b5g.model.TransactionStatus.FAILED,
        ussdResponse = "USSD popup timeout",
        timestampMs = now
      )
    )

    try {
      val resolver = ctx.contentResolver
      resolver.insert(
        android.provider.Telephony.Sms.Inbox.CONTENT_URI,
        android.content.ContentValues().apply {
          put(android.provider.Telephony.Sms.ADDRESS, "180")
          put(
            android.provider.Telephony.Sms.BODY,
            "You have successfully bought 250MB for 0712345001 valid for 24hrs."
          )
          put(android.provider.Telephony.Sms.DATE, now + 2_000L)
        }
      )
      resolver.insert(
        android.provider.Telephony.Sms.Inbox.CONTENT_URI,
        android.content.ContentValues().apply {
          put(android.provider.Telephony.Sms.ADDRESS, "SAFARICOM")
          put(
            android.provider.Telephony.Sms.BODY,
            "Dear 0700111222, you have successfully bought 350mins for 788222333."
          )
          put(android.provider.Telephony.Sms.DATE, now + 3_000L)
        }
      )

      val summary = com.b5g.engine.B5gEngine.scanSafaricomCommissionInbox(ctx)
      assertFalse(summary.permissionMissing)
      assertEquals(2, summary.scannedMessages)
      assertEquals(2, summary.updatedTransactions)

      val t1 = B5gRepository.transactions.value.first { it.id == "inbox_conf_await" }
      val t2 = B5gRepository.transactions.value.first { it.id == "inbox_conf_failed" }
      assertEquals(com.b5g.model.TransactionStatus.SUCCESSFUL, t1.status)
      assertEquals(com.b5g.model.TransactionStatus.SUCCESSFUL, t2.status)
    } finally {
      B5gRepository.deleteTransactions(setOf("inbox_conf_await", "inbox_conf_failed"))
    }
  }

  @Test
  fun receivingApp_fastInboxScanHandles07_7_01_1_maskedFormatsAndSkipsUnrelatedSms() {
    val ctx = ApplicationProvider.getApplicationContext<Context>()
    B5gRepository.init(ctx)
    val app = ctx.applicationContext as android.app.Application
    org.robolectric.Shadows.shadowOf(app).grantPermissions(android.Manifest.permission.READ_SMS)

    val rows = mutableListOf<android.content.ContentValues>()
    val fakeSmsProvider = object : android.content.ContentProvider() {
      override fun onCreate() = true
      override fun getType(uri: android.net.Uri) = "vnd.android.cursor.dir/sms"
      override fun insert(uri: android.net.Uri, values: android.content.ContentValues?): android.net.Uri? {
        if (values != null) {
          val copy = android.content.ContentValues(values)
          if (!copy.containsKey(android.provider.Telephony.Sms._ID)) {
            copy.put(android.provider.Telephony.Sms._ID, (rows.size + 100).toLong())
          }
          rows.add(copy)
          return android.net.Uri.withAppendedPath(uri, copy.getAsLong(android.provider.Telephony.Sms._ID).toString())
        }
        return null
      }
      override fun query(
        uri: android.net.Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
      ): android.database.Cursor {
        val cols = projection ?: arrayOf(
          android.provider.Telephony.Sms._ID,
          android.provider.Telephony.Sms.ADDRESS,
          android.provider.Telephony.Sms.BODY,
          android.provider.Telephony.Sms.DATE
        )
        val minDate = if (selection?.contains(">=") == true && !selectionArgs.isNullOrEmpty()) {
          selectionArgs[0].toLongOrNull() ?: 0L
        } else 0L
        val orderedRows = rows
          .filter { (it.getAsLong(android.provider.Telephony.Sms.DATE) ?: 0L) >= minDate }
          .sortedByDescending { it.getAsLong(android.provider.Telephony.Sms.DATE) ?: 0L }
        val cursor = android.database.MatrixCursor(cols)
        orderedRows.forEach { row ->
          val values = cols.map { col ->
            when (col) {
              android.provider.Telephony.Sms._ID -> row.getAsLong(col) ?: 0L
              android.provider.Telephony.Sms.DATE -> row.getAsLong(col) ?: 0L
              else -> row.getAsString(col)
            }
          }.toTypedArray()
          cursor.addRow(values)
        }
        return cursor
      }
      override fun update(uri: android.net.Uri, values: android.content.ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
      override fun delete(uri: android.net.Uri, selection: String?, selectionArgs: Array<out String>?) = 0
    }
    org.robolectric.shadows.ShadowContentResolver.registerProviderInternal("sms", fakeSmsProvider)

    val now = System.currentTimeMillis()
    B5gRepository.addTransaction(
      com.b5g.model.ReceiverTransaction(
        id = "fmt_01_await",
        customerName = "Carol",
        customerPhone = "0112345689",
        txCode = "TXF1",
        offerName = "250MB",
        ussdCommand = "*180#",
        amount = 20.0,
        status = com.b5g.model.TransactionStatus.AWAITING_COMMISSION,
        timestampMs = now - 5_000L
      )
    )
    B5gRepository.addTransaction(
      com.b5g.model.ReceiverTransaction(
        id = "fmt_1_await",
        customerName = "Dave",
        customerPhone = "0114998877",
        txCode = "TXF2",
        offerName = "1GB",
        ussdCommand = "*180#",
        amount = 50.0,
        status = com.b5g.model.TransactionStatus.AWAITING_COMMISSION,
        timestampMs = now - 4_000L
      )
    )
    B5gRepository.addTransaction(
      com.b5g.model.ReceiverTransaction(
        id = "fmt_7mask_await",
        customerName = "Eve",
        customerPhone = "0712345699",
        txCode = "TXF3",
        offerName = "250MB",
        ussdCommand = "*180#",
        amount = 20.0,
        status = com.b5g.model.TransactionStatus.AWAITING_COMMISSION,
        timestampMs = now - 3_000L
      )
    )

    try {
      val resolver = ctx.contentResolver
      // Seed unrelated chat SMS + 3 Safaricom confirmation SMS in 112..., 01******89, 7******99 formats
      resolver.insert(
        android.provider.Telephony.Sms.Inbox.CONTENT_URI,
        android.content.ContentValues().apply {
          put(android.provider.Telephony.Sms.ADDRESS, "0799000111")
          put(android.provider.Telephony.Sms.BODY, "Hey, see you later at 5pm!")
          put(android.provider.Telephony.Sms.DATE, now + 1_000L)
        }
      )
      resolver.insert(
        android.provider.Telephony.Sms.Inbox.CONTENT_URI,
        android.content.ContentValues().apply {
          put(android.provider.Telephony.Sms.ADDRESS, "180")
          put(android.provider.Telephony.Sms.BODY, "You have successfully bought 250MB for 01******89.")
          put(android.provider.Telephony.Sms.DATE, now + 2_000L)
        }
      )
      resolver.insert(
        android.provider.Telephony.Sms.Inbox.CONTENT_URI,
        android.content.ContentValues().apply {
          put(android.provider.Telephony.Sms.ADDRESS, "Safaricom")
          put(android.provider.Telephony.Sms.BODY, "You have successfully bought 1GB bundle for 114998877.")
          put(android.provider.Telephony.Sms.DATE, now + 3_000L)
        }
      )
      resolver.insert(
        android.provider.Telephony.Sms.Inbox.CONTENT_URI,
        android.content.ContentValues().apply {
          put(android.provider.Telephony.Sms.ADDRESS, "Safaricom")
          put(android.provider.Telephony.Sms.BODY, "You have earned Ksh 1.80 commission for selling Bingwa bundle to 7******99.")
          put(android.provider.Telephony.Sms.DATE, now + 4_000L)
        }
      )

      val firstScan = com.b5g.engine.B5gEngine.scanSafaricomCommissionInbox(ctx)
      assertEquals(4, firstScan.scannedMessages)
      assertEquals(3, firstScan.updatedTransactions)
      assertEquals(1.80, firstScan.totalCommissionAdded, 0.01)

      assertEquals(com.b5g.model.TransactionStatus.SUCCESSFUL, B5gRepository.transactions.value.first { it.id == "fmt_01_await" }.status)
      assertEquals(com.b5g.model.TransactionStatus.SUCCESSFUL, B5gRepository.transactions.value.first { it.id == "fmt_1_await" }.status)
      val t3 = B5gRepository.transactions.value.first { it.id == "fmt_7mask_await" }
      assertEquals(com.b5g.model.TransactionStatus.SUCCESSFUL, t3.status)
      assertEquals(1.80, t3.commissionEarned, 0.01)

      // Repeat scan immediately skips cached non-commission and already-claimed SMS
      val secondScan = com.b5g.engine.B5gEngine.scanSafaricomCommissionInbox(ctx)
      assertEquals(0, secondScan.scannedMessages)
      assertEquals(0, secondScan.updatedTransactions)
    } finally {
      B5gRepository.deleteTransactions(setOf("fmt_01_await", "fmt_1_await", "fmt_7mask_await"))
    }
  }

  @Test
  fun bidirectionalOfferSync_reconcilesCreateEditDeletePreservesSignaturesAndPropagatesHostChanges() {
    val ctx = ApplicationProvider.getApplicationContext<Context>()
    B5gRepository.init(ctx)

    // 1. Payload serialization & response parsing
    val createdOffer = com.b5g.model.OfferItem(
      id = "rx_new_1",
      name = "1GB Night",
      category = OfferCategory.DATA,
      triggerAmount = 55.0,
      ussdCode = "*180*5*9*BH#",
      isAdvanced = true,
      limitActiveHours = true,
      startTime = "10:00 PM",
      endTime = "06:00 AM",
      signature = com.b5g.model.OfferSignature(enabled = true, autoSwitchOnChange = true)
    )
    val payload = HotspotBridgeClient.buildOfferSyncPayloadJson(
      deviceId = "rx-1",
      upserts = listOf(createdOffer),
      deletes = listOf("old_1")
    ).toString()
    assertTrue(payload.contains("\"rx_new_1\""))
    assertTrue(payload.contains("\"old_1\""))

    val parsedResp = HotspotBridgeClient.parseOfferSyncResponseJson(
      """
      {
        "ok": true,
        "offersVersion": 10,
        "appliedUpserts": ["rx_new_1"],
        "appliedDeletes": ["old_1"],
        "offers": [
          {"id": "rx_new_1", "name": "1GB Night", "category": "DATA", "triggerAmount": 55.0, "ussdCode": "*180*5*9*BH#", "isAdvanced": true, "limitActiveHours": true, "startTime": "10:00 PM", "endTime": "06:00 AM"}
        ]
      }
      """.trimIndent()
    )
    assertTrue(parsedResp.ok)
    assertEquals(10L, parsedResp.offersVersion)
    assertEquals(listOf("rx_new_1"), parsedResp.appliedUpsertIds)
    assertEquals(listOf("old_1"), parsedResp.appliedDeleteIds)

    // 2. Seed initial host offers and make local edits/deletes
    val baseHostOffer = com.b5g.model.OfferItem("two_way_host", "Base Host Offer", OfferCategory.DATA, 30.0, "*180*1*BH#")
    B5gRepository.updateSyncedOffers(listOf(baseHostOffer), version = 1L)
    B5gRepository.addOrUpdateLocalOffer(createdOffer)
    B5gRepository.addOrUpdateLocalOffer(baseHostOffer.copy(name = "Receiver Edited", triggerAmount = 35.0))
    B5gRepository.deleteOffer("two_way_host")
    assertTrue(B5gRepository.hasPendingOfferChanges())

    // Simulate Receiver creating another offer, pushing it, and getting Host ack
    B5gRepository.addOrUpdateLocalOffer(baseHostOffer.copy(name = "Receiver Re-added", triggerAmount = 40.0))
    val snap = B5gRepository.getPendingOfferSyncSnapshot()
    assertTrue(snap.upserts.any { it.id == "rx_new_1" })
    assertTrue(snap.upserts.any { it.id == "two_way_host" })

    // Acknowledge push with Host authoritative list (includes both)
    B5gRepository.acknowledgeOfferSync(
      sentUpserts = snap.upserts.associateBy { it.id },
      sentDeleteIds = snap.deletes.toSet(),
      hostOffers = listOf(
        createdOffer.copy(signature = null),
        baseHostOffer.copy(name = "Receiver Re-added", triggerAmount = 40.0)
      ),
      hostVersion = 3L
    )
    assertFalse(B5gRepository.hasPendingOfferChanges())
    // Signature is preserved even though Host JSON omits it
    val afterAck = B5gRepository.mergedOffers.value.first { it.id == "rx_new_1" }
    assertTrue(afterAck.signature?.enabled == true)

    // 3. Subsequent Host-side edit overrides previously synced offer cleanly
    val hostEdited = createdOffer.copy(name = "1GB Night Host Edited", triggerAmount = 60.0, signature = null)
    B5gRepository.updateSyncedOffers(
      listOf(hostEdited, baseHostOffer.copy(name = "Receiver Re-added", triggerAmount = 40.0)),
      version = 4L
    )
    val mergedAfterHostEdit = B5gRepository.mergedOffers.value
    assertEquals("1GB Night Host Edited", mergedAfterHostEdit.first { it.id == "rx_new_1" }.name)
    assertEquals(60.0, mergedAfterHostEdit.first { it.id == "rx_new_1" }.triggerAmount, 0.01)
    assertTrue(mergedAfterHostEdit.first { it.id == "rx_new_1" }.signature?.enabled == true)

    // 4. Subsequent Host-side delete removes it on Receiver too
    B5gRepository.updateSyncedOffers(listOf(hostEdited), version = 5L)
    assertFalse(B5gRepository.mergedOffers.value.any { it.id == "two_way_host" })

    // 5. Receiver delete acknowledged clears tombstone so future Host re-create with same ID appears
    B5gRepository.deleteOffer("rx_new_1")
    B5gRepository.acknowledgeOfferSync(
      sentUpserts = emptyMap(),
      sentDeleteIds = setOf("rx_new_1"),
      hostOffers = emptyList(),
      hostVersion = 6L
    )
    assertFalse(B5gRepository.mergedOffers.value.any { it.id == "rx_new_1" })
    B5gRepository.updateSyncedOffers(listOf(hostEdited.copy(name = "Recreated By Host")), version = 7L)
    assertEquals("Recreated By Host", B5gRepository.mergedOffers.value.first { it.id == "rx_new_1" }.name)

    // 6. Concurrent edit during in-flight push is NOT cleared by stale ack
    val v1Offer = com.b5g.model.OfferItem("race_offer", "Version 1", OfferCategory.SMS, 10.0, "*180*2*BH#")
    val v2Offer = v1Offer.copy(name = "Version 2")
    B5gRepository.addOrUpdateLocalOffer(v1Offer)
    B5gRepository.addOrUpdateLocalOffer(v2Offer)
    B5gRepository.acknowledgeOfferSync(
      sentUpserts = mapOf("race_offer" to v1Offer),
      sentDeleteIds = emptySet(),
      hostOffers = listOf(v1Offer),
      hostVersion = 8L
    )
    assertTrue(B5gRepository.hasPendingOfferChanges())
    assertEquals("Version 2", B5gRepository.mergedOffers.value.first { it.id == "race_offer" }.name)
  }

  @Test
  fun simultaneousSms_queuesAllPendingWithIconAndExecutesFifoAtLightningSpeed() =
    kotlinx.coroutines.runBlocking {
      val ctx = ApplicationProvider.getApplicationContext<Context>()
      B5gRepository.init(ctx)
      activatePaidSubscriptionForTest()
      B5gRepository.addOrUpdateLocalOffer(
        com.b5g.model.OfferItem("sim_o_20", "250MBs Data", OfferCategory.DATA, 20.0, "*180*5*2*BH*1#")
      )

      // 1. Concatenated dual M-PESA receipt splitting vs single receipt with balance prefix
      val singleWithBalance = "Your M-PESA balance is Ksh500.00. SIM111111 Confirmed. You have received Ksh20.00 from ALICE 0712000001."
      assertEquals(1, com.b5g.receiver.B5gSmsReceiver.splitConcatenatedReceipts("MPESA", singleWithBalance).size)

      val dual = "SIM111111 Confirmed. You have received Ksh20.00 from ALICE 0712000001. SIM222222 Confirmed. You have received Ksh20.00 from BOB 0712000002."
      val split = com.b5g.receiver.B5gSmsReceiver.splitConcatenatedReceipts("MPESA", dual)
      assertEquals(2, split.size)
      assertTrue(split[0].startsWith("SIM111111"))
      assertTrue(split[1].startsWith("SIM222222"))

      // 2. PENDING icon always wins over Pata Twice green double tick while waiting in queue
      val now = System.currentTimeMillis()
      val pendingRepeatTx = com.b5g.model.ReceiverTransaction(
        id = "sim_pending_repeat",
        customerName = "ALICE",
        customerPhone = "0712000001",
        txCode = "SIMREP1",
        offerName = "250MBs Data",
        ussdCommand = "*180*5*2*0712000001*1#",
        amount = 20.0,
        status = com.b5g.model.TransactionStatus.PENDING,
        timestampMs = now,
        offerCategory = OfferCategory.DATA
      )
      assertEquals(
        com.b5g.ui.screens.TransactionRowIconType.QUEUED,
        com.b5g.ui.screens.resolveTransactionRowIconType(
          tx = pendingRepeatTx,
          pataTwicePhonesToday = setOf("0712000001"),
          todayStartMs = now - 60_000L
        )
      )

      // 3. Three simultaneous SMS queue immediately as PENDING (#2, #3) and run strictly one-by-one FIFO
      val firstStarted = kotlinx.coroutines.CompletableDeferred<Unit>()
      val releaseFirst = kotlinx.coroutines.CompletableDeferred<Unit>()
      val dialed = java.util.Collections.synchronizedList(mutableListOf<String>())
      val prevExec = com.b5g.engine.B5gEngine.testUssdExecutor
      com.b5g.engine.B5gEngine.testUssdExecutor = { code ->
        dialed.add(code)
        if (code.contains("0712111111")) {
          firstStarted.complete(Unit)
          releaseFirst.await()
        }
        true to "Bundle purchased"
      }
      try {
        com.b5g.engine.B5gEngine.processIncomingDirectSmsAwait(
          ctx, "MPESA", "SIMQ10001 Confirmed. You have received Ksh20.00 from ONE 0712111111.", now, -1
        )
        firstStarted.await()
        com.b5g.engine.B5gEngine.processIncomingDirectSmsAwait(
          ctx, "MPESA", "SIMQ20002 Confirmed. You have received Ksh20.00 from TWO 0712222222.", now + 1, -1
        )
        com.b5g.engine.B5gEngine.processIncomingDirectSmsAwait(
          ctx, "MPESA", "SIMQ30003 Confirmed. You have received Ksh20.00 from THREE 0712333333.", now + 2, -1
        )

        val tx2 = B5gRepository.transactions.value.first { it.txCode == "SIMQ20002" }
        val tx3 = B5gRepository.transactions.value.first { it.txCode == "SIMQ30003" }
        assertEquals(com.b5g.model.TransactionStatus.PENDING, tx2.status)
        assertEquals(com.b5g.model.TransactionStatus.PENDING, tx3.status)
        assertTrue(tx2.ussdResponse.contains("#2"))
        assertTrue(tx3.ussdResponse.contains("#3"))
        assertEquals(1, dialed.size)

        releaseFirst.complete(Unit)
        val deadline = System.currentTimeMillis() + 5_000L
        while (dialed.size < 3 && System.currentTimeMillis() < deadline) {
          kotlinx.coroutines.delay(15)
        }
        assertEquals(
          listOf(
            "*180*5*2*0712111111*1#",
            "*180*5*2*0712222222*1#",
            "*180*5*2*0712333333*1#"
          ),
          dialed.toList()
        )
      } finally {
        com.b5g.engine.B5gEngine.testUssdExecutor = prevExec
        val toDelete = B5gRepository.transactions.value
          .filter { it.txCode in setOf("SIMQ10001", "SIMQ20002", "SIMQ30003") }
          .map { it.id }
          .toSet()
        B5gRepository.deleteTransactions(toDelete)
        B5gRepository.deleteOffer("sim_o_20")
      }
    }

  @Test
  fun transactionDetail_strictSafaricomSenderIdAndGiftMpesaFormatting() {
    val ctx = ApplicationProvider.getApplicationContext<Context>()
    B5gRepository.init(ctx)

    // 1. Strict Safaricom sender ID check
    assertTrue(B5gRepository.isExactSafaricomSenderId("Safaricom"))
    assertTrue(B5gRepository.isExactSafaricomSenderId(" SAFARICOM "))
    assertFalse(B5gRepository.isExactSafaricomSenderId("180"))
    assertFalse(B5gRepository.isExactSafaricomSenderId("22122"))
    assertFalse(B5gRepository.isExactSafaricomSenderId("MPESA"))
    assertFalse(B5gRepository.isExactSafaricomSenderId("Safaricom Promo"))
    assertFalse(B5gRepository.isExactSafaricomSenderId(""))

    // 2. Non-Safaricom sender ID must NOT populate safaricomConfirmationMessage;
    //    exact Safaricom sender ID MUST populate it with the exact raw SMS body.
    val now = System.currentTimeMillis()
    val tx = com.b5g.model.ReceiverTransaction(
      id = "strict_saf_tx_1",
      customerName = "Grace",
      customerPhone = "0712555666",
      txCode = "TXSAF1",
      offerName = "250MB",
      ussdCommand = "*180#",
      amount = 20.0,
      status = com.b5g.model.TransactionStatus.AWAITING_COMMISSION,
      ussdResponse = "Generic USSD reply",
      rawMessage = "TXSAF1 Confirmed. You have received Ksh20.00 from GRACE 0712555666.",
      source = "M-PESA SMS",
      timestampMs = now
    )
    B5gRepository.addTransaction(tx)
    try {
      com.b5g.engine.B5gEngine.processIncomingDirectSmsAwait(
        context = ctx,
        sender = "180",
        body = "You have successfully bought 250MB for 0712555666 valid for 24hrs.",
        timestampMs = now + 1_000L,
        subscriptionId = -1
      )
      val after180 = B5gRepository.transactions.value.first { it.id == "strict_saf_tx_1" }
      assertEquals("", after180.safaricomConfirmationMessage)

      val exactSafBody = "Congratulations! You have earned Ksh 2.40 commission for selling 250MB to 0712555666."
      com.b5g.engine.B5gEngine.processIncomingDirectSmsAwait(
        context = ctx,
        sender = "Safaricom",
        body = exactSafBody,
        timestampMs = now + 2_000L,
        subscriptionId = -1
      )
      val afterSaf = B5gRepository.transactions.value.first { it.id == "strict_saf_tx_1" }
      assertEquals(com.b5g.model.TransactionStatus.SUCCESSFUL, afterSaf.status)
      assertEquals(exactSafBody, afterSaf.safaricomConfirmationMessage)

      // 3. Gift vs normal SMS detection
      assertFalse(B5gRepository.isGiftTransaction(afterSaf))
      assertEquals("M-PESA", B5gRepository.detectMpesaFormat(afterSaf))

      val giftTx = tx.copy(
        id = "gift_tx_1",
        txCode = "QUICKDIAL",
        rawMessage = "GIFT",
        source = "Quick Dial"
      )
      assertTrue(B5gRepository.isGiftTransaction(giftTx))
      assertEquals("Gift", B5gRepository.detectMpesaFormat(giftTx))
    } finally {
      B5gRepository.deleteTransactions(setOf("strict_saf_tx_1", "gift_tx_1"))
    }
  }

  @Test
  fun signatureAutoSwitch_runsAlternativeUssdCodeWhenSignatureChanges() =
    kotlinx.coroutines.runBlocking {
      val ctx = ApplicationProvider.getApplicationContext<Context>()
      B5gRepository.init(ctx)
      activatePaidSubscriptionForTest()
      val altOffer = com.b5g.model.OfferItem(
        id = "sig_alt_offer_20",
        name = "250MB Alt Test",
        category = OfferCategory.DATA,
        triggerAmount = 20.0,
        ussdCode = "*180*5*2*n*1#",
        signature = com.b5g.model.OfferSignature(
          enabled = true,
          autoSwitchOnChange = true,
          alternativeUssdCode = "*180*9*4*n*1#",
          steps = listOf(
            com.b5g.model.OfferSignatureStep(
              stepIndex = 0,
              stepLabel = "Bingwa Sokoni",
              inputToken = "5",
              expectedKeywords = listOf("bingwa", "sokoni")
            )
          )
        )
      )
      B5gRepository.addOrUpdateLocalOffer(altOffer)

      val dialedCodes = java.util.Collections.synchronizedList(mutableListOf<String>())
      val prevExec = com.b5g.engine.B5gEngine.testUssdExecutor
      try {
        // 1. Step mismatch triggers alternativeUssdCode with customer phone substituted
        com.b5g.engine.B5gEngine.testUssdExecutor = { code ->
          dialedCodes.add(code)
          if (code == "*180#") {
            true to "1. Tunukiwa\n5. Completely Different Menu"
          } else {
            true to "You have purchased 250MB for 0712444555."
          }
        }
        val res = com.b5g.engine.OfferSignatureManager.verifyOfferBeforeExecution(
          context = ctx,
          offer = altOffer,
          customerPhone = "0712444555"
        )
        assertTrue(res is com.b5g.engine.OfferSignatureManager.VerificationResult.Verified)
        val verified = res as com.b5g.engine.OfferSignatureManager.VerificationResult.Verified
        assertTrue(verified.usedAlternativeCode)
        assertEquals("*180*9*4*0712444555*1#", verified.ussdToExecute)

        // 2. Full B5gEngine execution runs alternative code when signature detects change
        dialedCodes.clear()
        com.b5g.engine.B5gEngine.processIncomingDirectSmsAwait(
          context = ctx,
          sender = "MPESA",
          body = "SIGALT123 Confirmed. You have received Ksh20.00 from ALT USER 0712444555.",
          timestampMs = System.currentTimeMillis(),
          subscriptionId = -1
        )
        val deadline = System.currentTimeMillis() + 5_000L
        while (System.currentTimeMillis() < deadline) {
          val tx = B5gRepository.transactions.value.firstOrNull { it.txCode == "SIGALT123" }
          if (tx != null && tx.status != com.b5g.model.TransactionStatus.PENDING) break
          kotlinx.coroutines.delay(20)
        }
        val doneTx = B5gRepository.transactions.value.first { it.txCode == "SIGALT123" }
        assertEquals(com.b5g.model.TransactionStatus.AWAITING_COMMISSION, doneTx.status)
        assertEquals("*180*9*4*0712444555*1#", doneTx.ussdCommand)
        assertTrue(dialedCodes.contains("*180*9*4*0712444555*1#"))
      } finally {
        com.b5g.engine.B5gEngine.testUssdExecutor = prevExec
        val toDelete = B5gRepository.transactions.value.filter { it.txCode == "SIGALT123" }.map { it.id }.toSet()
        B5gRepository.deleteTransactions(toDelete)
        B5gRepository.deleteOffer("sig_alt_offer_20")
      }
    }

  @Test
  fun airtimeUsedToday_persistsAcrossDeletedTransactionsAndIgnoresSubscriptionPayment() {
    val ctx = ApplicationProvider.getApplicationContext<Context>()
    B5gRepository.init(ctx)
    B5gRepository.resetSalesAirtimeUsedTodayForTest()
    val now = System.currentTimeMillis()

    val existingIds = B5gRepository.transactions.value.map { it.id }.toSet()
    if (existingIds.isNotEmpty()) {
      B5gRepository.deleteTransactions(existingIds)
    }
    B5gRepository.resetSalesAirtimeUsedTodayForTest(now)

    val sale1 = com.b5g.model.ReceiverTransaction(
      id = "airtime_sale_1",
      customerName = "Alice",
      customerPhone = "0711000111",
      txCode = "AIR1",
      offerName = "250MB",
      ussdCommand = "*180#",
      amount = 20.0,
      status = com.b5g.model.TransactionStatus.SUCCESSFUL,
      timestampMs = now
    )
    val sale2 = sale1.copy(id = "airtime_sale_2", txCode = "AIR2", amount = 50.0, timestampMs = now + 1_000L)

    try {
      B5gRepository.addTransaction(sale1)
      B5gRepository.deductAirtimeOnSuccess(20.0)
      B5gRepository.addTransaction(sale2)
      B5gRepository.deductAirtimeOnSuccess(50.0)
      assertEquals(70.0, B5gRepository.resolveAirtimeUsedToday(B5gRepository.transactions.value, now), 0.01)

      // Deleting sale1 must NOT reduce airtime used today
      B5gRepository.deleteTransaction("airtime_sale_1")
      assertEquals(70.0, B5gRepository.resolveAirtimeUsedToday(B5gRepository.transactions.value, now), 0.01)

      // Analytics creditUsed preserves the deleted today sale too
      val report = com.b5g.data.B5gAnalytics.computeReport(
        transactions = B5gRepository.transactions.value,
        offers = emptyList(),
        airtimeBalance = 100.0,
        period = com.b5g.data.AnalyticsPeriod.TODAY,
        nowMs = now,
        persistedSalesAirtimeUsedToday = B5gRepository.airtimeUsedToday.value
      )
      assertEquals(70.0, report.creditUsed, 0.01)

      // Paying a subscription must NOT change sales-based airtime used today
      B5gRepository.activateSubscriptionFromSambaza(
        com.b5g.data.SubscriptionPlanDto(99, "Daily Pass", "1 day", 1, 50, false)
      )
      assertEquals(70.0, B5gRepository.resolveAirtimeUsedToday(B5gRepository.transactions.value, now), 0.01)

      // Subsequent sale adds cleanly on top of the preserved 70.0
      val sale3 = sale1.copy(id = "airtime_sale_3", txCode = "AIR3", amount = 30.0, timestampMs = now + 2_000L)
      B5gRepository.addTransaction(sale3)
      B5gRepository.deductAirtimeOnSuccess(30.0)
      assertEquals(100.0, B5gRepository.resolveAirtimeUsedToday(B5gRepository.transactions.value, now), 0.01)
    } finally {
      B5gRepository.deleteTransactions(setOf("airtime_sale_1", "airtime_sale_2", "airtime_sale_3"))
      B5gRepository.resetSalesAirtimeUsedTodayForTest(now)
    }
  }

  @Test
  fun lowAirtimeAlarm_checksRealtime144BalanceBeforeRinging() = kotlinx.coroutines.runBlocking {
    val ctx = ApplicationProvider.getApplicationContext<Context>()
    B5gRepository.init(ctx)
    val prevExec = com.b5g.engine.B5gEngine.testUssdExecutor
    val settings = B5gRepository.settings.value.copy(
      lowAirtimeAlarmEnabled = true,
      lowAirtimeThreshold = 50.0
    )
    com.b5g.engine.B5gAlarmManager.resetStateForTest()
    val dialedCodes = mutableListOf<String>()

    try {
      // 1. Fresh *144# returns 180.00 (> 50.00) -> alarm must NOT ring, balance updated to 180.00
      com.b5g.engine.B5gEngine.testUssdExecutor = { code ->
        dialedCodes.add(code)
        true to "Your airtime balance is Ksh 180.00."
      }
      val rangWhenHigh = com.b5g.engine.B5gAlarmManager.evaluateBalanceBeforeAlarmSuspend(
        context = ctx,
        settings = settings,
        fallbackBalance = 20.0,
        fallbackMessage = "Low balance"
      )
      assertFalse(rangWhenHigh)
      assertEquals(listOf("*144#"), dialedCodes)
      assertEquals(180.0, B5gRepository.airtimeBalance.value, 0.01)
      org.junit.Assert.assertNull(com.b5g.engine.B5gAlarmManager.activeAlarmMessage.value)

      // 2. Fresh *144# returns 24.50 (<= 50.00) -> alarm rings with real-time Ksh 24.50 balance
      dialedCodes.clear()
      com.b5g.engine.B5gEngine.testUssdExecutor = { code ->
        dialedCodes.add(code)
        true to "Your airtime balance is Ksh 24.50."
      }
      val rangWhenLow = com.b5g.engine.B5gAlarmManager.evaluateBalanceBeforeAlarmSuspend(
        context = ctx,
        settings = settings,
        fallbackBalance = 40.0,
        fallbackMessage = "Fallback low"
      )
      assertTrue(rangWhenLow)
      assertEquals(listOf("*144#"), dialedCodes)
      assertEquals(24.50, B5gRepository.airtimeBalance.value, 0.01)
      assertTrue(com.b5g.engine.B5gAlarmManager.activeAlarmMessage.value?.contains("24.50") == true)

      // 3. *144# fails -> falls back to ringing with fallback alert message
      com.b5g.engine.B5gAlarmManager.stopAlarm(ctx)
      com.b5g.engine.B5gEngine.testUssdExecutor = { false to "MMI error" }
      val rangFallback = com.b5g.engine.B5gAlarmManager.evaluateBalanceBeforeAlarmSuspend(
        context = ctx,
        settings = settings,
        fallbackBalance = 15.0,
        fallbackMessage = "USSD reported insufficient airtime"
      )
      assertTrue(rangFallback)
      assertEquals("USSD reported insufficient airtime", com.b5g.engine.B5gAlarmManager.activeAlarmMessage.value)
    } finally {
      com.b5g.engine.B5gEngine.testUssdExecutor = prevExec
      com.b5g.engine.B5gAlarmManager.resetStateForTest()
    }
  }

  @Test
  fun loginConnectionErrors_showConnectionErrorWhenOfflineOrUnreachable() =
    kotlinx.coroutines.runBlocking {
      val ctx = ApplicationProvider.getApplicationContext<Context>()
      B5gRepository.init(ctx)

      assertTrue(
        B5gRepository.formatLoginException(java.net.UnknownHostException("no dns"))
          .contains("Connection error", ignoreCase = true)
      )
      assertTrue(
        B5gRepository.formatLoginException(java.net.SocketTimeoutException("timeout"))
          .contains("Connection error", ignoreCase = true)
      )
      assertTrue(
        B5gRepository.formatLoginHttpError(503, "Service Unavailable")
          .contains("Connection error", ignoreCase = true)
      )
      assertTrue(
        B5gRepository.formatLoginHttpError(401, """{"message":"Wrong phone or password"}""")
          .contains("Wrong phone or password", ignoreCase = true)
      )
      assertTrue(
        B5gRepository.formatLoginHttpError(401, null)
          .contains("Wrong phone number or password", ignoreCase = true)
      )

      // Simulate offline device during login: must report Connection error, never Wrong credentials
      val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
      org.robolectric.Shadows.shadowOf(cm).setActiveNetworkInfo(null)
      val ok = B5gRepository.login("0712000000", "secret")
      assertFalse(ok)
      assertTrue(
        "Expected connection error, got: ${B5gRepository.authMessage.value}",
        B5gRepository.authMessage.value.orEmpty().contains("Connection error", ignoreCase = true)
      )

      // Logged-in offline user stays logged in and unaffected
      B5gRepository.enterViaHotspot()
      assertEquals(com.b5g.model.AuthState.LOGGED_IN, B5gRepository.authState.value)
    }

  @Test
  fun specificAmountAutoReply_sendsReplyAndSkipsUssdEvenWhenOfferMatches() =
    kotlinx.coroutines.runBlocking {
      val ctx = ApplicationProvider.getApplicationContext<Context>()
      B5gRepository.init(ctx)
      activatePaidSubscriptionForTest()
      B5gRepository.enterViaHotspot()
      val prevSettings = B5gRepository.settings.value
      B5gRepository.updateSettings(prevSettings.copy(engageBotEnabled = true))
      B5gRepository.resetSalesAirtimeUsedTodayForTest()

      val offer20 = com.b5g.model.OfferItem(
        id = "ar_offer_20",
        name = "250MB Offer",
        category = OfferCategory.DATA,
        triggerAmount = 20.0,
        ussdCode = "*180*5*2*BH*1#"
      )
      val offer50 = com.b5g.model.OfferItem(
        id = "ar_offer_50",
        name = "500MB Offer",
        category = OfferCategory.DATA,
        triggerAmount = 50.0,
        ussdCode = "*180*5*3*BH*1#"
      )
      val rule20 = com.b5g.model.AutoReplyRule(
        id = "ar_rule_20",
        name = "Ksh 20 Promo Reply",
        triggers = listOf(com.b5g.model.AutoReplyTrigger.SUCCESSFUL_TRANSACTION),
        specificAmounts = listOf(20),
        isActive = true,
        replyMessage = "Hi <firstName>, got Ksh <amount> (<mpesaCode>) for <phone>."
      )
      val failOnlyRule30 = com.b5g.model.AutoReplyRule(
        id = "ar_rule_fail_30",
        name = "Ksh 30 Failure Only",
        triggers = listOf(com.b5g.model.AutoReplyTrigger.FAILED_TRANSACTION),
        specificAmounts = listOf(30),
        isActive = true,
        replyMessage = "Sorry <firstName>, Ksh <amount> failed."
      )
      val offer30 = com.b5g.model.OfferItem(
        id = "ar_offer_30",
        name = "300MB Offer",
        category = OfferCategory.DATA,
        triggerAmount = 30.0,
        ussdCode = "*180*5*4*BH*1#"
      )

      B5gRepository.addOrUpdateLocalOffer(offer20)
      B5gRepository.addOrUpdateLocalOffer(offer50)
      B5gRepository.addOrUpdateLocalOffer(offer30)
      B5gRepository.saveAutoReplyRule(rule20)
      B5gRepository.saveAutoReplyRule(failOnlyRule30)

      val dialedUssd = java.util.Collections.synchronizedList(mutableListOf<String>())
      val sentSms = java.util.Collections.synchronizedList(mutableListOf<Pair<String, String>>())
      val prevExec = com.b5g.engine.B5gEngine.testUssdExecutor
      val prevSms = com.b5g.engine.B5gEngine.testSmsSender
      try {
        com.b5g.engine.B5gEngine.testUssdExecutor = { code ->
          dialedUssd.add(code)
          true to "You have purchased bundle."
        }
        com.b5g.engine.B5gEngine.testSmsSender = { dest, body ->
          sentSms.add(dest to body)
          true
        }

        // 1. Incoming Ksh 20 matches BOTH offer20 and rule20 -> MUST send SMS and SKIP USSD
        val airtimeUsedBefore = B5gRepository.airtimeUsedToday.value
        com.b5g.engine.B5gEngine.processIncomingDirectSmsAwait(
          context = ctx,
          sender = "MPESA",
          body = "UAR20001 Confirmed. You have received Ksh20.00 from JANE DOE 0712111222 on 19/12/26 at 09:00 AM.",
          timestampMs = System.currentTimeMillis(),
          subscriptionId = -1
        )
        assertTrue("USSD must NOT be dialed for matching specific-amount rule", dialedUssd.isEmpty())
        assertEquals(1, sentSms.size)
        assertEquals("0712111222", sentSms[0].first)
        assertTrue("Expected Hi Jane in '${sentSms[0].second}'", sentSms[0].second.contains("Hi Jane", ignoreCase = true))
        assertTrue("Expected Ksh 20 in '${sentSms[0].second}'", sentSms[0].second.contains("20"))
        assertTrue("Expected UAR20001 in '${sentSms[0].second}'", sentSms[0].second.contains("UAR20001"))
        assertTrue("Expected 0712111222 in '${sentSms[0].second}'", sentSms[0].second.contains("0712111222"))

        val tx20 = B5gRepository.transactions.value.first { it.txCode == "UAR20001" }
        assertEquals(com.b5g.model.TransactionStatus.SUCCESSFUL, tx20.status)
        assertEquals("", tx20.ussdCommand)
        assertTrue(tx20.autoReplySent)
        assertEquals(airtimeUsedBefore, B5gRepository.airtimeUsedToday.value, 0.01)

        // 2. Incoming Ksh 50 does NOT match rule20 -> MUST dial USSD normally
        sentSms.clear()
        com.b5g.engine.B5gEngine.processIncomingDirectSmsAwait(
          context = ctx,
          sender = "MPESA",
          body = "UAR50002 Confirmed. You have received Ksh50.00 from JOHN DOE 0712333444 on 19/12/26 at 09:01 AM.",
          timestampMs = System.currentTimeMillis(),
          subscriptionId = -1
        )
        val deadline = System.currentTimeMillis() + 5_000L
        while (dialedUssd.isEmpty() && System.currentTimeMillis() < deadline) {
          kotlinx.coroutines.delay(25)
        }
        assertEquals(listOf("*180*5*3*0712333444*1#"), dialedUssd.toList())

        // 3. Failure-only specific-amount rule (Ksh 30) MUST NOT block USSD on normal payment
        dialedUssd.clear()
        com.b5g.engine.B5gEngine.processIncomingDirectSmsAwait(
          context = ctx,
          sender = "MPESA",
          body = "UAR30003 Confirmed. You have received Ksh30.00 from MARY 0712555666 on 19/12/26 at 09:02 AM.",
          timestampMs = System.currentTimeMillis(),
          subscriptionId = -1
        )
        val deadline30 = System.currentTimeMillis() + 5_000L
        while (dialedUssd.isEmpty() && System.currentTimeMillis() < deadline30) {
          kotlinx.coroutines.delay(25)
        }
        assertEquals(listOf("*180*5*4*0712555666*1#"), dialedUssd.toList())

        // 4. Trigger-based dispatch fires for FAILED_TRANSACTION on rule 30
        sentSms.clear()
        val failedSent = com.b5g.engine.B5gEngine.dispatchAutoReplyIfEnabled(
          context = ctx,
          trigger = com.b5g.model.AutoReplyTrigger.FAILED_TRANSACTION,
          customerPhone = "0712555666",
          customerName = "MARY",
          txCode = "UAR30003",
          amount = 30.0,
          offerName = "300MB Offer",
          offerPrice = 30.0
        )
        assertTrue(failedSent)
        assertEquals(1, sentSms.size)
        assertTrue("Expected Sorry Mary in '${sentSms[0].second}'", sentSms[0].second.contains("Sorry Mary", ignoreCase = true))

        // 5. When EngageBot is disabled, specific-amount rule must NOT silently swallow USSD
        B5gRepository.updateSettings(B5gRepository.settings.value.copy(engageBotEnabled = false))
        dialedUssd.clear()
        sentSms.clear()
        com.b5g.engine.B5gEngine.processIncomingDirectSmsAwait(
          context = ctx,
          sender = "MPESA",
          body = "UAR20004 Confirmed. You have received Ksh20.00 from BOB 0712777888 on 19/12/26 at 09:03 AM.",
          timestampMs = System.currentTimeMillis(),
          subscriptionId = -1
        )
        val deadlineOff = System.currentTimeMillis() + 5_000L
        while (dialedUssd.isEmpty() && System.currentTimeMillis() < deadlineOff) {
          kotlinx.coroutines.delay(25)
        }
        assertTrue("No SMS when EngageBot disabled", sentSms.isEmpty())
        assertEquals(listOf("*180*5*2*0712777888*1#"), dialedUssd.toList())
      } finally {
        com.b5g.engine.B5gEngine.testUssdExecutor = prevExec
        com.b5g.engine.B5gEngine.testSmsSender = prevSms
        B5gRepository.updateSettings(prevSettings)
        B5gRepository.deleteAutoReplyRule("ar_rule_20")
        B5gRepository.deleteAutoReplyRule("ar_rule_fail_30")
        B5gRepository.deleteOffer("ar_offer_20")
        B5gRepository.deleteOffer("ar_offer_50")
        B5gRepository.deleteOffer("ar_offer_30")
        val toDelete = B5gRepository.transactions.value
          .filter { it.txCode in setOf("UAR20001", "UAR50002", "UAR30003", "UAR20004") }
          .map { it.id }
          .toSet()
        if (toDelete.isNotEmpty()) {
          B5gRepository.deleteTransactions(toDelete)
        }
      }
    }

  private fun activatePaidSubscriptionForTest() {
    B5gRepository.activateSubscriptionFromSambaza(
      com.b5g.data.SubscriptionPlanDto(
        id = 999,
        name = "Test Monthly",
        description = "Test plan",
        durationDays = 30,
        airtimePrice = 100,
        isPopular = false
      )
    )
  }

  private fun clearTestSubscription(ctx: Context) {
    B5gRepository.init(ctx)
    B5gRepository.clearSubscriptionAndCreditStateForTest()
  }

  @Test
  fun noSubscription_queuesOrderAsPendingAndRunsImmediatelyOnSubscribe() =
    kotlinx.coroutines.runBlocking {
      val ctx = ApplicationProvider.getApplicationContext<Context>()
      clearTestSubscription(ctx)
      B5gRepository.addOrUpdateLocalOffer(
        com.b5g.model.OfferItem("sub_o_20", "250MB Sub Test", OfferCategory.DATA, 20.0, "*180*5*2*BH*1#")
      )
      val dialed = java.util.Collections.synchronizedList(mutableListOf<String>())
      val prevExec = com.b5g.engine.B5gEngine.testUssdExecutor
      try {
        com.b5g.engine.B5gEngine.testUssdExecutor = { code ->
          dialed.add(code)
          true to "You have purchased 250MB."
        }
        assertFalse(B5gRepository.hasActiveSubscription())

        com.b5g.engine.B5gEngine.processIncomingDirectSmsAwait(
          context = ctx,
          sender = "MPESA",
          body = "SUBP1001 Confirmed. You have received Ksh20.00 from ALICE 0712000111 on 19/12/26 at 09:10 AM.",
          timestampMs = System.currentTimeMillis(),
          subscriptionId = -1
        )
        kotlinx.coroutines.delay(150)

        assertTrue("USSD must NOT run without subscription", dialed.isEmpty())
        val pendingTx = B5gRepository.transactions.value.first { it.txCode == "SUBP1001" }
        assertEquals(com.b5g.model.TransactionStatus.PENDING, pendingTx.status)
        assertTrue(com.b5g.engine.B5gEngine.isPendingForSubscription(pendingTx))

        // Immediately upon subscribing, the pending order MUST run automatically
        activatePaidSubscriptionForTest()
        val deadline = System.currentTimeMillis() + 5_000L
        while ("*180*5*2*0712000111*1#" !in dialed && System.currentTimeMillis() < deadline) {
          kotlinx.coroutines.delay(25)
        }
        assertTrue(
          "Expected *180*5*2*0712000111*1# in $dialed",
          "*180*5*2*0712000111*1#" in dialed
        )
      } finally {
        com.b5g.engine.B5gEngine.testUssdExecutor = prevExec
        val toDelete = B5gRepository.transactions.value.filter { it.txCode == "SUBP1001" }.map { it.id }.toSet()
        if (toDelete.isNotEmpty()) B5gRepository.deleteTransactions(toDelete)
        B5gRepository.deleteOffer("sub_o_20")
      }
    }

  @Test
  fun depletedCredit_queuesPendingAndRunsImmediatelyOnTopUpOrRefresh() =
    kotlinx.coroutines.runBlocking {
      val ctx = ApplicationProvider.getApplicationContext<Context>()
      B5gRepository.init(ctx)
      activatePaidSubscriptionForTest()
      B5gRepository.updateAirtimeBalance(0.0, skipAlarmCheck = true, skipLiveBalanceCheck = true)
      B5gRepository.addOrUpdateLocalOffer(
        com.b5g.model.OfferItem("crd_o_20", "250MB Credit Test", OfferCategory.DATA, 20.0, "*180*5*2*BH*1#")
      )

      val dialed = java.util.Collections.synchronizedList(mutableListOf<String>())
      val prevExec = com.b5g.engine.B5gEngine.testUssdExecutor
      try {
        com.b5g.engine.B5gEngine.testUssdExecutor = { code ->
          if (code == "*144#") {
            true to "Your airtime balance is Ksh 30.00"
          } else {
            dialed.add(code)
            true to "You have purchased 250MB."
          }
        }

        val now = System.currentTimeMillis()
        com.b5g.engine.B5gEngine.processIncomingDirectSmsAwait(
          context = ctx,
          sender = "MPESA",
          body = "CRD10001 Confirmed. You have received Ksh20.00 from JOHN 0712000222 on 19/12/26 at 09:11 AM.",
          timestampMs = now,
          subscriptionId = -1
        )
        com.b5g.engine.B5gEngine.processIncomingDirectSmsAwait(
          context = ctx,
          sender = "MPESA",
          body = "CRD10002 Confirmed. You have received Ksh20.00 from MARY 0712000333 on 19/12/26 at 09:12 AM.",
          timestampMs = now + 100L,
          subscriptionId = -1
        )
        kotlinx.coroutines.delay(150)

        assertTrue("USSD must NOT run when credit is depleted", dialed.isEmpty())
        val tx1 = B5gRepository.transactions.value.first { it.txCode == "CRD10001" }
        val tx2 = B5gRepository.transactions.value.first { it.txCode == "CRD10002" }
        assertEquals(com.b5g.model.TransactionStatus.PENDING, tx1.status)
        assertEquals(com.b5g.model.TransactionStatus.PENDING, tx2.status)
        assertTrue(com.b5g.engine.B5gEngine.isPendingForLowAirtime(tx1))

        // Refresh balance returns Ksh 30 -> ONLY first Ksh 20 order runs immediately; second stays Pending
        val (ok, _) = com.b5g.engine.B5gEngine.refreshAirtimeBalance(ctx)
        assertTrue(ok)
        val deadline = System.currentTimeMillis() + 5_000L
        while (dialed.isEmpty() && System.currentTimeMillis() < deadline) {
          kotlinx.coroutines.delay(25)
        }
        kotlinx.coroutines.delay(150)
        assertEquals(listOf("*180*5*2*0712000222*1#"), dialed.toList())
        val tx2AfterPartial = B5gRepository.transactions.value.first { it.txCode == "CRD10002" }
        assertEquals(com.b5g.model.TransactionStatus.PENDING, tx2AfterPartial.status)

        // Top up to Ksh 50 -> second order runs immediately too
        B5gRepository.updateAirtimeBalance(50.0, skipAlarmCheck = true, skipLiveBalanceCheck = true)
        val deadline2 = System.currentTimeMillis() + 5_000L
        while (dialed.size < 2 && System.currentTimeMillis() < deadline2) {
          kotlinx.coroutines.delay(25)
        }
        assertEquals(
          "Expected both orders; bal=${B5gRepository.airtimeBalance.value}, known=${B5gRepository.airtimeBalanceKnown.value}, sub=${B5gRepository.hasActiveSubscription()}, pending=${B5gRepository.transactions.value.filter { it.status == com.b5g.model.TransactionStatus.PENDING }.map { Triple(it.txCode, it.amount, it.ussdResponse) }}",
          listOf("*180*5*2*0712000222*1#", "*180*5*2*0712000333*1#"),
          dialed.toList()
        )
      } finally {
        com.b5g.engine.B5gEngine.testUssdExecutor = prevExec
        val toDelete = B5gRepository.transactions.value
          .filter { it.txCode in setOf("CRD10001", "CRD10002") }
          .map { it.id }
          .toSet()
        if (toDelete.isNotEmpty()) B5gRepository.deleteTransactions(toDelete)
        B5gRepository.deleteOffer("crd_o_20")
        B5gRepository.clearSubscriptionAndCreditStateForTest()
      }
    }

  @Test
  fun insufficientAirtimeUssdResponse_movesToPendingAndRunsOnBalanceRefresh() =
    kotlinx.coroutines.runBlocking {
      val ctx = ApplicationProvider.getApplicationContext<Context>()
      B5gRepository.init(ctx)
      activatePaidSubscriptionForTest()
      B5gRepository.updateAirtimeBalance(100.0, skipAlarmCheck = true, skipLiveBalanceCheck = true)
      B5gRepository.addOrUpdateLocalOffer(
        com.b5g.model.OfferItem("ins_o_20", "250MB Ins Test", OfferCategory.DATA, 20.0, "*180*5*2*BH*1#")
      )

      var attempt = 0
      val prevExec = com.b5g.engine.B5gEngine.testUssdExecutor
      try {
        com.b5g.engine.B5gEngine.testUssdExecutor = { code ->
          if (code == "*144#") {
            true to "Your airtime balance is Ksh 50.00"
          } else {
            attempt++
            if (attempt == 1) {
              false to "Insufficient airtime balance to complete this transaction."
            } else {
              true to "You have purchased 250MB."
            }
          }
        }

        com.b5g.engine.B5gEngine.processIncomingDirectSmsAwait(
          context = ctx,
          sender = "MPESA",
          body = "INS10001 Confirmed. You have received Ksh20.00 from BOB 0712000444 on 19/12/26 at 09:15 AM.",
          timestampMs = System.currentTimeMillis(),
          subscriptionId = -1
        )
        val deadline1 = System.currentTimeMillis() + 5_000L
        while (attempt < 1 && System.currentTimeMillis() < deadline1) {
          kotlinx.coroutines.delay(25)
        }
        kotlinx.coroutines.delay(150)

        val afterInsufficient = B5gRepository.transactions.value.first { it.txCode == "INS10001" }
        assertEquals(com.b5g.model.TransactionStatus.PENDING, afterInsufficient.status)
        assertTrue(com.b5g.engine.B5gEngine.isPendingForLowAirtime(afterInsufficient))

        // Refreshing balance sees Ksh 50 -> automatically re-runs the Pending order
        com.b5g.engine.B5gEngine.refreshAirtimeBalance(ctx)
        val deadline2 = System.currentTimeMillis() + 5_000L
        while (attempt < 2 && System.currentTimeMillis() < deadline2) {
          kotlinx.coroutines.delay(25)
        }
        assertEquals(2, attempt)
      } finally {
        com.b5g.engine.B5gEngine.testUssdExecutor = prevExec
        val toDelete = B5gRepository.transactions.value.filter { it.txCode == "INS10001" }.map { it.id }.toSet()
        if (toDelete.isNotEmpty()) B5gRepository.deleteTransactions(toDelete)
        B5gRepository.deleteOffer("ins_o_20")
        B5gRepository.clearSubscriptionAndCreditStateForTest()
      }
    }
}
