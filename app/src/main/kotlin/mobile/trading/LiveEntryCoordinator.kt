package mobile.trading

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import core.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal data class LiveQueueRow(val signal:String,val mode:String,val state:LiveQueueState,val time:Long,val detail:String)
internal class LiveEntryQueueDb(context:Context):SQLiteOpenHelper(context.applicationContext,"live_entry_queue.db",null,1){
    override fun onCreate(db:SQLiteDatabase){
        db.execSQL("CREATE TABLE queue (account TEXT NOT NULL,signal TEXT NOT NULL,mode TEXT NOT NULL,status TEXT NOT NULL,time INTEGER NOT NULL,detail TEXT NOT NULL,PRIMARY KEY(account,signal))")
    }
    override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int)=error("Unsupported migration")
    fun reserve(account:String,signal:String,mode:String,now:Long):Boolean{
        require(account.matches(Regex("[a-f0-9]{64}"))&&BookExecution.usesBook(signal)&&mode in setOf("MANUAL","AUTO")&&now>0)
        return writableDatabase.insertWithOnConflict("queue",null,ContentValues().apply{
            put("account",account);put("signal",signal);put("mode",mode);put("status",LiveQueueState.RESERVED.name);put("time",now);put("detail","Проверка зарезервирована")
        },SQLiteDatabase.CONFLICT_IGNORE)!=-1L
    }
    fun seen(account:String,signal:String)=readableDatabase.rawQuery("SELECT 1 FROM queue WHERE account=? AND signal=?",arrayOf(account,signal)).use{it.moveToFirst()}
    fun finish(account:String,signal:String,state:LiveQueueState,detail:String){
        require(LiveQueueTransition.allowed(LiveQueueState.RESERVED,state))
        check(writableDatabase.update("queue",ContentValues().apply{put("status",state.name);put("detail",detail.take(180))},"account=? AND signal=? AND status=?",arrayOf(account,signal,LiveQueueState.RESERVED.name))==1)
    }
    fun latest(account:String)=readableDatabase.rawQuery("SELECT signal,mode,status,time,detail FROM queue WHERE account=? ORDER BY time DESC LIMIT 20",arrayOf(account)).use{c->buildList{
        while(c.moveToNext())add(LiveQueueRow(c.getString(0),c.getString(1),LiveQueueState.valueOf(c.getString(2)),c.getLong(3),c.getString(4)))
    }}
}
internal data class LiveEntrySelection(val armedAt:Long=0,val account:String="",val manual:String?=null,val generation:Long=0,val detail:String="Автопроверка выключена")
internal data class LiveFollowHealth(val lastChecked:Long=0,val detail:String="Нет сверки",val requiresReview:Boolean=false,val external:Boolean=false)
internal object LiveEntryControl{
    private val mutable=MutableStateFlow(LiveEntrySelection())
    val state=mutable.asStateFlow()
    private val busy=MutableStateFlow(false)
    val inFlight=busy.asStateFlow()
    private val healthState=MutableStateFlow(LiveFollowHealth())
    val health=healthState.asStateFlow()
    fun setBusy(value:Boolean){busy.value=value}
    fun report(detail:String,checked:Boolean,requiresReview:Boolean=false,external:Boolean=false,reset:Boolean=false){
        healthState.value=LiveFollowHealth(if(checked)System.currentTimeMillis() else if(reset)0L else healthState.value.lastChecked,detail.take(180),requiresReview,external)
    }
    @Synchronized fun disarm(){mutable.value=LiveEntrySelection(generation=mutable.value.generation+1)}
    @Synchronized fun auto(account:String){require(account.matches(Regex("[a-f0-9]{64}")));mutable.value=LiveEntrySelection(System.currentTimeMillis(),account,generation=mutable.value.generation+1,detail="Ожидание нового прогноза")}
    @Synchronized fun manual(account:String,signal:String){require(account.matches(Regex("[a-f0-9]{64}")));mutable.value=LiveEntrySelection(account=account,manual=signal,generation=mutable.value.generation+1,detail="Ручная проверка поставлена в очередь")}
    @Synchronized fun note(generation:Long,detail:String){if(mutable.value.generation==generation)mutable.value=mutable.value.copy(detail=detail)}
    @Synchronized fun consume(generation:Long){if(mutable.value.generation==generation)mutable.value=mutable.value.copy(manual=null)}
}
internal class LiveEntryCoordinator(private val runtime:TradingRuntime){
    private val context=runtime.context
    private val vault=DemoVault(context,AccountEnvironment.LIVE)
    private val executor=LiveExchangeExecutor(runtime)
    suspend fun run(){
        try{
            while(currentCoroutineContext().isActive){
                val selection=LiveEntryControl.state.value
                try{
                    // Existing cycles are always serviced, regardless of entry mode or arming.
                    val active=executor.follow()
                    // The executor reports whether protection, not just the REST call, was verified.
                    val external=if(active)false else reviewExternalPosition()
                    if(!active&&!external&&runtime.wantsMonitoring()&&(selection.armedAt>0||selection.manual!=null)){
                        LiveEntryControl.setBusy(true)
                        try{tick(selection)}finally{LiveEntryControl.setBusy(false)}
                    }
                }catch(e:CancellationException){throw e}catch(e:Exception){
                    val detail=e.message?.take(180)?:"LIVE: требуется сверка"
                    LiveEntryControl.report(detail,false,requiresReview=true)
                    LiveEntryControl.note(selection.generation,detail)
                }
                delay(1500)
            }
        }finally{LiveEntryControl.setBusy(false);LiveEntryControl.disarm();LiveEntryControl.report("Исполнитель остановлен",false)}
    }
    private fun reviewExternalPosition():Boolean{
        val observed=runtime.liveObserver.state.value
        val snapshot=observed.snapshot
        val fresh=vault.exists()&&observed.account.isNotBlank()&&observed.error==null&&snapshot!=null&&System.currentTimeMillis()-snapshot.received in 0..30_000L
        val previous=LiveEntryControl.health.value
        if(fresh&&snapshot!!.positions.isNotEmpty()){
            val selection=LiveEntryControl.state.value
            if(selection.armedAt>0||selection.manual!=null)LiveEntryControl.disarm()
            LiveEntryControl.report("Позиция без сохранённого управляемого цикла: "+snapshot.positions.joinToString{it.symbol}+". Перехват не выполнен.",false,requiresReview=true,external=true,reset=true)
            return true
        }
        if(!fresh&&vault.exists()&&previous.external){
            LiveEntryControl.report("Последняя сторонняя позиция: нет свежего снимка счёта",false,requiresReview=true,external=true,reset=true)
            return true
        }
        LiveEntryControl.report("Нет активного сохранённого цикла",false,reset=true)
        return false
    }
    private suspend fun tick(selection:LiveEntrySelection){
        if(!runtime.status.value.running||!runtime.wantsMonitoring()||FullBackup.blocked(context)||!vault.exists()){LiveEntryControl.disarm();return}
        val mode=LivePreparationStore(context).mode()
        if((selection.manual!=null&&mode!="MANUAL")||(selection.armedAt>0&&mode!="AUTO")){LiveEntryControl.disarm();return}
        val account=withContext(Dispatchers.IO){val (api,key)=vault.read();try{demoFingerprint(api)}finally{key.fill(0)}}
        if(selection.account!=account){LiveEntryControl.disarm();return}
        val now=System.currentTimeMillis()
        val selected=withContext(Dispatchers.IO){
            LiveEntryQueueDb(context).use{db->
                val rows=runtime.tracker.list(limit=100).filter{LiveEntryQueuePolicy.eligible(it,now,selection.armedAt.takeIf{v->v>0})&&it.candidate.key.asset in runtime.portfolio.favorites.value}
                if(selection.manual!=null)rows.singleOrNull{it.candidate.id==selection.manual&&!db.seen(account,it.candidate.id)}
                else rows.filter{runtime.ledger.liveAutoQualityAllows(it.candidate.id)}.filterNot{db.seen(account,it.candidate.id)}.maxByOrNull{it.enteredAt?:0}
            }
        }
        if(selected==null){if(selection.manual!=null){LiveEntryControl.consume(selection.generation);LiveEntryControl.note(selection.generation,"Прогноз устарел или уже проверен")};return}
        val signal=selected.candidate.id
        if(LiveEntryControl.state.value.generation!=selection.generation)return
        val reserved=withContext(Dispatchers.IO){LiveEntryQueueDb(context).use{it.reserve(account,signal,mode,now)}}
        if(!reserved)return
        LiveEntryControl.consume(selection.generation)
        LiveEntryControl.note(selection.generation,"Проверка "+selected.candidate.key.asset)
        try{
            check(LiveEntryControl.state.value.generation==selection.generation&&runtime.wantsMonitoring()&&LivePreparationStore(context).mode()==mode){"Режим изменён до проверки"}
            val result=LivePreflight(runtime).check(signal){
                check(LiveEntryControl.state.value.generation==selection.generation&&runtime.wantsMonitoring()&&runtime.status.value.running&&LivePreparationStore(context).mode()==mode&&!FullBackup.blocked(context)){"Разрешение входа отозвано"}
                val current=runtime.ledger.trackingTransaction{tracked(signal)}
                check(current!=null&&LiveEntryQueuePolicy.eligible(current,System.currentTimeMillis(),selection.armedAt.takeIf{it>0})){"Прогноз устарел"}
                check(mode!="AUTO"||runtime.ledger.liveAutoQualityAllows(signal)){"LIVE: порог качества не пройден или изменён"}
            }
            check(result.intentId==LiveIntentIdentity.forSignal(account,signal)){"Ключ LIVE изменён"}
            withContext(Dispatchers.IO){
                check(LiveCycleDb(context).use{it.prepare(LiveCycleRecord(account,mode,0,LiveCycleState(result.plan,result.intentId,result.rules)),result.checked)}){"Цикл уже существует"}
                LiveEntryQueueDb(context).use{it.finish(account,signal,LiveQueueState.TEST_ACCEPTED,"Проверка пройдена; отдельная сверка реального цикла")}
            }
            executor.enter(account,signal,result,selection,mode)
            LiveEntryControl.note(selection.generation,"LIVE: состояние заявки в торговом цикле")
        }catch(e:CancellationException){throw e}catch(e:Exception){
            withContext(Dispatchers.IO){runCatching{LiveEntryQueueDb(context).use{it.finish(account,signal,LiveQueueState.TEST_UNCONFIRMED,"Проверка не подтверждена")}}}
            LiveEntryControl.note(selection.generation,e.message?.take(180)?:"Проверка не подтверждена")
        }
    }
}
private suspend fun selectedAccount(context:Context):String=withContext(Dispatchers.IO){
    val (api,key)=DemoVault(context,AccountEnvironment.LIVE).read()
    try{demoFingerprint(api)}finally{key.fill(0)}
}
@Composable internal fun LiveEntryControlPanel(context:Context){
    val runtime=remember{TradingRuntime.get(context)}
    val control by LiveEntryControl.state.collectAsState()
    val monitor by runtime.status.collectAsState()
    val health by LiveEntryControl.health.collectAsState()
    val scope=rememberCoroutineScope()
    var confirm by remember{mutableStateOf(false)}
    var error by remember{mutableStateOf<String?>(null)}
    var rows by remember{mutableStateOf<List<LiveQueueRow>>(emptyList())}
    val auto=LivePreparationStore(context).mode()=="AUTO"
    LaunchedEffect(context){
        while(true){
            rows=try{val account=selectedAccount(context);withContext(Dispatchers.IO){LiveEntryQueueDb(context).use{it.latest(account)}}}catch(e:CancellationException){throw e}catch(_:Exception){emptyList()}
            delay(3000)
        }
    }
    Text("LIVE · реальное исполнение",style=MaterialTheme.typography.titleSmall)
    Text(control.detail,style=MaterialTheme.typography.bodySmall)
    Text("Сопровождение: "+health.detail,style=MaterialTheme.typography.bodySmall,color=if(health.requiresReview)Amber else MaterialTheme.colorScheme.onSurfaceVariant)
    if(health.lastChecked>0)Text("Последняя подтверждённая сверка: "+java.util.Date(health.lastChecked),style=MaterialTheme.typography.labelSmall)
    if(auto)Row(Modifier.fillMaxWidth(),verticalAlignment=androidx.compose.ui.Alignment.CenterVertically){Column(Modifier.weight(1f)){Text("Разрешение реальных автовходов",style=MaterialTheme.typography.titleSmall);Text(if(control.armedAt>0)"Новые входы разрешены" else "Новые входы заблокированы",style=MaterialTheme.typography.labelSmall,color=if(control.armedAt>0)Positive else Amber)};Switch(checked=control.armedAt>0,onCheckedChange={v->if(!v)LiveEntryControl.disarm() else confirm=true},enabled=monitor.running&&runtime.wantsMonitoring()&&DemoVault(context,AccountEnvironment.LIVE).exists())}
    if(confirm)AlertDialog(onDismissRequest={confirm=false},title={Text("Включить реальные сделки LIVE?")},text={Text("Приложение будет открывать реальные позиции Binance по новым рабочим прогнозам с текущим профилем риска. Плечо актива может быть изменено на выбранное в приложении до входа. Одна управляемая позиция за раз. Остановка новых входов не прекращает сопровождение.")},confirmButton={TextButton(onClick={confirm=false;scope.launch{try{val a=selectedAccount(context);check(runtime.status.value.running&&runtime.wantsMonitoring()&&LivePreparationStore(context).mode()=="AUTO");LiveEntryControl.auto(a);error=null}catch(e:CancellationException){throw e}catch(e:Exception){error=e.message}}}){Text("Включить LIVE")}},dismissButton={TextButton(onClick={confirm=false}){Text("Отмена")}})
    error?.let{Text(it,color=Amber)}
    if(rows.isNotEmpty())CoreDetails("Последние запросы LIVE",rows.take(5).joinToString("\n"){r->r.mode+" · "+r.state.name+" · "+r.detail})
}
@Composable internal fun LiveManualEntryPanel(f:TrackedForecast){
    val context=LocalContext.current.applicationContext
    val runtime=remember{TradingRuntime.get(context)}
    val monitor by runtime.status.collectAsState()
    val scope=rememberCoroutineScope()
    var error by remember{mutableStateOf<String?>(null)}
    var confirm by remember{mutableStateOf(false)}
    if(LivePreparationStore(context).mode()!="MANUAL")return
    OutlinedButton(onClick={confirm=true},enabled=monitor.running&&runtime.wantsMonitoring()){Text("Ручной вход LIVE")}
    if(confirm)AlertDialog(onDismissRequest={confirm=false},title={Text("Открыть реальную позицию "+f.candidate.key.asset+"?")},text={Text("После актуальной проверки параметров приложение может отправить реальный IOC-ордер Binance согласно профилю риска LIVE. При необходимости перед входом изменяется плечо актива. Сопровождение выполняется автоматически.")},confirmButton={TextButton(onClick={confirm=false;scope.launch{try{val a=selectedAccount(context);check(runtime.status.value.running&&runtime.wantsMonitoring()&&LivePreparationStore(context).mode()=="MANUAL");LiveEntryControl.manual(a,f.candidate.id);error=null}catch(e:CancellationException){throw e}catch(e:Exception){error=e.message}}}){Text("Разрешить реальный вход")}},dismissButton={TextButton(onClick={confirm=false}){Text("Отмена")}})
    error?.let{Text(it,color=Amber)}
}
