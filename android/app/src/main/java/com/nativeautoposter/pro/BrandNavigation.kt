package com.nativeautoposter.pro

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

@Composable internal fun BrandHeader(tr:(String,String)->String,enrolled:Boolean,working:Boolean,onSettings:()->Unit){
    Row(Modifier.fillMaxWidth().padding(horizontal=16.dp,vertical=10.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)){
        Surface(shape=RoundedCornerShape(12.dp),color=MaterialTheme.colorScheme.primaryContainer){
            Box(Modifier.size(42.dp),contentAlignment=Alignment.Center){Text("AP",fontWeight=FontWeight.Bold,color=MaterialTheme.colorScheme.onPrimaryContainer)}
        }
        Column(Modifier.weight(1f)){
            Text("AutoPoster PRO",style=MaterialTheme.typography.titleLarge,fontWeight=FontWeight.Bold)
            Text(tr("V10.3.1 · পরীক্ষামূলক","V10.3.1 · Development"),style=MaterialTheme.typography.labelMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)
            Text(if(enrolled)tr("নিজস্ব ওয়ার্কস্পেস","Personal workspace")else tr("ওয়ার্কস্পেস সংযোগ বাকি","Workspace enrollment pending"),style=MaterialTheme.typography.labelSmall)
        }
        TextButton(enabled=!working,onClick=onSettings){Text(tr("সেটিংস","Settings"))}
    }
    HorizontalDivider()
}

@Composable internal fun FeatureLink(title:String,description:String,enabled:Boolean,onClick:()->Unit){
    OutlinedCard(onClick=onClick,enabled=enabled,modifier=Modifier.fillMaxWidth()){
        Row(Modifier.padding(14.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
            Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(3.dp)){
                Text(title,style=MaterialTheme.typography.titleMedium,fontWeight=FontWeight.SemiBold)
                Text(description,style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text("›",style=MaterialTheme.typography.headlineSmall)
        }
    }
}

internal fun featureDescription(page:String,tr:(String,String)->String)=when(page){
    "Accounts"->tr("ডেমো সিঙ্ক ও অ্যাকাউন্টের অবস্থা","Demo sync and account status")
    "Groups"->tr("অনুমোদিত গন্তব্য ও পোস্টিং নির্বাচন","Authorized destinations and opt-in")
    "Templates"->tr("পুনর্ব্যবহারযোগ্য লেখা","Reusable text")
    "Activity"->tr("জব, ফলাফল ও রসিদ","Jobs, outcomes and receipts")
    "Analytics"->tr("জবের সারসংক্ষেপ","Job overview")
    "Health"->tr("Worker ও সিস্টেম পরীক্ষা","Worker and system checks")
    "Media"->tr("মিডিয়া স্টোরেজের অবস্থা","Media storage status")
    "Schedule history"->tr("শিডিউলের ফলাফল","Schedule outcomes")
    "Settings"->tr("ভাষা, থিম ও ডায়াগনস্টিকস","Language, appearance and diagnostics")
    else->tr("ডিভাইস ও ওয়ার্কস্পেস সংযোগ","Device and workspace connection")
}

@Composable internal fun PrimaryNavigation(page:String,tr:(String,String)->String,enabled:Boolean,navigate:(String)->Unit){
    val pages=listOf("Home","Posts","Schedule","More")
    val selected=if(page in pages)page else "More"
    val labels=listOf(tr("হোম","Home"),tr("পোস্ট","Post"),tr("শিডিউল","Schedule"),tr("আরও","More"))
    NavigationBar(containerColor=MaterialTheme.colorScheme.surface,windowInsets=WindowInsets(0,0,0,0)){
        pages.forEachIndexed{i,p->
            NavigationBarItem(selected=selected==p,onClick={navigate(p)},enabled=enabled,icon={NavigationGlyph(p,selected==p)},label={Text(labels[i],maxLines=1)})
        }
    }
}

@Composable private fun NavigationGlyph(page:String,selected:Boolean){
    val color=if(selected)MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant
    Canvas(Modifier.size(24.dp)){
        val u=size.width/24f
        fun point(x:Float,y:Float)=Offset(x*u,y*u)
        fun line(x:Float,y:Float,x2:Float,y2:Float)=drawLine(color,point(x,y),point(x2,y2),strokeWidth=2*u,cap=StrokeCap.Round)
        when(page){
            "Home"->{line(3f,11f,12f,3f);line(12f,3f,21f,11f);line(6f,10f,6f,21f);line(18f,10f,18f,21f);line(6f,21f,18f,21f);line(10f,21f,10f,15f);line(14f,21f,14f,15f)}
            "Posts"->{drawRoundRect(color,topLeft=point(4f,4f),size=Size(16*u,16*u),cornerRadius=androidx.compose.ui.geometry.CornerRadius(3*u),style=Stroke(2*u));line(8f,12f,16f,12f);line(12f,8f,12f,16f)}
            "Schedule"->{drawCircle(color,radius=9*u,center=point(12f,12f),style=Stroke(2*u));line(12f,6f,12f,12f);line(12f,12f,16f,14f)}
            else->{for(x in listOf(5f,12f,19f))drawCircle(color,2*u,point(x,12f))}
        }
    }
}
