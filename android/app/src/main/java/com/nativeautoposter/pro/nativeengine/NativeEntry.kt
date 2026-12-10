package com.nativeautoposter.pro.nativeengine

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalContext
import android.content.Context

/** Offline readiness screen: never requests real credentials in this batch. */
@Composable fun NativeEntry(legacy: @Composable () -> Unit, setSecure: (Boolean) -> Unit) {
    var cloud by remember { mutableStateOf(false) }
    var accountDemo by remember { mutableStateOf(false) }
    if (cloud) {
        BackHandler { setSecure(true); cloud = false }
        legacy()
        return
    }
    val prefs = LocalContext.current.getSharedPreferences("ui_settings", Context.MODE_PRIVATE)
    var bn by remember { mutableStateOf(prefs.getBoolean("bn", true)) }
    val mode = prefs.getInt("theme_mode", 0)
    val dark = mode == 2 || (mode == 0 && isSystemInDarkTheme())
    val colors = if (dark) darkColorScheme(primary = Color(0xFF9DBBFF), background = Color(0xFF0D1422), surface = Color(0xFF141E2D)) else lightColorScheme(primary = Color(0xFF2857A5), background = Color(0xFFF5F7FB), surface = Color.White)
    val tr: (String, String) -> String = { b, e -> if (bn) b else e }
    val gate = remember { AuthGate() }
    var stage by remember { mutableStateOf(AuthStage.START) }
    LaunchedEffect(Unit) { withFrameNanos {}; withFrameNanos {}; setSecure(false) }
    BackHandler(enabled = accountDemo) { accountDemo = false }
    MaterialTheme(colorScheme = colors) {
        Surface(Modifier.fillMaxSize(), color = colors.background) {
            Column(Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Native AutoPoster", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    TextButton(onClick = { bn = !bn; prefs.edit().putBoolean("bn", bn).apply() }) { Text(if (bn) "EN" else "বাংলা") }
                }
                Text("PRO / V11.1 DEV", color = colors.primary, style = MaterialTheme.typography.labelLarge)
                if (accountDemo) {
                    AccountDemoScreen(bn) { accountDemo = false }
                    return@Column
                }
                OutlinedButton(onClick = { accountDemo = true }, modifier = Modifier.fillMaxWidth()) { Text(tr("অ্যাকাউন্ট ম্যানেজার ডেমো", "Account manager demo")) }
                Text(tr("নিজের ফোনেই শুরু করুন", "Start on your own phone"), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
                Text(tr("লোকাল Telegram ইঞ্জিন · প্রস্তুতি পর্যায়", "Local Telegram engine · readiness"), style = MaterialTheme.typography.bodyMedium)
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(tr("ব্যক্তিগত অ্যাকাউন্ট", "Personal account"), fontWeight = FontWeight.SemiBold)
                        Text(tr("বাস্তব লগইন বন্ধ। Native build ও নিরাপত্তা যাচাই বাকি।", "Real login locked pending native build and security acceptance."))
                        Text(tr("এখানে আসল OTP, API hash বা পাসওয়ার্ড দেবেন না।", "Do not enter real OTP, API hash or password here."), style = MaterialTheme.typography.bodySmall)
                        HorizontalDivider()
                        Text(tr("অফলাইন ডেমো — বাস্তব সংযোগ নয়", "Offline demo — not a real connection"), fontWeight = FontWeight.Medium)
                        Text(when(stage) {
                            AuthStage.START -> tr("শুরু হয়নি", "Not started")
                            AuthStage.PARAMETERS -> tr("API সেটআপের নমুনা", "API setup example")
                            AuthStage.PHONE -> tr("ফোন ধাপের নমুনা", "Phone step example")
                            AuthStage.CODE -> tr("OTP ধাপের নমুনা", "OTP step example")
                            AuthStage.PASSWORD -> tr("2FA ধাপের নমুনা", "2FA step example")
                            AuthStage.VERIFY_IDENTITY -> tr("পরিচয় যাচাইয়ের নমুনা", "Identity verification example")
                            AuthStage.READY -> tr("ডেমো শেষ · বাস্তব লগইন হয়নি", "Demo complete · not logged in")
                            else -> tr("বন্ধ", "Closed")
                        })
                        Button(onClick = {
                            when (stage) {
                                AuthStage.START -> gate.update(AuthStage.PARAMETERS)
                                AuthStage.PARAMETERS -> { gate.begin(AuthAction.PARAMETERS)?.let { gate.complete(it) }; gate.update(AuthStage.PHONE) }
                                AuthStage.PHONE -> { gate.begin(AuthAction.PHONE)?.let { gate.complete(it) }; gate.update(AuthStage.CODE) }
                                AuthStage.CODE -> { gate.begin(AuthAction.CODE)?.let { gate.complete(it) }; gate.update(AuthStage.PASSWORD) }
                                AuthStage.PASSWORD -> { gate.begin(AuthAction.PASSWORD)?.let { gate.complete(it) }; gate.update(AuthStage.VERIFY_IDENTITY) }
                                AuthStage.VERIFY_IDENTITY -> gate.begin(AuthAction.IDENTITY)?.let { gate.complete(it, identity = 1L) }
                                else -> gate.reset()
                            }
                            stage = gate.state.stage
                        }, modifier = Modifier.fillMaxWidth()) { Text(if (stage == AuthStage.READY) tr("ডেমো রিসেট", "Reset demo") else tr("ডেমো পরবর্তী ধাপ", "Next demo step")) }
                    }
                }
                HorizontalDivider()
                Text(tr("আগের ওয়ার্কস্পেস", "Existing workspace"), fontWeight = FontWeight.SemiBold)
                Text(tr("Cloudflare ও পুরোনো mock ডেটা আলাদা রাখা হয়েছে।", "Cloudflare and existing mock data stay separate."))
                OutlinedButton(onClick = { setSecure(true); cloud = true }, modifier = Modifier.fillMaxWidth()) { Text(tr("পুরোনো ওয়ার্কস্পেস খুলুন", "Open existing workspace")) }
            }
        }
    }
}
