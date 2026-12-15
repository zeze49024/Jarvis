package com.zeze.jarvis

import org.json.*
import java.nio.ByteBuffer
import java.nio.ByteOrder

fun json(vararg fields: Pair<String,Any?>) = JSONObject().apply { fields.forEach { put(it.first,it.second) } }
fun event(name:String,vararg fields:Pair<String,Any?>) = json("action" to name,*fields)

object Protocol {
    fun attach(id:String?) = event("attach_session","memory_scope" to "session","session_id" to id)
    fun settings() = event("session.update","session" to json("reply_language" to "zh",
        "persona" to json("name" to "Jarvis","prompt" to "你是 Jarvis，沉稳、理性、简洁的私人智能助理。"),
        "instructions" to "用简短中文回答。画面看不清时说明，不假装执行外部操作。"))
    fun media(codecs:List<String>) = event("media.configure","playback" to "client",
        "video" to if(codecs.isEmpty()) null else json("stream" to json("codecs" to JSONArray(codecs),
            "fps" to 10,"bitrate_kbps" to 450,"max_long_side" to 640,"keyframe_interval_ms" to 2000)))
    fun camera(on:Boolean) = event("video.state","source" to "camera","enabled" to on)
    fun video(frame:ByteArray,samples:Long,key:Boolean):ByteArray =
        ByteBuffer.allocate(10+frame.size).order(ByteOrder.LITTLE_ENDIAN).put(5).putLong(samples)
            .put(if(key) 1.toByte() else 0.toByte()).put(frame).array()
    fun receipt(kind:String,ctx:JSONObject,ms:Long?=null) = event("playback.$kind",
        "run_id" to ctx.getString("run_id"),"turn_id" to ctx.getString("turn_id"),
        "chunk_id" to if(kind=="chunk.completed") ctx.getString("chunk_id") else null,"played_audio_ms" to ms)
}
