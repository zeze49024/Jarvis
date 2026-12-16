package com.zeze.jarvis

import android.Manifest
import android.app.*
import android.content.*
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.net.Uri
import android.os.*
import android.text.InputType
import android.view.*
import android.webkit.*
import android.widget.*
import androidx.core.view.*
import androidx.webkit.*
import org.json.JSONObject

class MainActivity:Activity() {
    lateinit var root:FrameLayout
    lateinit var call:Call
    private lateinit var web:WebView
    private lateinit var updates:Updates
    private val vault by lazy { Vault(this) }
    private val prefs by lazy { getSharedPreferences("consent",0) }
    private var bridge:JavaScriptReplyProxy?=null
    private var pending:JSONObject?=null
    private var pendingCamera:okhttp3.WebSocket?=null
    private var foreground=false
    private val origin="https://appassets.androidplatform.net"
    private fun emit(o:JSONObject) { if(!isDestroyed) runCatching { bridge?.postMessage(o.toString()) } }
    private fun notice(text:String)=emit(json("notice" to text))
    private fun sync() {
        emit(json("configured" to vault.configured,"version" to updates.current,
            "dark" to (resources.configuration.uiMode and 48 == 32)))
        ViewCompat.requestApplyInsets(root)
    }
    override fun onCreate(saved:Bundle?) {
        super.onCreate(saved)
        WindowCompat.setDecorFitsSystemWindows(window,false)
        window.statusBarColor=Color.TRANSPARENT
        window.navigationBarColor=Color.TRANSPARENT
        window.isNavigationBarContrastEnforced=false
        window.attributes=window.attributes.apply { layoutInDisplayCutoutMode=if(Build.VERSION.SDK_INT>=30) 3 else 1 }
        root=FrameLayout(this)
        web=WebView(this)
        root.addView(web)
        setContentView(root)
        call=Call(this,vault,::emit)
        updates=Updates(this,::emit)
        ViewCompat.setOnApplyWindowInsetsListener(root) { _,insets ->
            val bars=insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout() or WindowInsetsCompat.Type.ime())
            val d=resources.displayMetrics.density
            emit(json("insets" to org.json.JSONArray(listOf(bars.top,bars.right,bars.bottom,bars.left).map { it/d })))
            WindowInsetsCompat.CONSUMED
        }
        val loader=WebViewAssetLoader.Builder().addPathHandler("/assets/",WebViewAssetLoader.AssetsPathHandler(this)).build()
        web.setBackgroundColor(Color.rgb(7,9,22))
        web.settings.apply { javaScriptEnabled=true; domStorageEnabled=true; allowFileAccess=false; allowContentAccess=false }
        web.webViewClient=object:WebViewClient(){
            override fun shouldOverrideUrlLoading(view:WebView,request:WebResourceRequest)=true
            override fun shouldInterceptRequest(view:WebView,request:WebResourceRequest)=loader.shouldInterceptRequest(request.url)
                ?: WebResourceResponse("text/plain","utf-8",403,"Blocked",emptyMap(),null)
            override fun onRenderProcessGone(view:WebView,detail:RenderProcessGoneDetail):Boolean {
                call.finish("")
                root.removeView(web)
                web.destroy()
                finish()
                return true
            }
        }
        if(!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            setContentView(TextView(this).apply { text="请更新 Android 系统 WebView 后重试"; gravity=Gravity.CENTER })
            return
        }
        WebViewCompat.addWebMessageListener(web,"Jarvis",setOf(origin)) { _,message,source,main,reply ->
            if(main && source.toString().trimEnd('/')==origin && foreground) {
                bridge=reply
                runCatching { action(JSONObject(message.data!!)) }.onFailure { notice("操作失败，请重试") }
            }
        }
        web.loadUrl("$origin/assets/index.html")
    }
    fun canCapture()=foreground && getSystemService(PowerManager::class.java).isInteractive &&
        !getSystemService(KeyguardManager::class.java).isKeyguardLocked

    private fun copyTranscript() {
        val text=call.transcript()
        if(text.isEmpty()) return
        val clip=ClipData.newPlainText("Jarvis",text)
        clip.description.extras=PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE",true) }
        runCatching { getSystemService(ClipboardManager::class.java).setPrimaryClip(clip) }
            .onFailure { return notice("系统无法复制此段字幕，可能超出剪贴板容量") }
        notice("字幕已复制，可能含有个人信息")
    }
    private fun action(o:JSONObject) {
        when(o.optString("action")) {
            "ready" -> sync()
            "exit" -> if(!call.busy) moveTaskToBack(true)
            "theme" -> WindowCompat.getInsetsController(window,web).apply {
                isAppearanceLightStatusBars=o.optBoolean("light")
                isAppearanceLightNavigationBars=o.optBoolean("light")
            }
            "openKeySettings" -> if(!call.busy) keyDialog()
            "testConnection" -> if(vault.configured) call.begin(true,o)
            "startCall" -> if(vault.configured && !call.busy) {
                if(prefs.getBoolean("accepted",false)) permit(1,o)
                else AlertDialog.Builder(this).setTitle("开始首次通话？")
                    .setMessage("语音和你主动开启的摄像头画面将发送给 MOSS 云服务。数据处理遵循 MOSS 政策，用量计入你的账户，视频开启后可能计费。应用不保存音视频或字幕历史。字幕终稿在本次通话结束卡关闭或退后台后清除。")
                    .setNegativeButton("取消",null).setPositiveButton("同意并继续") { _,_ ->
                        prefs.edit().putBoolean("accepted",true).apply()
                        permit(1,o)
                    }.show()
            }
            "endCall" -> call.end()
            "copyTranscript" -> copyTranscript()
            "dismissSummary" -> call.dismiss()
            "setMuted" -> call.mute()
            "setCameraEnabled" -> if(call.live) { if(o.optBoolean("enabled")) permit(2,o) else call.camera(false) }
            "flip" -> call.flip()
            "torch" -> call.torch()
            "route" -> call.route(o.optString("route"))
            "check" -> updates.checkNow(o.optBoolean("beta"),o.optBoolean("manual"))
            "download" -> if(!call.busy) updates.download()
            "skip" -> updates.skip()
            "github" -> if(!call.busy) startActivity(Intent(Intent.ACTION_VIEW,Uri.parse(repo)))
        }
    }
    private fun permit(code:Int,o:JSONObject) {
        val name=if(code==1) Manifest.permission.RECORD_AUDIO else Manifest.permission.CAMERA
        pendingCamera=if(code==2) call.cameraConnection else null
        pending=o
        if(checkSelfPermission(name)==PackageManager.PERMISSION_GRANTED) granted(code)
        else requestPermissions(arrayOf(name),code)
    }
    private fun granted(code:Int) {
        val opts=pending?:return
        pending=null
        val source=pendingCamera
        pendingCamera=null
        if(canCapture()) {
            if(code==1) call.begin(false,opts)
            else if(source!=null && source===call.cameraConnection) call.camera(true)
        }
    }
    override fun onRequestPermissionsResult(code:Int,permissions:Array<out String>,results:IntArray) {
        if(results.firstOrNull()==PackageManager.PERMISSION_GRANTED) granted(code)
        else { pending=null; pendingCamera=null; notice(if(code==1) "请允许麦克风权限后重试" else "相机未授权，语音继续") }
    }
    private fun keyDialog() {
        val input=EditText(this).apply {
            hint="输入 MOSS API Key"
            inputType=InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            importantForAutofill=View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            isSaveEnabled=false
            imeOptions=android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        }
        fun change(value:String?) {
            runCatching {
                if(value==null) vault.clear() else { require(value.isNotBlank()); vault.save(value) }
                emit(json("testResult" to ""))
                sync()
            }.onFailure { notice("无法保存，请检查输入和设备安全设置") }
        }
        val dialog=AlertDialog.Builder(this).setTitle(if(vault.configured) "更换 API Key" else "配置 API Key")
            .setView(input).setPositiveButton("保存") { _,_ -> change(input.text.toString().trim()) }
            .setNegativeButton("取消",null).apply {
                if(vault.configured) setNeutralButton("清除") { _,_ -> change(null) }
            }.create()
        dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        dialog.setOnDismissListener { input.text.clear() }
        dialog.show()
    }
    override fun onConfigurationChanged(c:Configuration) {
        super.onConfigurationChanged(c)
        sync()
        if(call.live) call.camera(false)
    }
    override fun onStart() { super.onStart(); foreground=true }
    override fun onResume() {
        super.onResume()
        web.post { if(bridge!=null) sync(); if(packageManager.canRequestPackageInstalls()) updates.install() }
    }
    override fun onWindowFocusChanged(hasFocus:Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if(hasFocus && ::updates.isInitialized && packageManager.canRequestPackageInstalls()) updates.install()
    }
    override fun onPause() {
        if(!getSystemService(PowerManager::class.java).isInteractive) call.background()
        super.onPause()
    }
    override fun onStop() { foreground=false; pending=null; pendingCamera=null; call.background(); super.onStop() }
    override fun onDestroy() { bridge=null; call.dismiss(); call.finish(""); web.destroy(); super.onDestroy() }
    override fun onBackPressed() { if(call.busy) call.end() else emit(json("back" to true)) }
}
