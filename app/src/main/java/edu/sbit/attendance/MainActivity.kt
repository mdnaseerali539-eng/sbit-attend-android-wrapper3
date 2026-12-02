package edu.sbit.attendance

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Bundle
import android.os.Message
import android.view.View
import android.webkit.CookieManager
import android.webkit.GeolocationPermissions
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private lateinit var securityBridge: SbitSecurityBridge
    private var connectivityManager: ConnectivityManager? = null
    private var networkCallbackRegistered = false
    private var pendingGeoOrigin: String? = null
    private var pendingGeoCallback: GeolocationPermissions.Callback? = null
    private var pendingWebPermissionRequest: PermissionRequest? = null
    private var permissionConsentDialog: AlertDialog? = null
    private var integrityBlockDialog: AlertDialog? = null

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        private fun notifyWeb() {
            runOnUiThread {
                if (::webView.isInitialized) {
                    webView.evaluateJavascript("window.dispatchEvent(new Event('focus'));", null)
                }
                if (::securityBridge.isInitialized) {
                    syncNativeIntegrityDialog()
                }
            }
        }

        override fun onAvailable(network: Network) {
            notifyWeb()
        }

        override fun onLost(network: Network) {
            notifyWeb()
        }

        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
            notifyWeb()
        }
    }

    private val runtimePermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val locationGranted =
            results[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            results[Manifest.permission.ACCESS_COARSE_LOCATION] == true
        if (locationGranted) {
            securityBridge.startLocationMonitoring()
        }
        pendingGeoCallback?.invoke(pendingGeoOrigin, locationGranted, false)
        pendingGeoOrigin = null
        pendingGeoCallback = null

        val cameraGranted = results[Manifest.permission.CAMERA] == true
        pendingWebPermissionRequest?.let { req ->
            if (cameraGranted) {
                req.grant(req.resources)
            } else {
                req.deny()
            }
        }
        pendingWebPermissionRequest = null
        if (::webView.isInitialized) {
            webView.evaluateJavascript("window.dispatchEvent(new Event('focus'));", null)
        }
        if (::securityBridge.isInitialized) {
            syncNativeIntegrityDialog()
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        webView = WebView(this)
        setContentView(webView)

        val cookieManager = CookieManager.getInstance()
        cookieManager.setAcceptCookie(true)
        cookieManager.setAcceptThirdPartyCookies(webView, true)

        webView.overScrollMode = View.OVER_SCROLL_NEVER
        webView.isHorizontalScrollBarEnabled = false

        with(webView.settings) {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            setGeolocationEnabled(true)
            mediaPlaybackRequiresUserGesture = false
            allowFileAccess = false
            allowContentAccess = true
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            javaScriptCanOpenWindowsAutomatically = true
            setSupportMultipleWindows(true)
            setSupportZoom(false)
            builtInZoomControls = false
            displayZoomControls = false
            useWideViewPort = false
            loadWithOverviewMode = true
            textZoom = 100
            // Use standard Chrome mobile user-agent string (without "; wv") so Google OAuth popups function properly
            userAgentString = userAgentString.replace("; wv)", ")").replace("Version/4.0 ", "")
        }

        securityBridge = SbitSecurityBridge(
            context = this,
            onSecurityStateChanged = {
                runOnUiThread {
                    webView.evaluateJavascript("window.dispatchEvent(new Event('focus'));", null)
                    syncNativeIntegrityDialog()
                }
            },
            onRequestSecurityPermissions = {
                runOnUiThread {
                    requestRequiredRuntimePermissions(showExplainerIfNeeded = true, forceExplainer = true)
                }
            }
        )
        webView.addJavascriptInterface(securityBridge, "SBITNativeSecurity")
        connectivityManager = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager

        webView.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                view?.evaluateJavascript(
                    "window.dispatchEvent(new CustomEvent('sbit-native-security-ready')); window.dispatchEvent(new Event('focus'));",
                    null
                )
            }

            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?
            ): Boolean {
                val url = request?.url?.toString() ?: return false
                val host = request.url?.host.orEmpty()
                if (url.startsWith("https://") || url.startsWith("http://")) {
                    if (host.endsWith("run.app") ||
                        host.endsWith("google.com") ||
                        host.endsWith("googleapis.com") ||
                        host.endsWith("firebaseapp.com") ||
                        host.endsWith("gstatic.com")
                    ) {
                        return false
                    }
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                    return true
                }
                return false
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onGeolocationPermissionsShowPrompt(
                origin: String,
                callback: GeolocationPermissions.Callback
            ) {
                val fineGranted = ContextCompat.checkSelfPermission(
                    this@MainActivity,
                    Manifest.permission.ACCESS_FINE_LOCATION
                ) == PackageManager.PERMISSION_GRANTED
                if (fineGranted) {
                    callback.invoke(origin, true, false)
                } else {
                    pendingGeoOrigin = origin
                    pendingGeoCallback = callback
                    requestRequiredRuntimePermissions()
                }
            }

            override fun onPermissionRequest(request: PermissionRequest) {
                val cameraGranted = ContextCompat.checkSelfPermission(
                    this@MainActivity,
                    Manifest.permission.CAMERA
                ) == PackageManager.PERMISSION_GRANTED
                if (cameraGranted) {
                    runOnUiThread { request.grant(request.resources) }
                } else {
                    pendingWebPermissionRequest = request
                    requestRequiredRuntimePermissions()
                }
            }

            override fun onCreateWindow(
                view: WebView?,
                isDialog: Boolean,
                isUserGesture: Boolean,
                resultMsg: Message?
            ): Boolean {
                val popupWebView = WebView(this@MainActivity)
                with(popupWebView.settings) {
                    javaScriptEnabled = true
                    domStorageEnabled = true
                    userAgentString = webView.settings.userAgentString
                }
                popupWebView.webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(
                        v: WebView?,
                        req: WebResourceRequest?
                    ): Boolean {
                        val url = req?.url?.toString() ?: return false
                        if (url.contains("run.app")) {
                            webView.loadUrl(url)
                            return true
                        }
                        return false
                    }
                }
                val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false
                transport.webView = popupWebView
                resultMsg.sendToTarget()
                return true
            }
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (webView.canGoBack()) {
                    webView.goBack()
                } else {
                    finish()
                }
            }
        })

        requestRequiredRuntimePermissions(showExplainerIfNeeded = true, forceExplainer = false)
        webView.loadUrl(getString(R.string.sbit_portal_url))
    }

    override fun onResume() {
        super.onResume()
        securityBridge.startLocationMonitoring()
        if (!networkCallbackRegistered) {
            try {
                connectivityManager?.registerDefaultNetworkCallback(networkCallback)
                networkCallbackRegistered = true
            } catch (_: Exception) {
                // Ignore if device restricts default network callback
            }
        }
        // Re-evaluate Developer Options, LocaEdit/Fake GPS/VPN uninstall status, and live GPS whenever returning to app
        webView.evaluateJavascript("window.dispatchEvent(new Event('focus'));", null)
        syncNativeIntegrityDialog()
    }

    override fun onPause() {
        if (networkCallbackRegistered) {
            try {
                connectivityManager?.unregisterNetworkCallback(networkCallback)
            } catch (_: Exception) {
                // Ignore unregister errors
            }
            networkCallbackRegistered = false
        }
        securityBridge.stopLocationMonitoring()
        super.onPause()
    }

    override fun onDestroy() {
        permissionConsentDialog?.dismiss()
        integrityBlockDialog?.dismiss()
        super.onDestroy()
    }

    private fun syncNativeIntegrityDialog() {
        if (isFinishing || isDestroyed) return
        if (permissionConsentDialog?.isShowing == true) return
        val violationMsg = securityBridge.evaluateBlockingViolationMessage()
        if (violationMsg == null) {
            integrityBlockDialog?.dismiss()
            integrityBlockDialog = null
            return
        }

        if (integrityBlockDialog?.isShowing == true) {
            integrityBlockDialog?.setMessage(
                "To use SBIT Attend and mark attendance, fix the following on your phone:\n\n$violationMsg"
            )
            return
        }

        val builder = AlertDialog.Builder(this)
            .setTitle("Security Check Failed")
            .setMessage(
                "To use SBIT Attend and mark attendance, fix the following on your phone:\n\n$violationMsg"
            )
            .setCancelable(false)
            .setPositiveButton("Re-Check Now") { dialog, _ ->
                dialog.dismiss()
                integrityBlockDialog = null
                webView.evaluateJavascript("window.dispatchEvent(new Event('focus'));", null)
                syncNativeIntegrityDialog()
            }

        if (securityBridge.isDeveloperOptionsEnabled()) {
            builder.setNegativeButton("Off Developer Options") { _, _ ->
                securityBridge.openDeveloperOptionsSettings()
            }
        }

        builder.setNeutralButton("Delete VPN / Apps") { _, _ ->
            securityBridge.openAppsManagerSettings()
        }

        integrityBlockDialog = builder.show()
    }

    private fun collectMissingRuntimePermissions(): List<String> {
        val needed = mutableListOf<String>()
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            needed.add(Manifest.permission.CAMERA)
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            needed.add(Manifest.permission.ACCESS_FINE_LOCATION)
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            needed.add(Manifest.permission.ACCESS_COARSE_LOCATION)
        }
        // Request Xiaomi/Oppo/Vivo OEM installed-apps permission when recognized by device OS
        try {
            val oemPerm = "com.android.permission.GET_INSTALLED_APPS"
            packageManager.getPermissionInfo(oemPerm, 0)
            if (ContextCompat.checkSelfPermission(this, oemPerm) != PackageManager.PERMISSION_GRANTED) {
                needed.add(oemPerm)
            }
        } catch (_: Exception) {
            // Standard Android OS relies on manifest QUERY_ALL_PACKAGES + <queries>
        }
        return needed
    }

    private fun requestRequiredRuntimePermissions(
        showExplainerIfNeeded: Boolean = false,
        forceExplainer: Boolean = false
    ) {
        val needed = collectMissingRuntimePermissions()
        val prefs = getSharedPreferences("sbit_security_prefs", Context.MODE_PRIVATE)
        val alreadyExplained = prefs.getBoolean("security_permission_explained_v2", false)

        if ((needed.isNotEmpty() || forceExplainer || !alreadyExplained) && showExplainerIfNeeded) {
            if (permissionConsentDialog?.isShowing == true) return
            integrityBlockDialog?.dismiss()
            integrityBlockDialog = null
            permissionConsentDialog = AlertDialog.Builder(this)
                .setTitle("Permissions & Device Security Check")
                .setMessage(
                    "SBIT Attend needs permission to verify:\n" +
                        "• Camera (Face Liveness & Attendance Scan)\n" +
                        "• Precise GPS Location (Campus Geofence)\n" +
                        "• Installed Apps & Device Settings (Developer Options OFF & No VPN / Fake GPS Apps Installed)\n\n" +
                        "Tap Allow & Verify to continue."
                )
                .setCancelable(false)
                .setPositiveButton("Allow & Verify") { dialog, _ ->
                    dialog.dismiss()
                    permissionConsentDialog = null
                    prefs.edit().putBoolean("security_permission_explained_v2", true).apply()
                    val latestNeeded = collectMissingRuntimePermissions()
                    if (latestNeeded.isNotEmpty()) {
                        runtimePermissionLauncher.launch(latestNeeded.toTypedArray())
                    } else {
                        webView.evaluateJavascript("window.dispatchEvent(new Event('focus'));", null)
                        syncNativeIntegrityDialog()
                    }
                }
                .setNeutralButton("App Permissions") { _, _ ->
                    securityBridge.openAppPermissionsSettings()
                }
                .show()
            return
        }

        if (needed.isNotEmpty()) {
            runtimePermissionLauncher.launch(needed.toTypedArray())
        }
    }
}
