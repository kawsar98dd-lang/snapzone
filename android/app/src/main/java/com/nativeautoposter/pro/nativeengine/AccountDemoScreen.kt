package com.nativeautoposter.pro.nativeengine

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.util.UUID

/** Explicitly synthetic, in-memory only. No credentials, native session or network.
 * Never use this demo as a production activation route. */
@Composable
internal fun AccountDemoScreen(bn: Boolean, onBack: () -> Unit) {
    val tr: (String,String)->String = { b,e -> if(bn)b else e }
    val customer=remember { UUID.randomUUID() }
    val license=remember { UUID.randomUUID() }
    val registry=remember { AccountRegistry(customer,license).also {
        check(it.applyPolicy(SlotPolicy(customer,license,1,5,100,true)))
    } }
    var limit by remember { mutableIntStateOf(5) }
    var revision by remember { mutableLongStateOf(1L) }
    var sequence by remember { mutableLongStateOf(0L) }
    var slots by remember { mutableStateOf(registry.snapshot()) }
    var selected by remember { mutableStateOf<AccountScope?>(null) }
    var pendingRemoval by remember { mutableStateOf<AccountScope?>(null) }
    fun refresh() {
        slots=registry.snapshot()
        if (selected?.let { registry.canOperate(it,1) } != true) selected=null
    }
    TextButton(onClick=onBack) { Text(tr("ফিরে যান","Back")) }
    Text(tr("অ্যাকাউন্ট ম্যানেজার","Account manager"),style=MaterialTheme.typography.headlineMedium,fontWeight=FontWeight.Bold)
    Text(tr("অফলাইন ডেমো · বাস্তব লাইসেন্স বা Telegram সংযোগ নয়","Offline demo · no real license or Telegram connection"),
        color=MaterialTheme.colorScheme.primary,style=MaterialTheme.typography.labelLarge)
    Text(tr("আসল ফোন নম্বর, API hash, OTP বা পাসওয়ার্ড এখানে দেওয়ার প্রয়োজন নেই।","No real phone number, API hash, OTP or password is needed here."))
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(10.dp)) {
            Text(tr("নমুনা প্যাকেজ","Sample package"),fontWeight=FontWeight.SemiBold)
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(4.dp)) {
                for (n in listOf(5,10,15,20,30)) {
                    FilterChip(selected=limit==n,onClick={
                        if(limit!=n && registry.applyPolicy(SlotPolicy(customer,license,revision+1,n,100,true))) {
                            revision++; limit=n; refresh()
                        }
                    },label={ Text(n.toString()) })
                }
            }
            Text(tr("ব্যবহৃত স্লট","Used slots")+": "+slots.size+" / "+limit,style=MaterialTheme.typography.titleLarge)
            LinearProgressIndicator(progress={ (slots.size.toFloat()/limit).coerceIn(0f,1f) },modifier=Modifier.fillMaxWidth())
            if(slots.size>limit) Text(tr("অতিরিক্ত স্লট সংরক্ষিত, ব্যবহার বন্ধ।","Excess slots are preserved and parked."))
            Button(enabled=slots.size<limit,onClick={
                registry.reserve(1)?.let {
                    sequence++
                    check(registry.verifyIdentity(it.scope,sequence,1))
                    refresh()
                }
            },modifier=Modifier.fillMaxWidth()) { Text(tr("নমুনা অ্যাকাউন্ট যোগ করুন","Add demo account")) }
        }
    }
    Text(tr("অ্যাকাউন্ট তালিকা","Account list"),style=MaterialTheme.typography.titleMedium,fontWeight=FontWeight.SemiBold)
    if(slots.isEmpty()) Text(tr("এখনো কোনো নমুনা অ্যাকাউন্ট নেই।","No sample accounts yet."))
    for(slot in slots) {
        key(slot.scope.slot) {
            val eligible=registry.canOperate(slot.scope,1)
            OutlinedCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
                    Text(tr("নমুনা অ্যাকাউন্ট","Demo account")+" "+slot.providerId,fontWeight=FontWeight.Medium)
                    Text(if(selected==slot.scope) tr("নির্বাচিত","Selected") else if(eligible) tr("নমুনা স্লট","Sample slot") else tr("সাময়িকভাবে বন্ধ","Parked"),
                        color=MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                        TextButton(enabled=eligible && selected!=slot.scope,onClick={selected=slot.scope}) { Text(tr("নির্বাচন","Select")) }
                        TextButton(onClick={pendingRemoval=slot.scope}) { Text(tr("ডেমো সরান","Remove demo")) }
                    }
                }
            }
        }
    }
    pendingRemoval?.let { scope ->
        AlertDialog(onDismissRequest={pendingRemoval=null},title={Text(tr("নমুনা সরাবেন?","Remove sample?"))},
            text={Text(tr("শুধু এই অফলাইন ডেমোর স্লট সরানো হবে। বাস্তব ডেটা বা Telegram session প্রভাবিত হবে না।","Only this offline demo slot will be removed. No real data or Telegram session is affected."))},
            confirmButton={TextButton(onClick={
                if(registry.beginClose(scope)) registry.confirmClosed(scope)
                pendingRemoval=null; refresh()
            }){Text(tr("সরান","Remove"))}},
            dismissButton={TextButton(onClick={pendingRemoval=null}){Text(tr("বাতিল","Cancel"))}})
    }
}
