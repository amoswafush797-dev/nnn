package com.b5g.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.net.wifi.WifiNetworkSpecifier
import android.os.Build
import com.b5g.model.ForwardedCommand
import com.b5g.model.OfferCategory
import com.b5g.model.OfferItem
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.ConnectionPool
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.Inet4Address
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

data class WifiQrCredentials(
  val ssid: String = "",
  val password: String = "",
  val hostIp: String? = null,
  val port: Int? = null,
  val candidateIps: List<String> = emptyList()
)

data class HostMaskedQuery(
  val id: String,
  val maskedPhone: String,
  val senderName: String,
  val txCode: String,
  val timestampMs: Long
)

data class HostRegisterResult(
  val ok: Boolean,
  val deviceId: String = "",
  val routing: String = "",
  val offersVersion: Long = 0L,
  val offers: List<OfferItem> = emptyList(),
  val maskedQueries: List<HostMaskedQuery> = emptyList(),
  val message: String = ""
)

data class HostPollResult(
  val ok: Boolean,
  val removed: Boolean = false,
  val commands: List<ForwardedCommand> = emptyList(),
  val offersVersion: Long = 0L,
  val offersUpdated: Boolean = false,
  val offers: List<OfferItem> = emptyList(),
  val maskedQueries: List<HostMaskedQuery> = emptyList(),
  val error: String = ""
)

data class HostOfferSyncResult(
  val ok: Boolean,
  val offersVersion: Long = 0L,
  val offers: List<OfferItem> = emptyList(),
  val appliedUpsertIds: List<String> = emptyList(),
  val appliedDeleteIds: List<String> = emptyList(),
  val error: String = ""
)

object HotspotBridgeClient {
  private val IPV4_REGEX = Regex("^((25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)\\.){3}(25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)$")

  private val httpClient: OkHttpClient = OkHttpClient.Builder()
    .connectionPool(ConnectionPool(4, 30, TimeUnit.SECONDS))
    .connectTimeout(1200, TimeUnit.MILLISECONDS)
    .readTimeout(2000, TimeUnit.MILLISECONDS)
    .writeTimeout(1200, TimeUnit.MILLISECONDS)
    .retryOnConnectionFailure(true)
    .build()

  @Volatile
  private var cachedWifiNetwork: Network? = null

  @Volatile
  private var cachedWifiClient: OkHttpClient? = null

  @Volatile
  private var activeWifiCallback: ConnectivityManager.NetworkCallback? = null

  fun isValidIpv4(ip: String?): Boolean {
    val clean = ip?.trim().orEmpty()
    return clean.isNotEmpty() && IPV4_REGEX.matches(clean) && clean != "0.0.0.0"
  }

  fun inferSubnetGatewayIp(localIpv4: String?): String? {
    val clean = localIpv4?.trim().orEmpty()
    if (!isValidIpv4(clean)) return null
    val parts = clean.split(".")
    if (parts.size != 4) return null
    val candidate = "${parts[0]}.${parts[1]}.${parts[2]}.1"
    return if (candidate == clean) null else candidate
  }

  @Suppress("DEPRECATION")
  fun findWifiNetwork(context: Context): Network? {
    return try {
      val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return null
      val cached = cachedWifiNetwork
      if (cached != null && cm.getNetworkCapabilities(cached)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true) {
        return cached
      }
      val active = cm.activeNetwork
      if (active != null && cm.getNetworkCapabilities(active)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true) {
        return active
      }
      cm.allNetworks.firstOrNull { net ->
        cm.getNetworkCapabilities(net)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
      }
    } catch (_: Exception) {
      null
    }
  }

  private fun clientForContext(context: Context?): OkHttpClient {
    if (context == null) return httpClient
    val wifiNet = findWifiNetwork(context) ?: return httpClient
    val existingNet = cachedWifiNetwork
    val existingClient = cachedWifiClient
    if (existingNet == wifiNet && existingClient != null) return existingClient
    return try {
      val bound = httpClient.newBuilder()
        .socketFactory(wifiNet.socketFactory)
        .build()
      cachedWifiNetwork = wifiNet
      cachedWifiClient = bound
      bound
    } catch (_: Exception) {
      httpClient
    }
  }

