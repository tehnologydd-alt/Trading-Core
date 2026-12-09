package mobile.trading

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import core.*
import kotlinx.coroutines.*
import java.math.BigDecimal

@Composable internal fun LivePreparationPanel(snapshot:DemoSnapshot?=null,stale:Boolean=false,account:String="",page:String="control",onSettings:()->Unit={}){
    val context=LocalContext.current.applicationContext
    val store=remember{LivePreparationStore(context)}
    var mode by remember{mutableStateOf(store.mode())}
    var error by remember{mutableStateOf<String?>(null)}
    val (visual,visualError)=rememberLiveVisualCycle(context,account)
    when(page){
        "control"->{
            TradingCard("Управление торговлей","target"){
                Text("Режим новых входов",style=MaterialTheme.typography.labelMedium)
                CoreSegments(listOf("MANUAL","AUTO"),mode,listOf("Ручной","Автоматический")){v->try{store.saveMode(v);mode=v;error=null}catch(e:Exception){error=e.message}}
                key(mode){LiveEntryControlPanel(context)}
                Text("Сопровождение автоматически. Остановка новых входов не прекращает сопровождение.",style=MaterialTheme.typography.labelSmall)
                if(mode=="MANUAL")Text("Ручной вход — из карточки рабочего прогноза.",style=MaterialTheme.typography.labelSmall)
                error?.let{Text(it,color=Amber)}
            }
        }
        "settings"->{DemoRiskPanel(store.risk,"LIVE",snapshot,stale);QualityEntryPanel(TradingRuntime.get(context).ledger,"LIVE")}
        "positions"->{val count=rememberTradingProfile("LIVE",TradingRuntime.get(context).ledger){store.risk.read()}.first?.targetCount
            if(count!=null)LiveVisualCyclePanel(visual,visualError,count)
        }
        else->{
            TradingCard("Диагностика LIVE","timeline"){
                Text("Тест API не создаёт ордер и не меняет плечо.",style=MaterialTheme.typography.labelSmall)
                if(DemoVault(context,AccountEnvironment.LIVE).exists())LiveApiDiagnostic("BTCUSDT","BUY")
            }
            LiveCycleStatusPanel(context)
            LiveValidationJournalPanel(context)
        }
    }
}
@Composable internal fun LiveForecastCheck(f:TrackedForecast){
    val context=LocalContext.current.applicationContext
    val runtime=remember{TradingRuntime.get(context)}
    val scope=rememberCoroutineScope()
    var result by remember(f.candidate.id){mutableStateOf<LiveCheckResult?>(null)}
    var busy by remember(f.candidate.id){mutableStateOf(false)}
    var error by remember(f.candidate.id){mutableStateOf<String?>(null)}
    var confirm by remember{mutableStateOf(false)}
    if(AccountEnvironment.forForecast(f.candidate.id)!=AccountEnvironment.LIVE||!BookExecution.usesBook(f.candidate.id))return
    if(!DemoVault(context,AccountEnvironment.LIVE).exists())return
    if(f.status!=ForecastStatus.ACTIVE||f.hits!=0||f.stored.route!=OutcomeMode.WORKING)return
    LiveManualEntryPanel(f)
    LiveApiDiagnostic(f.candidate.key.asset,if(f.candidate.key.side==Side.LONG)"BUY" else "SELL")
    OutlinedButton(onClick={confirm=true},enabled=!busy){Text("Проверить готовность реальной сделки")}
    if(confirm)AlertDialog(onDismissRequest={confirm=false},title={Text("Проверить параметры на Binance?")},text={Text("Проверяется достаточность средств, риск, плечо, цена входа и тестовый запрос /order/test. Реальные ордера не создаются.")},confirmButton={TextButton(onClick={
        confirm=false;busy=true;result=null;error=null
        scope.launch{try{result=LivePreflight(runtime).check(f.candidate.id)}catch(e:CancellationException){throw e}catch(e:Exception){error=e.message?.take(180)?:"Проверка не завершена"}finally{busy=false}}
    }){Text("Проверить")}},dismissButton={TextButton(onClick={confirm=false}){Text("Отмена")}})
    if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
    error?.let{Text(it,color=Amber,style=MaterialTheme.typography.bodySmall)}
    result?.let{r->
        fun fmt(n:BigDecimal)=n.stripTrailingZeros().toPlainString()
        val p=r.plan
        Text("Тестовая заявка принята · "+java.util.Date(r.checked),color=Positive,style=MaterialTheme.typography.titleSmall)
        Text("Снимок проверки, не активная сделка. "+p.side+" "+p.symbol+" · "+p.leverage+"×",style=MaterialTheme.typography.bodySmall)
        Text("Client ID: "+r.intentId,style=MaterialTheme.typography.labelSmall)
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)){
            MetricTile("Маржа, USDT",fmt(p.margin),Modifier.weight(1f))
            MetricTile("Номинал, USDT",fmt(p.notional),Modifier.weight(1f))
        }
        Text("Цена "+fmt(p.entry)+" · объём "+fmt(p.quantity)+" · риск "+fmt(p.risk)+" USDT")
        Text("SL "+fmt(p.stop)+" · комиссия "+fmt(p.fee.movePointRight(2))+"% (оценка)")
        TradeEstimatePanel(p.side=="BUY",p.entry,p.stop,p.quantities,p.targets,p.fee)
        Text("Тест не подтверждает фактическое исполнение или размещение SL.",style=MaterialTheme.typography.labelSmall)
    }
}

@Composable private fun LiveApiDiagnostic(symbol:String,side:String){
    val context=LocalContext.current.applicationContext
    val runtime=remember{TradingRuntime.get(context)}
    val scope=rememberCoroutineScope()
    var busy by remember(symbol,side){mutableStateOf(false)}
    var result by remember(symbol,side){mutableStateOf<LiveApiTestResult?>(null)}
    var error by remember(symbol,side){mutableStateOf<String?>(null)}
    OutlinedButton(enabled=!busy,onClick={
        busy=true;result=null;error=null
        scope.launch{
            try{result=LivePreflight(runtime).testApi(symbol,side)}
            catch(e:CancellationException){throw e}
            catch(e:Exception){error=e.message?.take(350)?:"Не удалось проверить API"}
            finally{busy=false}
        }
    }){Text("Тест API LIVE · без сделки")}
    if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
    error?.let{Text(it,color=Amber,style=MaterialTheme.typography.bodySmall)}
    result?.let{r->
        Text("Чтение счёта и подпись: подтверждены",color=Positive,style=MaterialTheme.typography.bodySmall)
        Text("Баланс USDT: "+(r.balance?.toPlainString()?:"нет данных")+" · доступно "+(r.available?.toPlainString()?:"нет данных"))
        Text("canTrade: "+if(r.canTrade)"да" else "нет",style=MaterialTheme.typography.labelSmall)
        Text(r.detail,color=if(r.accepted)Positive else Amber,style=MaterialTheme.typography.bodySmall)
        Text(if(r.available?.signum()==0)"Средств для реальной сделки нет. Тест не пополняет счёт." else "Тест не доказывает готовность реальной сделки.",style=MaterialTheme.typography.labelSmall)
        Text("Тест "+r.symbol+" · "+java.util.Date(r.time)+" · без создания ордера",style=MaterialTheme.typography.labelSmall)
    }
}
