package com.nativeautoposter.pro.nativeengine

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.foundation.Image
import androidx.compose.ui.res.painterResource
import androidx.compose.foundation.shape.RoundedCornerShape
import com.nativeautoposter.pro.R
import com.nativeautoposter.pro.BuildConfig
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
    var appearanceExpanded by remember { mutableStateOf(false) }
    var reminderStatus by remember { mutableStateOf<Boolean?>(null) }
    var reminderFeedback by remember { mutableStateOf(false) }
    val dark = mode == 2 || (mode == 0 && isSystemInDarkTheme())
    val colors = if (dark) darkColorScheme(
        primary=Color(0xFF72D9BA),onPrimary=Color(0xFF00382C),
        primaryContainer=Color(0xFF16493E),onPrimaryContainer=Color(0xFFB2F3DE),
        secondary=Color(0xFFA7CBBF),background=Color(0xFF10191B),
        surface=Color(0xFF172426),surfaceVariant=Color(0xFF243435),
        onSurface=Color(0xFFE5F1ED),onSurfaceVariant=Color(0xFFB8CDC6),
        outline=Color(0xFF80958E)
    ) else lightColorScheme(
        primary=Color(0xFF006B56),onPrimary=Color.White,
        primaryContainer=Color(0xFFB8F1DF),onPrimaryContainer=Color(0xFF002E23),
        secondary=Color(0xFF45665B),background=Color(0xFFF3F7F5),
        surface=Color.White,surfaceVariant=Color(0xFFE0EBE6),
        onSurface=Color(0xFF152824),onSurfaceVariant=Color(0xFF405952),
        outline=Color(0xFF71857C)
    )
    val tr: (String,String)->String = { b,e -> if(bn)b else e }
    // Activity applies temporary owner-pilot capture exception; production policy unchanged.
    // Customer capture is intentionally permitted on every foreground screen.
    // The activity also enforces this policy if another screen requests security.
    SideEffect { if(customer) setSecure(false) else if(pilot) setSecure(true) }
    LaunchedEffect(pilot,customer) { if(!pilot && !customer) { withFrameNanos {}; withFrameNanos {}; setSecure(false) } }
    MaterialTheme(colorScheme=colors) {
        Surface(Modifier.fillMaxSize(),color=colors.background) {
            Column(Modifier.safeDrawingPadding().imePadding().fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal=16.dp,vertical=20.dp),verticalArrangement=Arrangement.spacedBy(16.dp)) {
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)) {
                    Image(painterResource(R.drawable.tgpostone_mark),contentDescription=null,modifier=Modifier.size(48.dp))
                    Column(Modifier.weight(1f)) {
                        Text("TGPostOne",style=MaterialTheme.typography.titleLarge,fontWeight=FontWeight.Bold)
                        Text(tr("নিরাপদ পোস্টিং ওয়ার্কস্পেস","SECURE POSTING WORKSPACE"),style=MaterialTheme.typography.labelSmall,color=colors.onSurfaceVariant)
                    }
                    if(customer){
                        TextButton(onClick={reminderStatus=if(ProjectReviewJobs.armed(context))true else CalendarReviewJobs.anyArmed(context);reminderFeedback=false;appearanceExpanded=true}) { Text(tr("সেটিংস","Settings"),fontWeight=FontWeight.SemiBold) }
                    }else{
                        TextButton(onClick={bn=!bn; prefs.edit().putBoolean("bn",bn).apply()}) { Text(if(bn)"EN" else "বাংলা",fontWeight=FontWeight.SemiBold) }
                    }
                }
                val themeLabels=listOf(tr("সিস্টেম","System"),tr("লাইট","Light"),tr("ডার্ক","Dark"))
                if(customer && appearanceExpanded){
                    // A dialog keeps the login/composer subtree mounted. Do not save OTP or draft state.
                    AlertDialog(onDismissRequest={appearanceExpanded=false},
                        title={Text(tr("সেটিংস","Settings"))},
                        text={
                            Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
                                Text(tr("ভাষা","Language"),style=MaterialTheme.typography.titleSmall)
                                Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                                    FilterChip(selected=bn,onClick={bn=true;prefs.edit().putBoolean("bn",true).apply()},label={Text("বাংলা")})
                                    FilterChip(selected=!bn,onClick={bn=false;prefs.edit().putBoolean("bn",false).apply()},label={Text("English")})
                                }
                                HorizontalDivider()
                                Text(tr("অ্যাপের থিম","Appearance"),style=MaterialTheme.typography.titleSmall)
                                themeLabels.forEachIndexed { i,label ->
                                    Row(verticalAlignment=Alignment.CenterVertically){
                                        RadioButton(selected=mode==i,onClick={mode=i;prefs.edit().putInt("theme_mode",i).apply()})
                                        Text(label)
                                    }
                                }
                                HorizontalDivider()
                                Text(tr("স্থানীয় রিমাইন্ডার","Local review reminder"),style=MaterialTheme.typography.titleSmall)
                                Text(when(reminderStatus){
                                    true->tr("একটি পরিকল্পনা চালু","One plan armed")
                                    false->tr("বন্ধ","Off")
                                    null->tr("অবস্থা নিশ্চিত নয়","Status unknown")
                                },style=MaterialTheme.typography.bodySmall)
                                TextButton(enabled=reminderStatus!=false,onClick={
                                    val projectStopped=ProjectReviewJobs.cancel(context)
                                    reminderFeedback=CalendarReviewJobs.stopAll(context)&&projectStopped
                                    reminderStatus=if(ProjectReviewJobs.armed(context))true else CalendarReviewJobs.anyArmed(context)
                                }){Text(tr("সব স্থানীয় রিমাইন্ডার বন্ধ","Stop all local reminders"))}
                                if(reminderFeedback)Text(tr("রিমাইন্ডার বন্ধ। ড্রাফট সংরক্ষিত।","Reminders off. Draft retained."),style=MaterialTheme.typography.bodySmall)
                                Text(tr("স্ক্রিনশট নেওয়া যাবে। OTP ও অ্যাক্টিভেশন কী শেয়ার করবেন না।","Screenshots are allowed. Do not share OTP or activation keys."),style=MaterialTheme.typography.bodySmall)
                                Text("TGPostOne · "+BuildConfig.VERSION_NAME,style=MaterialTheme.typography.labelSmall,color=colors.onSurfaceVariant)
                            }
                        },
                        confirmButton={TextButton(onClick={appearanceExpanded=false}){Text(tr("সম্পন্ন","Done"))}}
                    )
                }
                if(!customer)OutlinedCard(shape=RoundedCornerShape(20.dp),modifier=Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(horizontal=14.dp,vertical=4.dp),verticalArrangement=Arrangement.spacedBy(4.dp)) {
                        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                            Column(Modifier.weight(1f)){
                                Text(tr("অ্যাপের থিম","Appearance"),style=MaterialTheme.typography.titleSmall)
                                Text(themeLabels[mode],style=MaterialTheme.typography.bodySmall,color=colors.onSurfaceVariant)
                            }
                            TextButton(onClick={appearanceExpanded=!appearanceExpanded}){
                                Text(if(appearanceExpanded)tr("বন্ধ","Close") else tr("পরিবর্তন","Change"))
                            }
                        }
                        if(appearanceExpanded){
                            themeLabels.forEachIndexed { i,label ->
                                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                                    RadioButton(selected=mode==i,onClick={mode=i; prefs.edit().putInt("theme_mode",i).apply()})
                                    Text(label,style=MaterialTheme.typography.bodyMedium)
                                }
                            }
                        }
                    }
                }
                if(customer) {
                    CommercialActivationPanel(bn)
                } else {
                    Text(tr("Telegram অ্যাকাউন্ট","Telegram account"),style=MaterialTheme.typography.headlineMedium,fontWeight=FontWeight.Bold)
                    NativeLoginPanel(bn)
                }
                if(!customer)Text(tr("অ্যাপের সংস্করণ","App version")+" · "+BuildConfig.VERSION_NAME,color=colors.onSurfaceVariant,style=MaterialTheme.typography.labelSmall)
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
