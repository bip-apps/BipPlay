package app.bipplay.data

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** The first-use tour shows once, on a fresh grown-up's phone only. */
class FirstRunTest {
    @Test fun freshStartShowsTheTour() {
        assertTrue(FirstRun.shouldShow(seen = false, alreadySetUp = false, kidPhone = false, openedByLink = false))
    }

    @Test fun neverAgainOnceSeen() {
        assertFalse(FirstRun.shouldShow(seen = true, alreadySetUp = false, kidPhone = false, openedByLink = false))
    }

    @Test fun notForSomeoneAlreadyUsingTheApp() {
        assertFalse(FirstRun.shouldShow(seen = false, alreadySetUp = true, kidPhone = false, openedByLink = false))
    }

    @Test fun notOnAKidsPhone() {
        assertFalse(FirstRun.shouldShow(seen = false, alreadySetUp = false, kidPhone = true, openedByLink = false))
    }

    @Test fun anInviteLinkGoesFirst() {
        assertFalse(FirstRun.shouldShow(seen = false, alreadySetUp = false, kidPhone = false, openedByLink = true))
    }
}
