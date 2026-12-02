package app.bipplay.engine

import org.json.JSONArray
import org.json.JSONObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.Signature
import java.time.Instant
import java.util.Base64

/** Ed25519 checks and engine rules packs: good, bad signature, rollback, expired, clamping, data only. */
class RulePackTest {
    private fun ms(iso: String) = Instant.parse(iso).toEpochMilli()
    private val now = ms("2026-12-03T00:00:00Z")

    // ---- Ed25519 (RFC 8032 test vectors, and the JDK's own signer)

    @Test fun rfc8032Vectors() {
        val pub1 = Ed25519.hex("d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a")
        val sig1 = Ed25519.hex("e5564300c360ac729086e2cc806e828a84877f1eb8e5d974d873e065224901555fb8821590a33bacc61e39701cf9b46bd25bf5f0595bbe24655141438e7a100b")
        assertTrue(Ed25519.verify(pub1, ByteArray(0), sig1))
        val pub2 = Ed25519.hex("3d4017c3e843895a92b70aa74d1b7ebc9c982ccf2ec4968cc0cd55f12af4660c")
        val sig2 = Ed25519.hex("92a009a9f0d4cab8720e820b5f642540a2b27b5416503f8fb3762223ebdb69da085ac1e43e15996e458f3613d0f11d8c387b2eaeb4302aeeb00d291612bb0c00")
        assertTrue(Ed25519.verify(pub2, byteArrayOf(0x72), sig2))
        assertFalse(Ed25519.verify(pub2, byteArrayOf(0x73), sig2))
        assertFalse(Ed25519.verify(pub1, byteArrayOf(0x72), sig2))
    }

    private class TestKey {
        private val pair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
        val public: ByteArray = pair.public.encoded.takeLast(32).toByteArray() // X.509: raw key at the end
        val private: PrivateKey = pair.private
        fun sign(data: ByteArray): ByteArray = Signature.getInstance("Ed25519").run {
            initSign(private); update(data); sign()
        }
    }

    @Test fun agreesWithTheJdk() {
        val k = TestKey()
        repeat(5) { i ->
            val msg = "engine rules $i".toByteArray()
            val sig = k.sign(msg)
            assertTrue(Ed25519.verify(k.public, msg, sig))
            sig[i] = (sig[i].toInt() xor 1).toByte()
            assertFalse(Ed25519.verify(k.public, msg, sig))
        }
    }

    // ---- packs

    private val sample = javaClass.getResource("/rulepack-sample.json")!!.readText()

    @Test fun theOwnersSignedPackIsAccepted() {
        // Signed with the real rules key (tools/make_rule_pack.py): checked with the key built into the app.
        val c = RulePacks.check(sample, now, lastSequence = 0)
        assertTrue(c is PackCheck.Accepted, c.toString())
        val pack = (c as PackCheck.Accepted).pack
        assertEquals(listOf("visionos", "android_vr"), pack.ways.map { it.id })
        assertEquals(setOf(Accept.HLS), pack.ways[1].accept)
        assertEquals("VISIONOS", pack.ways[0].profile.clientName)
        assertEquals(32, pack.ways[1].profile.androidSdkVersion)
    }

    @Test fun noRollback() {
        val seq = (RulePacks.check(sample, now, 0) as PackCheck.Accepted).pack.sequence
        assertEquals(PackProblem.NOT_NEWER, (RulePacks.check(sample, now, seq) as PackCheck.Rejected).problem)
        assertEquals(PackProblem.NOT_NEWER, (RulePacks.check(sample, now, seq + 1) as PackCheck.Rejected).problem)
        assertTrue(RulePacks.check(sample, now, seq, allowSame = true) is PackCheck.Accepted) // the stored one, re-read
    }

    @Test fun expiredIsRefused() {
        val c = RulePacks.check(sample, ms("2027-06-01T00:00:00Z"), 0)
        assertEquals(PackProblem.EXPIRED, (c as PackCheck.Rejected).problem)
    }

    @Test fun badSignatureIsRefused() {
        val env = JSONObject(sample)
        val payload = String(Base64.getDecoder().decode(env.getString("payload"))).replace("\"maxParallel\":2", "\"maxParallel\":1")
        env.put("payload", Base64.getEncoder().encodeToString(payload.toByteArray()))
        assertEquals(PackProblem.BAD_SIGNATURE, (RulePacks.check(env.toString(), now, 0) as PackCheck.Rejected).problem)
        // A pack signed by any other key is refused too.
        val other = signed(TestKey(), payload())
        assertEquals(PackProblem.BAD_SIGNATURE, (RulePacks.check(other, now, 0) as PackCheck.Rejected).problem)
    }

    @Test fun malformedAndWrongFormatAreRefused() {
        assertEquals(PackProblem.MALFORMED, (RulePacks.check("{nope", now, 0) as PackCheck.Rejected).problem)
        assertEquals(PackProblem.WRONG_FORMAT, (RulePacks.check("{\"format\":2}", now, 0) as PackCheck.Rejected).problem)
        assertEquals(PackProblem.TOO_LARGE, (RulePacks.check("x".repeat(70_000), now, 0) as PackCheck.Rejected).problem)
        val k = TestKey()
        val wrong = signed(k, payload().put("format", 2))
        assertEquals(PackProblem.WRONG_FORMAT, (RulePacks.check(wrong, now, 0, signer = k.public) as PackCheck.Rejected).problem)
    }

