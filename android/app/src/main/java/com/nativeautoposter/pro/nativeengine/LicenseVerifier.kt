package com.nativeautoposter.pro.nativeengine

import java.math.BigInteger
import java.nio.charset.StandardCharsets
import java.security.AlgorithmParameters
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.PublicKey
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import java.util.UUID

/** Development wire format NAP1. Keys must come from trusted app configuration,
 * never an activation response. No actual production trust key is configured. */
internal data class LicenseBinding(val customer: UUID, val license: UUID, val device: UUID,
                                   val fingerprint: String) {
    init { require(fingerprint.matches(Regex("[0-9a-f]{64}"))) }
}

internal class VerifiedLease internal constructor(
    val binding: LicenseBinding,
    val revision: Long,
    val limit: Int,
    val featureMask: Int,
    val enabled: Boolean,
    val expiresAt: Long,
    private val anchorSeconds: Long,
    private val receivedElapsed: Long
) {
    /** elapsedRealtime milliseconds, not the user-adjustable wall clock. In-memory only. */
    fun trustedNow(elapsed: Long): Long? {
        if (elapsed < receivedElapsed || elapsed < 0) return null
        val delta = elapsed - receivedElapsed
        if (delta > 86_400_000L) return null
        val now = anchorSeconds + (delta + 999L)/1000L
        return now.takeIf { it < expiresAt }
    }
    fun policy(elapsed: Long): SlotPolicy? = trustedNow(elapsed)?.let {
        SlotPolicy(binding.customer,binding.license,revision,limit,expiresAt,enabled)
    }
    fun allows(feature: PostingFeature, elapsed: Long): Boolean =
        enabled && trustedNow(elapsed) != null && FeaturePolicy.allows(featureMask,feature)
}

internal class LicenseVerifier(trustedSpki: Map<String,ByteArray>) {
    private val kidPattern = Regex("[A-Za-z0-9_-]{1,32}")
    private val keys: Map<String,PublicKey> = trustedSpki.mapValues { (kid,spki) ->
        require(kidPattern.matches(kid) && spki.size in 64..256)
        val key = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(spki)) as ECPublicKey
        val params = AlgorithmParameters.getInstance("EC").apply { init(ECGenParameterSpec("secp256r1")) }
            .getParameterSpec(ECParameterSpec::class.java)
        require(key.params.curve == params.curve && key.params.generator == params.generator &&
            key.params.order == params.order && key.params.cofactor == params.cofactor)
        key
    }
    private val order = BigInteger("ffffffff00000000ffffffffffffffffbce6faada7179e84f3b9cac2fc632551",16)

    private fun decode(value: String, max: Int): ByteArray {
        require(value.length <= (max*4+2)/3 && value.matches(Regex("[A-Za-z0-9_-]+")))
        val bytes = Base64.getUrlDecoder().decode(value)
        require(bytes.size <= max && Base64.getUrlEncoder().withoutPadding().encodeToString(bytes) == value)
        return bytes
    }
    /** WebCrypto ECDSA raw r||s to JCA DER. Strict scalar range checks. */
    private fun der(raw: ByteArray): ByteArray {
        require(raw.size == 64)
        fun integer(part: ByteArray): ByteArray {
            val n = BigInteger(1,part)
            require(n.signum() > 0 && n < order)
            val v = n.toByteArray()
            return byteArrayOf(2,v.size.toByte()) + v
        }
        val values = integer(raw.copyOfRange(0,32)) + integer(raw.copyOfRange(32,64))
        return byteArrayOf(48,values.size.toByte()) + values
    }
    private fun number(text: String): Long {
        require(text.matches(Regex("0|[1-9][0-9]{0,15}")))
        return text.toLong().also { require(it <= 9_007_199_254_740_991L) }
    }

    /** Caller creates a cryptographically random 32-byte challenge per request,
     * keeps it in memory, and supplies its actual send/receive elapsedRealtime timestamps.
     * Must discard challenge after a response. Server signs challenge only after device proof.
     * No wall-clock or persisted token fallback. */
    fun verify(token: String, expected: LicenseBinding, challenge: ByteArray,
               sentElapsed: Long, receivedElapsed: Long): VerifiedLease? {
        return try {
            require(token.length <= 2048 && challenge.size == 32 && sentElapsed >= 0 &&
                receivedElapsed >= sentElapsed && receivedElapsed-sentElapsed <= 30_000L)
            val pieces = token.split('.')
            require(pieces.size == 4 && pieces[0] == "NAP1" && kidPattern.matches(pieces[1]))
            val key = keys[pieces[1]] ?: return null
            val payload = decode(pieces[2],1024)
            val sig = der(decode(pieces[3],64))
            require(Signature.getInstance("SHA256withECDSA").run {
                initVerify(key); update(payload); verify(sig)
            })
            require(payload.all { it.toInt() in 32..126 || it == 10.toByte() })
            val lines = String(payload,StandardCharsets.US_ASCII).split('\n')
            require(lines.size == 15 && lines[0] == "NAP1" &&
                lines[1] == "native-autoposter-license" && lines[2] == "native-autoposter-android" &&
                lines[3] == pieces[1])
            require(lines[4] == expected.customer.toString() && lines[5] == expected.license.toString() &&
                lines[6] == expected.device.toString() && lines[7] == expected.fingerprint)
            require(MessageDigest.isEqual(decode(lines[8],32),challenge))
            val revision = number(lines[9])
            val limit = number(lines[10])
            val mask = number(lines[11])
            require(revision > 0 && limit in setOf(5L,10L,15L,20L,30L) && mask in 0..31L)
            require(lines[12] == "0" || lines[12] == "1")
            val issued = number(lines[13])
            val expires = number(lines[14])
            require(issued > 0 && expires > issued && expires-issued <= 86_400L)
            val anchor = issued + (receivedElapsed-sentElapsed+999L)/1000L
            require(anchor < expires)
            VerifiedLease(expected,revision,limit.toInt(),mask.toInt(),lines[12]=="1",expires,anchor,receivedElapsed)
        } catch (_: Exception) { null }
    }
}