  fun releaseBoundWifiRequest(context: Context) {
    val cb = activeWifiCallback ?: return
    activeWifiCallback = null
    try {
      val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
      cm?.unregisterNetworkCallback(cb)
    } catch (_: Exception) {}
    cachedWifiNetwork = null
    cachedWifiClient = null
  }

  suspend fun connectToWifiIfNeededAndBind(
    context: Context,
    ssid: String,
    password: String,
    timeoutMs: Long = 10_000L
  ): Network? {
    val cleanSsid = ssid.trim()
    if (cleanSsid.isBlank() || Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
      return null
    }
    val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
      ?: return null

    releaseBoundWifiRequest(context)

    val specifierBuilder = WifiNetworkSpecifier.Builder().setSsid(cleanSsid)
    if (password.isNotBlank()) {
      specifierBuilder.setWpa2Passphrase(password)
    }
    val request = NetworkRequest.Builder()
      .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
      .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
      .setNetworkSpecifier(specifierBuilder.build())
      .build()

    return withTimeoutOrNull(timeoutMs) {
      suspendCancellableCoroutine { cont ->
        val callback = object : ConnectivityManager.NetworkCallback() {
          override fun onAvailable(network: Network) {
            cachedWifiNetwork = network
            try {
              cachedWifiClient = httpClient.newBuilder()
                .socketFactory(network.socketFactory)
                .build()
            } catch (_: Exception) {}
            if (cont.isActive) cont.resume(network)
          }

          override fun onUnavailable() {
            if (cont.isActive) cont.resume(null)
          }

          override fun onLost(network: Network) {
            if (cachedWifiNetwork == network) {
              cachedWifiNetwork = null
              cachedWifiClient = null
            }
          }
        }
        activeWifiCallback = callback
        try {
          cm.requestNetwork(request, callback)
        } catch (_: Exception) {
          activeWifiCallback = null
          if (cont.isActive) cont.resume(null)
        }
        cont.invokeOnCancellation {
          if (cont.isCancelled) {
            try {
              cm.unregisterNetworkCallback(callback)
              if (activeWifiCallback === callback) activeWifiCallback = null
            } catch (_: Exception) {}
          }
        }
      }
    }
  }

  private fun unescapeWifiField(value: String): String {
    val sb = StringBuilder(value.length)
    var i = 0
    while (i < value.length) {
      val ch = value[i]
      if (ch == '\\' && i + 1 < value.length) {
        sb.append(value[i + 1])
        i += 2
      } else {
        sb.append(ch)
        i++
      }
    }
    return sb.toString()
  }

  private fun splitEscapedTokens(body: String): List<String> {
    val result = mutableListOf<String>()
    val current = StringBuilder()
    var escaped = false
    for (ch in body) {
      if (escaped) {
        current.append('\\').append(ch)
        escaped = false
      } else if (ch == '\\') {
        escaped = true
      } else if (ch == ';') {
        result.add(current.toString())
        current.clear()
      } else {
        current.append(ch)
      }
    }
    if (current.isNotEmpty()) result.add(current.toString())
    return result
  }

