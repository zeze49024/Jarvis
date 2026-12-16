package com.zeze.jarvis

import okhttp3.WebSocket
import org.json.JSONObject

/** Confined to the main looper. Each logical call gets a fresh instance. */
class Recovery {
    private var generation=0L
    var socket:WebSocket?=null
        private set
    var session:String?=null
        private set
    var attempt=0
        private set
    var deadline=0L
        private set
    private var due=0L
    private var expected=""
    var attached=false
        private set

    fun open(ws:WebSocket):Long {
        check(socket==null)
        socket=ws
        expected="session_attached"
        return ++generation
    }
    fun current(token:Long,ws:WebSocket)=token==generation && socket===ws
    fun attach()=socket?.send(Protocol.attach(session).toString())==true
    fun accept(action:String,next:String):Boolean {
        if(expected!=action) return false
        expected=next
        return true
    }
    fun confirm(value:String):Boolean {
        if(value.isBlank() || (session!=null && session!=value)) return false
        session=value
        attached=true
        return true
    }
    fun detach(graceful:Boolean=false) {
        ++generation
        val old=socket
        socket=null
        attached=false
        expected=""
        if(graceful) old?.close(1000,null) else old?.cancel()
    }
    fun restored() { attempt=0; deadline=0 }
    fun waitForRetry(now:Long):Boolean {
        check(socket==null)
        if(session==null || attempt>=3) return false
        if(deadline==0L) deadline=now+20000
        due=now+(1000L shl attempt)
        return due<deadline
    }
    fun expired(now:Long)=deadline!=0L && now>=deadline
    fun startRetry(now:Long,online:Boolean):Boolean {
        if(!online || deadline==0L || now<due || expired(now) || socket!=null || attempt>=3) return false
        attempt++
        due=Long.MAX_VALUE
        return true
    }
}

/** No persistence. Only validated segment receipts and final text are retained. */
class CallRecord {
    private var start:Long?=null
    private var elapsed=0L
    private var segments=0
    private var receipts=0
    private var lastReceipt=0
    private var audioMs=0L
    private var videoMs=0L
    private val finals=linkedMapOf<String,String>()
    var video=false
    var connected=false
        private set

    fun attach(){ segments++ }
    fun live(now:Long){ start=now; connected=true }
    fun duration(now:Long)=elapsed+(start?.let { now-it }?:0L)
    fun pause(now:Long){ elapsed=duration(now); start=null }
    fun receipt(usage:JSONObject?) {
        if(usage==null || segments==0 || lastReceipt==segments) return
        fun millis(key:String):Long? {
            val n=usage.opt(key) as? Number?:return null
            return n.toLong().takeIf { it>=0 && it.toDouble()==n.toDouble() && it<=3600000L }
        }
        val a=millis("audio_duration_ms")?:return
        val v=millis("video_duration_ms")?:return
        audioMs+=a
        videoMs+=v
        lastReceipt=segments
        receipts++
    }
    fun finalLine(key:String,text:String) {
        if(key.length>1 && text.isNotBlank()) finals[key]=(if(key.startsWith("u")) "你：" else "Jarvis：")+text
    }
    fun transcript()=finals.values.joinToString("\n\n")
    fun summary(now:Long,reason:String)=json("seconds" to duration(now)/1000,
        "mode" to when { video -> "语音和视频"; connected -> "语音"; else -> "未接通" },
        "reason" to reason,"copyable" to finals.isNotEmpty(),
        "usage" to if(receipts==0) null else json("partial" to (receipts<segments),
            "audio" to audioMs,"video" to videoMs))
}
