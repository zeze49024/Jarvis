<script setup lang="ts">
import {computed,reactive,ref,watch,onMounted} from 'vue'
import {GlassButton,GlassCard,GlassDialog,GlassSwitch,GlassTabs,GlassThinkingOrbs,GlassToaster,toast} from '@thegw/liquidglass-vue'
import {Settings2,Phone,PhoneOff,Copy,Mic,MicOff,Video,VideoOff,SwitchCamera,Flashlight,X,ChevronRight,AudioLines,Volume2,ArrowDown,KeyRound,Captions,CaptionsOff,ArrowUpCircle,ShieldCheck,Radio} from 'lucide-vue-next'
import licenses from './licenses.txt?raw'
const bridge=(window as any).Jarvis
const prefs=reactive({...{theme:'system',voice:'mu',route:'speaker',glass:true,reduced:false,captions:true,front:false,mirror:true,channel:'beta',auto:true},...JSON.parse(localStorage.prefs||'{}')})
watch(prefs,()=>localStorage.prefs=JSON.stringify(prefs))
const s=reactive({dark:matchMedia('(prefers-color-scheme: dark)').matches,version:'0.0.1-beta4',configured:false,phase:'idle',testing:false,seconds:0,muted:false,playing:false,camera:false,flash:false,testResult:'',serial:0,progress:-1,checking:false,attempt:0})
type Summary={reason:string,mode:string,seconds:number,copyable:boolean,usage?:{audio:number,video:number,partial:boolean}}
const summary=ref<Summary>()
function done(){
 summary.value=undefined
 send('dismissSummary')
}
function restart(){
 if(s.phase!=='idle')return
 done()
 call()
}
const active=computed(()=>s.phase!=='idle'&&!s.testing&&s.phase!=='closing')
const live=computed(()=>s.phase==='live')
const panel=ref(false),info=ref(''),update=ref<{tag:string,notes:string}>(),dialog=ref(false)
const lines=ref<{id:string,text:string,you:boolean}[]>([])
const transcript=ref<HTMLElement>()
const following=ref(true)

function jumpToLatest(){
 const box=transcript.value
 following.value=true
 if(box)box.scrollTop=box.scrollHeight
}
function trackPosition(){
 const box=transcript.value
 if(box)following.value=box.scrollHeight-box.clientHeight-box.scrollTop<=4
}
watch(transcript,(box,_,cleanup)=>{
 if(!box)return
 jumpToLatest()
 const resize=new ResizeObserver(()=>{if(following.value)jumpToLatest()})
 resize.observe(box)
 cleanup(()=>resize.disconnect())
},{flush:'post'})
watch(lines,()=>{
 if(!lines.value.length)following.value=true
 if(following.value)jumpToLatest()
},{flush:'post'})
const light=computed(()=>prefs.theme==='light'||(prefs.theme==='system'&&!s.dark))
const reduced=ref(matchMedia('(prefers-reduced-motion: reduce)').matches)
const lowFps=ref(false)
const still=computed(()=>!prefs.glass||prefs.reduced||reduced.value)
const time=(n:number)=>[Math.floor(n/60),n%60].map(v=>String(v).padStart(2,'0')).join(':')
const state=computed(()=>live.value?(s.playing?'正在回答':s.muted?'已静音':'正在聆听'):({connecting:'正在连接',waiting:'正在重连',restoring:'正在重连',closing:'正在结束'} as Record<string,string>)[s.phase])
const routes=[['speaker','扬声器'],['ear','听筒'],['headset','耳机']]
const options=(pairs:string[][])=>pairs.map(([value,label])=>({value,label}))
function send(action:string,data={}) {bridge?.postMessage(JSON.stringify({action,...data}))}
function theme(){document.documentElement.classList.toggle('dark',!light.value);document.documentElement.dataset.theme=light.value?'light':'dark';send('theme',{light:light.value})}
watch(light,theme,{immediate:true})
function check(manual=true){s.checking=manual;send('check',{beta:prefs.channel==='beta',manual})}
function call(){
 if(!s.configured){panel.value=true;return}
 send('startCall',{voice:prefs.voice,route:prefs.route,front:prefs.front,mirror:prefs.mirror})
}
const controls=computed(()=>[{label:s.muted?'取消静音':'静音',value:'setMuted'},{label:s.camera?'关闭视频':'视频',value:'setCameraEnabled'},{label:'音频输出',value:'route'}])
watch(()=>prefs.captions,enabled=>{if(!enabled)lines.value=[]})
const routing=ref(false)
function control(value:string){if(value==='route')routing.value=!routing.value;else send(value,{enabled:!s.camera})}
watch(()=>prefs.route,route=>{if(live.value)send('route',{route})})
function close(){if(summary.value)done();else if(info.value)info.value='';else if(panel.value)panel.value=false;else if(dialog.value)dialog.value=false;else send('exit')}
let y=0,autoChecked=false
function receive(e:MessageEvent){
 const m=JSON.parse(e.data)
 if(m.serial!==undefined && m.serial<s.serial)return
 if(m.version&&prefs.auto&&!autoChecked){autoChecked=true;check(false)}
 if(m.insets)m.insets.forEach((v:number,i:number)=>document.documentElement.style.setProperty('--i'+i,v+'px'))
 if(m.back)close()
 if(m.version&&!localStorage.prefs)prefs.channel=m.version.includes('-')?'beta':'stable'
 if(m.notice)toast(m.notice)
 if(m.update){update.value=m.update;dialog.value=true}
 if(prefs.captions && m.line && m.line.text){
   // MOSS sends snapshots. Late corrections keep their original position.
   const list=lines.value.slice()
   const index=list.findIndex(x=>x.id===m.line.id)
   if(index<0)list.push(m.line)
   else list[index]=m.line
   lines.value=list.slice(following.value?-3:-12)
 }
 if(m.phase==='idle')lines.value=[]
 if(m.phase && m.phase!=='live')routing.value=false
 if(m.phase==='connecting'||m.clearSummary)summary.value=undefined
 if(m.summary)summary.value=m.summary
 if(m.clearSummary||m.summary){lines.value=[];routing.value=false}
 for(const k of Object.keys(s))if(k in m)Object.assign(s,{[k]:m[k]})
}
onMounted(()=>{
 if(bridge){bridge.onmessage=receive;send('ready');theme();}
 document.addEventListener('webglcontextlost',()=>reduced.value=true,true)
 let start=performance.now(),frames=0
 function measure(t:number){frames++;if(t-start<3500)requestAnimationFrame(measure);else if(!document.hidden&&frames<65)lowFps.value=true}
 requestAnimationFrame(measure)
})
</script>

