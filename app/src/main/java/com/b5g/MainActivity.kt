package com.b5g

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.b5g.data.AppUpdateChecker
import com.b5g.data.AppUpdateInfo
import com.b5g.data.B5gRepository
import com.b5g.engine.B5gAlarmManager
import com.b5g.model.AuthState
import com.b5g.model.B5gScreen
import com.b5g.service.B5gReceiverService
import com.b5g.ui.components.B5gSidebar
import com.b5g.ui.screens.*
import com.b5g.ui.theme.B5gTheme
import com.b5g.ui.theme.DarkBackground
import com.b5g.ui.theme.DarkSurface
import com.b5g.ui.theme.PrimaryGreen
import com.b5g.ui.theme.StatusRed
import com.b5g.ui.theme.TextPrimary
import com.b5g.ui.theme.TextSecondary
import com.example.BuildConfig
import kotlinx.coroutines.launch

import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import com.b5g.engine.B5gEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers

class MainActivity : ComponentActivity() {
  private val startupPermLauncher = registerForActivityResult(
    ActivityResultContracts.RequestMultiplePermissions()
  ) { results ->
    if (results[Manifest.permission.READ_SMS] == true) {
      CoroutineScope(Dispatchers.IO).launch {
        B5gEngine.scanSafaricomCommissionInbox(applicationContext)
      }
    }
  }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    enableEdgeToEdge()
    B5gRepository.init(applicationContext)
    B5gEngine.ensureCommissionObserverRegistered(applicationContext)

    val initialPerms = buildList {
      add(Manifest.permission.CALL_PHONE)
      add(Manifest.permission.READ_PHONE_STATE)
      add(Manifest.permission.SEND_SMS)
      add(Manifest.permission.RECEIVE_SMS)
      add(Manifest.permission.READ_SMS)
      add(Manifest.permission.WRITE_CONTACTS)
      add(Manifest.permission.READ_CONTACTS)
      add(Manifest.permission.CAMERA)
      if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        add(Manifest.permission.POST_NOTIFICATIONS)
      }
    }.toTypedArray()
    startupPermLauncher.launch(initialPerms)

    setContent {
      val settings by B5gRepository.settings.collectAsState()
      B5gTheme(appFont = settings.appFont) {
        Surface(
          modifier = Modifier.fillMaxSize(),
          color = DarkBackground
        ) {
          B5gAppRoot(
            onStartService = { B5gReceiverService.startService(applicationContext) }
          )
        }
      }
    }
  }
}

