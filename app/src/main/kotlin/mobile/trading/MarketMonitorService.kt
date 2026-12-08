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

internal data class MonitorEvent(val seq:Long,val forecastId:String,val asset:String,val kind:String,val time:Long,val message:String,val eventKey:String="")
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
    fun setWanted(value:Boolean){check(prefs.edit().putBoolean("enabled",value).commit())}
    // Failure to read a trading journal is never evidence that execution is idle.
    fun liveActive()=runCatching{LiveCycleDb(context).use{it.hasActive()}}.getOrDefault(true)
    fun demoActive()=runCatching{DemoAutoStore(context).active()||DemoIntentJournal(context).read()?.let{!core.DemoOrderProtocol.terminal(it.status)}==true}.getOrDefault(true)
    fun needsMonitoring()=wantsMonitoring()||liveActive()||demoActive()
    fun canDrain()=!wantsMonitoring()&&!liveActive()&&!demoActive()&&!LiveEntryControl.inFlight.value
    fun requestStop(){
        LiveEntryControl.disarm()
        setWanted(false)
        // Stop new DEMO entries as well; existing DEMO cycles continue their own reconciliation.
        val disabled=runCatching{DemoAutoStore(context).let{it.enable(false);it.enableHandoff(false)}}.isSuccess
        val detail=if(disabled)"Новые входы LIVE и DEMO выключены · ожидание завершения управляемых циклов" else "Наблюдение выключено · не удалось сохранить отключение автовхода DEMO"
        setStatus(status.value.copy(detail=detail))
        if(!disabled)rememberStop(detail)
    }
    fun setStatus(status:MonitorStatus){mutable.value=status}
    fun lastStopReason()=prefs.getString("last_stop_reason",null)
    fun lastStopTime()=prefs.getLong("last_stop_time",0)
    fun rememberStop(detail:String){prefs.edit().putString("last_stop_reason",detail.take(300)).putLong("last_stop_time",System.currentTimeMillis()).commit()}
    fun recordStop(detail:String){rememberStop(detail);setStatus(MonitorStatus(detail=detail))}
    fun startIfIdle(activity:Activity,enableMonitoring:Boolean=true){
        if(status.value.running||status.value.busy)return
        if(FullBackup.blocked(context)){setWanted(false);setStatus(MonitorStatus(detail="Сначала завершите откат в настройках"));return}
        if(enableMonitoring)setWanted(true)
        if(!needsMonitoring())return
        setStatus(MonitorStatus(busy=true,detail="Запуск наблюдения"))
        try { activity.startForegroundService(Intent(activity,MarketMonitorService::class.java)) }
        catch(e:Exception){recordStop("Не удалось запустить наблюдение: "+(e.message?:e.javaClass.simpleName))}
    }
    fun stop(){
        // The service owns shutdown. Do not stop it between a durable entry reservation and dispatch.
        requestStop()
        if(!status.value.running&&!status.value.busy&&canDrain())recordStop("Наблюдение остановлено пользователем")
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
        if(intent?.action==STOP){
            runtime.requestStop()
            if(worker?.isActive==true)return START_STICKY
        }
        if(!runtime.needsMonitoring() || FullBackup.blocked(runtime.context)){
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
                    runtime.setStatus(MonitorStatus(running=true,detail=if(runtime.wantsMonitoring())"Наблюдение работает · VIRTUAL / DEMO / LIVE" else "Восстановление управляемых циклов · новые входы LIVE выключены"))
                    try{
                        // A new process/service cannot prove events during downtime.
                        runtime.tracker.gap(System.currentTimeMillis())
                        runtime.demoTracker.gap(System.currentTimeMillis())
                        coroutineScope{
                            launch{supervise("Рынок LIVE"){runtime.portfolio.run()}}
                            launch{supervise("Рынок DEMO"){runtime.demoPortfolio.run()}}
                            launch{supervise("Уведомления"){dispatchEvents()}}
                            launch{supervise("Исполнитель DEMO"){DemoAutoEngine(runtime).run()}}
                            launch{supervise("Счёт DEMO"){runtime.demoObserver.run()}}
                            launch{supervise("Счёт LIVE"){runtime.liveObserver.run()}}
                            launch{supervise("История DEMO"){syncDemoHistory()}}
                            launch{supervise("История LIVE"){syncLiveHistory()}}
                            launch{supervise("Ордера LIVE"){LiveOrderObserver(runtime).run()}}
                            launch{supervise("Исполнитель LIVE"){LiveEntryCoordinator(runtime).run()}}
                            launch{supervise("Расчёты DEMO"){DemoSettlementWorker(runtime.context).run()}}
                            launch{supervise("Расчёты LIVE"){LiveSettlementWorker(runtime.context).run()}}
                            launch{supervise("Funding VIRTUAL"){VirtualFundingWorker(runtime.ledger).run()}}
                            launch{supervise("Адаптация VIRTUAL"){trainPreEntry()}}
                            launch{supervise("Автоснятие VIRTUAL"){
                                val manager=core.PaperManager(runtime.ledger)
                                while(currentCoroutineContext().isActive){
                                    manager.tryAutoWithdrawal()
                                    delay(5_000L)
                                }
                            }}
                            launch{drainAndNotify()}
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
                runtime.recordStop(if(runtime.canDrain()&&!FullBackup.blocked(runtime.context))"Наблюдение остановлено пользователем" else reason)
            }}
        }
        return START_STICKY
    }
    private suspend fun trainPreEntry(){
        var lastSequence=-1L
        var lastElapsed=0L
        while(currentCoroutineContext().isActive){
            val elapsed=android.os.SystemClock.elapsedRealtime()
            val seq=runtime.ledger.verifiedWorkingSequence()
            // Refit after new verified outcomes; occasional refresh also covers new cohorts.
            if(runtime.wantsMonitoring()&&(seq!=lastSequence||elapsed-lastElapsed>=600_000L)){
                runtime.ledger.refreshPreEntryFits(System.currentTimeMillis())
                lastSequence=seq
                lastElapsed=elapsed
            }
            delay(60_000L)
        }
    }
    private suspend fun supervise(name:String,block:suspend ()->Unit){
        var retry=1000L
        while(currentCoroutineContext().isActive){
            val started=android.os.SystemClock.elapsedRealtime()
            try{block();error("Рабочий цикл завершился")}
            catch(e:CancellationException){throw e}
            catch(e:Exception){
                if(name=="Исполнитель LIVE")LiveEntryControl.disarm()
                runtime.rememberStop(name+": "+(e.message?:e.javaClass.simpleName))
                TradingAlerts.send(this,AlertGroup.SYSTEM,AlertType.ERROR,name,"Рабочий модуль перезапускается: "+e.javaClass.simpleName,null,"worker:"+name+":"+System.currentTimeMillis()/300_000)
                if(android.os.SystemClock.elapsedRealtime()-started>60_000)retry=1000
                delay(retry);retry=(retry*2).coerceAtMost(30_000)
            }
        }
    }
    private suspend fun drainAndNotify(){
        var warned=false
        while(currentCoroutineContext().isActive){
            if(runtime.canDrain()){
                reason="Наблюдение остановлено после завершения управляемых циклов"
                stopSelf();return
            }
            val active=runtime.liveActive()
            val health=LiveEntryControl.health.value
            val stale=active&&(health.lastChecked==0L||System.currentTimeMillis()-health.lastChecked !in 0..30_000L)
            val requiresReview=health.external||(active&&(health.requiresReview||stale))
            if(requiresReview&&!warned){
                publishLiveAlert("LIVE: сопровождение требует проверки",health.detail.take(180)+". Проверьте позицию и защиту на бирже.")
                warned=true
            }else if(!requiresReview&&warned){notifications.cancel(LIVE_ALERT_ID);warned=false}
            try{notifications.notify(FOREGROUND_ID,foregroundNotification())}catch(_:Exception){}
            delay(5000)
        }
    }
    private fun publishLiveAlert(title:String,detail:String){
        TradingAlerts.send(this,if(title.startsWith("LIVE:"))AlertGroup.LIVE else AlertGroup.SYSTEM,AlertType.ERROR,title,detail,null,"system:"+title+":"+System.currentTimeMillis(),fixedId=LIVE_ALERT_ID)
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
                val group=if(e.kind=="TRADE")AlertGroup.VIRTUAL else if(ledger===runtime.demoLedger)AlertGroup.DEMO_FORECAST else AlertGroup.LIVE_FORECAST
                val type=AlertType.fromEvent(e.eventKey,e.kind)
                if(System.currentTimeMillis()-e.time in 0..15*60_000L)
                    TradingAlerts.send(this,group,type,e.asset,e.message,e.forecastId,"ledger:"+group.name+":"+e.eventKey)
                ledger.markEventHandled(e.seq)
            }
            delay(1000)
        }
    }
    private fun createChannels(){
        notifications.createNotificationChannel(NotificationChannel(MONITOR_CHANNEL,"Фоновое наблюдение",NotificationManager.IMPORTANCE_LOW))
        notifications.createNotificationChannel(NotificationChannel(SIGNAL_CHANNEL,"Прогнозы и цели",NotificationManager.IMPORTANCE_DEFAULT))
        notifications.createNotificationChannel(NotificationChannel(TRADE_CHANNEL,"Виртуальные сделки",NotificationManager.IMPORTANCE_DEFAULT))
        TradingAlerts.createChannels(this)
    }
    private fun foregroundNotification():Notification{
        val open=PendingIntent.getActivity(this,1,Intent(this,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val stop=PendingIntent.getService(this,2,Intent(this,MarketMonitorService::class.java).setAction(STOP),PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val detail=if(runtime.liveActive())"LIVE · сопровождение · "+LiveEntryControl.health.value.detail else if(runtime.wantsMonitoring())"Наблюдение за избранными активами" else "Завершение рабочих циклов"
        return Notification.Builder(this,MONITOR_CHANNEL).setSmallIcon(R.drawable.ic_trading_core_notification).setColor(0xFF38A8FC.toInt()).setContentTitle("Trading Core").setContentText(detail.take(160)).setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true).addAction(Notification.Action.Builder(android.graphics.drawable.Icon.createWithResource(this,android.R.drawable.ic_media_pause),"Остановить",stop).build()).build()
    }
    override fun onTimeout(startId:Int,fgsType:Int){
        reason="Достигнут системный лимит фоновой работы Android. При открытии приложения наблюдение возобновится, если оно включено."
        // Persist before Android terminates the service; do not erase the user preference.
        LiveEntryControl.disarm()
        runtime.rememberStop(reason)
        // Do not attempt to evade the OS timeout. Alert separately from the foreground notification.
        publishLiveAlert("Trading Core · системная остановка","Откройте приложение для возобновления. При активной сделке проверьте биржевой SL.")
        stopSelf()
    }
    override fun onDestroy(){
        worker?.cancel()
        scope.cancel()
        if(worker==null)runtime.recordStop(if(runtime.canDrain()&&!FullBackup.blocked(runtime.context))"Наблюдение остановлено пользователем" else reason)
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
        private const val LIVE_CHANNEL="live_supervision_alerts"
        private const val LIVE_ALERT_ID=101
    }
}