<template>
<main :class="{still,lowFps,active,video:s.camera,reading:active&&prefs.captions&&lines.length>0}">
 <section class="result" v-if="summary" aria-label="通话结果">
  <GlassCard class="result-card">
   <div class="report">
    <PhoneOff :size="26"/>
    <h1>{{summary.reason?'通话中断':'通话结束'}}</h1>
    <p v-if="summary.reason" class="reason">{{summary.reason}}</p>
    <strong>{{time(summary.seconds)}}</strong>
    <p>{{summary.mode}} · 本地连接时长</p>
    <div v-if="summary.usage" class="receipt">
     <b>{{summary.usage.partial?'部分用量':'服务端用量'}}</b>
     <span>语音 {{time(Math.floor(summary.usage.audio/1000))}} · 视频 {{time(Math.floor(summary.usage.video/1000))}}</span>
     <small v-if="summary.usage.partial">仅包含收到回执的连接段</small>
    </div>
    <small v-else>{{s.phase==='closing'?'等待服务端回执…':'未收到有效用量回执'}}</small>
    <small>本地计时不等于计费时长</small>
    <div class="result-actions">
     <GlassButton :disabled="!summary.copyable" @click="send('copyTranscript')"><template #icon><Copy/></template>复制字幕</GlassButton>
     <GlassButton material="tinted" class="blue" @click="done">完成</GlassButton>
    </div>
    <small v-if="summary.copyable">字幕可能含有个人信息，完成后将清除</small>
    <template v-if="summary.reason">
     <button class="retry" :disabled="s.phase!=='idle'" @click="restart">重新发起通话</button>
     <small>新通话不会延续原会话的上下文</small>
    </template>
   </div>
  </GlassCard>
 </section>
 <template v-else>
 <header :style="{visibility:panel?'hidden':'visible'}">
  <div class="brand"><AudioLines :size="23" :stroke-width="2.3"/>Jarvis</div>
  <span v-if="active" class="timer" :class="{connected:live}"><i/>{{time(s.seconds)}}</span>
  <GlassButton v-else aria-label="设置" class="gear circle" size="lg" @click="panel=true"><Settings2/></GlassButton>
 </header>
 <section class="hero">
  <div class="orb" :class="{talk:s.playing,quiet:s.muted&&!s.playing}" aria-hidden="true">
   <div class="cloud"><i/><i/><i/></div>
   <GlassThinkingOrbs v-if="active&&!live" :size="60" color="#fff" :paused="still||lowFps" state="connecting"/>
  </div>
  <div class="intro">
   <h1>{{active?state:'我是 Jarvis'}}</h1>
   <p v-if="s.phase==='waiting'">等待网络恢复 · 可随时挂断</p>
   <p v-else-if="s.phase==='restoring'">正在接回原会话 · 第 {{s.attempt}} / 3 次</p>
   <p v-else-if="!active">你可以直接说，也可以让我看看。</p>
   <p v-else-if="s.camera||s.muted&&s.playing">{{[s.camera?'摄像头已开启':'',s.muted&&s.playing?'麦克风已静音':''].filter(Boolean).join(' · ')}}</p>
  </div>
 </section>
 <section class="lower">
  <div class="caption-area" :class="{review:!following}" v-if="active&&prefs.captions&&lines.length">
   <div class="conversation" ref="transcript" @scroll.passive="trackPosition" role="log" aria-label="实时字幕" tabindex="0">
   <div class="bubble" v-for="line in lines" :key="line.id" :class="{mine:line.you}">
    <span class="sr-only">{{line.you?'你':'Jarvis'}}</span>
    <p>{{line.text}}</p>
   </div>
  </div>
   <button v-if="!following" class="latest" @click="jumpToLatest"><ArrowDown :size="14"/>回到最新</button>
  </div>
  <div v-if="live" class="extra">
    <GlassTabs v-if="routing" label="音频输出" v-model="prefs.route" :options="options(routes)"/>
    <template v-else-if="s.camera"><GlassButton size="lg" class="circle" @click="send('flip')" aria-label="切换摄像头"><SwitchCamera/></GlassButton><GlassButton size="lg" class="circle" @click="send('torch')" aria-label="补光" :class="{on:s.flash}"><Flashlight/></GlassButton></template>
  </div>
  <div class="dock" v-if="active">
   <template v-if="live">
    <div v-for="(o,index) in controls" :key="o.value" class="tool">
     <GlassButton :aria-label="o.label" class="circle" size="lg"
       :aria-pressed="[s.muted,s.camera,routing][index]"
       :material="[s.muted,s.camera,routing][index]?'tinted':'clear'"
       :class="{blue:[s.muted,s.camera,routing][index]}" @click="control(o.value)">
      <component :is="[s.muted?MicOff:Mic,s.camera?VideoOff:Video,Volume2][index]"/>
     </GlassButton>
     <span>{{[s.muted?'已静音':'静音',s.camera?'关视频':'视频',routes.find(r=>r[0]===prefs.route)?.[1]||'音频'][index]}}</span>
    </div>
    <div class="tool">
     <GlassButton :material="prefs.captions?'tinted':'clear'" size="lg" class="circle" :class="{blue:prefs.captions}"
      :aria-label="prefs.captions?'关闭字幕':'显示字幕'" :aria-pressed="prefs.captions" @click="prefs.captions=!prefs.captions">
      <component :is="prefs.captions?Captions:CaptionsOff"/>
     </GlassButton>
     <span>字幕</span>
    </div>
   </template>
   <div class="tool">
    <GlassButton material="tinted" size="lg" :disabled="s.phase==='closing'" :aria-label="s.phase==='connecting'?'取消':'挂断'" class="hang circle" @click="send('endCall')"><PhoneOff/></GlassButton>
    <span>{{s.phase==='closing'?'结束中':s.phase==='connecting'?'取消':'挂断'}}</span>
   </div>
  </div>
  <template v-else>
   <GlassButton material="tinted" size="lg" class="start blue" icon-position="start" :disabled="s.testing||s.phase==='closing'" @click="call">
    <template #icon><Phone :size="20"/></template>{{s.configured?'开始通话':'配置 API Key'}}
   </GlassButton>
   <button class="hint" @click="panel=true"><span v-if="s.configured" class="ready"/> {{s.configured?'MOSS-Live 1.1':'首次使用需配置 MOSS 密钥'}}<ChevronRight :size="14"/></button>
  </template>
 </section>
 <Transition name="up">
 <div class="shade" role="dialog" aria-modal="true" :aria-label="info||'设置'" v-if="panel" @click.self="panel=false">
 <article>
  <div class="handle" @touchstart="y=$event.touches[0].clientY" @touchend="$event.changedTouches[0].clientY-y>42 && (panel=false)">
   <i></i><strong>{{info||'设置'}}</strong><button class="dismiss circle" type="button" @click="close" aria-label="关闭"><X :size="20"/></button>
  </div>
  <div class="scroll" v-if="!info">
   <h2><KeyRound/>API 服务</h2>
   <GlassCard class="group"><div class="rows">
    <button @click="send('openKeySettings')" :disabled="s.testing">API Key <span><i class="ready" v-if="s.configured"/>{{s.configured?'已配置':'未配置'}} <ChevronRight/></span></button>
    <button :disabled="!s.configured||s.testing" @click="send('testConnection')">测试连接 <span>{{s.testing?'测试中…':s.testResult}}<ChevronRight/></span></button>
    <div>当前模型 <span>MOSS-Live 1.1</span></div>
   </div></GlassCard>
   <small>测试不上传音视频，可能计入 MOSS 用量。</small>
   <h2><Settings2/>个性化</h2>
   <GlassCard class="group"><div class="rows">
    <div>外观<GlassTabs label="外观" v-model="prefs.theme" :options="options([['system','系统'],['light','浅色'],['dark','深色']])"/></div>
    <div>音色<GlassTabs label="音色" v-model="prefs.voice" :options="options([['mu','沐沐'],['nuan','暖暖'],['default','默认']])"/></div>
    <div>液态玻璃效果<GlassSwitch size="sm" :theme="light?'light':'dark'" label="" v-model="prefs.glass" aria-label="液态玻璃效果"/></div>
    <div>减少动态效果<GlassSwitch size="sm" :theme="light?'light':'dark'" label="" aria-label="减少动态效果" v-model="prefs.reduced"/></div>
   </div></GlassCard>
   <h2><Radio/>通话</h2>
   <GlassCard class="group"><div class="rows">
    <div>实时字幕<GlassSwitch size="sm" :theme="light?'light':'dark'" label="" aria-label="实时字幕" v-model="prefs.captions"/></div>
    <div>默认前置摄像头<GlassSwitch size="sm" :theme="light?'light':'dark'" label="" aria-label="默认前置摄像头" v-model="prefs.front"/></div>
    <div>前置预览镜像<GlassSwitch size="sm" :theme="light?'light':'dark'" label="" aria-label="前置预览镜像" v-model="prefs.mirror"/></div>
    <div>输出<GlassTabs label="音频输出" v-model="prefs.route" :options="options(routes)"/></div>
   </div></GlassCard>
   <h2><ArrowUpCircle/>应用更新</h2>
   <GlassCard class="group"><div class="rows">
    <div>当前版本<span>V{{s.version}}</span></div>
    <div>更新渠道<GlassTabs label="更新渠道" v-model="prefs.channel" :options="options([['stable','正式版'],['beta','测试版']])"/></div>
    <div>每天自动检查<GlassSwitch size="sm" :theme="light?'light':'dark'" label="" aria-label="每天自动检查" v-model="prefs.auto"/></div>
    <button @click="check()" :disabled="s.checking">{{s.checking?'检查中…':'检查更新'}}<ChevronRight/></button>
   </div></GlassCard>
   <h2><ShieldCheck/>关于</h2>
   <GlassCard class="group"><div class="rows"><button v-for="item in ['隐私说明','开源许可','GitHub 仓库']" :key="item" @click="item.startsWith('Git')?send('github'):info=item">{{item}}<ChevronRight/></button></div></GlassCard>
  </div>
  <div class="scroll copy" v-else>{{info==='开源许可'?licenses:'密钥由 Android Keystore 保护，仅用于直连 MOSS。语音和主动开启的摄像头画面发送至 MOSS，云端处理遵循其政策。关闭实时字幕只影响显示，字幕终稿仅在本次通话和结束卡中临时保留。点击复制会写入系统剪贴板，关闭结束卡或退后台清除应用内文本。费用以你的 MOSS 账单为准。清除本地密钥不会撤销服务端密钥。检查更新会连接 GitHub，可关闭每日自动检查。'}}</div>
 </article></div>
 </Transition>
 </template>
 <GlassDialog v-if="update&&!active&&!summary" v-model="dialog" :title="'发现新版本 '+update.tag" modal>
   <div class="notes">{{update.notes}}</div>
   <template #actions><button @click="dialog=false;send('skip')">跳过此版本</button><button @click="dialog=false">稍后提醒</button><button @click="dialog=false;send('download')">下载安装</button></template>
 </GlassDialog>
 <div class="progress" v-if="s.progress>=0">正在下载 {{s.progress}}%<progress :value="s.progress" max="100"/></div>
 <GlassToaster side="top" :offset="86"/>
</main>
</template>
