package com.nativeautoposter.pro.nativeengine
import androidx.compose.runtime.Composable
internal fun projectNativeIdle()=true
internal fun projectNativeStop()=Unit
@Composable internal fun ProjectNativeLoginPanel(bn:Boolean,license:ProjectLicenseClient,slots:List<String>,enabled:Boolean)=Unit

internal fun projectNativeLogoutConfirmed(slot:java.util.UUID)=false
