package com.talkingtess.avatar

import com.talkingtess.avatar.news.NewsHeadline
import com.talkingtess.avatar.news.NewsMatchRules
import com.talkingtess.avatar.news.NewsRadar
import org.junit.Assert.*
import org.junit.Test

class NewsMatchRulesTest {
    private val now = 1_800_000_000_000L
    private fun h(source: String, headline: String, time: Long = now) =
        NewsHeadline(source, headline, "https://example.com", time)

    @Test fun matchesIndependentSimilarFreshHeadlines() {
        assertTrue(NewsMatchRules.matches(h("a", "Storm disrupts major rail services across northern Europe"), h("b", "Major storm disrupts rail services across northern Europe"), now))
    }
    @Test fun refusesSameSourceOrStale() {
        val a = h("a", "Storm disrupts major rail services across northern Europe")
        assertFalse(NewsMatchRules.matches(a, a, now))
        assertFalse(NewsMatchRules.matches(a, h("b", a.title, now - 25 * 3600000L), now))
    }
    @Test fun rejectsDifferentNumbersNegationAndUnrelatedNews() {
        val a = h("a", "Storm disrupts 20 major rail services across northern Europe")
        assertFalse(NewsMatchRules.matches(a, h("b", "Storm disrupts 30 major rail services across northern Europe"), now))
        assertFalse(NewsMatchRules.matches(a, h("b", "Storm does not disrupt 20 major rail services across northern Europe"), now))
        assertFalse(NewsMatchRules.matches(a, h("b", "Local council announces new park project"), now))
    }
    @Test fun dedupIgnoresWordOrderAndCase() {
        assertEquals(NewsMatchRules.fingerprint("Storm disrupts rail services"), NewsMatchRules.fingerprint("Rail services disrupts storm"))
    }
    @Test fun recognizesOnlyExplicitNewsRequests() {
        assertTrue(NewsRadar.isNewsRequest("What's the news?"))
        assertTrue(NewsRadar.isNewsRequest("check news"))
        assertFalse(NewsRadar.isNewsRequest("I heard some interesting news yesterday"))
    }
}
