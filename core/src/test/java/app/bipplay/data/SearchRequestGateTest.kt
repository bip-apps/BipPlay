package app.bipplay.data

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SearchRequestGateTest {
    @Test fun rejectsOldSearchAndPaginationAfterQueryOrFilterChanges() {
        val gate = SearchRequestGate("parent")
        val first = gate.current
        gate.invalidate()
        assertFalse(gate.accepts(first, "parent"))
        assertTrue(gate.accepts(gate.current, "parent"))
    }

    @Test fun rejectsAnotherProfileAndInvalidatesUponSwitch() {
        val gate = SearchRequestGate("parent")
        val request = gate.current
        assertFalse(gate.accepts(request, "kid"))
        gate.invalidate()
        assertFalse(gate.accepts(request, "parent"))
    }
}
