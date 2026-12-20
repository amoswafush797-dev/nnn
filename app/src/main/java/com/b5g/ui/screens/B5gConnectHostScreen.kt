package com.b5g.ui.screens

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings
import android.util.Size
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.b5g.data.B5gRepository
import com.b5g.engine.B5gEngine
import com.b5g.model.HostConnectionState
import com.b5g.model.HostConnectionStatus
import com.b5g.network.HotspotBridgeClient
import com.b5g.network.WifiQrCredentials
import com.b5g.ui.theme.*
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun B5gConnectHostScreen(onBack: () -> Unit) {
  val context = LocalContext.current
  val lifecycleOwner = LocalLifecycleOwner.current
  val scope = rememberCoroutineScope()

  val settings by B5gRepository.settings.collectAsState()
  val connectionStatus by B5gRepository.connectionStatus.collectAsState()

  var isConnecting by remember { mutableStateOf(false) }
  var isScanning by remember { mutableStateOf(false) }
  var showManualDialog by remember { mutableStateOf(false) }
  var detectedGatewayIp by remember { mutableStateOf("") }
  var hasCameraPermission by remember {
    mutableStateOf(
      ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
    )
  }

  LaunchedEffect(Unit) {
    detectedGatewayIp = withContext(Dispatchers.IO) {
      HotspotBridgeClient.detectHotspotGatewayIp(context)
    }
  }

  val cameraPermissionLauncher = rememberLauncherForActivityResult(
    contract = ActivityResultContracts.RequestPermission()
  ) { granted ->
    hasCameraPermission = granted
    if (granted) {
      isScanning = true
    } else {
      Toast.makeText(context, "Camera permission required to scan Host QR", Toast.LENGTH_SHORT).show()
    }
  }

  fun triggerConnect(targetIp: String, targetPort: Int) {
    if (isConnecting) return
    isConnecting = true
    scope.launch {
      val result = withContext(Dispatchers.IO) {
        B5gEngine.connectNow(context, targetIp, targetPort)
      }
      isConnecting = false
      Toast.makeText(
        context,
        if (result.ok) "Connected to Host! Synced ${result.offers.size} offers." else result.message,
        Toast.LENGTH_LONG
      ).show()
    }
  }

  fun triggerQrConnect(creds: WifiQrCredentials) {
    if (isConnecting) return
    isConnecting = true
    scope.launch {
      val result = withContext(Dispatchers.IO) {
        B5gEngine.connectWithQrCredentials(context, creds, settings.hostPort)
      }
      isConnecting = false
      Toast.makeText(
        context,
        if (result.ok) "Connected to Host! Synced ${result.offers.size} offers." else result.message,
        Toast.LENGTH_LONG
      ).show()
    }
  }

  fun onScanToConnectClick() {
    if (isConnecting) return
    if (hasCameraPermission) {
      isScanning = true
    } else {
      cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
    }
  }

  val statusColor = when (connectionStatus.state) {
    HostConnectionState.CONNECTED -> PrimaryGreen
    HostConnectionState.CONNECTING -> StatusAmber
    HostConnectionState.ERROR, HostConnectionState.REMOVED_BY_HOST -> StatusRed
    HostConnectionState.DISCONNECTED -> TextSecondary
  }

  Scaffold(
    topBar = {
      TopAppBar(
        title = { Text("Connect to Host", color = TextPrimary, fontWeight = FontWeight.Bold) },
        navigationIcon = {
          IconButton(onClick = onBack, modifier = Modifier.minimumInteractiveComponentSize()) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = TextPrimary)
          }
        },
        actions = {
          IconButton(
            onClick = {
              try {
                context.startActivity(Intent(Settings.ACTION_WIFI_SETTINGS))
              } catch (_: Exception) {}
            },
            modifier = Modifier
              .minimumInteractiveComponentSize()
              .testTag("b5g_open_wifi_settings_button")
          ) {
            Icon(Icons.Default.Wifi, contentDescription = "Wi-Fi Settings", tint = AccentTeal)
          }
        },
        colors = TopAppBarDefaults.topAppBarColors(containerColor = DarkBackground)
      )
    },
    containerColor = DarkBackground
  ) { padding ->
    BoxWithConstraints(
      modifier = Modifier
        .fillMaxSize()
        .padding(padding)
        .navigationBarsPadding()
        .padding(horizontal = 20.dp, vertical = 16.dp)
    ) {
      val useCenteredBoxLayout = !isScanning && maxHeight >= 520.dp

      if (useCenteredBoxLayout) {
        Box(modifier = Modifier.fillMaxSize()) {
          ConnectionStatusMiddleCard(
            connectionStatus = connectionStatus,
            statusColor = statusColor,
            detectedGatewayIp = detectedGatewayIp,
            isConnecting = isConnecting,
            onReconnectClick = {
              val target = detectedGatewayIp.ifBlank { settings.hostIpAddress }
              triggerConnect(target, settings.hostPort)
            },
            onManualIpClick = { showManualDialog = true },
            modifier = Modifier
              .align(Alignment.Center)
              .widthIn(max = 520.dp)
              .fillMaxWidth()
          )

          ScanToConnectRoundButton(
            isConnecting = isConnecting,
            onClick = { onScanToConnectClick() },
            modifier = Modifier
              .align(Alignment.BottomCenter)
              .padding(bottom = 12.dp)
          )
        }
      } else {
        Column(
          modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
          horizontalAlignment = Alignment.CenterHorizontally,
          verticalArrangement = Arrangement.spacedBy(20.dp)
        ) {
          AnimatedVisibility(visible = isScanning && hasCameraPermission) {
            QrScannerPreviewCard(
              onQrCredsScanned = { creds ->
                scope.launch(Dispatchers.Main) {
                  if (!isScanning) return@launch
                  isScanning = false
                  val label = creds.hostIp ?: creds.ssid.ifBlank { "Host" }
                  Toast.makeText(
                    context,
                    "QR Scanned ($label). Connecting...",
                    Toast.LENGTH_SHORT
                  ).show()
                  triggerQrConnect(creds)
                }
              },
              lifecycleOwner = lifecycleOwner
            )
          }

          ConnectionStatusMiddleCard(
            connectionStatus = connectionStatus,
            statusColor = statusColor,
            detectedGatewayIp = detectedGatewayIp,
            isConnecting = isConnecting,
            onReconnectClick = {
              val target = detectedGatewayIp.ifBlank { settings.hostIpAddress }
              triggerConnect(target, settings.hostPort)
            },
            onManualIpClick = { showManualDialog = true },
            modifier = Modifier
              .widthIn(max = 520.dp)
              .fillMaxWidth()
          )

          Spacer(modifier = Modifier.height(4.dp))

          if (isScanning && hasCameraPermission) {
            CloseScannerRoundButton(
              onClick = { isScanning = false },
              modifier = Modifier.padding(bottom = 12.dp)
            )
          } else {
            ScanToConnectRoundButton(
              isConnecting = isConnecting,
              onClick = { onScanToConnectClick() },
              modifier = Modifier.padding(bottom = 12.dp)
            )
          }
        }
      }
    }
  }

  if (showManualDialog) {
    ManualHostIpDialog(
      initialIp = settings.hostIpAddress.ifBlank { detectedGatewayIp.ifBlank { "192.168.43.1" } },
      initialPort = settings.hostPort,
      onDismiss = { showManualDialog = false },
      onConnect = { ip, port ->
        showManualDialog = false
        triggerConnect(ip, port)
      }
    )
  }
}

