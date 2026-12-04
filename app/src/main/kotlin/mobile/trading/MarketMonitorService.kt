package mobile.trading

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import core.ForecastTracker
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal data class MonitorEvent(val seq:Long,val forecastId:String,val asset:String,val kind:String,val time:Long,val message:String)
internal data class MonitorStatus(val running:Boolean=false,val busy:Boolean=false,val detail:String="Наблюдение остановлено")
internal class TradingRuntime private constructor(val context:Context) {
    val ledger=SqlLedger(context)
    val tracker=ForecastTracker(ledger)
    val portfolio=MarketPortfolio(context,tracker)
    val demoLedger=SqlLedger(context,"demo_forecast.db")
    val demoTracker=ForecastTracker(demoLedger,simulatePaper=false,applyFilter=false)
    val demoPortfolio=MarketPortfolio(context,demoTracker,core.AccountEnvironment.DEMO,portfolio.favorites.value)
    val demoObserver=DemoAccountObserver(context)
    val liveObserver=DemoAccountObserver(context,core.AccountEnvironment.LIVE)
    private val prefs=context.getSharedPreferences("monitor",Context.MODE_PRIVATE)
    private val mutable=MutableStateFlow(MonitorStatus(detail=prefs.getString("last_stop_reason","Наблюдение остановлено")?: "Наблюдение остановлено"))
    val status=mutable.asStateFlow()
    val monitorLock=Mutex()
    fun wantsMonitoring()=prefs.getBoolean("enabled",true)
    fun setWanted(value:Boolean){prefs.edit().putBoolean("enabled",value).apply()}
    fun setStatus(status:MonitorStatus){mutable.value=status}
    fun lastStopReason()=prefs.getString("last_stop_reason",null)
    fun lastStopTime()=prefs.getLong("last_stop_time",0)
    fun rememberStop(detail:String){prefs.edit().putString("last_stop_reason",detail.take(300)).putLong("last_stop_time",System.currentTimeMillis()).commit()}
    fun recordStop(detail:String){rememberStop(detail);setStatus(MonitorStatus(detail=detail))}
    fun startIfIdle(activity:Activity){
        if(status.value.running||status.value.busy)return
        if(FullBackup.blocked(context)){setWanted(false);setStatus(MonitorStatus(detail="Сначала завершите откат в настройках"));return}
        setWanted(true)
        setStatus(MonitorStatus(busy=true,detail="Запуск наблюдения"))
        try { activity.startForegroundService(Intent(activity,MarketMonitorService::class.java)) }
        catch(e:Exception){recordStop("Не удалось запустить наблюдение: "+(e.message?:e.javaClass.simpleName))}
    }
    fun stop(){
        LiveEntryControl.disarm()
        if(runCatching{LiveCycleDb(context).use{it.hasActive()}}.getOrDefault(true)){
            setStatus(status.value.copy(detail="Новые входы выключены; завершите управляемый цикл LIVE"))
            return
        }
        setWanted(false)
        if(!context.stopService(Intent(context,MarketMonitorService::class.java)))recordStop("Наблюдение остановлено пользователем")
    }
    companion object{
        @Volatile private var instance:TradingRuntime?=null
        fun get(context:Context):TradingRuntime = instance?:synchronized(this){instance?:TradingRuntime(context.applicationContext).also{instance=it}}
    }
}
class MarketMonitorService:Service(){
    private lateinit var runtime:TradingRuntime
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.IO)
    private var worker:Job?=null
    @Volatile private var reason="Наблюдение остановлено системой или завершён сервис"
    private val notifications get()=getSystemService(NotificationManager::class.java)
    override fun onCreate(){super.onCreate(); runtime=TradingRuntime.get(applicationContext);createChannels()}
    override fun onBind(intent:Intent?):IBinder?=null
    override fun onStartCommand(intent:Intent?,flags:Int,startId:Int):Int{
        if(intent?.action==STOP&&runCatching{LiveCycleDb(runtime.context).use{it.hasActive()}}.getOrDefault(true)){
            LiveEntryControl.disarm()
            runtime.setStatus(runtime.status.value.copy(detail="Новые входы выключены; LIVE сопровождается"))
            return START_STICKY
        }
        if(intent?.action==STOP || !runtime.wantsMonitoring() || FullBackup.blocked(runtime.context)){
            runtime.setWanted(false)
            reason=if(FullBackup.blocked(runtime.context))"Сначала завершите откат в настройках" else "Наблюдение остановлено пользователем"
            stopSelf();return START_NOT_STICKY
        }
        try{
            val n=foregroundNotification()
            if(Build.VERSION.SDK_INT>=29)startForeground(FOREGROUND_ID,n,ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) else startForeground(FOREGROUND_ID,n)
        }catch(e:Exception){reason="Ошибка foreground service: "+(e.message?:e.javaClass.simpleName);runtime.recordStop(reason);stopSelf();return START_NOT_STICKY}
        if(worker?.isActive!=true){
            worker=scope.launch{
                runtime.monitorLock.withLock{
                    runtime.setStatus(MonitorStatus(running=true,detail="Наблюдение работает · Virtual"))
                    try{
                        // A new process/service cannot prove events during downtime.
                        runtime.tracker.gap(System.currentTimeMillis())
                        runtime.demoTracker.gap(System.currentTimeMillis())
                        coroutineScope{
                            launch{runtime.portfolio.run()}
                            launch{runtime.demoPortfolio.run()}
                            launch{dispatchEvents()}
                            launch{DemoAutoEngine(runtime).run()}
                            launch{runtime.demoObserver.run()}
                            launch{runtime.liveObserver.run()}
                            launch{syncDemoHistory()}
                            launch{syncLiveHistory()}
                            launch{LiveOrderObserver(runtime).run()}
                            launch{LiveEntryCoordinator(runtime).run()}
                            launch{DemoSettlementWorker(runtime.context).run()}
                            launch{LiveSettlementWorker(runtime.context).run()}
                            launch{VirtualFundingWorker(runtime.ledger).run()}
                        }
                    }catch(e:CancellationException){throw e}
                    catch(e:Exception){reason="Наблюдение остановлено: "+(e.message?:e.javaClass.simpleName);stopSelf()}
                    finally{
                        // Each ledger is reconciled even if the other one fails.
                        try{runtime.tracker.gap(System.currentTimeMillis())}catch(e:Exception){reason+=" · LIVE: "+e.javaClass.simpleName}
                        try{runtime.demoTracker.gap(System.currentTimeMillis())}catch(e:Exception){reason+=" · DEMO: "+e.javaClass.simpleName}
                    }
                }
            }.also{job->job.invokeOnCompletion{
                // Also runs if the service was cancelled before the worker acquired monitorLock.
                runtime.recordStop(if(!runtime.wantsMonitoring()&&!FullBackup.blocked(runtime.context))"Наблюдение остановлено пользователем" else reason)
            }}
        }
        return START_STICKY
    }
    private suspend fun syncDemoHistory(){
        val vault=DemoVault(runtime.context)
        val store=DemoAutoStore(runtime.context)
        while(currentCoroutineContext().isActive){
            if(vault.exists()){
                val symbols=(runtime.demoPortfolio.favorites.value+store.states().map{it.optString("symbol")}+runtime.demoObserver.state.value.snapshot?.positions.orEmpty().map{it.symbol}+listOfNotNull(DemoIntentJournal(runtime.context).read()?.symbol)).filter{it.matches(Regex("[A-Z0-9]{1,20}USDT"))}.distinct().take(10)
                val client=DemoHistoryClient(runtime.context)
                try{client.load(symbols)}catch(e:CancellationException){throw e}catch(_:Exception){}finally{client.close()}
            }
            delay(60_000)
        }
    }
    private suspend fun syncLiveHistory(){
        val vault=DemoVault(runtime.context,core.AccountEnvironment.LIVE)
        while(currentCoroutineContext().isActive){
            if(vault.exists()){
                val observed=runtime.liveObserver.state.value
                val symbols=(observed.snapshot?.positions.orEmpty().map{it.symbol}+runtime.portfolio.favorites.value)
                    .filter{it.matches(Regex("[A-Z0-9]{1,20}USDT"))}.distinct().take(10)
                val client=DemoHistoryClient(runtime.context,core.AccountEnvironment.LIVE)
                try{client.load(symbols)}catch(e:CancellationException){throw e}catch(_:Exception){}finally{client.close()}
            }
            delay(120_000)
        }
    }
    private suspend fun dispatchEvents(){
        while(currentCoroutineContext().isActive){
            for(ledger in listOf(runtime.ledger,runtime.demoLedger))for(e in ledger.pendingEvents()){
                val channel=if(e.kind=="TRADE") TRADE_CHANNEL else SIGNAL_CHANNEL
                val allowed=notifications.areNotificationsEnabled() && (Build.VERSION.SDK_INT<33 || checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)==PackageManager.PERMISSION_GRANTED) && notifications.getNotificationChannel(channel)?.importance!=NotificationManager.IMPORTANCE_NONE
                // Keep journal entries even if alerts disabled. Do not flood on next permission grant.
                if(allowed && System.currentTimeMillis()-e.time<=15*60_000L){
                    val i=Intent(this,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP).putExtra(FORECAST_ID,e.forecastId)
                    val id=(e.seq%900_000_000L).toInt()+if(ledger===runtime.demoLedger)1_000_001_000 else 1000
                    val click=PendingIntent.getActivity(this,id,i,PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
                    val note=Notification.Builder(this,channel).setSmallIcon(android.R.drawable.ic_dialog_info).setContentTitle(e.asset+" · "+if(e.kind=="TRADE")"Virtual" else if(ledger===runtime.demoLedger)"Прогноз DEMO" else "Прогноз LIVE").setContentText(e.message).setStyle(Notification.BigTextStyle().bigText(e.message)).setContentIntent(click).setAutoCancel(true).build()
                    try{notifications.notify(id,note)}catch(_:SecurityException){}
                }
                ledger.markEventHandled(e.seq)
            }
            delay(1000)
        }
    }
    private fun createChannels(){
        notifications.createNotificationChannel(NotificationChannel(MONITOR_CHANNEL,"Фоновое наблюдение",NotificationManager.IMPORTANCE_LOW))
        notifications.createNotificationChannel(NotificationChannel(SIGNAL_CHANNEL,"Прогнозы и цели",NotificationManager.IMPORTANCE_DEFAULT))
        notifications.createNotificationChannel(NotificationChannel(TRADE_CHANNEL,"Виртуальные сделки",NotificationManager.IMPORTANCE_DEFAULT))
    }
    private fun foregroundNotification():Notification{
        val open=PendingIntent.getActivity(this,1,Intent(this,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val stop=PendingIntent.getService(this,2,Intent(this,MarketMonitorService::class.java).setAction(STOP),PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this,MONITOR_CHANNEL).setSmallIcon(android.R.drawable.ic_popup_sync).setContentTitle("Trading Core · Virtual").setContentText("Наблюдение за избранными активами").setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true).addAction(Notification.Action.Builder(android.graphics.drawable.Icon.createWithResource(this,android.R.drawable.ic_media_pause),"Остановить",stop).build()).build()
    }
    override fun onTimeout(startId:Int,fgsType:Int){
        reason="Достигнут системный лимит фоновой работы Android. При открытии приложения наблюдение возобновится, если оно включено."
        // Persist before Android terminates the service; do not erase the user preference.
        runtime.rememberStop(reason)
        stopSelf()
    }
    override fun onDestroy(){
        worker?.cancel()
        scope.cancel()
        if(worker==null)runtime.recordStop(if(!runtime.wantsMonitoring()&&!FullBackup.blocked(runtime.context))"Наблюдение остановлено пользователем" else reason)
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }
    companion object{
        const val FORECAST_ID="forecast_id"
        private const val STOP="mobile.trading.STOP_MONITOR"
        private const val FOREGROUND_ID=100
        private const val MONITOR_CHANNEL="market_monitor"
        private const val SIGNAL_CHANNEL="forecast_alerts"
        private const val TRADE_CHANNEL="paper_alerts"
    }
}
