package com.zeze.jarvis

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.graphics.*
import android.hardware.camera2.*
import android.media.*
import android.os.*
import android.view.*
import android.widget.FrameLayout
import org.json.JSONObject
import kotlin.math.*

class CameraFeed(private val host:Activity,private val root:FrameLayout,private val config:JSONObject,
                 private val front:Boolean,private val mirror:Boolean,private val ready:()->Unit,
                 private val frame:(ByteArray,Boolean)->Boolean,private val error:()->Unit) {
    companion object {
        val formats=mapOf("vp8" to "video/x-vnd.on2.vp8","h264" to "video/avc","vp9" to "video/x-vnd.on2.vp9")
        fun codecs()=runCatching {
            formats.filterValues { mime -> MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.any {
                it.isEncoder && mime in it.supportedTypes &&
                    MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface in it.getCapabilitiesForType(mime).colorFormats
            }}.keys.toList()
        }.getOrDefault(emptyList())
    }
    private val view=TextureView(host)
    private val manager=host.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    private val handler=Handler(Looper.getMainLooper())
    private var device:CameraDevice?=null
    private var session:CameraCaptureSession?=null
    private var preview:Surface?=null
    private var encoder:MediaCodec?=null
    private var input:Surface?=null
    private var request:CaptureRequest.Builder?=null
    private var zoom=1f
    private var large=false
    private var closed=false
    private lateinit var info:CameraCharacteristics
    private val density=host.resources.displayMetrics.density
    private val scaler=ScaleGestureDetector(host,object:ScaleGestureDetector.SimpleOnScaleGestureListener(){
        override fun onScale(detector:ScaleGestureDetector):Boolean {
            zoom=(zoom*detector.scaleFactor).coerceIn(1f,info[CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM]?:1f)
            val rect=info[CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE]?:return false
            val crop=Rect(rect)
            crop.inset((rect.width()*(1-1/zoom)/2).toInt(),(rect.height()*(1-1/zoom)/2).toInt())
            request?.set(CaptureRequest.SCALER_CROP_REGION,crop)
            applyRequest()
            return true
        }
    })
    private fun applyRequest()=runCatching {
        session?.setRepeatingRequest(request!!.build(),null,handler)
    }.onFailure { fail() }
    fun light(on:Boolean):Boolean {
        if(info[CameraCharacteristics.FLASH_INFO_AVAILABLE]!=true || request==null) return false
        request?.set(CaptureRequest.FLASH_MODE,if(on) CaptureRequest.FLASH_MODE_TORCH else CaptureRequest.FLASH_MODE_OFF)
        return applyRequest().isSuccess
    }
    private fun resize() {
        val w=min((if(large) 270 else 126)*density,min(root.width*.88f,root.height*.39f)).toInt()
        view.layoutParams=FrameLayout.LayoutParams(w,w*4/3)
        view.x=root.width-w-16*density
        view.y=if(large) (root.height-w*4/3)*.38f else 94*density
        view.outlineProvider=object:ViewOutlineProvider(){
            override fun getOutline(v:View,out:Outline) { out.setRoundRect(0,0,v.width,v.height,22*density) }
        }
        view.clipToOutline=true
    }
    fun start() {
        val id=manager.cameraIdList.first { manager.getCameraCharacteristics(it)[CameraCharacteristics.LENS_FACING]==
            if(front) CameraCharacteristics.LENS_FACING_FRONT else CameraCharacteristics.LENS_FACING_BACK }
        info=manager.getCameraCharacteristics(id)
        resize()
        var dx=0f
        var dy=0f
        var tap=false
        view.setOnTouchListener { v,e ->
            scaler.onTouchEvent(e)
            when(e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { dx=v.x-e.rawX; dy=v.y-e.rawY; tap=true }
                MotionEvent.ACTION_POINTER_DOWN -> tap=false
                MotionEvent.ACTION_MOVE -> if(e.pointerCount==1) {
                    if(abs(e.rawX+dx-v.x)+abs(e.rawY+dy-v.y)>5*density) tap=false
                    if(!tap) {
                        v.x=(e.rawX+dx).coerceIn(0f,max(0f,(root.width-v.width).toFloat()))
                        v.y=(e.rawY+dy).coerceIn(0f,max(0f,root.height-v.height-105*density))
                    }
                }
                MotionEvent.ACTION_UP -> if(tap) { large=!large; resize() }
            }
            true
        }
        view.surfaceTextureListener=object:TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(t:SurfaceTexture,w:Int,h:Int) { runCatching { open(id,t) }.onFailure { fail() } }
            override fun onSurfaceTextureSizeChanged(t:SurfaceTexture,w:Int,h:Int) {}
            override fun onSurfaceTextureDestroyed(t:SurfaceTexture)=true
            override fun onSurfaceTextureUpdated(t:SurfaceTexture) {}
        }
        root.addView(view)
        handler.postDelayed({ if(session==null) fail() },8000)
    }
    private fun fail() { if(!closed) error() }

    @SuppressLint("MissingPermission")
    private fun open(id:String,t:SurfaceTexture) {
        val mime=formats.getValue(config.getString("codec"))
        val fps=config.optInt("fps",10).coerceIn(1,10)
        val maxSide=config.optInt("max_long_side",640)
        val size=info[CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP]!!.getOutputSizes(SurfaceTexture::class.java)
            .filter { it.width<=maxSide && it.width<=640 && it.height<=480 }.maxBy { it.width*it.height }
        t.setDefaultBufferSize(size.width,size.height)
        preview=Surface(t)
        // TextureView's bitmap is already in display orientation. Feed that camera-only
        // image into the encoder surface, never WebView content or UI overlays.
        val format=MediaFormat.createVideoFormat(mime,size.height,size.width).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT,MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE,config.optInt("bitrate_kbps",450)*1000)
            setInteger(MediaFormat.KEY_FRAME_RATE,fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL,max(1,config.optInt("keyframe_interval_ms",2000)/1000))
            if(mime=="video/avc") setInteger(MediaFormat.KEY_PROFILE,MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline)
        }
        val codec=MediaCodec.createEncoderByType(mime)
        encoder=codec
        codec.setCallback(object:MediaCodec.Callback(){
            var header=byteArrayOf()
            var needKey=true
            override fun onInputBufferAvailable(c:MediaCodec,i:Int) {}
            override fun onError(c:MediaCodec,e:MediaCodec.CodecException)=fail()
            override fun onOutputFormatChanged(c:MediaCodec,f:MediaFormat) {}
            override fun onOutputBufferAvailable(c:MediaCodec,i:Int,b:MediaCodec.BufferInfo) {
                if(closed) return
                runCatching {
                    val data=ByteArray(b.size)
                    c.getOutputBuffer(i)!!.get(data)
                    c.releaseOutputBuffer(i,false)
                    if(b.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG!=0) { if(mime=="video/avc") header=data; return }
                    val key=b.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME!=0
                    if(needKey && !key) return
                    needKey=!frame(if(key) header+data else data,key)
                    if(needKey && !closed) c.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME,0) })
                }.onFailure { fail() }
            }
        },handler)
        codec.configure(format,null,null,MediaCodec.CONFIGURE_FLAG_ENCODE)
        input=codec.createInputSurface()
        codec.start()
        manager.openCamera(id,object:CameraDevice.StateCallback(){
            override fun onDisconnected(c:CameraDevice) { c.close(); fail() }
            override fun onError(c:CameraDevice,e:Int) { c.close(); fail() }
            override fun onOpened(c:CameraDevice) {
                if(closed) { c.close(); return }
                device=c
                runCatching {
                    request=c.createCaptureRequest(CameraDevice.TEMPLATE_RECORD).apply { addTarget(preview!!) }
                    c.createCaptureSession(listOf(preview!!),object:CameraCaptureSession.StateCallback(){
                        override fun onConfigureFailed(s:CameraCaptureSession)=fail()
                        override fun onConfigured(s:CameraCaptureSession) {
                            if(closed) { s.close(); return }
                            session=s
                            if(applyRequest().isFailure) return
                            view.scaleX=if(front && !mirror) -1f else 1f
                            ready()
                            val image=Bitmap.createBitmap(size.height,size.width,Bitmap.Config.ARGB_8888)
                            val paint=Paint(Paint.FILTER_BITMAP_FLAG)
                            handler.post(object:Runnable {
                                override fun run() {
                                    if(closed) return
                                    runCatching {
                                        if(view.getBitmap(image)!=null) {
                                            val surface=input!!
                                            val canvas=surface.lockHardwareCanvas()
                                            try {
                                                if(front) canvas.scale(-1f,1f,image.width/2f,0f)
                                                canvas.drawBitmap(image,0f,0f,paint)
                                            } finally { surface.unlockCanvasAndPost(canvas) }
                                        }
                                        handler.postDelayed(this,1000L/fps)
                                    }.onFailure { fail() }
                                }
                            })
                        }
                    },handler)
                }.onFailure { fail() }
            }
        },handler)
    }
    fun close() {
        closed=true
        handler.removeCallbacksAndMessages(null)
        session?.close()
        device?.close()
        preview?.release()
        input?.release()
        runCatching { encoder?.release() }
        root.removeView(view)
    }
}
