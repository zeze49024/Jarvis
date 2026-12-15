package com.zeze.jarvis

import android.media.AudioManager
import android.os.*
import okhttp3.*
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.json.*
import java.util.concurrent.TimeUnit

class Call(private val host:MainActivity, private val vault:Vault, private val emit:(JSONObject)->Unit) {
    private val loop=Handler(Looper.getMainLooper())
    private val client=OkHttpClient.Builder().pingInterval(12,TimeUnit.SECONDS).followRedirects(false).build()
    private var socket:WebSocket?=null
    private var audio:Duplex?=null
    private var camera:CameraFeed?=null
    private var stream:JSONObject?=null
    private var context:JSONObject?=null
    private var id:String?=null
    private var serial=0L
    private var stage="idle"
    private var test=false
    private var attempts=0
    private var started=0L
    private var muted=false
    private var video=false
    private var flash=false
    private var front=false
    private var mirror=true
    private var voice=""
    private var route="speaker"
    private var fallback=false
    private var warned=false
    private var congestion=0
    val busy get()=stage!="idle"
    val live get()=stage=="live"
    private fun now()=SystemClock.elapsedRealtime()
    private fun notice(message:String)=emit(json("notice" to message))
    private fun state() {
        val seconds=if(started==0L) 0 else (now()-started)/1000
        emit(json("phase" to stage,"serial" to serial,"testing" to test,"muted" to muted,
            "camera" to video,"flash" to flash,"playing" to (audio?.playing==true),"seconds" to seconds))
    }
    private fun send(e:JSONObject) { socket?.send(e.toString()) }
    fun begin(check:Boolean,opts:JSONObject) {
        if(busy) return
        serial++
        attempts=0
        test=check
        muted=false
        front=opts.optBoolean("front")
        mirror=opts.optBoolean("mirror",true)
        route=opts.optString("route","speaker")
        voice=when(opts.optString("voice")) {
            "mu" -> "6cc93520-3207-4f7a-bca9-2d560b9c306b"
            "nuan" -> "6c3152b1-1d4f-4e49-ade3-09f447712fec"
            else -> ""
        }
        connect()
    }
    private fun connect() {
        stage=if(attempts==0) "connecting" else "reconnecting"
        state()
        fallback=false
        val request=runCatching {
            Request.Builder().url("wss://api.mosi.cn/v1/realtime?model=moss-live-1.1")
                .header("Authorization","Bearer "+vault.read()).build()
        }.getOrElse { return finish("请重新配置 API Key") }
        socket=client.newWebSocket(request,object:WebSocketListener(){
            fun dispatch(ws:WebSocket,block:()->Unit) {
                loop.post { if(ws===socket) runCatching(block).onFailure { finish("会话异常，请重试") } }
            }
            override fun onOpen(webSocket:WebSocket,response:Response)=dispatch(webSocket) {
                if(stage!="closing") send(Protocol.attach(id))
            }
            override fun onMessage(webSocket:WebSocket,text:String)=dispatch(webSocket) { receive(JSONObject(text)) }
            override fun onMessage(webSocket:WebSocket,bytes:ByteString)=dispatch(webSocket) {
                context?.let { audio?.enqueue(it,bytes.toByteArray()) }
                context=null
            }
            override fun onFailure(webSocket:WebSocket,t:Throwable,response:Response?)=dispatch(webSocket) {
                when(response?.code) {
                    401,403 -> finish("鉴权失败，请检查 API Key 和模型权限")
                    429 -> finish("已达用量或并发限制，请稍后重试")
                    else -> lost()
                }
            }
            override fun onClosing(webSocket:WebSocket,code:Int,reason:String)=dispatch(webSocket) { lost() }
        })
        loop.postDelayed({ if(!live && stage!="closing") lost() },18000)
    }
    private fun receive(msg:JSONObject) {
        val action=msg.optString("action")
        val data=msg.optJSONObject("data")?:JSONObject()
        if(action=="session.closed") {
            data.optJSONObject("usage")?.let { emit(json("usage" to json("audio" to it.optLong("audio_duration_ms"),
                "video" to it.optLong("video_duration_ms")))) }
            return finish(if(stage=="closing") "" else "会话已结束")
        }
        if(stage=="closing") return
        if(action=="error") return finish("服务拒绝请求，请检查密钥、模型权限或余额")
        if(data.optString("error").isNotBlank() && action!="media.configured") return finish("会话配置失败，请检查音色和账户权限")
        when(action) {
            "session_attached" -> {
                id=data.getString("session_id")
                started=now()
                warned=false
                if(test) {
                    emit(json("testResult" to "连接成功"))
                    end()
                } else if(voice.isEmpty()) send(Protocol.settings())
                else send(event("change_voice","voice_name" to voice))
            }
            "voice_changed" -> send(Protocol.settings())
            "session.updated" -> if(!live) {
                send(event("media.mode","binary_protocol" to "tagged-v1"))
                send(event("mic_state","enabled" to true))
                send(Protocol.media(CameraFeed.codecs()))
            }
            "media.configured" -> if(!live) {
                if(data.optString("error").isNotEmpty()) {
                    if(fallback) return finish("音频配置失败")
                    fallback=true
                    send(Protocol.media(emptyList()))
                    return
                }
                stream=data.optJSONObject("video")?.optJSONObject("stream")?.takeIf { it.optString("codec") in CameraFeed.formats }
                val ws=socket!!
                audio=Duplex(host.getSystemService(AudioManager::class.java),::send,
                    { ws.queueSize()<256000 && ws.send(it.toByteString()) },{ if(socket===ws) finish("音频中断，请检查设备或网络") })
                audio!!.muted=muted
                runCatching { audio!!.start(route) }.onFailure { return finish("无法使用麦克风或扬声器，请检查权限") }
                stage="live"
                tick()
            }
            "input.transcript.updated","input.transcript.done","output.transcript.updated","output.transcript.done" -> {
                val you=action.startsWith("input")
                emit(json("serial" to serial,"line" to json("you" to you,"text" to data.optString("text"),
                    "id" to if(you) "u"+data.optString("turn") else "a"+data.optString("run_id",data.optString("turn_id")))))
            }
            "response.audio.context" -> context=data
            "response.audio.done" -> audio?.finish(data)
            "response.audio.stop" -> { context=null; audio?.interrupt(data) }
        }
    }
    private fun tick() {
        if(!live) return
        if(now()-started>=3540000 && !warned) { warned=true; notice("本次连接将在一分钟内结束") }
        if(now()-started>=3598000) return end()
        state()
        loop.postDelayed(::tick,300)
    }
    fun mute() { if(live) { muted=!muted; audio?.muted=muted; state() } }
    fun route(name:String) { if(audio?.route(name)==false) notice("该输出设备不可用，请检查耳机连接") else route=name }
    fun torch() { if(camera?.light(!flash)==true) { flash=!flash; state() } else notice("当前摄像头不支持补光") }
    fun flip() { if(video) { camera(false); front=!front; camera(true) } }
    fun camera(enable:Boolean) {
        if(!enable) {
            val notify=video
            video=false
            flash=false
            camera?.close()
            camera=null
            if(notify) send(Protocol.camera(false))
            state()
            return
        }
        if(!live || camera!=null) return
        val cfg=stream?:return notice("视频编码不可用，语音继续")
        congestion=0
        val ws=socket!!
        fun fail() { camera(false); notice("视频不可用，已保留语音") }
        runCatching {
            camera=CameraFeed(host,host.root,cfg,front,mirror,{
                send(Protocol.camera(true))
                video=true
                state()
            },{ bytes,key ->
                if(!video || ws.queueSize()>64000) {
                    if(++congestion>5) loop.post { if(socket===ws && congestion>5) fail() }
                    false
                } else {
                    congestion=0
                    ws.send(Protocol.video(bytes,audio!!.samples,key).toByteString())
                }
            },::fail)
            camera!!.start()
        }.onFailure { fail() }
    }
    private fun releaseMedia() {
        loop.removeCallbacksAndMessages(null)
        camera(false)
        audio?.close()
        audio=null
        context=null
        stream=null
    }
    private fun lost() {
        if(stage=="closing") return finish("")
        if(test || attempts>=3 || (started>0 && now()-started>3540000)) return finish("连接中断，请检查网络后重试")
        stage="reconnecting"
        releaseMedia()
        socket?.cancel()
        socket=null
        loop.postDelayed(::connect,1000L shl attempts++)
    }
    fun end() {
        if(!busy || stage=="closing") return
        stage="closing"
        releaseMedia()
        if(socket==null || started==0L) return finish("")
        send(event("session.close"))
        loop.postDelayed({ finish("") },2500)
    }
    fun finish(reason:String) {
        releaseMedia()
        if(stage=="closing" && started!=0L) socket?.close(1000,null) else socket?.cancel()
        socket=null
        id=null
        stage="idle"
        started=0
        if(reason.isNotBlank()) { if(test) emit(json("testResult" to reason)); notice(reason) }
        test=false
        state()
    }
}