@Composable
private fun ConnectionStatusMiddleCard(
  connectionStatus: HostConnectionStatus,
  statusColor: Color,
  detectedGatewayIp: String,
  isConnecting: Boolean,
  onReconnectClick: () -> Unit,
  onManualIpClick: () -> Unit,
  modifier: Modifier = Modifier
) {
  val isConnected = connectionStatus.state == HostConnectionState.CONNECTED
  val titleText = when (connectionStatus.state) {
    HostConnectionState.CONNECTED -> "Host Connected"
    HostConnectionState.CONNECTING -> "Connecting to Host"
    HostConnectionState.ERROR -> "Connection Error"
    HostConnectionState.REMOVED_BY_HOST -> "Removed by Host"
    HostConnectionState.DISCONNECTED -> "Not Connected"
  }

  val headerGradient = remember(statusColor) {
    Brush.verticalGradient(
      listOf(
        statusColor.copy(alpha = 0.10f),
        Color.Transparent
      )
    )
  }
  Card(
    shape = RoundedCornerShape(22.dp),
    colors = CardDefaults.cardColors(containerColor = DarkSurface),
    border = BorderStroke(1.2.dp, statusColor.copy(alpha = 0.45f)),
    modifier = modifier.testTag("b5g_connection_status_card")
  ) {
    Column(
      modifier = Modifier
        .fillMaxWidth()
        .background(headerGradient)
        .padding(horizontal = 20.dp, vertical = 22.dp),
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
      Box(
        modifier = Modifier
          .size(64.dp)
          .clip(CircleShape)
          .background(statusColor.copy(alpha = 0.16f)),
        contentAlignment = Alignment.Center
      ) {
        Icon(
          imageVector = when (connectionStatus.state) {
            HostConnectionState.CONNECTED -> Icons.Default.Wifi
            HostConnectionState.CONNECTING -> Icons.Default.Sync
            HostConnectionState.ERROR, HostConnectionState.REMOVED_BY_HOST -> Icons.Default.WifiOff
            HostConnectionState.DISCONNECTED -> Icons.Default.WifiTethering
          },
          contentDescription = titleText,
          tint = statusColor,
          modifier = Modifier.size(32.dp)
        )
      }

      Text(
        text = titleText,
        style = MaterialTheme.typography.titleLarge,
        fontWeight = FontWeight.Bold,
        color = TextPrimary,
        textAlign = TextAlign.Center
      )

      Text(
        text = connectionStatus.message.ifBlank { "Tap Scan to Connect below to pair with B5G-Connect Host" },
        style = MaterialTheme.typography.bodyMedium,
        color = statusColor,
        textAlign = TextAlign.Center
      )

      HorizontalDivider(color = BorderColor.copy(alpha = 0.6f))

      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp)
      ) {
        StatusMetricPill(
          label = "Synced Offers",
          value = connectionStatus.syncedOffersCount.toString(),
          accent = AccentTeal,
          modifier = Modifier.weight(1f)
        )
        StatusMetricPill(
          label = "Commands",
          value = connectionStatus.commandsReceivedCount.toString(),
          accent = PrimaryGreen,
          modifier = Modifier.weight(1f)
        )
      }

      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp)
      ) {
        OutlinedButton(
          onClick = onReconnectClick,
          enabled = !isConnecting,
          border = BorderStroke(1.dp, PrimaryGreen.copy(alpha = 0.6f)),
          modifier = Modifier
            .weight(1f)
            .heightIn(min = 48.dp)
            .testTag("b5g_reconnect_host_button")
        ) {
          Icon(Icons.Default.Refresh, contentDescription = null, tint = PrimaryGreen, modifier = Modifier.size(18.dp))
          Spacer(modifier = Modifier.width(6.dp))
          Text("Reconnect", color = PrimaryGreen, fontWeight = FontWeight.SemiBold, maxLines = 1)
        }
        OutlinedButton(
          onClick = onManualIpClick,
          enabled = !isConnecting,
          border = BorderStroke(1.dp, BorderColor),
          modifier = Modifier
            .weight(1f)
            .heightIn(min = 48.dp)
            .testTag("b5g_manual_ip_button")
        ) {
          Icon(Icons.Default.Edit, contentDescription = null, tint = AccentTeal, modifier = Modifier.size(18.dp))
          Spacer(modifier = Modifier.width(6.dp))
          Text("Enter IP", color = TextPrimary, fontWeight = FontWeight.SemiBold, maxLines = 1)
        }
      }

      Text(
        text = if (isConnected && connectionStatus.hostIp.isNotBlank()) {
          "Host: ${connectionStatus.hostIp}:${connectionStatus.port}"
        } else if (detectedGatewayIp.isNotBlank()) {
          "Wi-Fi Gateway: $detectedGatewayIp • ID: ${B5gRepository.deviceId}"
        } else {
          "Device ID: ${B5gRepository.deviceId}"
        },
        style = MaterialTheme.typography.labelSmall,
        fontFamily = FontFamily.Monospace,
        color = TextSecondary,
        textAlign = TextAlign.Center
      )
    }
  }
}

