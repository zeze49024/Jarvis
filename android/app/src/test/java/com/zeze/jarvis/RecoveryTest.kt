package com.zeze.jarvis

import okhttp3.Request
import okhttp3.WebSocket
import okio.ByteString
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

private class FakeSocket: WebSocket {
    var cancelled=false
    var last=""
    override fun request()=Request.Builder().url("https://example.invalid").build()
    override fun queueSize()=0L
    override fun send(text:String):Boolean {last=text;return !cancelled}
    override fun send(bytes:ByteString)=!cancelled
    override fun close(code:Int,reason:String?):Boolean {cancelled=true;return true}
    override fun cancel(){cancelled=true}
}

class RecoveryTest {
    @Test fun oldCallbacksCannotReviveHungUpCall() {
        val link=Recovery()
        val first=FakeSocket()
        val token=link.open(first)
        assertTrue(link.attach())
        assertFalse(JSONObject(first.last).has("session_id"))
        assertTrue(link.confirm("original"))
        link.detach()
        assertTrue(first.cancelled)
        assertFalse(link.current(token,first))
        val second=FakeSocket()
        val next=link.open(second)
        assertTrue(link.attach())
        assertEquals("original",JSONObject(second.last).getString("session_id"))
        assertFalse(link.current(token,first))
        assertTrue(link.current(next,second))
        link.detach(true)
        assertFalse(link.current(next,second))
        assertFalse(link.accept("media.configured","live"))
    }
    @Test fun rejectForeignSessionAndOutOfOrderMedia() {
        val link=Recovery()
        link.open(FakeSocket())
        assertFalse(link.accept("media.configured","live"))
        assertTrue(link.accept("session_attached","session.updated"))
        assertTrue(link.confirm("original"))
        assertFalse(link.confirm("different"))
        assertFalse(link.accept("media.configured","live"))
        assertTrue(link.accept("session.updated","media.configured"))
        assertTrue(link.accept("media.configured","live"))
        assertFalse(link.accept("media.configured","live"))
    }
    @Test fun budgetResetsAfterSuccessAndNeverCreatesAnotherSession(){
        val link=Recovery()
        assertFalse(link.waitForRetry(0))
        link.confirm("old")
        var t=0L
        for(delay in listOf(1000,2000,4000)) {
            assertTrue(link.waitForRetry(t))
            t+=delay
            assertFalse(link.startRetry(t-1,true))
            assertFalse(link.startRetry(t,false))
            assertTrue(link.startRetry(t,true))
        }
        assertFalse(link.waitForRetry(t))
        link.restored()
        assertTrue(link.waitForRetry(t))
        assertTrue(link.startRetry(t+1000,true))
    }
    @Test fun noNetworkExpiresWithoutConnecting(){
        val link=Recovery()
        link.confirm("old")
        link.waitForRetry(500)
        assertFalse(link.startRetry(20499,false))
        assertFalse(link.startRetry(20500,true))
        assertTrue(link.expired(20500))
        assertEquals(0,link.attempt)
    }
    @Test fun disconnectedTimeAndMissingReceiptsAreExcluded(){
        val record=CallRecord()
        record.attach()
        record.live(1000)
        record.video=true
        record.pause(5000)
        record.attach()
        record.live(18000)
        record.pause(22000)
        assertEquals(8000L,record.duration(40000))
        record.receipt(json("audio_duration_ms" to 1000))
        assertFalse(record.summary(40000,"").has("usage"))
        record.receipt(json("audio_duration_ms" to 3500,"video_duration_ms" to 0))
        val result=record.summary(41000,"")
        assertTrue(result.getJSONObject("usage").getBoolean("partial"))
        assertEquals(3500,result.getJSONObject("usage").getInt("audio"))
        assertEquals("语音和视频",result.getString("mode"))
    }
    @Test fun finalSnapshotsReplaceAndStayInTurnOrder(){
        val record=CallRecord()
        val longText="长字幕".repeat(5000)
        record.finalLine("u1","原文")
        record.finalLine("a1",longText)
        record.finalLine("u1","修订")
        assertEquals("你：修订\n\nJarvis："+longText,record.transcript())
        assertTrue(CallRecord().transcript().isEmpty())
    }
}
