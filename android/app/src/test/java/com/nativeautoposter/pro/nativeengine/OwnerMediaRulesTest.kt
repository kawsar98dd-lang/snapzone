package com.nativeautoposter.pro.nativeengine

import org.junit.Assert.*
import org.junit.Test

class OwnerMediaRulesTest {
    @Test fun limitsAndTypes(){
        assertTrue(OwnerMediaRules.acceptsMime(OwnerMediaKind.PHOTO,"image/jpeg"))
        assertTrue(OwnerMediaRules.acceptsMime(OwnerMediaKind.PHOTO,"image/png"))
        assertFalse(OwnerMediaRules.acceptsMime(OwnerMediaKind.PHOTO,"image/gif"))
        assertFalse(OwnerMediaRules.acceptsMime(OwnerMediaKind.VIDEO,null))
        assertTrue(OwnerMediaRules.acceptsMime(OwnerMediaKind.VIDEO,"video/mp4"))
        for(kind in OwnerMediaKind.entries){
            val max=OwnerMediaRules.maxBytes(kind)
            assertTrue(OwnerMediaRules.validSize(kind,max))
            assertFalse(OwnerMediaRules.validSize(kind,max+1))
            assertFalse(OwnerMediaRules.validSize(kind,0))
            assertFalse(OwnerMediaRules.validSize(kind,Long.MAX_VALUE))
        }
    }
    @Test fun dimensionsAndDuration(){
        assertTrue(OwnerMediaRules.validPhoto(1000,1000))
        assertFalse(OwnerMediaRules.validPhoto(0,100))
        assertFalse(OwnerMediaRules.validPhoto(9999,9999))
        assertFalse(OwnerMediaRules.validPhoto(100,2100))
        assertTrue(OwnerMediaRules.validVideo(4096,4096,600_000_000))
        assertFalse(OwnerMediaRules.validVideo(4097,1,1))
        assertFalse(OwnerMediaRules.validVideo(1,1,600_000_001))
        assertFalse(OwnerMediaRules.validVideo(1,1,0))
    }
}
