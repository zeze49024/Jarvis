package com.zeze.jarvis

import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class ProtocolTest {
    private fun release(tag:String,pre:Boolean=false,draft:Boolean=false)=json("tag_name" to tag,
        "prerelease" to pre,"draft" to draft,"assets" to JSONArray().put(json(
            "browser_download_url" to "$repo/releases/download/$tag/Jarvis.apk")))
    private val items=JSONArray().put(release("v0.1.1-beta.2",true)).put(release("v0.1.0"))
        .put(release("v0.2.0-rc1",true)).put(release("v1.0.0",false,true))
    @Test fun stableFilter() {
        assertEquals("v0.1.0",selectRelease(items,"0.0.1-beta",false)?.tag)
        assertNull(selectRelease(items,"0.1.0",false))
        assertNull(selectRelease(items,"0.2.0-beta",false))
    }
    @Test fun betaFilter() {
        assertEquals("v0.2.0-rc1",selectRelease(items,"0.1.0",true)?.tag)
        assertNull(selectRelease(items,"0.2.0",true))
        assertEquals("V0.2.0",selectRelease(items.put(release("V0.2.0")),"0.2.0-rc1",true)?.tag)
    }
    @Test fun numericOrdering() {
        val ordered=listOf("0.0.1-alpha","0.0.1-beta","0.0.1-beta2","0.0.1-beta.10","0.0.1-rc1","0.0.1","0.0.10")
        assertTrue(ordered.zipWithNext().all { Version.parse(it.first)!!<Version.parse(it.second)!! })
        assertNull(Version.parse("latest"))
    }
    @Test fun rejectUnknownSource() {
        val bad=release("v9.0.0")
        bad.getJSONArray("assets").getJSONObject(0).put("browser_download_url","https://example.org/update.apk")
        assertNull(selectRelease(JSONArray().put(bad),"1.0.0",true))
    }
    @Test fun connection() {
        assertFalse(Protocol.attach(null).has("session_id"))
        assertEquals("abc",Protocol.attach("abc").getString("session_id"))
        assertEquals("session",Protocol.attach(null).getString("memory_scope"))
        assertFalse(Protocol.media(emptyList()).has("video"))
        assertEquals("vp8",Protocol.media(listOf("vp8")).getJSONObject("video").getJSONObject("stream").getJSONArray("codecs").getString(0))
    }
    @Test fun taggedKeyframe() {
        assertArrayEquals(byteArrayOf(5,-128,62,0,0,0,0,0,0,1,123),Protocol.video(byteArrayOf(123),16000,true))
    }
    @Test fun receipts() {
        val ctx=json("run_id" to "r","turn_id" to "t","chunk_id" to "c")
        assertEquals("c",Protocol.receipt("chunk.completed",ctx).getString("chunk_id"))
        val stop=Protocol.receipt("stopped",ctx,120)
        assertFalse(stop.has("chunk_id"))
        assertEquals(120,stop.getInt("played_audio_ms"))
        assertEquals("playback.stopped",stop.getString("action"))
    }
}