  fun parseWifiQrPayload(raw: String): WifiQrCredentials? {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return null

    // 1. Standard WIFI: QR with optional B5G Host IP / Port / IPs extensions
    if (trimmed.startsWith("WIFI:", ignoreCase = true)) {
      val body = trimmed.substringAfter(":")
      val tokens = splitEscapedTokens(body)
      var ssid = ""
      var password = ""
      var hostIp: String? = null
      var port: Int? = null
      val extraIps = mutableListOf<String>()
      for (token in tokens) {
        when {
          token.startsWith("S:", ignoreCase = true) -> ssid = unescapeWifiField(token.substring(2)).trim()
          token.startsWith("P:", ignoreCase = true) -> password = unescapeWifiField(token.substring(2))
          token.startsWith("H:", ignoreCase = true) -> hostIp = token.substring(2).trim().takeIf { isValidIpv4(it) }
          token.startsWith("PORT:", ignoreCase = true) -> port = token.substring(5).trim().toIntOrNull()?.takeIf { it in 1..65535 }
          token.startsWith("IPS:", ignoreCase = true) -> {
            token.substring(4).split(",").map { it.trim() }.filter { isValidIpv4(it) }.forEach { extraIps.add(it) }
          }
        }
      }
      val allIps = (listOfNotNull(hostIp) + extraIps).distinct()
      val effectiveHost = hostIp ?: allIps.firstOrNull()
      if (ssid.isNotBlank() || effectiveHost != null) {
        return WifiQrCredentials(
          ssid = ssid,
          password = password,
          hostIp = effectiveHost,
          port = port,
          candidateIps = allIps
        )
      }
    }

    // 2. B5G://connect?host=...&port=...&ips=...&ssid=...&pass=...
    if (trimmed.startsWith("b5g://", ignoreCase = true)) {
      try {
        val uri = URI(trimmed)
        val params = parseQueryParams(uri.rawQuery.orEmpty())
        val hostParam = params["host"]?.trim()?.takeIf { isValidIpv4(it) }
          ?: uri.host?.trim()?.takeIf { isValidIpv4(it) }
        val portParam = params["port"]?.trim()?.toIntOrNull()?.takeIf { it in 1..65535 }
          ?: uri.port.takeIf { it in 1..65535 }
        val ipsParam = params["ips"].orEmpty()
          .split(",")
          .map { it.trim() }
          .filter { isValidIpv4(it) }
        val allIps = (listOfNotNull(hostParam) + ipsParam).distinct()
        val effectiveHost = hostParam ?: allIps.firstOrNull()
        val ssid = params["ssid"].orEmpty().trim()
        val pass = params["pass"].orEmpty()
        if (effectiveHost != null || ssid.isNotBlank()) {
          return WifiQrCredentials(
            ssid = ssid,
            password = pass,
            hostIp = effectiveHost,
            port = portParam,
            candidateIps = allIps
          )
        }
      } catch (_: Exception) {}
    }

    // 3. JSON payload {"hostIp":"192.168.43.1","port":8080,"ssid":"...","password":"..."}
    if (trimmed.startsWith("{")) {
      try {
        val obj = JSONObject(trimmed)
        val hostIp = (obj.optString("hostIp").ifBlank { obj.optString("ip") })
          .trim().takeIf { isValidIpv4(it) }
        val port = obj.optInt("port", 0).takeIf { it in 1..65535 }
        val ssid = obj.optString("ssid", "").trim()
        val pass = obj.optString("password", obj.optString("pass", ""))
        val ipsArr = obj.optJSONArray("ips")
        val ips = mutableListOf<String>()
        if (ipsArr != null) {
          for (i in 0 until ipsArr.length()) {
            val v = ipsArr.optString(i, "").trim()
            if (isValidIpv4(v)) ips.add(v)
          }
        }
        val allIps = (listOfNotNull(hostIp) + ips).distinct()
        val effectiveHost = hostIp ?: allIps.firstOrNull()
        if (effectiveHost != null || ssid.isNotBlank()) {
          return WifiQrCredentials(
            ssid = ssid,
            password = pass,
            hostIp = effectiveHost,
            port = port,
            candidateIps = allIps
          )
        }
      } catch (_: Exception) {}
    }

    // 4. http://ip[:port], https://ip[:port], or plain ip[:port]
    val stripped = trimmed
      .removePrefix("http://")
      .removePrefix("https://")
      .substringBefore("/")
      .trim()
    val ipPart = stripped.substringBefore(":").trim()
    val portPart = stripped.substringAfter(":", "").trim().toIntOrNull()?.takeIf { it in 1..65535 }
    if (isValidIpv4(ipPart)) {
      return WifiQrCredentials(
        ssid = "",
        password = "",
        hostIp = ipPart,
        port = portPart,
        candidateIps = listOf(ipPart)
      )
    }

    return null
  }

  private fun parseQueryParams(rawQuery: String): Map<String, String> {
    if (rawQuery.isBlank()) return emptyMap()
    return rawQuery.split("&").mapNotNull { pair ->
      val idx = pair.indexOf("=")
      if (idx > 0) {
        try {
          val k = URLDecoder.decode(pair.substring(0, idx), "UTF-8")
          val v = URLDecoder.decode(pair.substring(idx + 1), "UTF-8")
          k to v
        } catch (_: Exception) {
          null
        }
      } else null
    }.toMap()
  }

