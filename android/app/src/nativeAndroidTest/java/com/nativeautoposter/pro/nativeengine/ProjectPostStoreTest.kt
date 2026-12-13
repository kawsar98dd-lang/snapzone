package com.nativeautoposter.pro.nativeengine

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

/** Real AtomicFile / filesystem checks. No Telegram connection; run only on debug package. */
@RunWith(AndroidJUnit4::class)
class ProjectPostStoreTest {
    private fun fixture(block:(File,ProjectPostStore)->Unit){
        val c=InstrumentationRegistry.getInstrumentation().targetContext
        check(c.packageName.endsWith(".dev"))
        val root=File(c.cacheDir,"project-post-test-"+UUID.randomUUID())
        check(root.mkdir())
        try{block(root,ProjectPostStore(root,42L))}finally{root.deleteRecursively()}
    }
    @Test fun terminalMediaCleanedBeforeReceiptExpires()=fixture{root,store->
        val t=1790000000L
        val r=store.begin(-100L,0,t)
        val dir=File(root,"project-post-stage-v1").also{check(it.mkdir())}
        val f=File(dir,ProjectMediaRules.fileName(r.attempt,OwnerMediaKind.PHOTO)).also{it.writeBytes(byteArrayOf(1))}
        store.finish(r.attempt,OwnerPostState.NOT_DISPATCHED,0,t+1)
        assertTrue(store.history(t+604802).isEmpty())
        assertFalse(f.exists())
    }
    @Test fun reviewedUncertainMediaPinsReceiptAfterRestart()=fixture{root,store->
        val t=1790000000L
        val r=store.begin(-100L,0,t)
        val dir=File(root,"project-post-stage-v1").also{check(it.mkdir())}
        val f=File(dir,ProjectMediaRules.fileName(r.attempt,OwnerMediaKind.VIDEO)).also{it.writeBytes(byteArrayOf(1))}
        store.review(r.attempt,true,t+1)
        val reopened=ProjectPostStore(root,42L)
        assertEquals(OwnerPostState.REVIEWED_UNCERTAIN,reopened.history(t+700000).single().record.state)
        assertTrue(f.exists())
        reopened.begin(-100L,0,t+700001)
        assertEquals(2,reopened.history(t+700001).size)
    }
    @Test fun unknownMediaPreserved()=fixture{root,store->
        val dir=File(root,"project-post-stage-v1").also{check(it.mkdir())}
        val f=File(dir,"unknown").also{it.writeBytes(byteArrayOf(1))}
        assertTrue(store.history(1790000000L).isEmpty())
        assertTrue(f.exists())
    }
    @Test fun explicitReviewedDiscardKeepsReceipt()=fixture{root,store->
        val t=1790000000L
        val r=store.begin(-100L,0,t)
        val dir=File(root,"project-post-stage-v1").also{check(it.mkdir())}
        val f=File(dir,ProjectMediaRules.fileName(r.attempt,OwnerMediaKind.PHOTO)).also{it.writeBytes(byteArrayOf(1))}
        assertFalse(store.discardReviewedMedia(true,true))
        store.review(r.attempt,true,t+1)
        assertFalse(store.discardReviewedMedia(false,true))
        assertFalse(store.discardReviewedMedia(true,false))
        assertTrue(f.exists())
        assertTrue(store.discardReviewedMedia(true,true))
        assertFalse(f.exists())
        assertEquals(OwnerPostState.REVIEWED_UNCERTAIN,store.history(t+2).single().record.state)
    }
    @Test fun explicitDiscardRefusesUnknownOrMultipleFiles()=fixture{root,store->
        val t=1790000000L
        val r=store.begin(-100L,0,t)
        val dir=File(root,"project-post-stage-v1").also{check(it.mkdir())}
        val f=File(dir,ProjectMediaRules.fileName(r.attempt,OwnerMediaKind.VIDEO)).also{it.writeBytes(byteArrayOf(1))}
        val unknown=File(dir,"unknown").also{it.writeBytes(byteArrayOf(2))}
        store.review(r.attempt,true,t+1)
        assertFalse(store.discardReviewedMedia(true,true))
        assertTrue(f.exists()&&unknown.exists())
    }
}
