package com.cosmod.launcherglass.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.Keep
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.cosmod.launcherglass.R
import com.cosmod.launcherglass.community.CommunityAccount
import com.cosmod.launcherglass.community.CommunityOAuth
import com.cosmod.launcherglass.community.CommunityNotifications
import com.kostubet.cpi.design.OFlowRoot
import com.kostubet.cpi.design.OFlowSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    private lateinit var session: OFlowSession
    private var pendingExportTitle = ""
    private var pendingExportDescription = ""

    private val importConfigLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null && ::session.isInitialized) {
            session.importConfig(uri)
        }
    }

    private val exportConfigLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null && ::session.isInitialized) {
            session.exportConfig(uri, pendingExportTitle, pendingExportDescription)
        }
    }

    private val bannerPermissionLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) BannerTestNotification.post(this)
    }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(UiLanguage.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) {
            pendingExportTitle = savedInstanceState.getString(KEY_PENDING_EXPORT_TITLE, "")
            pendingExportDescription = savedInstanceState.getString(KEY_PENDING_EXPORT_DESC, "")
        }
        val prefs = getSharedPreferences(SettingsProvider.PREFS_NAME, MODE_PRIVATE)
        SettingsDefaults.initialize(this, prefs)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(
                android.graphics.Color.TRANSPARENT,
                android.graphics.Color.TRANSPARENT,
            ),
            navigationBarStyle = SystemBarStyle.auto(
                android.graphics.Color.TRANSPARENT,
                android.graphics.Color.TRANSPARENT,
            ),
        )
        window.isNavigationBarContrastEnforced = false
        session = OFlowSession(
            activity = this,
            prefs = prefs,
            isModuleActive = ::isModuleActive,
            onLanguageChanged = { recreate() },
            onRequestImportConfig = {
                try {
                    // Some document providers give JSON files a different MIME type.
                    importConfigLauncher.launch(arrayOf("*/*"))
                } catch (_: ActivityNotFoundException) {
                    Toast.makeText(this, R.string.ui_file_picker_error, Toast.LENGTH_SHORT).show()
                }
            },
            onRequestExportConfig = { title, description ->
                pendingExportTitle = title
                pendingExportDescription = description
                val safe = title.replace(Regex("[^\\p{L}\\p{N}_-]+"), "_").trim('_').ifBlank { "OFlow-config" }
                try {
                    exportConfigLauncher.launch("$safe.json")
                } catch (_: ActivityNotFoundException) {
                    Toast.makeText(this, R.string.ui_file_picker_error, Toast.LENGTH_SHORT).show()
                }
            },
            onRequestTestBannerNotification = {
                if (Build.VERSION.SDK_INT >= 33 && !BannerTestNotification.hasPermission(this)) {
                    bannerPermissionLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                } else {
                    BannerTestNotification.post(this)
                }
            },
        )
        handleCommunitySignIn(intent)
        handleCommunityInbox(intent)

        setContent {
            OFlowRoot(
                session = session,
                onSystemBars = { dark ->
                    WindowCompat.getInsetsController(window, window.decorView).apply {
                        isAppearanceLightStatusBars = !dark
                        isAppearanceLightNavigationBars = !dark
                    }
                },
            )
        }
        session.attachSnow(this)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                CommunityNotifications.monitorForeground(this@MainActivity)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleCommunitySignIn(intent)
        handleCommunityInbox(intent)
    }

    private fun handleCommunityInbox(intent: Intent) {
        if (intent.action == CommunityNotifications.OPEN && ::session.isInitialized) {
            intent.action = null
            session.communityInboxRequest++
        }
    }

    private fun handleCommunitySignIn(intent: Intent) {
        if (intent.action != Intent.ACTION_VIEW || !CommunityAccount.configured) return
        val callback = intent.dataString?.let(CommunityOAuth::callback) ?: return
        intent.data = null
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                CommunityAccount.get(this@MainActivity).finishGitHubSignIn(callback)
            } ?: return@launch
            if (::session.isInitialized) {
                session.onCommunitySignInResult(result)
            }
            if (result == CommunityOAuth.Result.SIGNED_IN) {
                CommunityNotifications.schedule(this@MainActivity)
                CommunityNotifications.refresh(this@MainActivity)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (::session.isInitialized) {
            session.onResume()
        }
        CommunityNotifications.schedule(this)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(KEY_PENDING_EXPORT_TITLE, pendingExportTitle)
        outState.putString(KEY_PENDING_EXPORT_DESC, pendingExportDescription)
    }

    override fun onPause() {
        if (::session.isInitialized) {
            session.onPause()
        }
        super.onPause()
    }

    override fun onDestroy() {
        if (::session.isInitialized) {
            session.onDestroy()
        }
        super.onDestroy()
    }

    @Keep fun isModuleActive(): Boolean = false
    @Keep fun isVectorFramework(): Boolean = false

    private companion object {
        const val KEY_PENDING_EXPORT_TITLE = "pending_export_title"
        const val KEY_PENDING_EXPORT_DESC = "pending_export_desc"
    }
}
