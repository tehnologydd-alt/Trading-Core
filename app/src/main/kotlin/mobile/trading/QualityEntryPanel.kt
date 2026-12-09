package mobile.trading

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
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
private fun signedQuality(n:Double)=(if(n>0)"+" else "")+qualityNumber(n)
@Composable internal fun VirtualQualityCohorts(ledger:SqlLedger,refresh:Int=0){
    var rows by remember(ledger){mutableStateOf<List<QualityCohort>>(emptyList())}
    var current by remember(ledger){mutableStateOf<Int?>(null)}
    var error by remember{mutableStateOf<String?>(null)}
    var loading by remember{mutableStateOf(true)}
    LaunchedEffect(ledger,refresh){
        loading=true
        try{
            val data=withContext(Dispatchers.IO){ledger.qualityMinimum("VIRTUAL") to ledger.qualityCohorts()}
            current=data.first;rows=data.second;error=null
        }catch(e:CancellationException){throw e}catch(e:Exception){error=e.message?:"Статистика недоступна"}finally{loading=false}
    }
    VirtualFilterDashboard(rows,current,loading,error)
}

/** Presentation only: historical threshold cohorts are never merged or reclassified. */
@Composable internal fun VirtualFilterDashboard(rows:List<QualityCohort>,current:Int?,loading:Boolean=false,error:String?=null){
    val thresholds=(rows.map{it.minimum}+listOfNotNull(current)).distinct().sortedDescending()
    var selected by rememberSaveable{mutableStateOf<Int?>(null)}
    val minimum=selected?.takeIf{it in thresholds}?:current?:thresholds.firstOrNull()
    val groups=rows.filter{it.minimum==minimum}.sortedBy{when(it.cohort){"PASS","OFF"->0;"CONTROL"->1;else->2}}
    var menu by remember{mutableStateOf(false)}
    CoreFrame(Modifier.fillMaxWidth()){
        Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(6.dp)){
                Column(Modifier.weight(1f)){
                    Text("Эффективность фильтра",style=MaterialTheme.typography.titleMedium,fontWeight=FontWeight.SemiBold)
                    Text("VIRTUAL · "+(current?.let{if(it==0)"фильтр выключен" else "действует от "+it+"/100"}?:"порог неизвестен"),style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if(minimum!=null)Box{
                    OutlinedButton(onClick={menu=true},modifier=Modifier.testTag("quality-threshold-selector"),contentPadding=PaddingValues(horizontal=10.dp,vertical=4.dp),enabled=thresholds.size>1){
                        Text(if(minimum==0)"Без порога" else "$minimum/100")
                        if(thresholds.size>1)Text(" ▾")
                    }
                    DropdownMenu(expanded=menu,onDismissRequest={menu=false}){
                        thresholds.forEach{value->DropdownMenuItem(text={Text((if(value==0)"Без порога" else "От $value/100")+(if(value==current)" · текущий" else ""))},onClick={selected=value;menu=false})}
                    }
                }
            }
            if(loading)LinearProgressIndicator(Modifier.fillMaxWidth())
            error?.let{Text(it,color=Amber,style=MaterialTheme.typography.bodySmall)}
            if(groups.isEmpty()&&!loading)Text("Нет сигналов для выбранного порога.",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
            if(groups.isNotEmpty()){
                val total=groups.sumOf{it.signals}
                val wallet=groups.sumOf{it.wallet}
                val control=groups.sumOf{it.control}
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                    FilterMetric("Сигналы",total.toString(),Modifier.weight(1f))
                    FilterMetric("Капитал",wallet.toString(),Modifier.weight(1f),Positive)
                    FilterMetric("Контроль",control.toString(),Modifier.weight(1f),CoreLightBlue)
                }
                Text("Открытия по выбранному историческому порогу",style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                if(total>0)Row(Modifier.fillMaxWidth().height(6.dp),horizontalArrangement=Arrangement.spacedBy(2.dp)){
                    listOf(wallet to Positive,control to CoreLightBlue,(total-wallet-control).coerceAtLeast(0) to CoreBorder).forEach{(n,tint)->
                        if(n>0)Box(Modifier.weight(n.toFloat()).fillMaxHeight().background(tint,RoundedCornerShape(4.dp)))
                    }
                }
                groups.forEach{FilterCohortCard(it)}
            }
            CoreDetails("Как читать результаты","Группы фиксируются на момент наблюдаемого входа. Капитал — сделки виртуального счёта; контроль — изолированная симуляция, не баланс. P&L и R в этих группах относятся к сверенным результатам. TP — количество подтверждённых достижений, а не доля от всех сигналов. Контроль использует тот же профиль сделки и отдельный расчётный бюджет. Без допустимой цены или ликвидности остаётся наблюдение прогноза.")
        }
    }
}
@Composable private fun FilterMetric(label:String,value:String,modifier:Modifier=Modifier,tint:Color=MaterialTheme.colorScheme.onSurface){
    Column(modifier.background(MaterialTheme.colorScheme.surfaceVariant,RoundedCornerShape(8.dp)).padding(horizontal=7.dp,vertical=7.dp),verticalArrangement=Arrangement.spacedBy(2.dp)){
        Text(label,style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value,style=MaterialTheme.typography.titleMedium,color=tint,fontWeight=FontWeight.SemiBold)
    }
}
@Composable private fun FilterCohortCard(r:QualityCohort){
    val wallet=r.cohort=="PASS"||r.cohort=="OFF"
    val label=when(r.cohort){"PASS"->"Прошли порог";"CONTROL"->"Ниже порога";"UNKNOWN"->"Нет полной оценки";else->"Фильтр выключен"}
    val accent=if(wallet)Positive else if(r.cohort=="UNKNOWN")Amber else CoreLightBlue
    val muted=MaterialTheme.colorScheme.onSurfaceVariant
    val amount=if(wallet)r.walletNet else r.controlNet
    val amountLabel=if(wallet)"P&L счёта" else "Контрольный P&L"
    val winRate=if(r.verified>0)r.wins.toDouble()/r.verified else null
    Surface(shape=RoundedCornerShape(10.dp),color=CoreBackground.copy(alpha=.5f),border=BorderStroke(1.dp,CoreBorder)){
        Column(Modifier.fillMaxWidth().padding(10.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(6.dp)){
                Box(Modifier.size(8.dp).background(accent,RoundedCornerShape(4.dp)))
                Text(label,Modifier.weight(1f),style=MaterialTheme.typography.titleSmall,fontWeight=FontWeight.SemiBold)
                StatusPill(if(wallet)"Капитал" else "Контроль",if(wallet)Positive else CoreLightBlue)
            }
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
                Column(Modifier.weight(1f)){
                    Text(amountLabel,style=MaterialTheme.typography.labelSmall,color=muted)
                    Text(if(r.verified>0)signedQuality(amount)+" USDT" else "—",style=MaterialTheme.typography.titleLarge,fontWeight=FontWeight.SemiBold,color=if(!wallet)CoreLightBlue else if(r.verified==0)muted else if(amount<0)Negative else Positive)
                    if(!wallet)Text("Не влияет на баланс",style=MaterialTheme.typography.labelSmall,color=muted)
                }
                Column(horizontalAlignment=Alignment.End){
                    Text("Win rate",style=MaterialTheme.typography.labelSmall,color=muted)
                    Text(winRate?.let{qualityNumber(it*100)+"%"}?:"—",style=MaterialTheme.typography.titleMedium)
                    Text("Итог "+signedQuality(r.netR)+" R",style=MaterialTheme.typography.labelSmall,color=if(r.netR<0)Negative else if(r.netR>0)Positive else muted)
                }
            }
            if(winRate!=null)LinearProgressIndicator(progress={winRate.toFloat().coerceIn(0f,1f)},modifier=Modifier.fillMaxWidth().height(4.dp),color=Positive,trackColor=CoreBorder)
            Text("Сигналов "+r.signals+" · открыто "+(r.wallet+r.control)+" · сверено "+r.verified+" · в плюс "+r.wins,style=MaterialTheme.typography.labelSmall,color=muted)
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(5.dp)){
                r.hits.forEachIndexed{i,n->FilterMetric("TP"+(i+1),n.toString(),Modifier.weight(1f),if(n>0)Positive else muted)}
            }
        }
    }
}
