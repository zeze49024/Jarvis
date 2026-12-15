package com.zeze.jarvis

import android.annotation.SuppressLint
import android.media.*
import android.media.audiofx.AcousticEchoCanceler
import android.os.*
import org.json.JSONObject
import kotlin.concurrent.thread

class Duplex(private val manager: AudioManager, private val send:(JSONObject)->Unit,
             private val upstream:(ByteArray)->Boolean, private val failed:()->Unit) {
    private val handler = Handler(Looper.getMainLooper())
    private var recorder: AudioRecord? = null
    private var speaker: AudioTrack? = null
    private var aec: AcousticEchoCanceler? = null
    @Volatile private var running = false
    @Volatile var muted = false
    @Volatile var samples = 0L
    private var previousMode = manager.mode
    private var previousSpeaker = manager.isSpeakerphoneOn
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
        .setOnAudioFocusChangeListener { if(it<0 && running) failed() }.build()
    private data class Chunk(val ctx:JSONObject,val pcm:ByteArray,var offset:Int=0,var start:Long=-1)
    private val queue = ArrayDeque<Chunk>()
    private val done = mutableMapOf<String,JSONObject>()
    private var written = 0L
    private var base = 0L
    val playing get() = queue.isNotEmpty()

    @SuppressLint("MissingPermission")
    fun start(route:String) {
        check(manager.requestAudioFocus(focus)==AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
        manager.mode=AudioManager.MODE_IN_COMMUNICATION
        val mono=AudioFormat.CHANNEL_IN_MONO
        val pcm=AudioFormat.ENCODING_PCM_16BIT
        val mic=AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION,16000,mono,pcm,
            maxOf(6400,AudioRecord.getMinBufferSize(16000,mono,pcm)))
        recorder=mic
        if(AcousticEchoCanceler.isAvailable()) runCatching {
            aec=AcousticEchoCanceler.create(mic.audioSessionId)
            aec?.enabled=true
        }
        speaker=AudioTrack.Builder().setAudioAttributes(AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setAudioFormat(AudioFormat.Builder().setSampleRate(48000).setEncoding(pcm)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setBufferSizeInBytes(maxOf(9600,AudioTrack.getMinBufferSize(48000,AudioFormat.CHANNEL_OUT_MONO,pcm))).build()
        route(route)
        speaker!!.play()
        mic.startRecording()
        running=true
        pump()
        thread(name="Jarvis PCM") {
            Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
            try {
                while(running) {
                    val packet=ByteArray(641)
                    val n=mic.read(packet,1,640)
                    if(!running) break
                    check(n>0)
                    if(muted) packet.fill(0)
                    check(upstream(if(n==640) packet else packet.copyOf(n+1)))
                    samples+=n/2
                }
            } catch(_:Exception) { handler.post { if(running) failed() } }
        }
    }
    fun route(value:String):Boolean {
        val types=when(value) {
            "ear" -> listOf(1)
            "headset" -> listOf(3,4,7,22,26,11)
            else -> listOf(2)
        }
        if(Build.VERSION.SDK_INT>=31) {
            val device=manager.availableCommunicationDevices.firstOrNull { it.type in types } ?: return false
            return manager.setCommunicationDevice(device)
        }
        manager.isSpeakerphoneOn=value=="speaker"
        if(value=="headset" && manager.isBluetoothScoAvailableOffCall &&
            manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { it.type==7 }) {
            manager.startBluetoothSco()
            manager.isBluetoothScoOn=true
        } else if(manager.isBluetoothScoOn) {
            manager.stopBluetoothSco()
            manager.isBluetoothScoOn=false
        }
        return true
    }
    fun enqueue(ctx:JSONObject,bytes:ByteArray) {
        if(queue.sumOf { it.pcm.size }+bytes.size>48000*2*45) return failed()
        queue.add(Chunk(ctx,bytes))
    }
    fun finish(ctx:JSONObject) { done[ctx.getString("run_id")]=ctx }
    private fun acknowledge():Long {
        val head=(speaker!!.playbackHeadPosition.toLong() and 0xffffffffL)-base
        while(queue.isNotEmpty()) {
            val first=queue.first()
            if(first.start<0 || head<first.start+first.pcm.size/2) break
            queue.removeFirst()
            send(Protocol.receipt("chunk.completed",first.ctx))
        }
        return head
    }
    private fun pump() {
        if(!running) return
        try {
            acknowledge()
            for(chunk in queue) {
                if(chunk.offset==chunk.pcm.size) continue
                if(chunk.start<0) chunk.start=written
                val n=speaker!!.write(chunk.pcm,chunk.offset,chunk.pcm.size-chunk.offset,AudioTrack.WRITE_NON_BLOCKING)
                check(n>=0)
                chunk.offset+=n
                written+=n/2
                if(chunk.offset<chunk.pcm.size) break
            }
            done.entries.removeAll { (id,ctx) ->
                if(queue.any { it.ctx.optString("run_id")==id }) false
                else { send(Protocol.receipt("completed",ctx)); true }
            }
            handler.postDelayed(::pump,12)
        } catch(_:Exception) { failed() }
    }
    fun interrupt(ctx:JSONObject) {
        val id=ctx.getString("run_id")
        val head=acknowledge()
        val first=queue.firstOrNull { it.ctx.optString("run_id")==id }
        val ms=if(first!=null && first.start>=0) (head-first.start).coerceAtLeast(0)/48 else 0L
        if(first!=null) {
            val out=speaker!!
            out.pause()
            out.flush()
            base=out.playbackHeadPosition.toLong() and 0xffffffffL
            written=0
            queue.removeAll { it.ctx.optString("run_id")==id }
            queue.forEach {
                it.offset=if(it.start>=0) ((head-it.start)*2).coerceIn(0,it.pcm.size.toLong()).toInt() else 0
                it.start=-1
            }
            out.play()
        }
        done.remove(id)
        send(Protocol.receipt("stopped",ctx,ms))
    }
    fun close() {
        running=false
        handler.removeCallbacksAndMessages(null)
        runCatching { speaker?.pause(); speaker?.flush() }
        speaker?.release()
        runCatching { recorder?.stop() }
        aec?.release()
        recorder?.release()
        queue.clear()
        if(Build.VERSION.SDK_INT>=31) manager.clearCommunicationDevice()
        else { if(manager.isBluetoothScoOn) manager.stopBluetoothSco(); manager.isSpeakerphoneOn=previousSpeaker }
        manager.mode=previousMode
        manager.abandonAudioFocusRequest(focus)
    }
}
