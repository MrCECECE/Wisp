package com.wisp

import android.util.Base64
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.wisp.utils.HtmlParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class HtmlParserTest {

    @Test
    fun plainListIsParsed() {
        val text = "vless://a@b:443?x=1\nvmess://abc\ntrojan://t@h:443"
        assertEquals(3, HtmlParser.extractVpnUrls(text).size)
    }

    @Test
    fun base64SubscriptionIsDecoded() {
        val plain = (1..5).joinToString("\n") {
            "vless://id$it@host$it:443?security=reality#node$it"
        }
        val encoded = Base64.encodeToString(plain.toByteArray(), Base64.NO_WRAP)

        val urls = HtmlParser.extractVpnUrls(encoded)

        assertEquals(5, urls.size)
        assertTrue(urls.first().startsWith("vless://"))
    }

    @Test
    fun htmlPageIsParsed() {
        val html = "<html><body><div>vless://a@b:443?x=1</div><div>vmess://abc</div></body></html>"
        assertEquals(2, HtmlParser.extractVpnUrls(html).size)
    }
}
