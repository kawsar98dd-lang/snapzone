package com.nativeautoposter.pro.nativeengine

/** This is only the build-time private test restriction. Existing live ownership,
 * account identity, foreground, lease and durable receipt checks remain mandatory. */
internal object PrivateOwnedTextRules {
    fun allowed(enabled:Boolean,pinnedChat:Long,selectedChat:Long,at:Int):Boolean =
        enabled&&pinnedChat<0L&&selectedChat==pinnedChat&&at==0
}
