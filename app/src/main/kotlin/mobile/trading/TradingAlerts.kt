package mobile.trading

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationChannelGroup
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import core.*
import org.json.JSONObject
import java.security.MessageDigest

internal enum class AlertGroup(val label:String,val forecast:Boolean=false){
    LIVE_FORECAST("Прогнозы LIVE",true),DEMO_FORECAST("Прогнозы DEMO",true),
    VIRTUAL("VIRTUAL · симуляция"),DEMO("DEMO · биржевой тест"),LIVE("LIVE · реальные сделки"),SYSTEM("Система");
    val types:List<AlertType> get()=when(this){
        LIVE_FORECAST,DEMO_FORECAST->listOf(AlertType.NEW,AlertType.ENTRY,AlertType.TP1,AlertType.TP2,AlertType.TP3,AlertType.SL,AlertType.CLOSED,AlertType.CANCELLED,AlertType.ERROR)
        VIRTUAL->listOf(AlertType.ENTRY,AlertType.TP1,AlertType.TP2,AlertType.TP3,AlertType.SL,AlertType.MOVE,AlertType.CLOSED)
        DEMO,LIVE->listOf(AlertType.ENTRY,AlertType.TP1,AlertType.TP2,AlertType.TP3,AlertType.SL,AlertType.PROTECTION,AlertType.MOVE,AlertType.CLOSED,AlertType.ERROR)+(if(this==LIVE)listOf(AlertType.RESULT)else emptyList())
        SYSTEM->listOf(AlertType.ERROR)
    }
}
internal enum class AlertType(val label:String){
    NEW("Новый прогноз"),ENTRY("Вход"),TP1("TP1"),TP2("TP2"),TP3("TP3"),SL("Стоп-лосс"),
    PROTECTION("SL установлен"),MOVE("Перенос SL / безубыток"),CLOSED("Завершение"),CANCELLED("Отмена / истечение"),ERROR("Ошибки / разрыв данных"),RESULT("Финансовый результат");
    companion object{
        fun tp(i:Int)=listOf(TP1,TP2,TP3).getOrNull(i)
        fun fromEvent(key:String,kind:String):AlertType=when{
            key.endsWith(":PUBLISHED")->NEW
            key.endsWith(":ENTRY")||key.endsWith(":PAPER_ENTRY")->ENTRY
            key.endsWith(":TP1")||key.endsWith(":PAPER_TP1")->TP1
            key.endsWith(":TP2")||key.endsWith(":PAPER_TP2")->TP2
            key.endsWith(":TP3")||key.endsWith(":PAPER_TP3")->TP3
            key.endsWith(":END:STOP")||key.endsWith(":PAPER_SL")->SL
            key.endsWith(":END:UNVERIFIED")->ERROR
            key.endsWith(":END:EXPIRED")||key.endsWith(":END:CANCELLED")->CANCELLED
            key.contains(":PAPER_SL_MOVE")->MOVE
            else->CLOSED
        }
    }
}
internal object TradingAlerts{
    private fun prefs(c:Context)=c.getSharedPreferences("alert_settings_v1",Context.MODE_PRIVATE)
    private fun key(g:AlertGroup,t:AlertType)=g.name+"_"+t.name
    private fun channel(g:AlertGroup,t:AlertType)="tc_alert_"+key(g,t).lowercase(java.util.Locale.ROOT)
    // Preserve previously delivered categories by default. Additional noisy trade milestones are opt-in.
    fun enabled(c:Context,g:AlertGroup,t:AlertType)=prefs(c).getBoolean(key(g,t),g.forecast||g==AlertGroup.LIVE||g==AlertGroup.SYSTEM||(g==AlertGroup.VIRTUAL&&t in setOf(AlertType.ENTRY,AlertType.CLOSED)))
    fun set(c:Context,g:AlertGroup,t:AlertType,value:Boolean){prefs(c).edit().putBoolean(key(g,t),value).apply()}
    fun setGroup(c:Context,g:AlertGroup,value:Boolean){val e=prefs(c).edit();g.types.forEach{e.putBoolean(key(g,it),value)};e.apply()}
    fun exportSettings(c:Context)=JSONObject().also{j->AlertGroup.entries.forEach{g->g.types.forEach{t->j.put(key(g,t),enabled(c,g,t))}}}
    fun restoreSettings(c:Context,j:JSONObject){val e=prefs(c).edit();AlertGroup.entries.forEach{g->g.types.forEach{t->if(j.has(key(g,t)))e.putBoolean(key(g,t),j.getBoolean(key(g,t)))}};check(e.commit())}
    private fun manager(c:Context)=c.getSystemService(NotificationManager::class.java)
    fun createChannels(c:Context){
        val m=manager(c)
        for(g in AlertGroup.entries){
            val group="tc_group_"+g.name.lowercase(java.util.Locale.ROOT)
            m.createNotificationChannelGroup(NotificationChannelGroup(group,g.label))
            for(t in g.types){
                val high=(g==AlertGroup.LIVE&&t in setOf(AlertType.ENTRY,AlertType.SL,AlertType.ERROR))||g==AlertGroup.SYSTEM||(g.forecast&&t==AlertType.NEW)
                m.createNotificationChannel(NotificationChannel(channel(g,t),t.label,if(high)NotificationManager.IMPORTANCE_HIGH else NotificationManager.IMPORTANCE_DEFAULT).apply{this.group=group;description=g.label+" · "+t.label})
            }
        }
    }
    fun send(c:Context,g:AlertGroup,t:AlertType,asset:String,detail:String,forecast:String?,event:String,fixedId:Int?=null){
        // Notifications must never interrupt a trading transaction or worker.
        runCatching{
            if(t !in g.types||!enabled(c,g,t))return
            val m=manager(c)
            if(!m.areNotificationsEnabled()||(Build.VERSION.SDK_INT>=33&&c.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED))return
            val ch=channel(g,t)
            if(m.getNotificationChannel(ch)==null)createChannels(c)
            if(m.getNotificationChannel(ch)?.importance==NotificationManager.IMPORTANCE_NONE)return
            val id=fixedId?: (2000+(event.hashCode() and 0x3fffffff))
            val i=Intent(c,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            if(forecast!=null)i.putExtra(MarketMonitorService.FORECAST_ID,forecast)
            val click=PendingIntent.getActivity(c,id,i,PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            val body=if(g.forecast)detail+" · модель, не ордер" else detail
            val note=Notification.Builder(c,ch).setSmallIcon(R.drawable.ic_trading_core_notification).setColor(0xFF38A8FC.toInt())
                .setContentTitle(asset+" · "+g.label).setContentText(body).setStyle(Notification.BigTextStyle().bigText(body))
                .setContentIntent(click).setAutoCancel(true).setOnlyAlertOnce(true).build()
            m.notify(id,note)
        }
    }
    @Synchronized fun once(c:Context,g:AlertGroup,t:AlertType,asset:String,detail:String,forecast:String?,event:String){
        runCatching{
            val p=c.getSharedPreferences("alert_delivered_v1",Context.MODE_PRIVATE)
            val k=MessageDigest.getInstance("SHA-256").digest(event.toByteArray(Charsets.UTF_8)).joinToString(""){"%02x".format(it.toInt() and 255)}
            if(p.contains(k))return
            val now=System.currentTimeMillis()
            // Bounded dedup window; new events only. Do not re-notify when settings change.
            val ed=p.edit().putLong(k,now)
            if(p.all.size>4096)p.all.entries.sortedBy{it.value as? Long?:0L}.take(1024).forEach{ed.remove(it.key)}
            if(ed.commit())send(c,g,t,asset,detail,forecast,event)
        }
    }
    fun demoProgress(c:Context,old:JSONObject,s:JSONObject){runCatching{
        val id=s.getString("signal");val base=s.getString("base");val asset=s.getString("symbol")
        fun emit(t:AlertType,detail:String,suffix:String){once(c,AlertGroup.DEMO,t,asset,detail,id,"demo:"+base+":"+suffix)}
        if((old.optString("filled").toBigDecimalOrNull()?.signum()?:0)==0&&s.optString("filled").toBigDecimalOrNull()?.signum()==1)emit(AlertType.ENTRY,"Вход DEMO исполнен · "+s.optString("filled"),"entry")
        val rows=s.optJSONObject("targetResults")
        for(i in 0..2){
            val r=rows?.optJSONObject(i.toString())
            if(r?.optString("status")=="FILLED"&&old.optJSONObject("targetResults")?.optJSONObject(i.toString())?.optString("status")!="FILLED"){
                val plan=s.optJSONArray("plan");val price=r.optString("price").toBigDecimalOrNull()
                // A single DEMO target may be TP3. Match the actual price to the original target levels.
                val planned=plan?.optJSONObject(i)?.optString("p")?.toBigDecimalOrNull()
                val levels=s.optJSONArray("targets")
                val goal=(0 until minOf(3,levels?.length()?:0)).singleOrNull{k->price!=null&&levels?.optString(k)?.toBigDecimalOrNull()?.compareTo(price)==0}
                if(price!=null&&planned!=null&&price.compareTo(planned)==0&&goal!=null)emit(AlertType.tp(goal)!!,"TP"+(goal+1)+" DEMO исполнен · цена "+r.optString("price"),"target:"+goal)
            }
        }
        val sl=s.optString("slStatus")
        if(sl!=old.optString("slStatus")&&sl=="NEW")emit(AlertType.PROTECTION,"SL подтверждён Binance DEMO","sl")
        if(sl!=old.optString("slStatus")&&sl in setOf("TRIGGERED","FINISHED"))emit(AlertType.SL,"SL DEMO сработал · исполнение требует сверки","stop-trigger")
        if(s.optInt("trailStage")>old.optInt("trailStage"))emit(AlertType.MOVE,"SL DEMO · ступень "+s.optInt("trailStage"),"move:"+s.optInt("trailStage"))
        if(s.optString("phase")=="DONE"&&old.optString("phase")!="DONE"&&s.optString("filled").toBigDecimalOrNull()?.signum()==1)emit(AlertType.CLOSED,"Цикл DEMO завершён · финансовая сверка отдельно","done")
        val error=s.optString("lastError")
        if(error.isNotBlank()&&error!=old.optString("lastError"))emit(AlertType.ERROR,error,"error:"+error.hashCode()+":"+System.currentTimeMillis()/300_000)
    }}
    fun liveProgress(c:Context,old:LiveCycleRecord,next:LiveCycleRecord,e:LiveCycleEvidence){runCatching{
        val a=old.state;val s=next.state;val id=s.plan.signal;val asset=s.plan.symbol
        fun emit(t:AlertType,detail:String,suffix:String){once(c,AlertGroup.LIVE,t,asset,detail,id,"live:"+s.identity+":"+suffix)}
        if(a.filled.signum()==0&&s.filled.signum()>0)emit(AlertType.ENTRY,"Реальный вход подтверждён · объём "+s.filled.toPlainString(),"entry")
        if(e.ownedOnly)for((i,target) in s.allocation.withIndex()){
            val o=e.targets[s.child("t"+i)]
            if(o!=null&&o.status=="FILLED"&&o.symbol==asset&&o.side==s.opposite&&o.reduceOnly&&o.quantity.compareTo(target.qty)==0&&System.currentTimeMillis()-o.updated in 0..15*60_000L)
                emit(AlertType.tp(i)!!,"Целевой ордер LIVE "+(i+1)+" исполнен · цена "+target.price.toPlainString(),"tp:"+i)
        }
        if(a.activeStop==null&&s.activeStop!=null)emit(AlertType.PROTECTION,"SL LIVE подтверждён · "+s.activePrice?.toPlainString(),"sl")
        if(s.stage>a.stage)emit(AlertType.MOVE,"Перенос SL подтверждён · "+s.activePrice?.toPlainString(),"stage:"+s.stage)
        if(e.ownedOnly)for((stopId,stop) in e.stops)if(stop.status in setOf("TRIGGERED","FINISHED")&&stop.symbol==asset&&stop.side==s.opposite&&stop.closePosition)
            emit(AlertType.SL,"SL сработал · исполнение требует сверки","stop-trigger:"+stopId)
        if(s.phase==LiveCyclePhase.DONE&&a.phase!=LiveCyclePhase.DONE&&s.filled.signum()>0)emit(AlertType.CLOSED,"Цикл LIVE закрыт · финансовая сверка отдельно","done")
        if(s.phase in setOf(LiveCyclePhase.REVIEW,LiveCyclePhase.EXIT_PENDING)&&s.phase!=a.phase)emit(AlertType.ERROR,s.message,"phase:"+s.phase.name)
    }}
}
@Composable internal fun NotificationSettingsPanel(){
    val context=LocalContext.current
    var refresh by remember{mutableIntStateOf(0)}
    val permission=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()){refresh++}
    val manager=context.getSystemService(NotificationManager::class.java)
    LaunchedEffect(Unit){TradingAlerts.createChannels(context)}
    Text("Уведомления",style=MaterialTheme.typography.titleLarge)
    Text("Каждое событие можно включить отдельно. Прогнозы — касания уровней модели, сделки — подтверждённые исполнения или явно обозначенные состояния защиты.")
    if(!manager.areNotificationsEnabled()){
        Text("Системные уведомления отключены.",color=Amber)
        Button(onClick={if(Build.VERSION.SDK_INT>=33)permission.launch(Manifest.permission.POST_NOTIFICATIONS)else context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE,context.packageName))}){Text("Разрешить уведомления")}
    }
    OutlinedButton(onClick={context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE,context.packageName))}){Text("Звук, вибрация и приоритет Android")}
    key(refresh){for(g in AlertGroup.entries){
        CoreFrame(Modifier.fillMaxWidth()){Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(4.dp)){
            val selected=g.types.count{TradingAlerts.enabled(context,g,it)}
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                Column(Modifier.weight(1f)){Text(g.label,style=MaterialTheme.typography.titleMedium);Text("Включено "+selected+" / "+g.types.size,style=MaterialTheme.typography.labelSmall)}
                Switch(checked=selected==g.types.size,onCheckedChange={TradingAlerts.setGroup(context,g,it);refresh++})
            }
            g.types.forEach{t->
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                    Text(if(g.forecast&&t==AlertType.ENTRY)"Подтверждение входа прогноза" else if(g.forecast&&t in setOf(AlertType.TP1,AlertType.TP2,AlertType.TP3,AlertType.SL))t.label+" · касание уровня" else t.label,modifier=Modifier.weight(1f),style=MaterialTheme.typography.bodyMedium)
                    Switch(checked=TradingAlerts.enabled(context,g,t),onCheckedChange={TradingAlerts.set(context,g,t,it);refresh++})
                }
            }
        }}
    }}
    Text("Фоновое уведомление сервиса Android остаётся отдельно. При остановленном приложении или отсутствии сети мгновенная доставка не гарантируется.",style=MaterialTheme.typography.labelSmall)
}
