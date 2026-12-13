package com.nativeautoposter.pro.nativeengine

/** Explicit one-time text action in a forum owned by the authenticated account.
 * No scheduling, bulk posting, automatic retries or default-topic fallback. */
internal data class OwnedForumTopic(val accountId:Long,val chatId:Long,val topicId:Int,val title:String)
internal object OwnedForumRules {
    const val LIMIT=20
    fun valid(topic:OwnedForumTopic)=topic.accountId>0&&topic.chatId<0&&topic.topicId>0&&topic.title.isNotBlank()
    fun permits(p:LiveDestinationPermission,account:Long,chat:Long,topic:OwnedForumTopic,consent:Boolean):Boolean =
        consent&&valid(topic)&&account==topic.accountId&&chat==topic.chatId&&
            p.accountId==account&&p.chatId==chat&&p.forumOwner&&p.groupManager&&!p.ownedChannel&&
            p.assessment.state==DestinationPermissionState.AVAILABLE&&p.assessment.content.text
    fun matches(expected:Int?,actual:Int?):Boolean=expected==null||expected>0&&expected==actual
}
