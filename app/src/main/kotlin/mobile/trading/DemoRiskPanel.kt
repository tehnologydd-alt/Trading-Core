package mobile.trading

import androidx.compose.foundation.layout.*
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

@Composable internal fun DemoRiskPanel(store:DemoRiskStore,mode:String="DEMO"){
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
    Card(Modifier.fillMaxWidth(),colors=CardDefaults.cardColors(containerColor=MaterialTheme.colorScheme.surface)){
        Column(Modifier.padding(14.dp),verticalArrangement=Arrangement.spacedBy(10.dp)){
            Text("Настройки сделок "+mode,style=MaterialTheme.typography.titleLarge)
            if(loaded==null){
                Text(error?:"Загрузка параметров",color=if(error!=null)Amber else MaterialTheme.colorScheme.onSurfaceVariant)
                return@Column
            }
            OutlinedTextField(value=margin,onValueChange={margin=it},label={Text("Макс. маржа на сделку, USDT")},singleLine=true,modifier=Modifier.fillMaxWidth(),keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Decimal),isError=m==null||m !in 1.0..1000000.0,enabled=!busy)
            Text("Разрешённая сумма собственных средств на один вход, без плеча.",style=MaterialTheme.typography.bodySmall)
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween){
                Text("Плечо",style=MaterialTheme.typography.titleMedium)
                Text(leverage.toString()+"×",style=MaterialTheme.typography.titleLarge,color=MaterialTheme.colorScheme.primary)
            }
            Slider(leverage.toFloat(),{leverage=kotlin.math.round(it).toInt().coerceIn(1,MAX_TRADING_LEVERAGE)},valueRange=1f..MAX_TRADING_LEVERAGE.toFloat(),steps=MAX_TRADING_LEVERAGE-2,enabled=!busy)
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){Text("1×");Text(MAX_TRADING_LEVERAGE.toString()+"×")}
            Text("Лимит приложения; доступное плечо контракта подтверждает Binance. Повышение плеча не повышает установленный лимит риска.",style=MaterialTheme.typography.bodySmall)
            if(m!=null&&m in 1.0..1000000.0){
                MetricTile("Предельный номинал, USDT",exactRiskValue(minOf(1000.0,m*leverage)),Modifier.fillMaxWidth())
                if(m*leverage>1000.0)Text("Предельный номинал "+mode+": 1000 USDT.",color=Amber,style=MaterialTheme.typography.bodySmall)
            }
            Text("Количество тейк-профитов",style=MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement=Arrangement.spacedBy(6.dp)){
                (0..3).forEach{n->FilterChip(selected=targetCount==n,onClick={targetCount=n},label={Text(if(n==0)"Авто" else n.toString()+" TP")},enabled=!busy)}
            }
            Text(if(targetCount==0)"Совместимый режим прежнего расчёта." else "Выбранное число ближайших целей. Недостаточный объём блокирует новый вход.",style=MaterialTheme.typography.bodySmall)
            OutlinedTextField(value=risk,onValueChange={risk=it},label={Text("Макс. риск на вход, % баланса")},singleLine=true,modifier=Modifier.fillMaxWidth(),keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Decimal),isError=rp==null||rp !in 0.1..10.0,enabled=!busy)
            OutlinedTextField(value=daily,onValueChange={daily=it},label={Text("Дневной лимит убытка, USDT")},singleLine=true,modifier=Modifier.fillMaxWidth(),keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Decimal),isError=dl==null||dl !in 1.0..1000000.0,enabled=!busy)
            Text("Дневной лимит UTC учитывает закрытый P&L, комиссии, funding и резерв открытых циклов.",style=MaterialTheme.typography.bodySmall)
            Text("Одновременных позиций: "+positions)
            Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                (1..3).forEach{n->FilterChip(selected=positions==n,onClick={positions=n},label={Text(n.toString())},enabled=!busy)}
            }
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween){
                Text("Ступенчатая защита · обязательна",modifier=Modifier.weight(1f))
                Text("ВКЛ",color=Positive)
            }
            HorizontalDivider()
            Text("Правила исполнения",style=MaterialTheme.typography.titleMedium)
            Text("Вход IOC · One-way. При выбранном числе TP используются ближайшие цели. После частичного исполнения биржи план может потребовать защитного перерасчёта.",style=MaterialTheme.typography.bodySmall)
            if(mode=="LIVE")Text("При разрешённом новом входе плечо синхронизируется с Binance. Обычная проверка API плечо не меняет.",style=MaterialTheme.typography.bodySmall)
            Text("Фактический размер может быть меньше разрешённой суммы из-за риска, свободной маржи и ограничений биржи. Новый профиль действует на новые автоматические входы; существующие ордера не меняются.",style=MaterialTheme.typography.bodySmall)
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