  private fun extractWifiLinkGateways(linkProps: LinkProperties?): List<String> {
    if (linkProps == null) return emptyList()
    val result = mutableListOf<String>()
    // 1. Default route gateways first, then any route gateway
    val defaultGateways = mutableListOf<String>()
    val otherGateways = mutableListOf<String>()
    for (route in linkProps.routes) {
      val gw = route.gateway
      if (gw is Inet4Address) {
        val host = gw.hostAddress
        if (isValidIpv4(host)) {
          if (route.isDefaultRoute) defaultGateways.add(host!!) else otherGateways.add(host!!)
        }
      }
    }
    result.addAll(defaultGateways)
    result.addAll(otherGateways)

    // 2. DHCP Server Address (Android 11+) — often exact hotspot host IP
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
      val dhcpServer = linkProps.dhcpServerAddress
      if (dhcpServer is Inet4Address && isValidIpv4(dhcpServer.hostAddress)) {
        result.add(dhcpServer.hostAddress!!)
      }
    }

    // 3. Inferred .1 gateway from device's own Wi-Fi IPv4 address (handles Android hotspots without default route)
    for (linkAddr in linkProps.linkAddresses) {
      val addr = linkAddr.address
      if (addr is Inet4Address && !addr.isLoopbackAddress) {
        inferSubnetGatewayIp(addr.hostAddress)?.let { result.add(it) }
      }
    }

