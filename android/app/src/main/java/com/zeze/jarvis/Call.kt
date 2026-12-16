package com.zeze.jarvis

import android.media.AudioManager
import android.net.ConnectivityManager
import android.os.*
import okhttp3.*
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.json.*
import java.util.concurrent.TimeUnit

class Call(private val host:MainActivity, private val vault:Vault, private val emit:(JSONObject)->Unit) {
    private val loop=Handler(Looper.getMainLooper())
    private val client=OkHttpClient.Builder().pingInterval(12,TimeUnit.SECONDS).followRedirects(false).build()
    private var link=Recovery()
    private val socket get()=link.socket
    private var record=CallRecord()
    private var showing=false
    private var discarded=false
    private var allowed=true
    private var serverClosing=false
    private var closeReason=""
    private val network=host.getSystemService(ConnectivityManager::class.java)
    private var audio:Duplex?=null
    private var camera:CameraFeed?=null
    private var stream:JSONObject?=null
    private var context:JSONObject?=null
    private var serial=0L
    private var observer:ConnectivityManager.NetworkCallback?=null
    private fun observeChanges() {
        if(observer!=null) return
        val callback=object:ConnectivityManager.NetworkCallback() {
            var seen=false
            override fun onAvailable(network:android.net.Network) {
                if(seen && observer===this && live) notice("网络已切换")
                seen=true
            }
            override fun onLost(network:android.net.Network) {
                if(observer===this && live) notice("网络暂时不可用")
            }
        }
        runCatching {
            network.registerDefaultNetworkCallback(callback)
            observer=callback
        }
    }
    private var stage="idle"
    private var test=false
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
    val cameraConnection get()=if(live) socket else null
    private fun now()=SystemClock.elapsedRealtime()
    private fun notice(message:String)=emit(json("notice" to message))
    private fun state() {
        val seconds=record.duration(now())/1000
        emit(json("phase" to stage,"attempt" to link.attempt,"serial" to serial,"testing" to test,"muted" to muted,
            "camera" to video,"flash" to flash,"playing" to (audio?.playing==true),"seconds" to seconds))
    }
    private fun send(e:JSONObject) { socket?.send(e.toString()) }
    fun begin(check:Boolean,opts:JSONObject) {
        if(busy) return
        serial++
        dismiss()
        discarded=false
        link=Recovery()
        record=CallRecord()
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
        stage=if(link.attempt==0) "connecting" else "restoring"
        allowed=true
        serverClosing=false
        state()
        fallback=false
        val request=runCatching {
            Request.Builder().url("wss://api.mosi.cn/v1/realtime?model=moss-live-1.1")
                .header("Authorization","Bearer "+vault.read()).build()
        }.getOrElse { return finish("请重新配置 API Key") }
        val connection=link
        var token=0L
        val opened=client.newWebSocket(request,object:WebSocketListener(){
            fun dispatch(ws:WebSocket,block:()->Unit) {
                loop.post {
                    if(connection!==link || !connection.current(token,ws)) return@post
                    runCatching {
                        if(link.expired(now()) && stage!="closing") lost() else block()
                    }.onFailure { finish("会话异常，请重试") }
                }
            }
            override fun onOpen(webSocket:WebSocket,response:Response)=dispatch(webSocket) {
                if(stage!="closing" && !link.attach()) lost()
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
            override fun onClosing(webSocket:WebSocket,code:Int,reason:String)=dispatch(webSocket) {
                if(code==1008 || (code==1000 && !serverClosing)) allowed=false
                lost()
            }
        })
        token=connection.open(opened)
        val timeout=if(link.deadline==0L) 18000L else minOf(5000L,link.deadline-now())
        loop.postDelayed({ if(connection===link && connection.current(token,opened) && !live && stage!="closing") lost() },timeout)
    }
    private fun receive(msg:JSONObject) {
        val action=msg.optString("action")
        val data=msg.optJSONObject("data")?:JSONObject()
        if(action=="session.closed") {
            if(link.attached) record.receipt(data.optJSONObject("usage"))
            if(stage=="closing") return finish(closeReason)
            if(allowed && data.optBoolean("reconnect",serverClosing)) return lost()
            return finish("服务端已结束会话")
        }
        if(stage=="closing") return
        if(action=="session.closing") {
            serverClosing=true
            allowed=allowed && data.optBoolean("reconnect",false)
            loop.postDelayed({ if(serverClosing && stage!="closing") lost() },2500)
            return
        }
        if(serverClosing) return
        if(action=="error") return finish(if(stage=="restoring") "原会话无法恢复，请检查账户或重新发起通话" else "服务拒绝请求，请检查密钥、模型权限或余额")
        if(data.optString("error").isNotBlank() && action!="media.configured") return finish("会话配置失败，请检查音色和账户权限")
        when(action) {
            "session_attached" -> {
                if(!link.accept(action,if(voice.isEmpty()) "session.updated" else "voice_changed")) return
                if(!link.confirm(data.optString("session_id"))) return finish("原会话已失效")
                record.attach()
                started=now()
                warned=false
                if(test) {
                    emit(json("testResult" to "连接成功"))
                    end()
                } else if(voice.isEmpty()) send(Protocol.settings())
                else send(event("change_voice","voice_name" to voice))
            }
            "voice_changed" -> if(link.accept(action,"session.updated")) send(Protocol.settings())
            "session.updated" -> if(link.accept(action,"media.configured")) {
                send(event("media.mode","binary_protocol" to "tagged-v1"))
                send(event("mic_state","enabled" to true))
                send(Protocol.media(CameraFeed.codecs()))
            }
            "media.configured" -> if(link.accept(action,if(data.optString("error").isNotEmpty()) action else "live")) {
                if(data.optString("error").isNotEmpty()) {
                    if(fallback) return finish("音频配置失败")
                    fallback=true
                    send(Protocol.media(emptyList()))
                    return
                }
                stream=data.optJSONObject("video")?.optJSONObject("stream")?.takeIf { it.optString("codec") in CameraFeed.formats }
                if(!host.canCapture()) return background()
                val ws=socket!!
                audio=Duplex(host.getSystemService(AudioManager::class.java),::send,
                    { bytes ->
                        val sent=ws.queueSize()<256000 && ws.send(bytes.toByteString())
                        if(!sent) loop.post { if(socket===ws && live) lost() }
                        sent
                    },{ if(socket===ws) finish("音频中断，请检查设备或网络") })
                audio!!.muted=muted
                runCatching { audio!!.start(route) }.onFailure { return finish("无法使用麦克风或扬声器，请检查权限") }
                val resumed=stage=="restoring"
                link.restored()
                record.live(now())
                stage="live"
                observeChanges()
                if(resumed) notice("已恢复，摄像头已关闭")
                tick()
            }
            "input.transcript.updated","input.transcript.done","output.transcript.updated","output.transcript.done" -> {
                val you=action.startsWith("input")
                if(!live) return
                val key=if(you) "u"+data.optString("turn") else "a"+data.optString("run_id",data.optString("turn_id"))
                val text=data.optString("text")
                if(action.endsWith(".done")) record.finalLine(key,text)
                emit(json("serial" to serial,"line" to json("you" to you,"text" to text,"id" to key)))
            }
            "response.audio.context" -> context=data
            "response.audio.done" -> audio?.finish(data)
            "response.audio.stop" -> { context=null; audio?.interrupt(data) }
        }
    }
    private fun tick() {
        if(!live) return
        if(now()-started>=3540000 && !warned) { warned=true; notice("本次连接将在一分钟内结束") }
        if(now()-started>=3598000) return end("已到单次连接时限")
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
            runCatching { camera?.close() }
            camera=null
            if(notify && stage!="waiting") send(Protocol.camera(false))
            state()
            return
        }
        if(!live || camera!=null || !host.canCapture()) return
        val cfg=stream?:return notice("视频编码不可用，语音继续")
        congestion=0
        val ws=socket!!
        fun fail() { camera(false); notice("视频不可用，已保留语音") }
        runCatching {
            camera=CameraFeed(host,host.root,cfg,front,mirror,{
                send(Protocol.camera(true))
                record.video=true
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
        observer?.let { runCatching { network.unregisterNetworkCallback(it) } }
        observer=null
        loop.removeCallbacksAndMessages(null)
        record.pause(now())
        val previous=audio
        audio=null
        runCatching { previous?.close() }
        camera(false)
        context=null
        stream=null
    }
    private fun lost() {
        if(stage=="closing") return finish(closeReason)
        if(!busy || stage=="waiting") return
        if(test || link.session==null) return finish("无法建立连接，请检查网络")
        if(!allowed || (started>0 && now()-started>=3598000)) return finish("原会话已结束，无法恢复")
        stage="waiting"
        link.detach()
        releaseMedia()
        started=0
        if(!link.waitForRetry(now())) return finish("网络中断，未能恢复原会话")
        poll()
    }
    private fun poll() {
        if(stage!="waiting") return
        if(!host.canCapture()) return background()
        if(link.expired(now())) return finish("等待网络超时，未能恢复原会话")
        if(link.startRetry(now(),network.activeNetwork!=null)) connect()
        else loop.postDelayed(::poll,200)
    }
    private fun showCard(reason:String) {
        if(discarded || test) return
        showing=true
        emit(json("summary" to record.summary(now(),reason),"serial" to serial))
    }
    fun end(reason:String="") {
        if(!busy || stage=="closing") return
        closeReason=reason
        stage="closing"
        releaseMedia()
        showCard(reason)
        if(!link.attached) return finish(reason)
        if(!serverClosing) send(event("session.close"))
        loop.postDelayed({ finish(reason) },2500)
    }
    fun finish(reason:String) {
        val wasBusy=busy
        val normal=stage=="closing"
        releaseMedia()
        link.detach(normal && link.attached)
        stage="idle"
        started=0
        if(wasBusy) {
            if(!test) showCard(reason)
            else if(reason.isNotBlank()) { emit(json("testResult" to reason)); notice(reason) }
        }
        test=false
        state()
    }
    fun transcript():String=if(showing && !discarded) record.transcript() else ""
    fun dismiss() {
        discarded=true
        if(showing) emit(json("clearSummary" to true))
        showing=false
        record=CallRecord()
    }
    fun background() {
        dismiss()
        end()
        emit(json("clearSummary" to true))
    }
}