@Composable
private fun ManualHostIpDialog(
  initialIp: String,
  initialPort: Int,
  onDismiss: () -> Unit,
  onConnect: (String, Int) -> Unit
) {
  var ipInput by remember { mutableStateOf(initialIp) }
  var portInput by remember { mutableStateOf(initialPort.toString()) }

  AlertDialog(
    onDismissRequest = onDismiss,
    containerColor = DarkSurface,
    title = { Text("Enter Host IP", color = TextPrimary, fontWeight = FontWeight.Bold) },
    text = {
      Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
          text = "Check the Host Address shown on B5G-Connect Host's QR screen (e.g. 192.168.43.1).",
          style = MaterialTheme.typography.bodySmall,
          color = TextSecondary
        )
        OutlinedTextField(
          value = ipInput,
          onValueChange = { ipInput = it },
          label = { Text("Host IP Address") },
          singleLine = true,
          keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
          modifier = Modifier
            .fillMaxWidth()
            .testTag("b5g_manual_ip_input")
        )
        OutlinedTextField(
          value = portInput,
          onValueChange = { portInput = it.filter { ch -> ch.isDigit() } },
          label = { Text("Port") },
          singleLine = true,
          keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
          modifier = Modifier
            .fillMaxWidth()
            .testTag("b5g_manual_port_input")
        )
      }
    },
    confirmButton = {
      Button(
        onClick = {
          val cleanIp = ipInput.trim()
          val cleanPort = portInput.trim().toIntOrNull()?.takeIf { it in 1..65535 } ?: 8080
          onConnect(cleanIp, cleanPort)
        },
        colors = ButtonDefaults.buttonColors(containerColor = PrimaryGreen, contentColor = DarkBackground),
        modifier = Modifier.testTag("b5g_manual_connect_confirm")
      ) {
        Text("Connect", fontWeight = FontWeight.Bold)
      }
    },
    dismissButton = {
      TextButton(onClick = onDismiss) {
        Text("Cancel", color = TextSecondary)
      }
    }
  )
}

