package com.nativeautoposter.pro.nativeengine
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
internal fun nativeCommercialIdle():Boolean=false
internal fun nativeCommercialLogoutProof(scope:AccountScope):CommercialLogoutProof?=null
internal fun nativeCommercialForgetLogoutProof(scope:AccountScope)=Unit
internal fun nativeCommercialStop()=Unit
internal fun nativeCommercialPauseForCode():Boolean=false
internal fun nativeCommercialResumePaused():Boolean=false
@Composable internal fun CommercialNativeLoginPanel(bn:Boolean){
    Text(if(bn)"এই candidate-এ native TDLib নেই।" else "Native TDLib is not included in this candidate.")
}
