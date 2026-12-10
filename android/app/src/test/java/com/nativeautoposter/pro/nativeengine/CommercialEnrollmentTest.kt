package com.nativeautoposter.pro.nativeengine

import org.junit.Assert.*
import org.junit.Test
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.UUID

class CommercialEnrollmentTest {
    private val device=UUID.fromString("00000000-0000-4000-8000-000000000003")
    private val customer=UUID.fromString("00000000-0000-4000-8000-000000000001")
    private val license=UUID.fromString("00000000-0000-4000-8000-000000000002")
    private val fp="a".repeat(64)
    private val nonce=ByteArray(32)
    private val code="NAP-A1."+CommercialDeviceProof.b64(nonce)
    @Test fun canonicalCodeAndRenewalProof(){
        assertTrue(CommercialDeviceProof.validCode(code))
        assertFalse(CommercialDeviceProof.validCode(code+"="))
        assertFalse(CommercialDeviceProof.validCode(code.dropLast(1)+"B"))
        val b=LicenseBinding(customer,license,device,fp)
        val expected=listOf("NAP1-DEVICE-RENEW","native-autoposter-license",customer.toString(),license.toString(),device.toString(),fp,CommercialDeviceProof.b64(nonce),"1800000000").joinToString("\n")
        assertEquals(expected,String(CommercialDeviceProof.renewal(b,nonce,1800000000L),Charsets.US_ASCII))
    }
    @Test fun activationProofDoesNotContainPlaintextCode(){
        val bytes=CommercialDeviceProof.activation(code,device,fp,nonce,1800000000L)
        val fields=String(bytes,Charsets.US_ASCII).split('\n')
        assertEquals(7,fields.size);assertEquals("NAP1-DEVICE-ACTIVATE",fields[0])
        assertEquals(device.toString(),fields[2]);assertEquals(fp,fields[3])
        assertTrue(fields[4].matches(Regex("[0-9a-f]{64}")));assertFalse(String(bytes).contains(code))
    }
    @Test fun generatedDerSignatureHasRaw64Bytes(){
        val pair=KeyPairGenerator.getInstance("EC").apply{initialize(ECGenParameterSpec("secp256r1"))}.generateKeyPair()
        val der=Signature.getInstance("SHA256withECDSA").run{initSign(pair.private);update(nonce);sign()}
        assertEquals(64,CommercialDeviceProof.rawSignature(der).size)
        assertEquals(64,CommercialDeviceProof.fingerprint(pair.public.encoded).length)
    }
    @Test fun invalidDerRejected(){
        for(v in listOf(byteArrayOf(),byteArrayOf(48,6,2,1,0,2,1,1),byteArrayOf(48,6,2,1,-1,2,1,1),byteArrayOf(48,7,2,2,0,1,2,1,1))){
            assertTrue(runCatching{CommercialDeviceProof.rawSignature(v)}.isFailure)
        }
    }
    @Test fun newPendingAndBoundRecordsRoundTrip(){
        val initial=EnrollmentRecord(device,fp)
        val binding=LicenseBinding(customer,license,device,fp)
        for(record in listOf(initial,initial.copy(pending=true),initial.copy(binding=binding)))
            assertEquals(record,EnrollmentCodec.decode(EnrollmentCodec.encode(record)))
        assertTrue(runCatching{initial.copy(pending=true,binding=binding)}.isFailure)
        assertTrue(runCatching{initial.copy(binding=binding.copy(device=customer))}.isFailure)
        assertTrue(runCatching{EnrollmentCodec.decode(EnrollmentCodec.encode(initial)+byteArrayOf(10))}.isFailure)
    }
}
