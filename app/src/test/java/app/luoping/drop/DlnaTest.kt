package app.luoping.drop

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DlnaTest {
    @Test
    fun xmlUnescapeHandlesWeChatAmpersandUrls() {
        val soap = """
            <?xml version="1.0" encoding="utf-8"?>
            <s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/">
              <s:Body>
                <u:SetAVTransportURI xmlns:u="urn:schemas-upnp-org:service:AVTransport:1">
                  <InstanceID>0</InstanceID>
                  <CurrentURI>https://finder.video.qq.com/251/20302/stodownload?encfilekey=abc&amp;token=xyz&amp;idx=1&amp;bizid=1023</CurrentURI>
                  <CurrentURIMetaData>&lt;DIDL-Lite xmlns:dc="http://purl.org/dc/elements/1.1/"&gt;&lt;item&gt;&lt;dc:title&gt;微信视频号测试&amp;amp;标题&lt;/dc:title&gt;&lt;/item&gt;&lt;/DIDL-Lite&gt;</CurrentURIMetaData>
                </u:SetAVTransportURI>
              </s:Body>
            </s:Envelope>
        """.trimIndent()

        val uri = DlnaXml.extractTag(soap, "CurrentURI")
        assertEquals(
            "https://finder.video.qq.com/251/20302/stodownload?encfilekey=abc&token=xyz&idx=1&bizid=1023",
            uri,
        )

        val meta = DlnaXml.extractTag(soap, "CurrentURIMetaData")
        assertNotNull(meta)
        assertEquals("微信视频号测试&标题", DlnaXml.extractTitleFromDidl(meta))
        assertEquals("SetAVTransportURI", DlnaXml.extractActionFromSoapBody(soap))
    }

    @Test
    fun timeFormatAndParseRoundTrip() {
        assertEquals("00:00:00", DlnaXml.formatTime(0))
        assertEquals("00:00:00", DlnaXml.formatTime(-500))
        assertEquals("01:02:03", DlnaXml.formatTime(3723_456))

        assertEquals(3723_000L, DlnaXml.parseTimeMs("01:02:03"))
        assertEquals(83_500L, DlnaXml.parseTimeMs("00:01:23.500"))
        assertEquals(125_000L, DlnaXml.parseTimeMs("02:05"))
        assertEquals(42_000L, DlnaXml.parseTimeMs("42"))
        assertNull(DlnaXml.parseTimeMs("not-a-time"))
    }

    @Test
    fun ssdpSearchParsingAndMatching() {
        val msearch = "M-SEARCH * HTTP/1.1\r\n" +
            "HOST: 239.255.255.250:1900\r\n" +
            "MAN: \"ssdp:discover\"\r\n" +
            "MX: 3\r\n" +
            "ST: urn:schemas-upnp-org:device:MediaRenderer:1\r\n\r\n"

        val st = SsdpServer.parseSearchTarget(msearch)
        assertEquals(DlnaXml.DEVICE_TYPE, st)

        val udn = "11111111-2222-3333-4444-555555555555"
        val matched = SsdpServer.matchedTargets(st!!, udn)
        assertEquals(1, matched.size)
        assertEquals(DlnaXml.DEVICE_TYPE, matched[0].first)
        assertEquals("uuid:$udn::${DlnaXml.DEVICE_TYPE}", matched[0].second)

        val all = SsdpServer.matchedTargets("ssdp:all", udn)
        assertEquals(6, all.size)

        val resp = SsdpServer.buildSearchResponse(matched[0].first, matched[0].second, "http://192.168.1.10:18770/dlna/device.xml")
        assertTrue(resp.startsWith("HTTP/1.1 200 OK\r\n"))
        assertTrue(resp.contains("LOCATION: http://192.168.1.10:18770/dlna/device.xml\r\n"))
        assertTrue(resp.contains("ST: ${DlnaXml.DEVICE_TYPE}\r\n"))

        val notify = "NOTIFY * HTTP/1.1\r\nST: ssdp:all\r\n\r\n"
        assertNull(SsdpServer.parseSearchTarget(notify))
    }

    @Test
    fun deviceXmlContainsRequiredDmrFields() {
        val xml = DlnaXml.deviceXml("test-udn-1234", "落屏")
        assertTrue(xml.contains("<friendlyName>落屏</friendlyName>"))
        assertTrue(xml.contains("<deviceType>${DlnaXml.DEVICE_TYPE}</deviceType>"))
        assertTrue(xml.contains("<UDN>uuid:test-udn-1234</UDN>"))
        assertTrue(xml.contains("DMR-1.50"))
        assertTrue(xml.contains("<controlURL>/dlna/avt/control</controlURL>"))
        assertTrue(xml.contains("<controlURL>/dlna/rc/control</controlURL>"))
        assertTrue(xml.contains("<controlURL>/dlna/cm/control</controlURL>"))
    }

    @Test
    fun castControllerTracksStateWithoutBridge() {
        val events = mutableListOf<Hub.Event>()
        val listener: (Hub.Event) -> Unit = { events.add(it) }
        Hub.listen(listener)
        try {
            CastController.setAvTransportUri("https://example.com/a.mp4?k=1&t=2", "<dc:title>Demo</dc:title>")
            assertEquals("TRANSITIONING", CastController.snapshot().transportState)
            assertEquals("Demo", CastController.snapshot().title)

            CastController.play()
            assertTrue(events.any { it is Hub.Event.CastOpen && it.uri == "https://example.com/a.mp4?k=1&t=2" })

            CastController.seek(15_000L)
            assertEquals(15_000L, CastController.snapshot().pendingSeekMs)

            CastController.pause()
            assertEquals("PAUSED_PLAYBACK", CastController.snapshot().transportState)

            CastController.stop()
            assertEquals("STOPPED", CastController.snapshot().transportState)
        } finally {
            Hub.unlisten(listener)
        }
    }
}
