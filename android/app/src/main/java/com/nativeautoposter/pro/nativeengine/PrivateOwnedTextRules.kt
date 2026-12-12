package com.nativeautoposter.pro.nativeengine

/** Build-time private test restriction only. Existing live ownership, account
 * identity, foreground, lease and durable receipt checks remain mandatory. */
internal object PrivateOwnedTextRules {
    fun pinned(enabled:Boolean,pinnedChat:Long,selectedChat:Long):Boolean =
        enabled&&pinnedChat<0L&&selectedChat==pinnedChat
    fun allowed(enabled:Boolean,pinnedChat:Long,selectedChat:Long,at:Int,
        onceEnabled:Boolean=false,now:Long=0L):Boolean =
        pinned(enabled,pinnedChat,selectedChat)&&(at==0||
            (onceEnabled&&OwnerPostRules.validSchedule(at.toLong(),now)))
    /** Only existing locally journaled plain text schedules may be controlled;
     * caller separately verifies provider type, ownership, receipt and freshness. */
    fun controlAllowed(enabled:Boolean,onceEnabled:Boolean,pinnedChat:Long,selectedChat:Long):Boolean =
        onceEnabled&&pinned(enabled,pinnedChat,selectedChat)
}
