package com.nativeautoposter.pro.nativeengine

/** Conservative snapshot of provider-reported permissions. Never a delivery guarantee. */
internal enum class DestinationRole { OWNER, ADMIN, MEMBER, RESTRICTED_MEMBER, NON_MEMBER, UNKNOWN }
internal enum class DestinationPermissionState { AVAILABLE, DENIED, UNSUPPORTED, UNKNOWN }
internal data class ContentPermissions(val text:Boolean=false,val photo:Boolean=false,val video:Boolean=false) {
    fun intersect(other:ContentPermissions) = ContentPermissions(text&&other.text,photo&&other.photo,video&&other.video)
    fun any() = text || photo || video
}
internal data class DestinationFacts(
    val kind:LiveChatKind,val role:DestinationRole,
    val channelPost:Boolean=false,
    val general:ContentPermissions=ContentPermissions(),
    val personal:ContentPermissions=ContentPermissions(),
    val unsupported:Boolean=false
)
internal data class DestinationAssessment(
    val state:DestinationPermissionState,val content:ContentPermissions=ContentPermissions()
)
internal data class LiveDestinationPermission(val chatId:Long,val accountId:Long,val assessment:DestinationAssessment,val ownedChannel:Boolean=false,val groupManager:Boolean=false,val forumOwner:Boolean=false)
internal object DestinationPermissionRules {
    private val all = ContentPermissions(true,true,true)
    fun assess(facts:DestinationFacts):DestinationAssessment {
        if(facts.unsupported) return DestinationAssessment(DestinationPermissionState.UNSUPPORTED)
        if(facts.role==DestinationRole.UNKNOWN) return DestinationAssessment(DestinationPermissionState.UNKNOWN)
        if(facts.role==DestinationRole.NON_MEMBER) return DestinationAssessment(DestinationPermissionState.DENIED)
        val content = if(facts.kind==LiveChatKind.CHANNEL) {
            if(facts.role==DestinationRole.OWNER || (facts.role==DestinationRole.ADMIN && facts.channelPost)) all else ContentPermissions()
        } else when(facts.role) {
            DestinationRole.OWNER,DestinationRole.ADMIN -> all
            DestinationRole.MEMBER -> facts.general
            DestinationRole.RESTRICTED_MEMBER -> facts.general.intersect(facts.personal)
            else -> ContentPermissions()
        }
        return DestinationAssessment(if(content.any()) DestinationPermissionState.AVAILABLE else DestinationPermissionState.DENIED,content)
    }
}
