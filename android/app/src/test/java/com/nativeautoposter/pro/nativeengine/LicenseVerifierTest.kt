package com.nativeautoposter.pro.nativeengine

import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class LicenseVerifierTest {
    private val pair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
    private val verifier = LicenseVerifier(mapOf("test-key" to pair.public.encoded))
    private val binding = LicenseBinding(UUID.randomUUID(),UUID.randomUUID(),UUID.randomUUID(),"a".repeat(64))
    private val challenge = ByteArray(32) { it.toByte() }
    private val now = 1_800_000_000L
    private fun b64(b: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(b)
    private fun payload(revision: Long=1, limit: Int=5, mask: Int=1, enabled: Boolean=true, duration: Long=60) =
        listOf("NAP1","native-autoposter-license","native-autoposter-android","test-key",
            binding.customer.toString(),binding.license.toString(),binding.device.toString(),binding.fingerprint,b64(challenge),
            revision.toString(),limit.toString(),mask.toString(),if(enabled)"1" else "0",now.toString(),(now+duration).toString()).joinToString("\n")
    private fun token(text: String=payload()): String {
        val bytes = text.toByteArray(Charsets.US_ASCII)
        val signature = Signature.getInstance("SHA256withECDSA").run { initSign(pair.private); update(bytes); sign() }
        var i=2
        fun scalar(): ByteArray {
            check(signature[i++]==2.toByte())
            val len=signature[i++].toInt()
            val part=signature.copyOfRange(i,i+len); i+=len
            val positive=if(part.size==33)part.copyOfRange(1,33)else part
            return ByteArray(32-positive.size)+positive
        }
        val raw=scalar()+scalar()
        return "NAP1.test-key."+b64(bytes)+"."+b64(raw)
    }
    private fun verify(raw: String=token(), expected: LicenseBinding=binding, nonce: ByteArray=challenge,
                       sent: Long=1000, received: Long=2000) = verifier.verify(raw,expected,nonce,sent,received)

    @Test fun authenticLeaseAndConservativeTime() {
        val lease=verify()!!
        assertEquals(now+1,lease.trustedNow(2000))
        assertEquals(5,lease.policy(2000)!!.limit)
        assertTrue(lease.allows(PostingFeature.TEXT,2000))
        assertFalse(lease.allows(PostingFeature.MEDIA,2000))
        assertNull(lease.trustedNow(1999))
        assertNull(lease.trustedNow(61_000))
        assertNull(lease.policy(Long.MAX_VALUE))
    }
    @Test fun alteredPayloadOrSignatureRejected() {
        val raw=token()
        val parts=raw.split('.').toMutableList()
        parts[2]=b64(payload(limit=30).toByteArray())
        assertNull(verify(parts.joinToString(".")))
        val signatureBytes=Base64.getUrlDecoder().decode(raw.substringAfterLast('.'))
        val changed=signatureBytes.copyOf()
        changed[0]=(changed[0].toInt() xor 1).toByte()
        assertFalse(signatureBytes.contentEquals(changed))
        val altered=raw.substringBeforeLast('.')+"."+b64(changed)
        assertNotEquals(raw,altered)
        assertNull(verify(altered))
        assertNull(verify(raw.replace("test-key","untrusted")))
    }
    @Test fun wrongTenantLicenseDeviceFingerprintRejected() {
        for (other in listOf(binding.copy(customer=UUID.randomUUID()),binding.copy(license=UUID.randomUUID()),
            binding.copy(device=UUID.randomUUID()),binding.copy(fingerprint="b".repeat(64)))) assertNull(verify(expected=other))
    }
    @Test fun nonceAndSlowOrInvalidClockRejected() {
        assertNull(verify(nonce=ByteArray(32)))
        assertNull(verify(nonce=ByteArray(31)))
        assertNull(verify(received=31_001))
        assertNull(verify(sent=2001))
        assertNull(verify(sent=-1))
        assertNull(verify(token(payload(duration=1))))
    }
    @Test fun malformedSignedClaimsRejected() {
        for (text in listOf(payload(limit=31),payload(limit=6),payload(mask=32),payload(mask=-1),
            payload(revision=0),payload(duration=86_401),payload(duration=0),payload()+"\n",
            payload().replace("native-autoposter-android","another-app"),
            payload().replace("native-autoposter-license","another-issuer"),
            payload().replace("\n5\n","\n05\n"))) assertNull(verify(token(text)))
    }
    @Test fun noTrustKeysMeansNoAuthorization() {
        assertNull(LicenseVerifier(emptyMap()).verify(token(),binding,challenge,1000,2000))
    }
    @Test fun allApprovedPackagesAndDisabledLease() {
        for (n in listOf(5,10,15,20,30)) assertEquals(n,verify(token(payload(limit=n)))!!.limit)
        val disabled=verify(token(payload(enabled=false)))!!
        assertFalse(disabled.allows(PostingFeature.TEXT,2000))
        assertFalse(disabled.policy(2000)!!.enabled)
    }
    @Test fun integrationEnforcesSlotsFeatureAndExpiry() {
        val registry=AccountRegistry(binding.customer,binding.license)
        val gate=LicensedRegistry(registry,binding)
        assertNull(gate.reserve(2000))
        val lease=verify()!!
        assertTrue(gate.accept(lease,2000))
        val slot=gate.reserve(2000)!!.scope
        assertFalse(gate.permits(slot,PostingFeature.TEXT,2000))
        assertTrue(gate.verifyIdentity(slot,123,2000))
        assertTrue(gate.permits(slot,PostingFeature.TEXT,2000))
        assertFalse(gate.permits(slot,PostingFeature.MEDIA,2000))
        repeat(4){ assertNotNull(gate.reserve(2000)) }
        assertNull(gate.reserve(2000))
        assertFalse(gate.permits(slot,PostingFeature.TEXT,61_000))
        assertFalse(gate.accept(lease,2000))
        val suspended=verify(token(payload(revision=2,enabled=false)))!!
        assertTrue(gate.accept(suspended,2000))
        assertFalse(gate.permits(slot,PostingFeature.TEXT,2000))
        assertNull(gate.reserve(2000))
        gate.invalidate()
        assertNull(gate.reserve(2000))
    }
    @Test fun invalidatedLeaseCannotBeReaccepted() {
        val registry=AccountRegistry(binding.customer,binding.license)
        val gate=LicensedRegistry(registry,binding)
        val lease=verify()!!
        assertTrue(gate.accept(lease,2000))
        gate.invalidate()
        assertFalse(gate.accept(lease,2000))
        assertFalse(LicensedRegistry(registry,binding).accept(lease,2000))
        assertTrue(gate.accept(verify(token(payload(revision=2)))!!,2000))
    }

    @Test fun commercialAdmissionDowngradeAndExpiryParkExistingSlots(){
        val r=AccountRegistry(binding.customer,binding.license)
        val gate=LicensedRegistry(r,binding)
        assertTrue(gate.accept(verify(token(payload(limit=10)))!!,2000))
        val slots=(1..10).map{gate.reserve(2000)!!.scope}
        assertNull(gate.reserve(2000))
        assertTrue(slots.all{gate.canStart(it,2000)})
        assertFalse(gate.canStart(slots[0].copy(customer=UUID.randomUUID()),2000))
        assertFalse(gate.permits(slots[0],PostingFeature.TEXT,2000))
        assertTrue(gate.accept(verify(token(payload(revision=2,limit=5)))!!,2000))
        assertEquals(10,r.snapshot().size)
        assertEquals(5,slots.count{gate.canStart(it,2000)})
        assertNull(gate.reserve(2000))
        assertFalse(gate.canStart(slots[0],61_000))
        gate.invalidate();assertFalse(gate.canStart(slots[0],2000))
    }
    @Test fun recoveryProofDomainAndCanonicalFields(){
        val proof=CommercialDeviceProof.recovery(binding.device,binding.fingerprint,challenge,now)
        assertEquals(listOf("NAP1-DEVICE-RECOVER","native-autoposter-license",binding.device.toString(),
            binding.fingerprint,b64(challenge),now.toString()).joinToString("\n"),String(proof,Charsets.US_ASCII))
        assertTrue(runCatching{CommercialDeviceProof.recovery(binding.device,binding.fingerprint,ByteArray(31),now)}.isFailure)
    }

    @Test fun disconnectPreservesSlotButRequiresFreshProviderIdentity(){
        val r=AccountRegistry(binding.customer,binding.license)
        val gate=LicensedRegistry(r,binding)
        assertTrue(gate.accept(verify()!!,2000))
        val slot=gate.reserve(2000)!!.scope
        assertTrue(gate.verifyIdentity(slot,77,2000))
        assertTrue(gate.permits(slot,PostingFeature.TEXT,2000))
        gate.disconnect(slot)
        assertFalse(gate.permits(slot,PostingFeature.TEXT,2000))
        assertTrue(gate.canStart(slot,2000))
        assertEquals(1,r.snapshot().size)
        assertEquals(77L,r.snapshot().single().providerId)
        assertFalse(gate.verifyIdentity(slot,78,2000))
        assertTrue(gate.verifyIdentity(slot,77,2000))
    }
    @Test fun eligibleSlotsExcludeDowngradeAndExpiredOrInvalidatedLease(){
        val r=AccountRegistry(binding.customer,binding.license)
        val gate=LicensedRegistry(r,binding)
        assertTrue(gate.eligibleSlots(2000).isEmpty())
        assertTrue(gate.accept(verify(token(payload(limit=10)))!!,2000))
        repeat(10){assertNotNull(gate.reserve(2000))}
        assertEquals(10,gate.eligibleSlots(2000).size)
        assertTrue(gate.accept(verify(token(payload(revision=2,limit=5)))!!,2000))
        assertEquals(5,gate.eligibleSlots(2000).size)
        assertEquals(10,r.snapshot().size)
        assertTrue(gate.eligibleSlots(61_000).isEmpty())
        gate.invalidate();assertTrue(gate.eligibleSlots(2000).isEmpty())
    }

    @Test fun operationRequiresEveryFeatureAndFreshIdentity(){
        val r=AccountRegistry(binding.customer,binding.license)
        val gate=LicensedRegistry(r,binding)
        assertTrue(gate.accept(verify(token(payload(mask=5)))!!,2000))
        val slot=gate.reserve(2000)!!.scope
        assertFalse(gate.permitsOperation(slot,CommercialOperation.ONCE_TEXT,2000))
        assertTrue(gate.verifyIdentity(slot,99,2000))
        assertTrue(gate.permitsOperation(slot,CommercialOperation.TEXT,2000))
        assertTrue(gate.permitsOperation(slot,CommercialOperation.ONCE_TEXT,2000))
        assertFalse(gate.permitsOperation(slot,CommercialOperation.PHOTO,2000))
        assertFalse(gate.permitsOperation(slot,CommercialOperation.ONCE_VIDEO,2000))
        assertTrue(gate.accept(verify(token(payload(revision=2,mask=2)))!!,2000))
        assertTrue(gate.permitsOperation(slot,CommercialOperation.PHOTO,2000))
        assertFalse(gate.permitsOperation(slot,CommercialOperation.ONCE_PHOTO,2000))
        assertFalse(gate.permitsOperation(slot,CommercialOperation.TEXT,2000))
        assertFalse(gate.permitsOperation(slot,CommercialOperation.PHOTO,61000))
        gate.disconnect(slot)
        assertFalse(gate.permitsOperation(slot,CommercialOperation.PHOTO,2000))
    }
    @Test fun operationMasksExhaustive(){
        for(mask in 0..31)for(op in CommercialOperation.entries){
            val expected=op.features.fold(0){a,f->a or f.bit}
            assertEquals((mask and expected)==expected,CommercialOperationRules.allows(mask,op))
        }
        assertFalse(CommercialOperationRules.allows(32,CommercialOperation.TEXT))
    }
}