@Composable
private fun StatusMetricPill(
  label: String,
  value: String,
  accent: Color,
  modifier: Modifier = Modifier
) {
  Surface(
    shape = RoundedCornerShape(14.dp),
    color = DarkSurfaceVariant.copy(alpha = 0.85f),
    border = BorderStroke(1.dp, BorderColor),
    modifier = modifier
  ) {
    Column(
      modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
      Text(
        text = value,
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.Bold,
        color = accent
      )
      Text(
        text = label,
        style = MaterialTheme.typography.labelSmall,
        color = TextSecondary
      )
    }
  }
}

private val ScanGlowBrush = Brush.radialGradient(
  listOf(
    PrimaryGreen.copy(alpha = 0.24f),
    Color.Transparent
  )
)
private val ScanButtonBrush = Brush.linearGradient(
  listOf(PrimaryGreen, PrimaryGreenVariant)
)

@Composable
private fun ScanToConnectRoundButton(
  isConnecting: Boolean,
  onClick: () -> Unit,
  modifier: Modifier = Modifier
) {
  Box(
    modifier = modifier.size(144.dp),
    contentAlignment = Alignment.Center
  ) {
    Box(
      modifier = Modifier
        .size(144.dp)
        .clip(CircleShape)
        .background(ScanGlowBrush)
    )
    Surface(
      shape = CircleShape,
      color = PrimaryGreen,
      shadowElevation = 10.dp,
      border = BorderStroke(2.dp, AccentTeal.copy(alpha = 0.7f)),
      modifier = Modifier
        .size(124.dp)
        .clip(CircleShape)
        .clickable(
          enabled = !isConnecting,
          role = Role.Button,
          onClickLabel = "Scan to Connect",
          onClick = onClick
        )
        .testTag("b5g_scan_to_connect_button")
    ) {
      Column(
        modifier = Modifier
          .fillMaxSize()
          .background(ScanButtonBrush)
          .padding(12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
      ) {
        if (isConnecting) {
          CircularProgressIndicator(
            color = DarkBackground,
            strokeWidth = 3.dp,
            modifier = Modifier.size(30.dp)
          )
          Spacer(modifier = Modifier.height(6.dp))
          Text(
            text = "Connecting",
            color = DarkBackground,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center
          )
        } else {
          Icon(
            imageVector = Icons.Default.QrCodeScanner,
            contentDescription = "Scan to Connect",
            tint = DarkBackground,
            modifier = Modifier.size(34.dp)
          )
          Spacer(modifier = Modifier.height(6.dp))
          Text(
            text = "Scan to\nConnect",
            color = DarkBackground,
            fontSize = 13.sp,
            lineHeight = 15.sp,
            fontWeight = FontWeight.ExtraBold,
            textAlign = TextAlign.Center
          )
        }
      }
    }
  }
}

@Composable
private fun CloseScannerRoundButton(
  onClick: () -> Unit,
  modifier: Modifier = Modifier
) {
  Surface(
    shape = CircleShape,
    color = DarkSurfaceVariant,
    border = BorderStroke(1.5.dp, BorderColor),
    modifier = modifier
      .size(84.dp)
      .clip(CircleShape)
      .clickable(
        role = Role.Button,
        onClickLabel = "Close Scanner",
        onClick = onClick
      )
      .testTag("b5g_close_scanner_button")
  ) {
    Column(
      modifier = Modifier.fillMaxSize(),
      horizontalAlignment = Alignment.CenterHorizontally,
      verticalArrangement = Arrangement.Center
    ) {
      Icon(
        imageVector = Icons.Default.Close,
        contentDescription = "Close Scanner",
        tint = TextPrimary,
        modifier = Modifier.size(26.dp)
      )
      Spacer(modifier = Modifier.height(2.dp))
      Text(
        text = "Close",
        color = TextSecondary,
        fontSize = 11.sp,
        fontWeight = FontWeight.SemiBold
      )
    }
  }
}

@Composable
private fun QrScannerPreviewCard(
  onQrCredsScanned: (WifiQrCredentials) -> Unit,
  lifecycleOwner: androidx.lifecycle.LifecycleOwner
) {
  val context = LocalContext.current
  val executor = remember { Executors.newSingleThreadExecutor() }
  var boundCameraProvider by remember { mutableStateOf<ProcessCameraProvider?>(null) }

  DisposableEffect(Unit) {
    onDispose {
      try {
        boundCameraProvider?.unbindAll()
      } catch (_: Exception) {}
      executor.shutdownNow()
    }
  }

  Card(
    shape = RoundedCornerShape(20.dp),
    colors = CardDefaults.cardColors(containerColor = DarkSurface),
    border = BorderStroke(1.2.dp, PrimaryGreen.copy(alpha = 0.6f)),
    modifier = Modifier
      .widthIn(max = 520.dp)
      .fillMaxWidth()
  ) {
    Column(
      modifier = Modifier.padding(14.dp),
      verticalArrangement = Arrangement.spacedBy(10.dp),
      horizontalAlignment = Alignment.CenterHorizontally
    ) {
      Text(
        text = "Point camera at Host QR Code",
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.Bold,
        color = PrimaryGreen
      )
      Box(
        modifier = Modifier
          .fillMaxWidth()
          .height(250.dp)
          .clip(RoundedCornerShape(14.dp))
          .background(DarkSurfaceVariant)
      ) {
        @Suppress("DEPRECATION")
        AndroidView(
          factory = { ctx ->
            val previewView = PreviewView(ctx)
            val cameraProviderFuture = ProcessCameraProvider.getInstance(ctx)
            val reader = MultiFormatReader().apply {
              setHints(
                mapOf(
                  DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
                  DecodeHintType.TRY_HARDER to true,
                  DecodeHintType.CHARACTER_SET to "UTF-8"
                )
              )
            }
            var decodedOnce = false

            cameraProviderFuture.addListener({
              try {
                val cameraProvider = cameraProviderFuture.get()
                boundCameraProvider = cameraProvider
                val preview = Preview.Builder().build().also {
                  it.setSurfaceProvider(previewView.surfaceProvider)
                }
                val analyzer = ImageAnalysis.Builder()
                  .setTargetResolution(Size(1280, 720))
                  .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                  .build()
                analyzer.setAnalyzer(executor) { imageProxy ->
                  try {
                    if (!decodedOnce) {
                      val plane = imageProxy.planes[0]
                      val buffer = plane.buffer
                      val width = imageProxy.width
                      val height = imageProxy.height
                      val rowStride = plane.rowStride
                      val pixelStride = plane.pixelStride

                      val yBytes = if (rowStride == width && pixelStride == 1) {
                        ByteArray(buffer.remaining()).also { buffer.get(it) }
                      } else {
                        ByteArray(width * height).also { out ->
                          val rowBuf = ByteArray(rowStride)
                          for (row in 0 until height) {
                            buffer.position(row * rowStride)
                            val toRead = minOf(rowStride, buffer.remaining())
                            buffer.get(rowBuf, 0, toRead)
                            if (pixelStride == 1) {
                              System.arraycopy(rowBuf, 0, out, row * width, minOf(width, toRead))
                            } else {
                              for (col in 0 until width) {
                                val srcIdx = col * pixelStride
                                if (srcIdx < toRead) {
                                  out[row * width + col] = rowBuf[srcIdx]
                                }
                              }
                            }
                          }
                        }
                      }

                      val source = PlanarYUVLuminanceSource(
                        yBytes,
                        width,
                        height,
                        0,
                        0,
                        width,
                        height,
                        false
                      )
                      val decodedText = try {
                        reader.decodeWithState(BinaryBitmap(HybridBinarizer(source))).text
                      } catch (_: Exception) {
                        reader.reset()
                        reader.decodeWithState(BinaryBitmap(HybridBinarizer(source.invert()))).text
                      }
                      val creds = HotspotBridgeClient.parseWifiQrPayload(decodedText)
                      if (creds != null) {
                        decodedOnce = true
                        onQrCredsScanned(creds)
                      }
                    }
                  } catch (_: Exception) {
                  } finally {
                    reader.reset()
                    imageProxy.close()
                  }
                }
                cameraProvider.unbindAll()
                cameraProvider.bindToLifecycle(
                  lifecycleOwner,
                  CameraSelector.DEFAULT_BACK_CAMERA,
                  preview,
                  analyzer
                )
              } catch (_: Exception) {}
            }, ContextCompat.getMainExecutor(ctx))

            previewView
          },
          modifier = Modifier.fillMaxSize()
        )
      }
    }
  }
}
