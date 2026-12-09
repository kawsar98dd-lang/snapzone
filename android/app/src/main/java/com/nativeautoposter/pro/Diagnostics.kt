package com.nativeautoposter.pro

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

internal fun networkFailure(e:Exception):String=when(e){
    is SafeError->ClientRules.safeFailure(e.code)
    is java.net.SocketTimeoutException->"NETWORK_TIMEOUT"
    is java.net.UnknownHostException->"DNS_FAILURE"
    is javax.net.ssl.SSLException->"TLS_FAILURE"
    is org.json.JSONException->"INVALID_API_RESPONSE"
    else->"NETWORK_FAILURE"
}

@Composable internal fun MetricTile(label:String,value:Int,modifier:Modifier=Modifier){
    Card(modifier,colors=CardDefaults.cardColors(containerColor=MaterialTheme.colorScheme.surfaceVariant)){
        Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(4.dp)){
            Text(label,style=MaterialTheme.typography.bodySmall)
            Text(value.toString(),style=MaterialTheme.typography.headlineMedium,fontWeight=FontWeight.Bold)
        }
    }
}

@Composable internal fun DiagnosticsPanel(tr:(String,String)->String,working:Boolean,enrolled:Boolean,secure:Boolean,lastFailure:String,diagnostic:String,diagnosticVersion:String,url:String,origin:String,onUrl:(String)->Unit,onClear:()->Unit,onProbe:()->Unit){
    Card(Modifier.fillMaxWidth()){
        Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(10.dp)){
            Text(tr("সংযোগ পরীক্ষা","Connection check"),style=MaterialTheme.typography.titleLarge)
            Text(tr("শুধু API health পরীক্ষা হবে। কোনো টোকেন, OTP বা পোস্ট পাঠানো হবে না।","Only public API health is checked. No tokens, OTP or posts are sent."))
            if(!enrolled)OutlinedTextField(value=url,onValueChange=onUrl,label={Text("HTTPS API URL")},singleLine=true,enabled=!working,modifier=Modifier.fillMaxWidth())
            Button(enabled=!working&&(if(enrolled)origin else url).isNotBlank(),onClick=onProbe,modifier=Modifier.fillMaxWidth()){Text(tr("API পরীক্ষা করুন","Check API"))}
            val hint=when(diagnostic){
                "API_REACHABLE"->tr("API পৌঁছানো যাচ্ছে। D1, Worker বা Telegram সফল প্রমাণিত নয়।","API reachable. D1, worker and Telegram are not verified.")
                "INVALID_API_URL"->tr("শুধু HTTPS origin দিন; শেষে /v1 বা অন্য path দেবেন না।","Use only an HTTPS origin, without /v1 or another path.")
                "DNS_FAILURE"->tr("ডোমেইন ও ইন্টারনেট পরীক্ষা করুন।","Check the domain and internet connection.")
                "TLS_FAILURE"->tr("TLS সার্টিফিকেট ঠিক করুন; নিরাপত্তা বাইপাস করবেন না।","Fix TLS certificate; do not bypass security.")
                "NETWORK_TIMEOUT"->tr("সার্ভার সময়মতো উত্তর দেয়নি। Worker deployment পরীক্ষা করুন।","Server timed out. Check Worker deployment.")
                "INVALID_API_RESPONSE","API_ERROR"->tr("সঠিক API deployment ও /v1/health রুট যাচাই করুন।","Check the API deployment and /v1/health route.")
                "NOT_CHECKED"->tr("এখনো পরীক্ষা হয়নি।","Not checked yet.")
                "CHECKING"->tr("পরীক্ষা চলছে।","Checking.")
                else->tr("সংযোগ ব্যর্থ। ইন্টারনেট ও API পরীক্ষা করুন।","Connection failed. Check internet and API.")
            }
            Text(hint)
            if(diagnosticVersion.isNotBlank())Text("API version: $diagnosticVersion")
            HorizontalDivider()
            Text(tr("নিরাপদ রিপোর্ট (কপি করে জানাতে পারেন)","Safe report (share manually)"),fontWeight=FontWeight.SemiBold)
            SelectionContainer{Text("App: V10.3.1\nWorkspace: ${if(enrolled)"ENROLLED" else "NOT_ENROLLED"}\nAPI: $diagnostic\nLast operation error: $lastFailure\nScreen protection: ${if(secure)"ON" else "OFF"}\nProduction: BLOCKED")}
            Text(tr("রিপোর্টে কোনো URL, ফোন নম্বর, টোকেন বা সেশন নেই। সমস্যা হলে শুধু রিপোর্টের তথ্য জানান।","Report contains no URL, phone number, token or session. Share only report values."),style=MaterialTheme.typography.bodySmall)
            if(!enrolled)OutlinedButton(enabled=!working&&url.isNotBlank(),onClick=onClear){Text(tr("URL লুকিয়ে রিপোর্ট দেখুন","Clear URL for report screenshot"))}
        }
    }
}
