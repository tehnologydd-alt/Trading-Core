package mobile.trading

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import core.RiskPolicy
import core.MAX_TRADING_LEVERAGE
import kotlinx.coroutines.*
import java.math.BigDecimal

private fun exactRiskValue(value:Double)=BigDecimal.valueOf(value).stripTrailingZeros().toPlainString()

@Composable internal fun DemoRiskPanel(store:DemoRiskStore,mode:String="DEMO",snapshot:DemoSnapshot?=null,stale:Boolean=false){
    var loaded by remember(store){mutableStateOf<RiskPolicy?>(null)}
    var margin by remember(store){mutableStateOf("")}
    var leverage by remember(store){mutableIntStateOf(1)}
    var risk by remember(store){mutableStateOf("")}
    var daily by remember(store){mutableStateOf("")}
    var positions by remember(store){mutableIntStateOf(3)}
    var targetCount by remember(store){mutableIntStateOf(0)}
    var be by remember(store){mutableStateOf(true)}
    var busy by remember(store){mutableStateOf(false)}
    var error by remember(store){mutableStateOf<String?>(null)}
    val scope=rememberCoroutineScope()
    fun apply(p:RiskPolicy){
        loaded=p; margin=exactRiskValue(p.maxNotional); leverage=p.leverage
        risk=exactRiskValue(p.riskPercent); daily=exactRiskValue(p.dailyLoss);positions=p.maxPositions;be=p.breakEven;targetCount=p.targetCount
    }
    LaunchedEffect(store){
        try{apply(withContext(Dispatchers.IO){store.read()})}
        catch(e:CancellationException){throw e}catch(e:Exception){error=e.message?:"Не удалось прочитать настройки"}
    }
    fun number(s:String)=s.trim().replace(',','.').toDoubleOrNull()?.takeIf{it.isFinite()}
    val m=number(margin); val rp=number(risk); val dl=number(daily)
    val draft=if(m!=null&&rp!=null&&dl!=null)runCatching{RiskPolicy(m,rp,dl,positions,be,leverage,targetCount)}.getOrNull()else null
    Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(10.dp)){
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween){
            Text("Настройки сделки "+mode,modifier=Modifier.weight(1f),style=MaterialTheme.typography.titleLarge,fontWeight=FontWeight.Bold)
            StatusPill(mode,MaterialTheme.colorScheme.primary)
        }
        Text("Подготовка входа и сопровождение позиции",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        if(loaded==null){
            Text(error?:"Загрузка параметров",color=if(error!=null)Amber else MaterialTheme.colorScheme.onSurfaceVariant)
            return@Column
        }
        TradeVisualCard("Торговое плечо"){
            if(snapshot!=null){
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween){
                    Text("Баланс, USDT",style=MaterialTheme.typography.bodyMedium)
                    Text(snapshot.wallet.toBigDecimalOrNull()?.stripTrailingZeros()?.toPlainString()?: "—",style=MaterialTheme.typography.titleLarge)
                }
                Text("Доступно: "+snapshot.available+" USDT · "+if(stale)"последний снимок, устарел" else "снимок Binance",style=MaterialTheme.typography.labelSmall,color=if(stale)Amber else MaterialTheme.colorScheme.onSurfaceVariant)
            }else Text("Баланс Binance · нет подтверждённых данных",style=MaterialTheme.typography.labelSmall,color=Amber)
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween){
                Text("Выбрано в приложении",style=MaterialTheme.typography.bodyMedium)
                Surface(color=MaterialTheme.colorScheme.primary.copy(alpha=.13f),shape=RoundedCornerShape(12.dp),border=BorderStroke(1.dp,MaterialTheme.colorScheme.primary.copy(alpha=.35f))){
                    Text("×"+leverage,Modifier.padding(horizontal=16.dp,vertical=6.dp),style=MaterialTheme.typography.headlineLarge,color=MaterialTheme.colorScheme.primary,fontWeight=FontWeight.Bold)
                }
            }
            Slider(leverage.toFloat(),{leverage=kotlin.math.round(it).toInt().coerceIn(1,MAX_TRADING_LEVERAGE)},valueRange=1f..MAX_TRADING_LEVERAGE.toFloat(),steps=MAX_TRADING_LEVERAGE-2,enabled=!busy)
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){listOf("×1","×20","×50","×75").forEach{Text(it,style=MaterialTheme.typography.labelSmall)}}
            Surface(color=MaterialTheme.colorScheme.surfaceVariant,shape=RoundedCornerShape(10.dp)){
                Column(Modifier.fillMaxWidth().padding(10.dp),verticalArrangement=Arrangement.spacedBy(3.dp)){
                    Text("Синхронизация плеча с Binance",style=MaterialTheme.typography.bodyMedium)
                    Text("Перед разрешённым входом · требуется подтверждение по активу",style=MaterialTheme.typography.labelSmall,color=Amber)
                }
            }
        }
        TradeVisualCard("Количество тейк-профитов"){
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(5.dp)){
                (0..3).forEach{n->
                    val selected=targetCount==n
                    Surface(onClick={targetCount=n},enabled=!busy,modifier=Modifier.weight(1f),shape=RoundedCornerShape(10.dp),
                        color=if(selected)MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
                        contentColor=if(selected)MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                        border=BorderStroke(1.dp,if(selected)MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline.copy(alpha=.45f))){
                        Box(Modifier.height(44.dp),contentAlignment=Alignment.Center){Text(if(n==0)"Авто" else n.toString()+" TP",style=MaterialTheme.typography.labelLarge,fontWeight=FontWeight.SemiBold)}
                    }
                }
            }
            Text(if(targetCount==0)"Прежний автоматический подбор целей." else "Ближайшие "+targetCount+" TP · объём проверяется по фильтрам биржи.",style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        }
        TradeVisualCard("Параметры позиции"){
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                MetricTile("Макс. маржа",m?.let{exactRiskValue(it)}?:"—",Modifier.weight(1f))
                MetricTile("Лимит номинала",m?.let{exactRiskValue(minOf(1000.0,it*leverage))}?:"—",Modifier.weight(1f))
                MetricTile("Комиссии","—",Modifier.weight(1f))
            }
            Text("USDT · лимиты, не размер заявки. Комиссии и фактический номинал рассчитываются для конкретного прогноза.",style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
            OutlinedTextField(value=margin,onValueChange={margin=it},label={Text("Макс. маржа на сделку, USDT")},singleLine=true,modifier=Modifier.fillMaxWidth(),keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Decimal),isError=m==null||m !in 1.0..1000000.0,enabled=!busy)
            OutlinedTextField(value=risk,onValueChange={risk=it},label={Text("Макс. риск на вход, % баланса")},singleLine=true,modifier=Modifier.fillMaxWidth(),keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Decimal),isError=rp==null||rp !in 0.1..10.0,enabled=!busy)
            OutlinedTextField(value=daily,onValueChange={daily=it},label={Text("Дневной лимит убытка, USDT")},singleLine=true,modifier=Modifier.fillMaxWidth(),keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Decimal),isError=dl==null||dl !in 1.0..1000000.0,enabled=!busy)
            Text("Одновременных позиций: "+positions,style=MaterialTheme.typography.bodyMedium)
            Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                (1..3).forEach{n->FilterChip(selected=positions==n,onClick={positions=n},label={Text(n.toString())},enabled=!busy)}
            }
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween){
                Text("Ступенчатая защита · обязательна",modifier=Modifier.weight(1f))
                StatusPill("ВКЛ",Positive)
            }
            Text("Дневной лимит UTC учитывает закрытый P&L, комиссии, funding и резерв открытых циклов. Профиль действует только на новые автоматические входы. При частичном исполнении план может потребовать перерасчёта.",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
            error?.let{Text(it,color=MaterialTheme.colorScheme.error)}
            if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
            Button(onClick={
                val next=draft?:return@Button
                busy=true;error=null
                scope.launch{
                    try{withContext(Dispatchers.IO){store.save(next)};apply(next)}
                    catch(e:CancellationException){throw e}catch(e:Exception){error=e.message?:"Не удалось сохранить настройки"}
                    finally{busy=false}
                }
            },enabled=!busy&&draft!=null&&draft!=loaded,modifier=Modifier.fillMaxWidth()){Text("Сохранить настройки "+mode)}
            if(draft==loaded)Text("Настройки сохранены",style=MaterialTheme.typography.labelSmall,color=Positive)
        }
    }
}
