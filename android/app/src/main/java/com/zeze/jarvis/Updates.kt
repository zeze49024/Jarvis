package com.zeze.jarvis

import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.core.content.FileProvider
import okhttp3.*
import org.json.*
import java.io.File
import java.security.MessageDigest
import kotlin.concurrent.thread

data class Version(val numbers:List<Int>):Comparable<Version> {
    override fun compareTo(other:Version):Int {
        numbers.indices.forEach { val n=numbers[it].compareTo(other.numbers[it]); if(n!=0) return n }
        return 0
    }
    val stable get()=numbers[3]==3
    companion object {
        private val pattern=Regex("""[vV]?(\d+)\.(\d+)\.(\d+)(?:-(alpha|beta|rc)\.?(\d*))?""")
        fun parse(s:String):Version? {
            val v=pattern.matchEntire(s)?.groupValues?:return null
            return runCatching { Version(listOf(v[1].toInt(),v[2].toInt(),v[3].toInt(),
                listOf("alpha","beta","rc","").indexOf(v[4]),v[5].ifBlank { "0" }.toInt())) }.getOrNull()
        }
    }
}
const val repo="https://github.com/zeze49024/Jarvis"
data class Release(val tag:String,val version:Version,val url:String,val hash:String,val notes:String)
fun selectRelease(items:JSONArray,current:String,beta:Boolean):Release? =
    (0 until items.length()).mapNotNull { i ->
        val r=items.getJSONObject(i)
        val tag=r.optString("tag_name")
        val v=Version.parse(tag)?:return@mapNotNull null
        if(r.optBoolean("draft") || (!beta && (r.optBoolean("prerelease") || !v.stable)) ||
            v<=Version.parse(current)!!) return@mapNotNull null
        val assets=r.optJSONArray("assets")?:return@mapNotNull null
        val apk=(0 until assets.length()).map { assets.getJSONObject(it) }.firstOrNull {
            val u=it.optString("browser_download_url")
            u.startsWith("$repo/releases/download/$tag/") && u.endsWith(".apk")
        }?:return@mapNotNull null
        Release(tag,v,apk.getString("browser_download_url"),apk.optString("digest").removePrefix("sha256:"),
            r.optString("body").take(1400))
    }.maxByOrNull { it.version }

class Updates(private val host:MainActivity,private val emit:(JSONObject)->Unit) {
    private val client=OkHttpClient.Builder().followSslRedirects(false).build()
    private val prefs=host.getSharedPreferences("updates",0)
    private var release:Release?=null
    private var pending:File?=null
    private var working=false
    private val pm=host.packageManager
    private val flags=PackageManager.GET_SIGNING_CERTIFICATES
    private val installed=pm.getPackageInfo(host.packageName,flags)
    val current=installed.versionName!!
    private fun progress(p:Int)=host.runOnUiThread { emit(json("progress" to p)) }
    fun checkNow(beta:Boolean,manual:Boolean) {
        if(working) { emit(json("checking" to false)); return }
        val day=java.time.LocalDate.now().toString()
        if(!manual && prefs.getString("day$beta",null)==day) return
        working=true
        release=null
        thread {
            val result=runCatching {
                val request=Request.Builder().url("https://api.github.com/repos/zeze49024/Jarvis/releases?per_page=100").build()
                client.newCall(request).execute().use {
                    check(it.isSuccessful)
                    selectRelease(JSONArray(it.body!!.string()),current,beta)
                }
            }
            host.runOnUiThread {
                working=false
                emit(json("checking" to false))
                if(result.isSuccess) prefs.edit().putString("day$beta",day).apply()
                val found=result.getOrNull()
                if(found!=null && (manual || prefs.getString("skip",null)!=found.tag)) {
                    release=found
                    emit(json("update" to json("tag" to found.tag,"notes" to found.notes)))
                } else if(manual) emit(json("notice" to if(result.isFailure) "无法连接 GitHub，请稍后重试" else "当前渠道已是最新版本"))
            }
        }
    }
    fun skip() { release?.let { prefs.edit().putString("skip",it.tag).apply() } }
    fun download() {
        val r=release?:return
        if(working) return
        working=true
        progress(0)
        thread {
            val file=File(host.cacheDir,"updates/jarvis.apk")
            val ok=runCatching {
                file.parentFile!!.mkdirs()
                val digest=MessageDigest.getInstance("SHA-256")
                client.newCall(Request.Builder().url(r.url).build()).execute().use { response ->
                    check(response.isSuccessful)
                    val body=response.body!!
                    val size=body.contentLength()
                    check(size in 1..250000000L)
                    val input=body.byteStream()
                    file.outputStream().use { out ->
                        val buffer=ByteArray(65536)
                        var count=0L
                        var last=0
                        while(true) {
                            val n=input.read(buffer)
                            if(n<0) break
                            digest.update(buffer,0,n)
                            out.write(buffer,0,n)
                            count+=n
                            val p=(count*100/size).toInt()
                            if(p>last) { progress(p); last=p }
                        }
                        check(count==size)
                    }
                }
                check(digest.digest().joinToString("") { "%02x".format(it) }==r.hash)
                val apk=pm.getPackageArchiveInfo(file.path,flags)!!
                check(apk.packageName==host.packageName && apk.longVersionCode>installed.longVersionCode &&
                    Version.parse(apk.versionName!!)==r.version &&
                    apk.signingInfo!!.apkContentsSigners.toSet()==installed.signingInfo!!.apkContentsSigners.toSet())
            }.isSuccess
            host.runOnUiThread {
                working=false
                progress(-1)
                if(ok) { pending=file; install() }
                else { file.delete(); emit(json("notice" to "下载或校验失败，未安装")) }
            }
        }
    }
    fun install() {
        val file=pending?:return
        if(!host.hasWindowFocus() || host.call.busy) return
        try {
            if(!pm.canRequestPackageInstalls()) {
                host.startActivity(Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,Uri.parse("package:"+host.packageName)))
                return
            }
            val uri=FileProvider.getUriForFile(host,host.packageName+".apk",file)
            host.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri,"application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        } catch(_:Exception) { emit(json("notice" to "请检查系统安装权限")) }
        finally { if(pm.canRequestPackageInstalls()) pending=null }
    }
}
