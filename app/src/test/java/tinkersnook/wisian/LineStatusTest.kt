package tinkersnook.wisian

import tinkersnook.wisian.engine.LineStatusFeed
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LineStatusTest {
    private val sample = """[
      {"${'$'}type":"x","id":"piccadilly","name":"Piccadilly","modeName":"tube","disruptions":[],"lineStatuses":[
        {"id":0,"statusSeverity":9,"statusSeverityDescription":"Minor Delays","reason":"Piccadilly Line: Minor delays."},
        {"id":1,"statusSeverity":6,"statusSeverityDescription":"Severe Delays","reason":"  Delays between Acton Town and \"Uxbridge\" \u00e9\n"}]},
      {"id":"central","name":"Central","modeName":"tube","lineStatuses":[{"statusSeverity":10,"statusSeverityDescription":"Good Service"}]},
      {"id":"waterloo-city","name":"Waterloo & City","modeName":"tube","lineStatuses":[{"statusSeverity":4,"statusSeverityDescription":"Planned Closure","reason":"Closed at weekends."}]},
      {"id":"elizabeth","name":"Elizabeth line","modeName":"elizabeth-line","lineStatuses":[{"statusSeverity":2,"statusSeverityDescription":"Suspended","reason":""}]},
      {"id":"dlr","name":"DLR","modeName":"dlr","lineStatuses":[{"statusSeverity":19,"statusSeverityDescription":"Information"}]},
      {"id":"windrush","name":"Windrush","modeName":"overground","crowding":{},"lineStatuses":[{"statusSeverity":18,"statusSeverityDescription":"No Issues"}]}
    ]"""

    @Test fun worstStatusLeadsAndQuietOnesDrop() {
        val all = LineStatusFeed.parse(sample)
        assertEquals(6, all.size)
        val bad = LineStatusFeed.troubled(all)
        assertEquals(listOf("Elizabeth line", "Piccadilly", "Waterloo & City"), bad.map { it.name })
        assertEquals("Severe Delays", bad[1].text)
        assertEquals("Delays between Acton Town and \"Uxbridge\" \u00e9", bad[1].reason)
    }

    @Test fun labelsReadAsTravellersSayThem() {
        val all = LineStatusFeed.parse(sample).associateBy { it.id }
        assertEquals("Piccadilly line", all["piccadilly"]!!.label)
        assertEquals("Elizabeth line", all["elizabeth"]!!.label)
        assertEquals("DLR", all["dlr"]!!.label)
        assertEquals("Windrush line", all["windrush"]!!.label)
    }

    @Test fun badTextGivesNothing() {
        assertTrue(LineStatusFeed.parse("<html>busy</html>").isEmpty())
        assertTrue(LineStatusFeed.parse("").isEmpty())
        assertTrue(LineStatusFeed.parse("{\"message\":\"rate limit\"}").isEmpty())
    }

    @Test fun londonBox() {
        assertTrue(LineStatusFeed.inLondon(51.5308, -0.1238))
        assertTrue(!LineStatusFeed.inLondon(50.87, 0.01))
        assertTrue(!LineStatusFeed.inLondon(52.48, -1.90))
    }
}