    return result.distinct()
  }

  @Suppress("DEPRECATION")
  fun detectHotspotGatewayIp(context: Context): String {
    try {
      val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
      val wifiNet = findWifiNetwork(context) ?: cm?.activeNetwork
      val linkProps = if (wifiNet != null) cm?.getLinkProperties(wifiNet) else null
      val wifiGateways = extractWifiLinkGateways(linkProps)
      if (wifiGateways.isNotEmpty()) {
        return wifiGateways.first()
      }
    } catch (_: Exception) {}

    try {
      val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
      val gwInt = wm?.dhcpInfo?.gateway ?: 0
      if (gwInt != 0) {
        val ip = "${gwInt and 0xff}.${gwInt shr 8 and 0xff}.${gwInt shr 16 and 0xff}.${gwInt shr 24 and 0xff}"
        if (isValidIpv4(ip)) return ip
      }
      val srvInt = wm?.dhcpInfo?.serverAddress ?: 0
      if (srvInt != 0) {
        val ip = "${srvInt and 0xff}.${srvInt shr 8 and 0xff}.${srvInt shr 16 and 0xff}.${srvInt shr 24 and 0xff}"
        if (isValidIpv4(ip)) return ip
      }
    } catch (_: Exception) {}

    return "192.168.43.1"
  }

  @Suppress("DEPRECATION")
  fun detectCandidateHostIps(
    context: Context,
    primaryHostIp: String? = null,
    extraIps: List<String> = emptyList(),
    savedHostIp: String? = null
  ): List<String> {
    val candidates = mutableListOf<String>()
    if (isValidIpv4(primaryHostIp)) candidates.add(primaryHostIp!!.trim())
    extraIps.filter { isValidIpv4(it) }.forEach { candidates.add(it.trim()) }

    try {
      val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
      val wifiNet = findWifiNetwork(context)
      if (wifiNet != null) {
        candidates.addAll(extractWifiLinkGateways(cm?.getLinkProperties(wifiNet)))
      }
    } catch (_: Exception) {}

    try {
      val wm = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
      val dhcp = wm?.dhcpInfo
      if (dhcp != null) {
        listOf(dhcp.gateway, dhcp.serverAddress).forEach { ipInt ->
          if (ipInt != 0) {
            val ip = "${ipInt and 0xff}.${ipInt shr 8 and 0xff}.${ipInt shr 16 and 0xff}.${ipInt shr 24 and 0xff}"
            if (isValidIpv4(ip)) candidates.add(ip)
          }
        }
      }
    } catch (_: Exception) {}

    if (isValidIpv4(savedHostIp)) candidates.add(savedHostIp!!.trim())
    candidates.add("192.168.43.1")
    return candidates.distinct()
  }

  private fun parseJsonObjectSafely(raw: String): Pair<JSONObject?, String?> {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) {
      return null to "Empty response from host"
    }
    if (!trimmed.startsWith("{")) {
      return null to "Non-B5G device responded at this IP (HTML/text instead of JSON). Confirm Host app is running and both phones share the same Hotspot/Wi-Fi."
    }
    return try {
      JSONObject(trimmed) to null
    } catch (e: Exception) {
      null to (e.localizedMessage ?: "Invalid JSON response")
    }
  }

  fun registerWithHost(
    hostIp: String,
    port: Int,
    deviceId: String,
    deviceName: String,
    b5gPortalEnabled: Boolean = false,
    context: Context? = null
  ): HostRegisterResult {
    val encodedId = URLEncoder.encode(deviceId, "UTF-8")
    val encodedName = URLEncoder.encode(deviceName, "UTF-8")
    val url = "http://$hostIp:$port/register?deviceId=$encodedId&name=$encodedName&b5gPortal=$b5gPortalEnabled"
    return try {
      val req = Request.Builder().url(url).get().build()
      clientForContext(context).newCall(req).execute().use { resp ->
        val body = resp.body?.string().orEmpty()
        if (!resp.isSuccessful || body.isBlank()) {
          HostRegisterResult(ok = false, message = "HTTP ${resp.code}")
        } else {
          parseRegisterResponseJson(body)
        }
      }
    } catch (e: Exception) {
      HostRegisterResult(ok = false, message = e.localizedMessage ?: "Host unreachable")
    }
  }

  fun pollHost(
    hostIp: String,
    port: Int,
    deviceId: String,
    deviceName: String,
    offersVersion: Long,
    b5gPortalEnabled: Boolean = false,
    context: Context? = null
  ): HostPollResult {
    val encodedId = URLEncoder.encode(deviceId, "UTF-8")
    val encodedName = URLEncoder.encode(deviceName, "UTF-8")
    val url = "http://$hostIp:$port/poll?deviceId=$encodedId&name=$encodedName&offersVersion=$offersVersion&b5gPortal=$b5gPortalEnabled"
    return try {
      val req = Request.Builder().url(url).get().build()
      clientForContext(context).newCall(req).execute().use { resp ->
        val body = resp.body?.string().orEmpty()
        if (!resp.isSuccessful || body.isBlank()) {
          HostPollResult(ok = false, error = "HTTP ${resp.code}")
        } else {
          parsePollResponseJson(body)
        }
      }
    } catch (e: Exception) {
      HostPollResult(ok = false, error = e.localizedMessage ?: "Host unreachable")
    }
  }

  data class HostMaskTriggerResult(
    val ok: Boolean,
    val resolvedCount: Int = 0,
    val error: String = ""
  )

  fun reportMaskTriggerToHost(
    hostIp: String,
    port: Int,
    deviceId: String,
    phones: List<String>,
    triggerText: String,
    isExplicit: Boolean,
    source: String,
    timestampMs: Long,
    context: Context? = null
  ): HostMaskTriggerResult {
    if (hostIp.isBlank() || phones.isEmpty()) {
      return HostMaskTriggerResult(ok = false, error = "Missing host IP or phones")
    }
    val encodedId = URLEncoder.encode(deviceId, "UTF-8")
    val encodedPhones = URLEncoder.encode(phones.joinToString(","), "UTF-8")
    val encodedText = URLEncoder.encode(triggerText.take(240), "UTF-8")
    val encodedSource = URLEncoder.encode(source, "UTF-8")
    val url = "http://$hostIp:$port/masked-trigger?deviceId=$encodedId&phones=$encodedPhones&text=$encodedText&isExplicit=$isExplicit&source=$encodedSource&ts=$timestampMs"
    return try {
      val req = Request.Builder().url(url).get().build()
      clientForContext(context).newCall(req).execute().use { resp ->
        val body = resp.body?.string().orEmpty()
        if (!resp.isSuccessful || body.isBlank()) {
          HostMaskTriggerResult(ok = false, error = "HTTP ${resp.code}")
        } else {
          val (obj, err) = parseJsonObjectSafely(body)
          if (obj == null) {
            HostMaskTriggerResult(ok = false, error = err ?: "Invalid host response")
          } else {
            HostMaskTriggerResult(
              ok = obj.optBoolean("ok", false),
              resolvedCount = obj.optInt("resolvedCount", 0),
              error = obj.optString("error", "")
            )
          }
        }
      }
    } catch (e: Exception) {
      HostMaskTriggerResult(ok = false, error = e.localizedMessage ?: "Host unreachable")
    }
  }

  data class HostResolveMaskedResult(
    val ok: Boolean,
    val resolved: Boolean = false,
    val error: String = ""
  )

  fun reportResolvedMaskedToHost(
    hostIp: String,
    port: Int,
    deviceId: String,
    messageId: String,
    resolvedPhone: String,
    source: String,
    context: Context? = null
  ): HostResolveMaskedResult {
    if (hostIp.isBlank() || messageId.isBlank() || resolvedPhone.isBlank()) {
      return HostResolveMaskedResult(ok = false, error = "Missing resolve parameters")
    }
    val encodedId = URLEncoder.encode(deviceId, "UTF-8")
    val encodedMsgId = URLEncoder.encode(messageId, "UTF-8")
    val encodedPhone = URLEncoder.encode(resolvedPhone, "UTF-8")
    val encodedSource = URLEncoder.encode(source, "UTF-8")
    val url = "http://$hostIp:$port/resolve-masked?deviceId=$encodedId&messageId=$encodedMsgId&phone=$encodedPhone&source=$encodedSource"
    return try {
      val req = Request.Builder().url(url).get().build()
      clientForContext(context).newCall(req).execute().use { resp ->
        val body = resp.body?.string().orEmpty()
        if (!resp.isSuccessful || body.isBlank()) {
          HostResolveMaskedResult(ok = false, error = "HTTP ${resp.code}")
        } else {
          val (obj, err) = parseJsonObjectSafely(body)
          if (obj == null) {
            HostResolveMaskedResult(ok = false, error = err ?: "Invalid host response")
          } else {
            HostResolveMaskedResult(
              ok = obj.optBoolean("ok", false),
              resolved = obj.optBoolean("resolved", false),
              error = obj.optString("error", "")
            )
          }
        }
      }
    } catch (e: Exception) {
      HostResolveMaskedResult(ok = false, error = e.localizedMessage ?: "Host unreachable")
    }
  }

  private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

  fun serializeOfferJson(offer: OfferItem): JSONObject {
    return JSONObject().apply {
      put("id", offer.id)
      put("name", offer.name)
      put("category", offer.category.name)
      put("triggerAmount", offer.triggerAmount)
      put("ussdCode", offer.ussdCode)
      put("isAdvanced", offer.isAdvanced)
      put("limitActiveHours", offer.limitActiveHours)
      put("startTime", offer.startTime)
      put("endTime", offer.endTime)
    }
  }

  fun buildOfferSyncPayloadJson(
    deviceId: String,
    upserts: List<OfferItem>,
    deletes: List<String>
  ): JSONObject {
    return JSONObject().apply {
      put("deviceId", deviceId)
      put("upserts", JSONArray().apply { upserts.forEach { put(serializeOfferJson(it)) } })
      put("deletes", JSONArray().apply { deletes.forEach { put(it) } })
    }
  }

  fun parseOfferSyncResponseJson(rawJson: String): HostOfferSyncResult {
    val (obj, err) = parseJsonObjectSafely(rawJson)
    if (obj == null) {
      return HostOfferSyncResult(ok = false, error = err ?: "Invalid offer sync response")
    }
    val ok = obj.optBoolean("ok", false)
    val offers = if (obj.has("offers")) parseOffersJsonArray(obj.optJSONArray("offers")) else emptyList()
    val appliedUpserts = mutableListOf<String>()
    obj.optJSONArray("appliedUpserts")?.let { arr ->
      for (i in 0 until arr.length()) {
        val v = arr.optString(i, "").trim()
        if (v.isNotEmpty()) appliedUpserts.add(v)
      }
    }
    val appliedDeletes = mutableListOf<String>()
    obj.optJSONArray("appliedDeletes")?.let { arr ->
      for (i in 0 until arr.length()) {
        val v = arr.optString(i, "").trim()
        if (v.isNotEmpty()) appliedDeletes.add(v)
      }
    }
    return HostOfferSyncResult(
      ok = ok,
      offersVersion = obj.optLong("offersVersion", 0L),
      offers = offers,
      appliedUpsertIds = appliedUpserts,
      appliedDeleteIds = appliedDeletes,
      error = obj.optString("error", "")
    )
  }

  fun syncOffersToHost(
    hostIp: String,
    port: Int,
    deviceId: String,
    upserts: List<OfferItem>,
    deletes: List<String>,
    context: Context? = null
  ): HostOfferSyncResult {
    if (hostIp.isBlank()) return HostOfferSyncResult(ok = false, error = "Missing Host IP")
    if (upserts.isEmpty() && deletes.isEmpty()) return HostOfferSyncResult(ok = true)
    val payload = buildOfferSyncPayloadJson(deviceId, upserts, deletes).toString()
    val encodedId = URLEncoder.encode(deviceId, "UTF-8")
    val url = "http://$hostIp:$port/offer-sync?deviceId=$encodedId"
    return try {
      val req = Request.Builder()
        .url(url)
        .post(payload.toRequestBody(JSON_MEDIA_TYPE))
        .build()
      clientForContext(context).newCall(req).execute().use { resp ->
        val body = resp.body?.string().orEmpty()
        if (!resp.isSuccessful || body.isBlank()) {
          HostOfferSyncResult(ok = false, error = "HTTP ${resp.code}")
        } else {
          parseOfferSyncResponseJson(body)
        }
      }
    } catch (e: Exception) {
      HostOfferSyncResult(ok = false, error = e.localizedMessage ?: "Host unreachable")
    }
  }

  fun notifyDisconnect(
    hostIp: String,
    port: Int,
    deviceId: String,
    context: Context? = null
  ): Boolean {
    val cleanIp = hostIp.trim()
    val cleanId = deviceId.trim()
    if (cleanIp.isEmpty() || cleanId.isEmpty()) return false
    return try {
      val encId = URLEncoder.encode(cleanId, "UTF-8")
      val url = "http://$cleanIp:$port/disconnect?deviceId=$encId"
      val req = Request.Builder().url(url).get().build()
      val fastClient = clientForContext(context).newBuilder()
        .connectTimeout(400, TimeUnit.MILLISECONDS)
        .readTimeout(400, TimeUnit.MILLISECONDS)
        .writeTimeout(400, TimeUnit.MILLISECONDS)
        .retryOnConnectionFailure(false)
        .build()
      fastClient.newCall(req).execute().use { resp -> resp.isSuccessful }
    } catch (_: Exception) {
      false
    }
  }

  fun parseRegisterResponseJson(rawJson: String): HostRegisterResult {
    val (obj, err) = parseJsonObjectSafely(rawJson)
    if (obj == null) {
      return HostRegisterResult(ok = false, message = err ?: "Invalid response")
    }
    val service = obj.optString("service", "")
    if (service.isNotBlank() && !service.equals("B5G-Connect", ignoreCase = true)) {
      return HostRegisterResult(ok = false, message = "Different service ($service) at this IP")
    }
    if (!obj.has("ok")) {
      return HostRegisterResult(ok = false, message = "Unexpected JSON response (not B5G-Connect Host)")
    }
    val ok = obj.optBoolean("ok", false)
    val offers = parseOffersJsonArray(obj.optJSONArray("offers"))
    val maskedQueries = parseMaskedQueriesJsonArray(obj.optJSONArray("maskedQueries"))
    return HostRegisterResult(
      ok = ok,
      deviceId = obj.optString("deviceId", ""),
      routing = obj.optString("routing", "All Offers"),
      offersVersion = obj.optLong("offersVersion", 0L),
      offers = offers,
      maskedQueries = maskedQueries,
      message = obj.optString("message", "")
    )
  }

  fun parsePollResponseJson(rawJson: String): HostPollResult {
    val (obj, err) = parseJsonObjectSafely(rawJson)
    if (obj == null) {
      return HostPollResult(ok = false, error = err ?: "Invalid poll payload")
    }
    val ok = obj.optBoolean("ok", false)
    val removed = obj.optBoolean("removed", false)
    val cmds = parseCommandsJsonArray(obj.optJSONArray("commands"))
    val offersUpdated = obj.optBoolean("offersUpdated", false)
    val offers = if (offersUpdated || obj.has("offers")) {
      parseOffersJsonArray(obj.optJSONArray("offers"))
    } else {
      emptyList()
    }
    val maskedQueries = parseMaskedQueriesJsonArray(obj.optJSONArray("maskedQueries"))
    return HostPollResult(
      ok = ok,
      removed = removed,
      commands = cmds,
      offersVersion = obj.optLong("offersVersion", 0L),
      offersUpdated = offersUpdated,
      offers = offers,
      maskedQueries = maskedQueries,
      error = obj.optString("error", "")
    )
  }

  fun parseMaskedQueriesJsonArray(arr: JSONArray?): List<HostMaskedQuery> {
    if (arr == null) return emptyList()
    val list = mutableListOf<HostMaskedQuery>()
    for (i in 0 until arr.length()) {
      val obj = arr.optJSONObject(i) ?: continue
      val id = obj.optString("id", "").trim()
      if (id.isBlank()) continue
      list.add(
        HostMaskedQuery(
          id = id,
          maskedPhone = obj.optString("maskedPhone", ""),
          senderName = obj.optString("senderName", ""),
          txCode = obj.optString("txCode", ""),
          timestampMs = obj.optLong("timestampMs", 0L)
        )
      )
    }
    return list
  }

  fun parseCommandsJsonArray(arr: JSONArray?): List<ForwardedCommand> {
    if (arr == null) return emptyList()
    val list = mutableListOf<ForwardedCommand>()
    for (i in 0 until arr.length()) {
      val item = arr.optJSONObject(i) ?: continue
      val catStr = item.optString("offerCategory", "")
      val category = catStr.takeIf { it.isNotBlank() }?.let {
        try {
          OfferCategory.valueOf(it.uppercase())
        } catch (_: Exception) {
          null
        }
      }
      val fullMsg = item.optString("fullMessage", "").ifBlank {
        item.optString("body", "").ifBlank { item.optString("message", "") }
      }
      list.add(
        ForwardedCommand(
          id = item.optString("id", ""),
          txCode = item.optString("txCode", ""),
          offerName = item.optString("offerName", ""),
          ussdCommand = item.optString("ussdCommand", ""),
          customerPhone = item.optString("customerPhone", ""),
          amount = item.optDouble("amount", 0.0),
          sender = item.optString("sender", ""),
          timestampMs = item.optLong("timestampMs", System.currentTimeMillis()),
          offerId = item.optString("offerId", "").takeIf { it.isNotBlank() },
          offerCategory = category,
          fullMessage = fullMsg,
          isAdvanced = item.optBoolean("isAdvanced", false)
        )
      )
    }
    return list
  }

  fun parseOffersJsonArray(arr: JSONArray?): List<OfferItem> {
    if (arr == null) return emptyList()
    val list = mutableListOf<OfferItem>()
    for (i in 0 until arr.length()) {
      val obj = arr.optJSONObject(i) ?: continue
      val catStr = obj.optString("category", "DATA")
      val category = try {
        OfferCategory.valueOf(catStr.uppercase())
      } catch (_: Exception) {
        OfferCategory.DATA
      }
      list.add(
        OfferItem(
          id = obj.optString("id", "host_$i"),
          name = obj.optString("name", "Offer"),
          category = category,
          triggerAmount = obj.optDouble("triggerAmount", 0.0),
          ussdCode = obj.optString("ussdCode", ""),
          isAdvanced = obj.optBoolean("isAdvanced", false),
          limitActiveHours = obj.optBoolean("limitActiveHours", false),
          startTime = obj.optString("startTime", "07:00 AM"),
          endTime = obj.optString("endTime", "07:00 PM")
        )
      )
    }
    return list
  }
}
