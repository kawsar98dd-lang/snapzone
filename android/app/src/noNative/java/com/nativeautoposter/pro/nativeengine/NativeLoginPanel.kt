package com.nativeautoposter.pro.nativeengine

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable

@Composable internal fun NativeLoginPanel(bn: Boolean) {
    Text(if(bn) "এই build-এ Telegram native engine নেই। যাচাইকৃত owner-pilot APK প্রয়োজন।" else "This build does not include the Telegram native engine. A verified owner-pilot APK is required.")
}

@Suppress("UNUSED_PARAMETER")
internal fun nativeOwnerForegroundChanged(context:android.content.Context,foreground:Boolean) = Unit
