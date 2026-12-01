package app.bipplay.data

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Circles (public app): the plain words, and friend invites (never the family's own invite). */
class CirclesTest {
    private val code = "fr-abc_DEF-1234567890123456789012"   // the shape of the server's "fr-" + token_urlsafe(24)

    @Test fun parsesTheServersFriendInvite() {
        // Exactly what server/bipplay_server/friends.py friend_link() builds (see test_circles.py).
        val p = FamilyInvite.parse("bipplay://invite?c=$code&s=https%3A%2F%2Fvideos.example.org&k=friend&n=Sam%20Friend&f=Alex")!!
        assertTrue(p.forFriend)
        assertEquals("Alex", p.friendOf)
        assertEquals("Sam Friend", p.friendName)
        assertEquals("https://videos.example.org", p.server)
        assertNull(p.kidName); assertNull(p.lan)
        assertFalse(p.forKid)
        // A family invite stays a family invite.
        assertFalse(FamilyInvite.parse("bipplay://invite?c=abc_DEF-123456789012345&s=https%3A%2F%2Fh.example.org")!!.forFriend)
    }

    @Test fun aTypedFriendCodeIsAFriendInvite() {
        assertTrue(FamilyInvite.isFriendCode(code))
        assertEquals(JoinCircle.Kind.INVITE, JoinCircle.kindOf(code))
        // Even a link without k=friend is treated as a friend invite when its code is one.
        assertTrue(FamilyInvite.parse("bipplay://invite?c=$code&s=https%3A%2F%2Fvideos.example.org")!!.forFriend)
    }

    @Test fun wordsForLinks() {
        val now = 1_000_000L
        assertEquals("Not opened yet · Ends in 6 days", CircleWords.status("active", 0, null, null, now + 6 * 86400 + 5, now))
        assertEquals("Opened once, 2 hours ago · Ends tomorrow · 2 of 3 views left",
            CircleWords.status("active", 1, 3, now - 7200, now + 86400 + 5, now))
        assertEquals("All views used · Opened 3 times, last yesterday", CircleWords.status("used_up", 3, 3, now - 90000, now, now))
        assertEquals("Expired · Not opened yet", CircleWords.status("expired", 0, null, null, now, now))
        assertEquals("Stopped · Opened once, just now", CircleWords.status("stopped", 1, null, now, now, now))
        assertEquals("Ends in a few minutes", CircleWords.ends(now + 60, now))
        assertEquals("1 day", CircleWords.days(1)); assertEquals("30 days", CircleWords.days(30))
    }

    @Test fun warnsWhenATitleHasAFamilyName() {
        val names = listOf("Home", "Guest", "Sam Lee", "Zoé", "Al")
        assertEquals("Sam", CircleWords.nameInTitle("Sam's songs", names))
        assertEquals("Sam Lee", CircleWords.nameInTitle("Songs for sam lee", names))
        assertEquals("Zoé", CircleWords.nameInTitle("Les dessins animés de ZOÉ", names))
        assertEquals("Al", CircleWords.nameInTitle("Al: road trip", names))
        assertNull(CircleWords.nameInTitle("Salsa all night", names))         // whole words only ("Sa", "al")
        assertNull(CircleWords.nameInTitle("Home videos for guests", names))  // "Home"/"Guest" aren't names
        assertNull(CircleWords.nameInTitle("Videos I like", names))
        assertNull(CircleWords.nameInTitle("", names))
        assertTrue(CircleWords.nameWarning("Sam").contains("Friends will see this title"))
    }

    @Test fun wordsForFriends() {
        assertEquals("All friends · Not seen yet", CircleWords.friendsStatus(true, emptyList(), emptyList(), 0))
        assertEquals("Al and Bea · Seen by Al · 1 like", CircleWords.friendsStatus(false, listOf("Al", "Bea"), listOf("Al"), 1))
        assertEquals("Seen by Al, Bea and 2 more", CircleWords.seenBy(listOf("Al", "Bea", "Cy", "Di")))
        assertEquals("1 video", CircleWords.videos(1)); assertEquals("12 videos", CircleWords.videos(12))
        assertEquals("liked", CircleWords.shareKey(null))
        assertEquals("https://www.youtube.com/playlist?list=PL1", CircleWords.shareKey("https://www.youtube.com/playlist?list=PL1"))
    }
}
