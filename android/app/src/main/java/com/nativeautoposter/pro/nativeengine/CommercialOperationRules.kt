package com.nativeautoposter.pro.nativeengine

/** Only explicitly confirmed single operations to an owned channel may be considered.
 * Entitlement alone is not provider permission. Future provider adapter must recheck
 * destination ownership and content permissions at dispatch. No sender is enabled here. */
internal enum class CommercialOperation(val features:Set<PostingFeature>){
    TEXT(setOf(PostingFeature.TEXT)),
    PHOTO(setOf(PostingFeature.MEDIA)),
    VIDEO(setOf(PostingFeature.MEDIA)),
    ONCE_TEXT(setOf(PostingFeature.TEXT,PostingFeature.ONCE)),
    ONCE_PHOTO(setOf(PostingFeature.MEDIA,PostingFeature.ONCE)),
    ONCE_VIDEO(setOf(PostingFeature.MEDIA,PostingFeature.ONCE))
}
internal object CommercialOperationRules {
    fun allows(mask:Int,operation:CommercialOperation):Boolean =
        operation.features.all{FeaturePolicy.allows(mask,it)}
}