    // ---- fields (signed with a test key)

    private fun way(id: String = "visionos") = JSONObject()
        .put("id", id).put("label", "Apple Vision Pro app").put("clientName", "VISIONOS").put("clientVersion", "1.04")
        .put("clientId", "101").put("userAgent", "ua/1.0").put("accept", JSONArray().put("direct"))
        .put("context", JSONObject().put("deviceMake", "Apple"))

    private fun payload(ways: JSONArray = JSONArray().put(way()), politeness: JSONObject = JSONObject()) = JSONObject()
        .put("format", 1).put("sequence", 10).put("issued", "2026-12-01T00:00:00Z").put("expires", "2027-03-01T00:00:00Z")
        .put("politeness", politeness).put("ways", ways)

    private fun signed(k: TestKey, p: JSONObject): String {
        val bytes = p.toString().toByteArray()
        return JSONObject().put("format", 1).put("payload", Base64.getEncoder().encodeToString(bytes))
            .put("signature", Base64.getEncoder().encodeToString(k.sign(bytes))).toString()
    }

    private fun accept(k: TestKey, p: JSONObject): RulePack {
        val c = RulePacks.check(signed(k, p), now, 0, signer = k.public)
        assertTrue(c is PackCheck.Accepted, c.toString())
        return (c as PackCheck.Accepted).pack
    }

    private fun problem(k: TestKey, p: JSONObject): PackProblem? =
        (RulePacks.check(signed(k, p), now, 0, signer = k.public) as? PackCheck.Rejected)?.problem

    @Test fun politenessIsClampedToSafeBounds() {
        val k = TestKey()
        val tooEager = JSONObject().put("minGapMs", 10).put("maxParallel", 9).put("maxWaysPerVideo", 50)
            .put("wayTripAfter", 0).put("wayRestMinutes", 0)
        val p = accept(k, payload(politeness = tooEager)).politeness
        assertEquals(PackPoliteness(minGapMs = 250, maxParallel = 2, maxWaysPerVideo = 3, wayTripAfter = 1, wayRestMinutes = 1), p)
        val slow = JSONObject().put("minGapMs", 999_999).put("maxParallel", 1).put("wayRestMinutes", 9999)
        val q = accept(k, payload(politeness = slow)).politeness
        assertEquals(10_000L, q.minGapMs)
        assertEquals(1, q.maxParallel)
        assertEquals(360, q.wayRestMinutes)
    }

    @Test fun packsAreDataOnly() {
        val k = TestKey()
        assertEquals(PackProblem.MALFORMED, problem(k, payload(JSONArray().put(way().put("script", "x")))))
        assertEquals(PackProblem.MALFORMED, problem(k, payload(JSONArray().put(way().put("accept", JSONArray().put("cipher"))))))
        assertEquals(PackProblem.MALFORMED, problem(k, payload(JSONArray().put(way().put("context", JSONObject().put("poToken", "x"))))))
        assertEquals(PackProblem.MALFORMED, problem(k, payload(JSONArray().put(way().put("clientName", "web; rm")))))
        assertEquals(PackProblem.MALFORMED, problem(k, payload(JSONArray().put(way()).put(way())))) // duplicate ids
        assertEquals(PackProblem.MALFORMED, problem(k, payload(JSONArray())))
    }

    @Test fun killSwitchAndDatesAreRead() {
        val k = TestKey()
        val pack = accept(k, payload(JSONArray().put(way()).put(way("android_vr").put("enabled", false))))
        assertEquals(listOf(true, false), pack.ways.map { it.enabled })
        assertEquals(ms("2027-03-01T00:00:00Z"), pack.expiresMs)
        assertEquals(PackProblem.NOT_YET_VALID, problem(k, payload().put("issued", "2026-12-10T00:00:00Z")))
        assertEquals(PackProblem.MALFORMED, problem(k, payload().put("expires", "2029-01-01T00:00:00Z"))) // too long
    }

    @Test fun builtInRulesStillWork() {
        assertTrue(RulePacks.builtIn.builtIn)
        assertEquals(listOf("visionos", "android_vr"), RulePacks.builtIn.ways.map { it.id })
        assertTrue(RulePacks.builtIn.ways.all { it.enabled })
    }

    @Test fun plainWords() {
        val date = { t: Long -> Instant.ofEpochMilli(t).toString().take(10) }
        val pack = (RulePacks.check(sample, now, 0) as PackCheck.Accepted).pack
        assertEquals("Engine rules: up to date (from 2026-12-02)", RuleWords.status(pack, now - 3600_000, null, "GitHub", now, date))
        assertTrue(RuleWords.status(pack, now - 5 * 86_400_000L, null, "GitHub", now, date).endsWith("not checked for 5 days"))
        assertEquals("Engine rules: built into this app (no update source)", RuleWords.status(RulePacks.builtIn, 0, null, null, now, date))
        assertTrue(RuleWords.status(pack, now, PackProblem.BAD_SIGNATURE, "your home server", now, date).endsWith("wasn't genuine"))
    }
}
