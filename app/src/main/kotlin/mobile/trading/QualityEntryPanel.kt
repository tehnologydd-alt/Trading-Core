package mobile.trading

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import kotlin.math.roundToInt
import java.util.Locale

@Composable internal fun QualityEntryPanel(ledger:SqlLedger,mode:String){
    var saved by remember(ledger,mode){mutableStateOf<Int?>(null)}
    var enabled by remember(ledger,mode){mutableStateOf(false)}
    var draft by remember(ledger,mode){mutableIntStateOf(if(mode=="VIRTUAL")60 else 70)}
    var busy by remember{mutableStateOf(false)}
    var error by remember{mutableStateOf<String?>(null)}
    val scope=rememberCoroutineScope()
    LaunchedEffect(ledger,mode){
        try{val value=withContext(Dispatchers.IO){ledger.qualityMinimum(mode)}
            saved=value;enabled=value>0;if(value>0)draft=value
        }catch(e:CancellationException){throw e}catch(e:Exception){error=e.message?:"Настройки недоступны"}
    }
    TradeVisualCard("Фильтр качества · "+mode){
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
            Text("Фильтр автовходов",Modifier.weight(1f))
            Switch(checked=enabled,onCheckedChange={enabled=it},enabled=!busy&&saved!=null)
        }
        Text(if(enabled)"От "+draft+" / 100" else "Все рабочие сигналы",style=MaterialTheme.typography.titleLarge,color=CoreLightBlue)
        if(enabled){
            Slider(value=draft.toFloat(),onValueChange={draft=it.roundToInt().coerceIn(1,100)},valueRange=1f..100f,enabled=!busy&&saved!=null)
            CoreSegments(listOf("50","60","70","80","90"),draft.toString(),enabled=!busy&&saved!=null){draft=it.toInt()}
            Text("Только полная оценка на момент входа. Нет полной оценки — нет автовхода.",style=MaterialTheme.typography.labelSmall)
        }
        val next=if(enabled)draft else 0
        Text("Действует: "+(saved?.let{if(it==0)"выключен" else "от "+it+"/100"}?:"загрузка"),style=MaterialTheme.typography.bodySmall)
        Button(enabled=!busy&&saved!=null&&next!=saved,onClick={busy=true;scope.launch{
            try{withContext(Dispatchers.IO){ledger.setQualityMinimum(mode,next)};saved=next;error=null}
            catch(e:CancellationException){throw e}catch(e:Exception){error=e.message?:"Не удалось сохранить"}finally{busy=false}
        }}){Text("Сохранить фильтр")}
        Text(if(mode=="VIRTUAL")"Ниже порога — отдельная контрольная симуляция без влияния на капитал. Все прогнозы продолжают отслеживаться." else "Только новые автоматические входы LIVE. Ручные входы и сопровождение позиций не ограничиваются фильтром.",style=MaterialTheme.typography.bodySmall)
        Text("Оценка качества не является вероятностью прибыли. Изменение порога действует на новые сигналы.",style=MaterialTheme.typography.labelSmall)
        error?.let{Text(it,color=Amber)}
    }
}
private fun qualityNumber(n:Double)=String.format(Locale.US,"%.2f",n)
@Composable internal fun VirtualQualityCohorts(ledger:SqlLedger){
    var rows by remember(ledger){mutableStateOf<List<QualityCohort>>(emptyList())}
    var error by remember{mutableStateOf<String?>(null)}
    var refresh by remember{mutableIntStateOf(0)}
    LaunchedEffect(ledger,refresh){
        try{rows=withContext(Dispatchers.IO){ledger.qualityCohorts()};error=null}
        catch(e:CancellationException){throw e}catch(e:Exception){error=e.message?:"Статистика недоступна"}
    }
    TradeVisualCard("VIRTUAL · результаты фильтра"){
        TextButton(onClick={refresh++}){Text("Обновить")}
        Text("Группы фиксируются при наблюдаемом входе. Сверенные исполнения отдельно от наблюдений и незавершённых сделок.",style=MaterialTheme.typography.labelSmall)
        if(rows.isEmpty())Text("Пока нет новых сигналов с зафиксированной оценкой.")
        rows.forEach{r->
            HorizontalDivider()
            val label=when(r.cohort){"PASS"->"Прошли порог";"CONTROL"->"Ниже порога";"UNKNOWN"->"Нет полной оценки";else->"Фильтр выключен"}
            Text(label+" · "+(if(r.minimum==0)"без порога" else "от "+r.minimum+"/100"),style=MaterialTheme.typography.titleMedium)
            Text("Сигналов "+r.signals+" · капитал "+r.wallet+" · контроль "+r.control)
            Text("Сверено "+r.verified+" · прибыльных "+r.wins+" · Win rate "+(if(r.verified==0)"—" else qualityNumber(100.0*r.wins/r.verified)+"%"))
            Text("TP1 / TP2 / TP3: "+r.hits.joinToString(" / ")+" · итог "+qualityNumber(r.netR)+" R")
            if(r.wallet>0)Text("P&L счёта: "+qualityNumber(r.walletNet)+" USDT",color=if(r.walletNet>=0)Positive else Negative)
            if(r.control>0)Text("Контрольный P&L: "+qualityNumber(r.controlNet)+" USDT · не баланс",color=CoreLightBlue)
        }
        Text("Контроль использует изолированный расчётный бюджет и тот же профиль сделки. Не все сигналы обязательно исполняются: без допустимой цены/ликвидности остаётся только наблюдение прогноза.",style=MaterialTheme.typography.labelSmall)
        error?.let{Text(it,color=Amber)}
    }
}
