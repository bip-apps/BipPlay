package app.bipplay.data

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TvUpdatePolicyTest {
    private val offer = AppUpdate.Offer("0.30.0", 20, 50_000_000, "a".repeat(64))

    @Test fun requiresNewerBoundedVerifiedOffer() {
        assertTrue(TvUpdatePolicy.usableOffer(offer, 19))
        assertFalse(TvUpdatePolicy.usableOffer(offer, 20))
        assertFalse(TvUpdatePolicy.usableOffer(offer.copy(sha256 = null), 19))
        assertFalse(TvUpdatePolicy.usableOffer(offer.copy(sha256 = "z".repeat(64)), 19))
        assertFalse(TvUpdatePolicy.usableOffer(offer.copy(size = 0), 19))
        assertFalse(TvUpdatePolicy.usableOffer(offer.copy(size = TvUpdatePolicy.MAX_BYTES + 1), 19))
    }

    @Test fun requiresMatchingPackageExactVersionAndSigningIdentity() {
        fun matches(pkg: String = "app.bipplay.tv", code: Long = 20,
                    old: Set<String> = setOf("certA"), new: Set<String> = setOf("certA")) =
            TvUpdatePolicy.matchesInstalledPackage("app.bipplay.tv", pkg, 19, code, 20, old, new)
        assertTrue(matches())
        assertFalse(matches(pkg = "app.bipplay"))
        assertFalse(matches(code = 19))
        assertFalse(matches(code = 21))
        assertFalse(matches(new = setOf("certB")))
        assertFalse(matches(old = emptySet(), new = emptySet()))
    }
}