/** Development integration boundary. One instance owns registry and current verified lease.
 * Registry's raw policy methods remain internal for existing tests; do not expose to UI. */
internal class LicensedRegistry(private val registry: AccountRegistry, private val binding: LicenseBinding) {
    private var lease: VerifiedLease? = null
    @Synchronized fun accept(next: VerifiedLease, elapsed: Long): Boolean {
        if (next.binding != binding) return false
        val policy = next.policy(elapsed) ?: return false
        val current = lease
        if (current != null && next.revision <= current.revision) return false
        lease = null
        if (!registry.applyFreshPolicy(policy)) return false
        lease = next
        return true
    }
    @Synchronized fun invalidate() { lease = null }
    @Synchronized fun view(elapsed:Long):CommercialLeaseView? {
        val current=lease ?: return null
        val now=current.trustedNow(elapsed) ?: return null
        if(!current.enabled)return null
        return CommercialLeaseView(current.limit,current.featureMask,current.expiresAt,
            current.expiresAt-now,registry.snapshot().size)
    }
    @Synchronized fun eligibleSlots(elapsed:Long):List<AccountSlot> {
        val active=lease ?: return emptyList()
        val now=active.trustedNow(elapsed) ?: return emptyList()
        if(!active.enabled)return emptyList()
        return registry.snapshot().filter{registry.canStart(it.scope,now)}
    }
    @Synchronized fun disconnect(scope:AccountScope){registry.disconnect(scope)}
    @Synchronized fun canStart(scope:AccountScope,elapsed:Long):Boolean {
        val active=lease ?: return false
        val now=active.trustedNow(elapsed) ?: return false
        return active.enabled&&registry.canStart(scope,now)
    }
    @Synchronized fun reserve(elapsed: Long): AccountSlot? {
        val active = lease ?: return null
        val now = active.trustedNow(elapsed) ?: return null
        return registry.reserve(now)
    }
    @Synchronized fun releaseUnused(scope:AccountScope,elapsed:Long,neverInitialized:()->Boolean):Boolean {
        val active=lease?:return false
        val now=active.trustedNow(elapsed)?:return false
        return active.enabled&&registry.releaseUnused(scope,now,neverInitialized)
    }
    @Synchronized fun releaseLoggedOut(proof:CommercialLogoutProof,elapsed:Long,storageVerified:()->Boolean):Boolean {
        val active=lease?:return false
        val now=active.trustedNow(elapsed)?:return false
        return active.enabled&&registry.releaseLoggedOut(proof,now,storageVerified)
    }
    @Synchronized fun verifyIdentity(scope: AccountScope, id: Long, elapsed: Long): Boolean {
        val active = lease ?: return false
        val now = active.trustedNow(elapsed) ?: return false
        return registry.verifyIdentity(scope,id,now)
    }
    @Synchronized fun permitsOperation(scope:AccountScope,operation:CommercialOperation,elapsed:Long):Boolean {
        val active=lease ?: return false
        val now=active.trustedNow(elapsed) ?: return false
        return active.enabled&&CommercialOperationRules.allows(active.featureMask,operation)&&registry.canOperate(scope,now)
    }
    @Synchronized fun permits(scope: AccountScope, feature: PostingFeature, elapsed: Long): Boolean {
        val active = lease ?: return false
        val now = active.trustedNow(elapsed) ?: return false
        return active.allows(feature,elapsed) && registry.canOperate(scope,now)
    }
}