@SuppressLint("BatteryLife")
@Composable
private fun B5gAppRoot(onStartService: () -> Unit) {
  val context = androidx.compose.ui.platform.LocalContext.current
  val lifecycleOwner = LocalLifecycleOwner.current
  val rootScope = rememberCoroutineScope()
  val authState by B5gRepository.authState.collectAsState()
  val resetPhone by B5gRepository.resetPhone.collectAsState()
  val isRunning by B5gRepository.isReceiverRunning.collectAsState()
  val availableUpdate by B5gRepository.availableUpdate.collectAsState()
  val showUpdatePopup by B5gRepository.showUpdatePopup.collectAsState()
  val activeAlarmMessage by B5gAlarmManager.activeAlarmMessage.collectAsState()
  var promptedBatteryOpt by remember { mutableStateOf(false) }

  LaunchedEffect(Unit) {
    B5gRepository.checkForUpdates(manual = false)
  }

  DisposableEffect(lifecycleOwner) {
    val observer = LifecycleEventObserver { _, event ->
      if (event == Lifecycle.Event.ON_RESUME) {
        rootScope.launch { B5gRepository.checkForUpdates(manual = false) }
        if (B5gRepository.authState.value == AuthState.LOGGED_IN &&
          ContextCompat.checkSelfPermission(context, Manifest.permission.READ_SMS) == PackageManager.PERMISSION_GRANTED
        ) {
          rootScope.launch(Dispatchers.IO) {
            B5gEngine.scanSafaricomCommissionInbox(context)
          }
        }
      }
    }
    lifecycleOwner.lifecycle.addObserver(observer)
    onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
  }

  LaunchedEffect(authState, isRunning) {
    if (authState == AuthState.LOGGED_IN && isRunning) {
      onStartService()
      if (!promptedBatteryOpt) {
        promptedBatteryOpt = true
        try {
          val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
          if (pm != null && !pm.isIgnoringBatteryOptimizations(context.packageName)) {
            val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
              data = Uri.parse("package:${context.packageName}")
            }
            context.startActivity(intent)
          }
        } catch (_: Exception) {}
      }
    }
  }

  when (authState) {
    AuthState.LOGGED_OUT, AuthState.LOGGING_IN -> B5gLoginScreen()
    AuthState.REGISTERING -> {
      BackHandler { B5gRepository.setAuthState(AuthState.LOGGED_OUT) }
      B5gRegisterScreen()
    }
    AuthState.FORGOT_PASSWORD -> {
      BackHandler { B5gRepository.setAuthState(AuthState.LOGGED_OUT) }
      B5gForgotPasswordScreen()
    }
    AuthState.RESET_PASSWORD -> {
      BackHandler { B5gRepository.setAuthState(AuthState.FORGOT_PASSWORD) }
      B5gResetPasswordScreen(resetPhone = resetPhone)
    }
    AuthState.LOGGED_IN -> {
      val connectionStatus by B5gRepository.connectionStatus.collectAsState()
      var currentScreen by remember { mutableStateOf<B5gScreen>(B5gScreen.Dashboard) }
      val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
      val scope = rememberCoroutineScope()

      BackHandler(enabled = drawerState.isOpen || currentScreen !is B5gScreen.Dashboard) {
        when (val active = currentScreen) {
          else -> when {
            drawerState.isOpen -> scope.launch { drawerState.close() }
            active is B5gScreen.TransactionDetail -> currentScreen = active.returnScreen
            active is B5gScreen.CreateAutoReply -> currentScreen = B5gScreen.AutoReplyList
            active is B5gScreen.AddOffer -> currentScreen = B5gScreen.MyOffers
            active is B5gScreen.AuthorizedSenders -> currentScreen = B5gScreen.Settings
            else -> currentScreen = B5gScreen.Dashboard
          }
        }
      }

      ModalNavigationDrawer(
        drawerState = drawerState,
        gesturesEnabled = currentScreen is B5gScreen.Dashboard,
        drawerContent = {
          B5gSidebar(
            currentScreen = currentScreen,
            connectionStatus = connectionStatus,
            onNavigate = { currentScreen = it },
            onCloseDrawer = { scope.launch { drawerState.close() } },
            onLogout = { B5gRepository.logout() }
          )
        }
      ) {
        when (val screen = currentScreen) {
          is B5gScreen.Dashboard -> {
            B5gDashboardScreen(
              onOpenDrawer = { scope.launch { drawerState.open() } },
              onNavigate = { currentScreen = it }
            )
          }
          is B5gScreen.Transactions -> {
            B5gTransactionsScreen(
              initialFilter = screen.initialFilter,
              initialSearchOpen = screen.initialSearchOpen,
              onOpenTransaction = { tx ->
                currentScreen = B5gScreen.TransactionDetail(
                  txId = tx.id,
                  returnScreen = screen
                )
              },
              onBack = { currentScreen = B5gScreen.Dashboard }
            )
          }
          is B5gScreen.TransactionDetail -> {
            B5gTransactionDetailScreen(
              txId = screen.txId,
              onBack = { currentScreen = screen.returnScreen },
              onOpenTransaction = { targetTxId ->
                currentScreen = B5gScreen.TransactionDetail(
                  txId = targetTxId,
                  returnScreen = screen.returnScreen
                )
              }
            )
          }
          is B5gScreen.MyOffers -> {
            B5gOffersScreen(
              onBack = { currentScreen = B5gScreen.Dashboard },
              onNavigate = { currentScreen = it }
            )
          }
          is B5gScreen.AddOffer -> {
            B5gAddOfferScreen(
              offerToEdit = screen.offerToEdit,
              initialCategory = screen.initialCategory,
              onBack = { currentScreen = B5gScreen.MyOffers },
              onSaveOffer = { B5gRepository.addOrUpdateLocalOffer(it) }
            )
          }
          is B5gScreen.AutoReplyList -> {
            B5gAutoReplyListScreen(
              onBack = { currentScreen = B5gScreen.Dashboard },
              onNavigate = { currentScreen = it }
            )
          }
          is B5gScreen.CreateAutoReply -> {
            B5gCreateAutoReplyScreen(
              ruleToEdit = screen.ruleToEdit,
              onBack = { currentScreen = B5gScreen.AutoReplyList }
            )
          }
          is B5gScreen.ConnectHost -> {
            B5gConnectHostScreen(
              onBack = { currentScreen = B5gScreen.Dashboard }
            )
          }
          is B5gScreen.QuickDial -> {
            B5gQuickDialScreen(
              onBack = { currentScreen = B5gScreen.Dashboard }
            )
          }
          is B5gScreen.CustomersBlacklist -> {
            B5gCustomersBlacklistScreen(
              onBack = { currentScreen = B5gScreen.Dashboard }
            )
          }
          is B5gScreen.AuthorizedSenders -> {
            B5gAuthorizedSendersScreen(
              onBack = { currentScreen = B5gScreen.Settings }
            )
          }
          is B5gScreen.Settings -> {
            B5gSettingsScreen(
              onBack = { currentScreen = B5gScreen.Dashboard },
              onNavigate = { currentScreen = it }
            )
          }
          is B5gScreen.Subscription -> {
            B5gSubscriptionScreen(
              onBack = { currentScreen = B5gScreen.Dashboard }
            )
          }
          is B5gScreen.Updates -> {
            B5gUpdatesScreen(
              onBack = { currentScreen = B5gScreen.Dashboard }
            )
          }
          is B5gScreen.Analytics -> {
            B5gAnalyticsScreen(
              onBack = { currentScreen = B5gScreen.Dashboard }
            )
          }
        }
      }
    }
  }

  if (activeAlarmMessage != null) {
    AlertDialog(
      onDismissRequest = { B5gAlarmManager.stopAlarm(context) },
      containerColor = DarkSurface,
      icon = {
        Icon(
          imageVector = Icons.Default.Warning,
          contentDescription = "Low Airtime Alarm",
          tint = StatusRed,
          modifier = Modifier.size(34.dp)
        )
      },
      title = {
        Text(
          text = "Low Airtime Balance",
          color = StatusRed,
          fontWeight = FontWeight.Bold
        )
      },
      text = {
        Text(
          text = activeAlarmMessage!!,
          style = MaterialTheme.typography.bodyMedium,
          color = TextPrimary
        )
      },
      confirmButton = {
        Button(
          onClick = { B5gAlarmManager.stopAlarm(context) },
          colors = ButtonDefaults.buttonColors(containerColor = StatusRed, contentColor = TextPrimary),
          modifier = Modifier.testTag("b5g_dismiss_alarm_button")
        ) {
          Text("Stop Alarm", fontWeight = FontWeight.Bold)
        }
      }
    )
  }

  if (showUpdatePopup && availableUpdate != null) {
    B5gUpdateAvailableDialog(
      info = availableUpdate!!,
      onLater = { B5gRepository.dismissUpdatePopupForLater() },
      onUpdateNow = {
        val info = availableUpdate!!
        val opened = AppUpdateChecker.openUpdateDownload(context, info.downloadUrl)
        if (!opened) {
          Toast.makeText(context, "Open ${info.downloadUrl.ifBlank { "update portal" }} to install v${info.versionName}", Toast.LENGTH_LONG).show()
        }
        B5gRepository.dismissUpdatePopupForLater()
      }
    )
  }
}

