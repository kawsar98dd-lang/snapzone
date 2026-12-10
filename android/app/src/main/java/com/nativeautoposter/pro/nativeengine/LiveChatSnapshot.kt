package com.nativeautoposter.pro.nativeengine

/** Explicit, bounded, read-only preview of the currently authenticated account's main chat list.
 * No messages, members, join actions or posting permission inferred from membership. */
internal enum class LiveChatKind { GROUP, CHANNEL }
internal data class LiveChatRow(val id: Long,val title: String,val kind: LiveChatKind)
internal data class LiveChatSnapshot(val rows: List<LiveChatRow>,val inspected: Int,val partial: Boolean)
internal object LiveChatRules {
    const val LIMIT=50
    fun boundedIds(ids: LongArray): List<Long> = ids.asSequence().filter { it!=0L }.distinct().take(LIMIT).toList()
    fun validSearch(query:String)=query.trim().length in 2..80 && query.none { Character.isISOControl(it) }
    fun title(raw:String):String = raw.filterNot { Character.isISOControl(it) || Character.getType(it)==Character.FORMAT.toInt() }.take(160)
}
