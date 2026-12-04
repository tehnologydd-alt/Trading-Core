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

@Composable internal fun LivePreparationPanel(){
    val context=LocalContext.current.applicationContext
    val store=remember{LivePreparationStore(context)}
    var mode by remember{mutableStateOf(store.mode())}
    var showRisk by remember{mutableStateOf(false)}
    var error by remember{mutableStateOf<String?>(null)}
    Card(Modifier.fillMaxWidth()){Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
        Text("Настройки исполнения LIVE",style=MaterialTheme.typography.titleMedium)
        Text("Реальные входы только после явного подтверждения. Автовход после перезапуска выключен.",color=Amber,style=MaterialTheme.typography.bodySmall)
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
            listOf("MANUAL" to "Ручной","AUTO" to "Авто").forEach{(v,label)->
                FilterChip(selected=mode==v,onClick={try{store.saveMode(v);mode=v;error=null}catch(e:Exception){error=e.message}},label={Text(label)})
            }
        }
        Text("Сопровождение независимо от режима входа: биржевой SL, TP, контроль остатка.",style=MaterialTheme.typography.bodySmall)
        OutlinedButton(onClick={showRisk=!showRisk}){Text(if(showRisk)"Скрыть настройки" else "Настройки сделок LIVE")}
        if(showRisk)DemoRiskPanel(store.risk,"LIVE")
        error?.let{Text(it,color=Amber)}
        Text("Проверка заявки доступна в карточке свежего рабочего прогноза LIVE. Не создаёт биржевой ордер.",style=MaterialTheme.typography.labelSmall)
        LiveEntryControlPanel(context)
        LiveCycleStatusPanel(context)
        LiveValidationJournalPanel(context)
    }}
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
    OutlinedButton(onClick={confirm=true},enabled=!busy){Text("Проверить заявку LIVE · без сделки")}
    if(confirm)AlertDialog(onDismissRequest={confirm=false},title={Text("Проверить параметры на Binance?")},text={Text("Будет выполнена проверка реального счёта и тестовый запрос /order/test. Средства не используются, ордера не создаются и плечо не меняется.")},confirmButton={TextButton(onClick={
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
        Text("Цена "+fmt(p.entry)+" · объём "+fmt(p.quantity)+" · маржа "+fmt(p.margin)+" USDT")
        Text("Номинал "+fmt(p.notional)+" USDT · расчётный риск "+fmt(p.risk)+" USDT")
        Text("SL "+fmt(p.stop)+" · комиссия "+fmt(p.fee.movePointRight(2))+"% (оценка)")
        p.quantities.forEachIndexed{i,q->Text("TP"+(i+1)+" "+fmt(p.targets[i])+" · "+fmt(q))}
        Text("Тест не подтверждает фактическое исполнение или размещение SL.",style=MaterialTheme.typography.labelSmall)
    }
}