@Composable
private fun B5gUpdateAvailableDialog(
  info: AppUpdateInfo,
  onLater: () -> Unit,
  onUpdateNow: () -> Unit
) {
  val remoteLabel = info.versionName.ifBlank { info.versionCode.toString() }
  AlertDialog(
    onDismissRequest = { if (!info.forceUpdate) onLater() },
    containerColor = DarkSurface,
    icon = {
      Icon(
        imageVector = Icons.Default.SystemUpdate,
        contentDescription = null,
        tint = PrimaryGreen,
        modifier = Modifier.size(32.dp)
      )
    },
    title = {
      Text(
        text = "Update Available",
        color = TextPrimary,
        fontWeight = FontWeight.Bold
      )
    },
    text = {
      Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
          text = "Version $remoteLabel is available (your app is version ${BuildConfig.VERSION_NAME}).",
          style = MaterialTheme.typography.bodyMedium,
          fontWeight = FontWeight.SemiBold,
          color = TextPrimary
        )
        if (info.releaseNotes.isNotBlank()) {
          Text(
            text = info.releaseNotes,
            style = MaterialTheme.typography.bodySmall,
            color = TextSecondary
          )
        }
        Text(
          text = "Updating keeps your existing app data, permissions, cache, and messages safe.",
          style = MaterialTheme.typography.labelSmall,
          color = PrimaryGreen
        )
      }
    },
    confirmButton = {
      Button(
        onClick = onUpdateNow,
        colors = ButtonDefaults.buttonColors(containerColor = PrimaryGreen, contentColor = DarkBackground),
        modifier = Modifier.testTag("b5g_update_now_button")
      ) {
        Text("Update", fontWeight = FontWeight.Bold)
      }
    },
    dismissButton = if (!info.forceUpdate) {
      {
        TextButton(
          onClick = onLater,
          modifier = Modifier.testTag("b5g_update_later_button")
        ) {
          Text("Later", color = TextSecondary)
        }
      }
    } else null
  )
}
