package edu.sbit.attendance

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Looper
import android.provider.Settings
import android.webkit.JavascriptInterface
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject
import java.net.NetworkInterface
import kotlin.math.max

class SbitSecurityBridge(
    private val context: Context,
    private val onSecurityStateChanged: (() -> Unit)? = null,
    private val onRequestSecurityPermissions: (() -> Unit)? = null
) {

    private val knownSpoofPackageTokens = listOf(
        "locaedit",
        "fakegps",
        "fake.gps",
        "mocklocation",
        "mock.location",
        "gps.emulator",
        "gpsemulator",
        "flygps",
        "lockito",
        "lexa.fakegps",
        "incorporateapps.fakegps",
        "theappninjas.fakegpsjoystick",
        "rosteam.gpsemulator",
        "gsmartstudio.fakegps",
        "newapphorizons.fakegps",
        "pe.fakegpsrun",
        "ltp.pro.fakelocation",
        "deniu.mocklocation",
        "a1024bytes.mockloc",
        "crazydog.fakegps",
        "spoof.gps",
        "gpsspoofer",
        "locationchanger",
        "anywhere.gps",
        "hola.fake"
    )

    private val knownSpoofLabelTokens = listOf(
        "locaedit",
        "fake gps",
        "mock location",
        "gps emulator",
        "gps joystick",
        "gps spoofer",
        "location changer",
        "fly gps",
        "lockito"
    )

    private val knownVpnPackageTokens = listOf(
        "nordvpn",
        "turbovpn",
        "free.vpn.unblock",
        "supervpn",
        "protonvpn",
        "ch.protonvpn",
        "cloudflare.onedotonedotonedotone",
        "psiphon",
        "surfshark",
        "expressvpn",
        "tailscale",
        "wireguard",
        "openvpn",
        "thundervpn",
        "fast.secure.vpn",
        "hola.org",
        "windscribe",
        "mullvad",
        "cyberghost",
        "tunnelbear",
        "ipvanish",
        "hotspotshield",
        "betternet",
        "ultrasurf",
        "lantern",
        "adguard.vpn",
        "orbot",
        "torproject",
        "urbanvpn",
        "tomato.vpn",
        "snapvpn",
        "hideme",
        "zerotier",
        "nekobox",
        "v2ray",
        "xray",
        "singbox",
        "sing.box",
        "clash",
        "shadowsocks",
        "outline",
        "nthlink",
        "privado",
        "atlasvpn",
        "octohide",
        "vpn.lat",
        "vpnify",
        "x.vpn",
        "xvpn",
        "secure.vpn",
        "1dot1dot1dot1"
    )

    private val knownVpnLabelTokens = listOf(
        "nordvpn",
        "turbo vpn",
        "supervpn",
        "super vpn",
        "proton vpn",
        "protonvpn",
        "1.1.1.1",
        "warp",
        "psiphon",
        "surfshark",
        "expressvpn",
        "tailscale",
        "wireguard",
        "openvpn",
        "thunder vpn",
        "hola vpn",
        "windscribe",
        "mullvad",
        "cyberghost",
        "tunnelbear",
        "ipvanish",
        "hotspot shield",
        "betternet",
        "ultrasurf",
        "orbot",
        "urban vpn",
        "tomato vpn",
        "snap vpn",
        "secure vpn",
        "hide.me",
        "v2ray",
        "nekobox",
        "sing-box",
        "shadowsocks",
        "outline vpn",
        "vpnify",
        "octohide",
        "x-vpn"
    )

    private val benignSystemPackagePrefixes = listOf(
        "com.android.",
        "android",
        "com.google.android.",
        "com.samsung.",
        "com.sec.",
        "com.qualcomm.",
        "com.mediatek.",
        "com.miui.",
        "com.xiaomi.",
        "com.coloros.",
        "com.oplus.",
        "com.oppo.",
        "com.vivo.",
        "com.oneplus."
    )

    @Volatile
    private var locationMonitoringActive = false
    @Volatile
    private var lastValidLocation: Location? = null
    @Volatile
    private var lastLocationTimestampMs: Long = 0L
    @Volatile
    private var liveMockDetected: Boolean = false
    @Volatile
    private var liveLocationJumpDetected: Boolean = false
    @Volatile
    private var liveLocationJumpAtMs: Long = 0L
    @Volatile
    private var liveLocationSpoofReason: String? = null

    private val liveLocationListener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            handleLiveLocationUpdate(location)
        }

        override fun onProviderEnabled(provider: String) {}
        override fun onProviderDisabled(provider: String) {}
        @Deprecated("Deprecated in Java")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
    }

    private fun isLocationFlaggedMock(loc: Location): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            loc.isMock
        } else {
            @Suppress("DEPRECATION")
            loc.isFromMockProvider
        }
    }

    private fun handleLiveLocationUpdate(loc: Location) {
        val nowMs = System.currentTimeMillis()
        if (isLocationFlaggedMock(loc)) {
            val changed = !liveMockDetected
            liveMockDetected = true
            liveLocationJumpAtMs = nowMs
            liveLocationSpoofReason = "Android OS flagged live GPS coordinate from ${loc.provider ?: "location"} as a Mock Location."
            if (changed) onSecurityStateChanged?.invoke()
            return
        }

        val prev = lastValidLocation
        val prevTime = lastLocationTimestampMs
        if (prev != null && prevTime > 0L) {
            val dtSec = max(0.5, (nowMs - prevTime) / 1000.0)
            val jumpMeters = prev.distanceTo(loc)
            val speedMetersPerSec = jumpMeters / dtSec
            if ((jumpMeters > 400f && dtSec < 10.0) || (jumpMeters > 1500f && speedMetersPerSec > 45.0)) {
                liveLocationJumpDetected = true
                liveLocationJumpAtMs = nowMs
                liveLocationSpoofReason =
                    "Sudden GPS location jump detected (${jumpMeters.toInt()}m in ${"%.1f".format(dtSec)}s). Close Fake GPS / Mock Location apps and wait for steady GPS."
                lastValidLocation = loc
                lastLocationTimestampMs = nowMs
                onSecurityStateChanged?.invoke()
                return
            }
        }

        // Clear transient jump warning after 20s of steady non-mock updates
        if (liveLocationJumpDetected && nowMs - liveLocationJumpAtMs > 20_000L) {
            liveLocationJumpDetected = false
            liveLocationSpoofReason = null
            onSecurityStateChanged?.invoke()
        }
        liveMockDetected = false
        lastValidLocation = loc
        lastLocationTimestampMs = nowMs
    }

    @SuppressLint("MissingPermission")
    fun startLocationMonitoring() {
        val hasFine = ContextCompat.checkSelfPermission(
            context,
            android.Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val hasCoarse = ContextCompat.checkSelfPermission(
            context,
            android.Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasFine && !hasCoarse) return
        if (locationMonitoringActive) return

        try {
            val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return
            val providers = listOfNotNull(
                LocationManager.GPS_PROVIDER,
                LocationManager.NETWORK_PROVIDER,
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) LocationManager.FUSED_PROVIDER else null
            )
            for (provider in providers) {
                try {
                    if (lm.isProviderEnabled(provider)) {
                        lm.requestLocationUpdates(
                            provider,
                            1500L,
                            0f,
                            liveLocationListener,
                            Looper.getMainLooper()
                        )
                    }
                } catch (_: Exception) {
                    // Ignore unavailable provider
                }
            }
            locationMonitoringActive = true
        } catch (_: Exception) {
            // Ignore monitoring startup failure
        }
    }

    fun stopLocationMonitoring() {
        if (!locationMonitoringActive) return
        try {
            val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
            lm?.removeUpdates(liveLocationListener)
        } catch (_: Exception) {
            // Ignore cleanup errors
        } finally {
            locationMonitoringActive = false
        }
    }

    @JavascriptInterface
    fun isDeveloperOptionsEnabled(): Boolean {
        val cr = context.contentResolver
        val globalDev = try {
            Settings.Global.getInt(cr, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) != 0
        } catch (_: Exception) {
            false
        }
        val secureDev = try {
            Settings.Secure.getInt(cr, "development_settings_enabled", 0) != 0
        } catch (_: Exception) {
            false
        }
        val systemDev = try {
            Settings.System.getInt(cr, "development_settings_enabled", 0) != 0
        } catch (_: Exception) {
            false
        }
        val legacyMockSetting = try {
            @Suppress("DEPRECATION")
            Settings.Secure.getInt(cr, Settings.Secure.ALLOW_MOCK_LOCATION, 0) != 0
        } catch (_: Exception) {
            false
        }
        val legacyMockStr = try {
            val raw = Settings.Secure.getString(cr, "mock_location")
            !raw.isNullOrBlank() && raw != "0" && raw != "false"
        } catch (_: Exception) {
            false
        }
        return globalDev || secureDev || systemDev || legacyMockSetting || legacyMockStr || isAdbEnabled()
    }

    private fun isAdbEnabled(): Boolean {
        val cr = context.contentResolver
        val usbAdb = try {
            Settings.Global.getInt(cr, Settings.Global.ADB_ENABLED, 0) != 0
        } catch (_: Exception) {
            false
        }
        val wifiAdb = try {
            Settings.Global.getInt(cr, "adb_wifi_enabled", 0) != 0
        } catch (_: Exception) {
            false
        }
        return usbAdb || wifiAdb
    }

    private fun isTunnelInterfaceName(name: String): Boolean {
        val lower = name.lowercase()
        return lower.startsWith("tun") ||
            lower.startsWith("ppp") ||
            lower.startsWith("wg") ||
            lower.startsWith("utun") ||
            lower.startsWith("cloak")
    }

    @JavascriptInterface
    fun isVpnActive(): Boolean {
        val hasTransportOrProxy = try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            if (cm != null) {
                val activeNet = cm.activeNetwork
                val activeCaps = if (activeNet != null) cm.getNetworkCapabilities(activeNet) else null
                val activeVpn = activeCaps != null && (
                    activeCaps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) ||
                    (activeCaps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                        !activeCaps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN))
                )
                val activeLinkVpn = activeNet?.let { net ->
                    cm.getLinkProperties(net)?.interfaceName?.let { isTunnelInterfaceName(it) } == true
                } == true

                @Suppress("DEPRECATION")
                val anyNetVpn = cm.allNetworks.any { net ->
                    val caps = cm.getNetworkCapabilities(net)
                    val capVpn = caps != null && (
                        caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) ||
                        (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                            !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN))
                    )
                    val linkVpn = cm.getLinkProperties(net)?.interfaceName?.let { isTunnelInterfaceName(it) } == true
                    capVpn || linkVpn
                }

                val sysProxy = cm.defaultProxy != null ||
                    !System.getProperty("http.proxyHost").isNullOrBlank() ||
                    !System.getProperty("https.proxyHost").isNullOrBlank()

                activeVpn || activeLinkVpn || anyNetVpn || sysProxy
            } else {
                false
            }
        } catch (_: Exception) {
            false
        }
        if (hasTransportOrProxy) return true

        // Fallback check on tun/ppp/wg/ipsec/xfrm network interfaces
        return try {
            val interfaces = NetworkInterface.getNetworkInterfaces()
            var tunActive = false
            while (interfaces != null && interfaces.hasMoreElements()) {
                val iface = interfaces.nextElement()
                val name = iface.name.orEmpty()
                if (iface.isUp && isTunnelInterfaceName(name)) {
                    tunActive = true
                    break
                }
            }
            tunActive
        } catch (_: Exception) {
            false
        }
    }

    @SuppressLint("MissingPermission")
    @JavascriptInterface
    fun isMockLocationActive(): Boolean {
        if (liveMockDetected) return true

        val hasFine = ContextCompat.checkSelfPermission(
            context,
            android.Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val hasCoarse = ContextCompat.checkSelfPermission(
            context,
            android.Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasFine && !hasCoarse) return false

        return try {
            val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
                ?: return false
            val providers = listOfNotNull(
                LocationManager.GPS_PROVIDER,
                LocationManager.NETWORK_PROVIDER,
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) LocationManager.FUSED_PROVIDER else null
            )
            for (provider in providers) {
                val loc: Location? = try {
                    lm.getLastKnownLocation(provider)
                } catch (_: Exception) {
                    null
                }
                if (loc != null && isLocationFlaggedMock(loc)) {
                    return true
                }
            }
            false
        } catch (_: Exception) {
            false
        }
    }

    private fun findInstalledMockLocationApps(): List<String> {
        val pm = context.packageManager
        val detected = LinkedHashSet<String>()

        // 1. Scan launcher activities (works on Android 11+ / restricted OEMs via <queries>)
        try {
            val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val resolvedActivities = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.queryIntentActivities(
                    launcherIntent,
                    PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_ALL.toLong())
                )
            } else {
                @Suppress("DEPRECATION")
                pm.queryIntentActivities(launcherIntent, PackageManager.MATCH_ALL)
            }
            for (ri in resolvedActivities) {
                try {
                    val actInfo = ri.activityInfo ?: continue
                    val pkgName = actInfo.packageName ?: continue
                    if (pkgName == context.packageName) continue
                    val appInfo = actInfo.applicationInfo
                    if (isBenignSystemPackage(pkgName, appInfo)) continue
                    val pkgLower = pkgName.lowercase()
                    val label = try {
                        ri.loadLabel(pm)?.toString()?.trim().orEmpty()
                    } catch (_: Exception) {
                        appInfo?.loadLabel(pm)?.toString()?.trim().orEmpty()
                    }
                    val labelLower = label.lowercase()
                    if (knownSpoofPackageTokens.any { pkgLower.contains(it) } ||
                        knownSpoofLabelTokens.any { labelLower.contains(it) }
                    ) {
                        detected.add(if (label.isNotEmpty()) "$label ($pkgName)" else pkgName)
                    }
                } catch (_: Exception) {
                    // Ignore malformed package entry
                }
            }
        } catch (_: Exception) {
            // Fall through to full package scan
        }

        // 2. Scan all installed packages & permissions
        val flags = PackageManager.GET_PERMISSIONS
        val packages = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getInstalledPackages(PackageManager.PackageInfoFlags.of(flags.toLong()))
            } else {
                @Suppress("DEPRECATION")
                pm.getInstalledPackages(flags)
            }
        } catch (_: Exception) {
            emptyList()
        }

        for (pkg in packages) {
            try {
                if (pkg.packageName == context.packageName) continue
                val appInfo = pkg.applicationInfo
                val isSystemApp = appInfo != null && (appInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0
                val pkgLower = pkg.packageName.lowercase()
                val appLabel = try {
                    appInfo?.loadLabel(pm)?.toString()?.trim().orEmpty()
                } catch (_: Exception) {
                    ""
                }
                val labelLower = appLabel.lowercase()

                val declaresMockPermission = !isSystemApp &&
                    (pkg.requestedPermissions?.any {
                        it == "android.permission.ACCESS_MOCK_LOCATION"
                    } == true)

                val matchesPackageToken = knownSpoofPackageTokens.any { token -> pkgLower.contains(token) }
                val matchesLabelToken = knownSpoofLabelTokens.any { token -> labelLower.contains(token) }

                if (declaresMockPermission || matchesPackageToken || matchesLabelToken) {
                    val display = if (appLabel.isNotEmpty()) "$appLabel (${pkg.packageName})" else pkg.packageName
                    detected.add(display)
                }
            } catch (_: Exception) {
                // Ignore malformed package entry
            }
        }

        return detected.toList()
    }

    private fun isBenignSystemPackage(pkgName: String, appInfo: ApplicationInfo?): Boolean {
        val isPureSystem = appInfo != null &&
            (appInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0 &&
            (appInfo.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0
        if (!isPureSystem) return false
        val lower = pkgName.lowercase()
        return benignSystemPackagePrefixes.any { lower == it || lower.startsWith(it) }
    }

    private fun findInstalledVpnApps(): List<String> {
        val pm = context.packageManager
        val detected = LinkedHashSet<String>()

        // 1. Detect ANY user-installed app declaring Android VpnService (even while turned OFF)
        try {
            val vpnIntent = Intent("android.net.VpnService")
            val resolvedServices = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.queryIntentServices(
                    vpnIntent,
                    PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_ALL.toLong())
                )
            } else {
                @Suppress("DEPRECATION")
                pm.queryIntentServices(vpnIntent, PackageManager.MATCH_ALL)
            }
            for (ri in resolvedServices) {
                try {
                    val svcInfo = ri.serviceInfo ?: continue
                    val pkgName = svcInfo.packageName ?: continue
                    if (pkgName == context.packageName) continue
                    val appInfo = svcInfo.applicationInfo
                    if (isBenignSystemPackage(pkgName, appInfo)) continue
                    val label = try {
                        appInfo?.loadLabel(pm)?.toString()?.trim().orEmpty()
                    } catch (_: Exception) {
                        ""
                    }
                    val display = if (label.isNotEmpty()) "$label ($pkgName)" else pkgName
                    detected.add(display)
                } catch (_: Exception) {
                    // Ignore malformed service entry
                }
            }
        } catch (_: Exception) {
            // Fall through to launcher & package scans
        }

        // 2. Scan launcher activities via <queries> (works even if OEM limits getInstalledPackages)
        try {
            val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val resolvedActivities = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.queryIntentActivities(
                    launcherIntent,
                    PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_ALL.toLong())
                )
            } else {
                @Suppress("DEPRECATION")
                pm.queryIntentActivities(launcherIntent, PackageManager.MATCH_ALL)
            }
            for (ri in resolvedActivities) {
                try {
                    val actInfo = ri.activityInfo ?: continue
                    val pkgName = actInfo.packageName ?: continue
                    if (pkgName == context.packageName) continue
                    val appInfo = actInfo.applicationInfo
                    if (isBenignSystemPackage(pkgName, appInfo)) continue
                    val pkgLower = pkgName.lowercase()
                    val appLabel = try {
                        ri.loadLabel(pm)?.toString()?.trim().orEmpty()
                    } catch (_: Exception) {
                        appInfo?.loadLabel(pm)?.toString()?.trim().orEmpty()
                    }
                    val labelLower = appLabel.lowercase()
                    val matchesVpnPkg = knownVpnPackageTokens.any { pkgLower.contains(it) } ||
                        Regex("(^|[._-])vpn($|[._-])").containsMatchIn(pkgLower)
                    val matchesVpnLabel = knownVpnLabelTokens.any { labelLower.contains(it) } ||
                        Regex("\\bvpn\\b").containsMatchIn(labelLower)
                    if (matchesVpnPkg || matchesVpnLabel) {
                        detected.add(if (appLabel.isNotEmpty()) "$appLabel ($pkgName)" else pkgName)
                    }
                } catch (_: Exception) {
                    // Ignore malformed launcher entry
                }
            }
        } catch (_: Exception) {
            // Fall through to full package scan
        }

        // 3. Scan installed packages with GET_SERVICES + GET_PERMISSIONS to catch VPN/proxy apps
        val pkgFlags = PackageManager.GET_SERVICES or PackageManager.GET_PERMISSIONS
        val packages = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getInstalledPackages(PackageManager.PackageInfoFlags.of(pkgFlags.toLong()))
            } else {
                @Suppress("DEPRECATION")
                pm.getInstalledPackages(pkgFlags)
            }
        } catch (_: Exception) {
            emptyList()
        }

        for (pkg in packages) {
            try {
                if (pkg.packageName == context.packageName) continue
                val appInfo = pkg.applicationInfo
                if (isBenignSystemPackage(pkg.packageName, appInfo)) continue
                val pkgLower = pkg.packageName.lowercase()
                val appLabel = try {
                    appInfo?.loadLabel(pm)?.toString()?.trim().orEmpty()
                } catch (_: Exception) {
                    ""
                }
                val labelLower = appLabel.lowercase()

                val declaresBindVpnService = pkg.services?.any {
                    it.permission == "android.permission.BIND_VPN_SERVICE"
                } == true
                val requestsVpnPerm = pkg.requestedPermissions?.any {
                    it == "android.permission.BIND_VPN_SERVICE" || it == "android.permission.CONTROL_VPN"
                } == true

                val matchesVpnPkg = knownVpnPackageTokens.any { token -> pkgLower.contains(token) } ||
                    Regex("(^|[._-])vpn($|[._-])").containsMatchIn(pkgLower)
                val matchesVpnLabel = knownVpnLabelTokens.any { token -> labelLower.contains(token) } ||
                    Regex("\\bvpn\\b").containsMatchIn(labelLower)

                if (declaresBindVpnService || requestsVpnPerm || matchesVpnPkg || matchesVpnLabel) {
                    val display = if (appLabel.isNotEmpty()) "$appLabel (${pkg.packageName})" else pkg.packageName
                    detected.add(display)
                }
            } catch (_: Exception) {
                // Ignore malformed package entry
            }
        }

        return detected.toList()
    }

    fun evaluateBlockingViolationMessage(): String? {
        val devOn = try { isDeveloperOptionsEnabled() } catch (_: Exception) { false }
        val vpnActive = try { isVpnActive() } catch (_: Exception) { false }
        val vpnApps = try { findInstalledVpnApps() } catch (_: Exception) { emptyList() }
        val mockApps = try { findInstalledMockLocationApps() } catch (_: Exception) { emptyList() }
        val osMock = try { isMockLocationActive() } catch (_: Exception) { false }

        val issues = mutableListOf<String>()
        if (vpnApps.isNotEmpty()) {
            issues.add("Delete installed VPN app(s): ${vpnApps.take(4).joinToString(", ")}")
        }
        if (vpnActive) {
            issues.add("Disconnect active VPN tunnel in Phone Settings")
        }
        if (devOn) {
            issues.add("Turn OFF Android Developer Options (Settings → System → Developer options)")
        }
        if (mockApps.isNotEmpty()) {
            issues.add("Delete Mock GPS / Fake Location app(s): ${mockApps.take(4).joinToString(", ")}")
        }
        if (osMock) {
            issues.add("Disable Mock Location app in Developer Options")
        }

        if (issues.isEmpty()) return null
        return issues.joinToString("\n• ", prefix = "• ")
    }

    @JavascriptInterface
    fun requestSecurityPermissions() {
        onRequestSecurityPermissions?.invoke()
    }

    @JavascriptInterface
    fun getPermissionsStatusJson(): String {
        val cameraGranted = ContextCompat.checkSelfPermission(
            context,
            android.Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED
        val fineLocationGranted = ContextCompat.checkSelfPermission(
            context,
            android.Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val coarseLocationGranted = ContextCompat.checkSelfPermission(
            context,
            android.Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED

        var oemInstalledAppsSupported = false
        var installedAppsPermissionGranted = true
        try {
            val oemPerm = "com.android.permission.GET_INSTALLED_APPS"
            context.packageManager.getPermissionInfo(oemPerm, 0)
            oemInstalledAppsSupported = true
            installedAppsPermissionGranted = ContextCompat.checkSelfPermission(
                context,
                oemPerm
            ) == PackageManager.PERMISSION_GRANTED
        } catch (_: Exception) {
            oemInstalledAppsSupported = false
            installedAppsPermissionGranted = true
        }

        val obj = JSONObject()
        obj.put("cameraGranted", cameraGranted)
        obj.put("fineLocationGranted", fineLocationGranted)
        obj.put("coarseLocationGranted", coarseLocationGranted)
        obj.put("oemInstalledAppsSupported", oemInstalledAppsSupported)
        obj.put("installedAppsPermissionGranted", installedAppsPermissionGranted)
        obj.put(
            "allGranted",
            cameraGranted && (fineLocationGranted || coarseLocationGranted) && installedAppsPermissionGranted
        )
        return obj.toString()
    }

    @JavascriptInterface
    fun openDeveloperOptionsSettings() {
        val devIntent = Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            context.startActivity(devIntent)
        } catch (_: Exception) {
            try {
                context.startActivity(
                    Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            } catch (_: Exception) {
                // Ignore unavailable settings screen
            }
        }
    }

    @JavascriptInterface
    fun openAppsManagerSettings() {
        val appsIntent = Intent(Settings.ACTION_MANAGE_APPLICATIONS_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            context.startActivity(appsIntent)
        } catch (_: Exception) {
            try {
                context.startActivity(
                    Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            } catch (_: Exception) {
                // Ignore unavailable settings screen
            }
        }
    }

    @JavascriptInterface
    fun openAppPermissionsSettings() {
        val appDetailsIntent = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", context.packageName, null)
        ).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            context.startActivity(appDetailsIntent)
        } catch (_: Exception) {
            openAppsManagerSettings()
        }
    }

    @JavascriptInterface
    fun getInstalledMockLocationAppsJson(): String {
        return try {
            JSONArray(findInstalledMockLocationApps()).toString()
        } catch (_: Exception) {
            "[]"
        }
    }

    @JavascriptInterface
    fun getInstalledVpnAppsJson(): String {
        return try {
            JSONArray(findInstalledVpnApps()).toString()
        } catch (_: Exception) {
            "[]"
        }
    }

    @JavascriptInterface
    fun getDeviceIntegrityJson(): String {
        val mockApps = try { findInstalledMockLocationApps() } catch (_: Exception) { emptyList() }
        val vpnApps = try { findInstalledVpnApps() } catch (_: Exception) { emptyList() }
        val devOn = try { isDeveloperOptionsEnabled() } catch (_: Exception) { false }
        val adbOn = try { isAdbEnabled() } catch (_: Exception) { false }
        val mockReported = try { isMockLocationActive() } catch (_: Exception) { false }
        val vpnActive = try { isVpnActive() } catch (_: Exception) { false }
        val nowMs = System.currentTimeMillis()
        val activeJump = liveLocationJumpDetected && (nowMs - liveLocationJumpAtMs <= 25_000L)
        val obj = JSONObject()
        obj.put("appPlatform", "android_native")
        obj.put("developerOptionsEnabled", devOn)
        obj.put("adbEnabled", adbOn)
        obj.put("mockLocationAppsInstalled", JSONArray(mockApps))
        obj.put("vpnAppsInstalled", JSONArray(vpnApps))
        obj.put("activeMockProviderPackage", mockApps.firstOrNull() ?: JSONObject.NULL)
        obj.put("isMockLocationReported", mockReported)
        obj.put("nativeVpnActive", vpnActive)
        obj.put("liveLocationJumpDetected", activeJump)
        obj.put("locationSpoofReason", liveLocationSpoofReason ?: JSONObject.NULL)
        obj.put("packageVersion", "1.2.0")
        return obj.toString()
    }
}
