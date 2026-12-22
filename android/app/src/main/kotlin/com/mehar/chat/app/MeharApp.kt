package com.mehar.chat.app

import android.Manifest
import android.app.Application
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.mehar.chat.data.*
import com.mehar.chat.olm.OlmE2ee
import com.mehar.chat.ui.MeharChatApp
import com.mehar.chat.ui.MeharTheme
import com.mehar.chat.ui.ThemeChoice

class MeharApp : Application() {
    override fun onCreate() {
        super.onCreate()
        val push = if (BuildConfig.FCM_PROJECT.isEmpty()) null else PushConfig(BuildConfig.FCM_PROJECT, BuildConfig.FCM_APP, BuildConfig.FCM_KEY, BuildConfig.FCM_SENDER)
        ChatRuntime.start(this, ChatConfig(BuildConfig.SERVER_URL, OlmE2ee(), push))
    }
}

class MainActivity : ComponentActivity() {
    private var openChat by mutableStateOf<String?>(null)
    private val askNotify = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) openChat = intent.getStringExtra(Notifications.EXTRA_CHAT)
        val rt = ChatRuntime.get(); val prefs = getSharedPreferences("mehar_ui", MODE_PRIVATE)
        if (Build.VERSION.SDK_INT >= 33 && rt.ready) askNotify.launch(Manifest.permission.POST_NOTIFICATIONS)
        var theme by mutableStateOf(ThemeChoice.entries[prefs.getInt("theme", 0)])
        setContent {
            MeharTheme(theme) { MeharChatApp(rt, openChat, { openChat = null }, theme) { theme = it; prefs.edit().putInt("theme", it.ordinal).apply() } }
        }
    }
    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); openChat = intent.getStringExtra(Notifications.EXTRA_CHAT) }
}
