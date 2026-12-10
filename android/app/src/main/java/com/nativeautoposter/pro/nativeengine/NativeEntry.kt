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

/** No synthetic account or simulated login route in the native customer entry. */
@Composable fun NativeEntry(legacy: @Composable () -> Unit, setSecure: (Boolean) -> Unit) {
    var cloud by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val pilot = context.packageName == "com.nativeautoposter.pro.pilot"
    val customer = CommercialCandidateConfig.isCandidate(context)
    if (cloud && !pilot && !customer) {
        BackHandler { setSecure(true); cloud = false }
        legacy()
        return
    }
    val prefs = context.getSharedPreferences("ui_settings", Context.MODE_PRIVATE)
    var bn by remember { mutableStateOf(prefs.getBoolean("bn", true)) }
    var mode by remember { mutableIntStateOf(prefs.getInt("theme_mode",0).coerceIn(0,2)) }
    val dark = mode == 2 || (mode == 0 && isSystemInDarkTheme())
    val colors = if (dark) darkColorScheme(primary=Color(0xFF9DBBFF),background=Color(0xFF0D1422),surface=Color(0xFF141E2D)) else lightColorScheme(primary=Color(0xFF2857A5),background=Color(0xFFF5F7FB),surface=Color.White)
    val tr: (String,String)->String = { b,e -> if(bn)b else e }
    // Activity applies temporary owner-pilot capture exception; production policy unchanged.
    SideEffect { if(pilot || customer) setSecure(true) }
    LaunchedEffect(pilot,customer) { if(!pilot && !customer) { withFrameNanos {}; withFrameNanos {}; setSecure(false) } }
    MaterialTheme(colorScheme=colors) {
        Surface(Modifier.fillMaxSize(),color=colors.background) {
            Column(Modifier.safeDrawingPadding().imePadding().verticalScroll(rememberScrollState()).padding(20.dp),verticalArrangement=Arrangement.spacedBy(14.dp)) {
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
                    Text("Native AutoPoster",style=MaterialTheme.typography.titleLarge,fontWeight=FontWeight.Bold)
                    TextButton(onClick={bn=!bn; prefs.edit().putBoolean("bn",bn).apply()}) { Text(if(bn)"EN" else "বাংলা") }
                }
                Text("PRO / V11.2.1",color=colors.primary,style=MaterialTheme.typography.labelLarge)
                Row(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                    listOf(tr("সিস্টেম","System"),tr("লাইট","Light"),tr("ডার্ক","Dark")).forEachIndexed { i,label ->
                        FilterChip(selected=mode==i,onClick={mode=i; prefs.edit().putInt("theme_mode",i).apply()},label={Text(label)})
                    }
                }
                if(customer) {
                    CommercialActivationPanel(bn)
                } else {
                    Text(tr("Telegram অ্যাকাউন্ট","Telegram account"),style=MaterialTheme.typography.headlineMedium,fontWeight=FontWeight.Bold)
                    NativeLoginPanel(bn)
                }
                if(!pilot && !customer) {
                    HorizontalDivider()
                    Text(tr("আগের ওয়ার্কস্পেস","Existing workspace"),fontWeight=FontWeight.SemiBold)
                    Text(tr("বিদ্যমান ওয়ার্কস্পেস ও ডেটা অপরিবর্তিত।","Existing workspace and data are preserved."))
                    OutlinedButton(onClick={setSecure(true);cloud=true},modifier=Modifier.fillMaxWidth()) { Text(tr("পুরোনো ওয়ার্কস্পেস খুলুন","Open existing workspace")) }
                }
            }
        }
    }
}
