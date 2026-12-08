package mobile.trading

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.ui.graphics.Brush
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
import core.PositionSizing
import core.MAX_TRADING_LEVERAGE
import kotlinx.coroutines.*
import java.math.BigDecimal

private fun exactRiskValue(value:Double)=BigDecimal.valueOf(value).stripTrailingZeros().toPlainString()

@Composable internal fun DemoRiskPanel(store:DemoRiskStore,mode:String="DEMO",snapshot:DemoSnapshot?=null,stale:Boolean=false,visual:VisualCycle?=null,afterSummary:@Composable (Int)->Unit={}){
    var loaded by remember(store){mutableStateOf<RiskPolicy?>(null)}
    var margin by remember(store){mutableStateOf("")}
    var leverage by remember(store){mutableIntStateOf(1)}
    var risk by remember(store){mutableStateOf("")}
    var daily by remember(store){mutableStateOf("")}
    var positions by remember(store){mutableIntStateOf(3)}
    var targetCount by remember(store){mutableIntStateOf(0)}
    var sizing by remember(store){mutableStateOf(PositionSizing.RISK)}
    var be by remember(store){mutableStateOf(true)}
    var busy by remember(store){mutableStateOf(false)}
    var error by remember(store){mutableStateOf<String?>(null)}
    var editDetails by remember(store){mutableStateOf(false)}
    val scope=rememberCoroutineScope()
    fun apply(p:RiskPolicy){
        loaded=p; margin=exactRiskValue(p.maxNotional); leverage=p.leverage
        risk=exactRiskValue(p.riskPercent); daily=exactRiskValue(p.dailyLoss);positions=p.maxPositions;be=p.breakEven;targetCount=p.targetCount;sizing=p.sizing
    }
    LaunchedEffect(store){
        try{apply(withContext(Dispatchers.IO){store.read()})}
        catch(e:CancellationException){throw e}catch(e:Exception){error=e.message?:"Не удалось прочитать настройки"}
    }
    fun number(s:String)=s.trim().replace(',','.').toDoubleOrNull()?.takeIf{it.isFinite()}
    val m=number(margin); val rp=number(risk); val dl=number(daily)
    val draft=if(m!=null&&rp!=null&&dl!=null)runCatching{RiskPolicy(m,rp,dl,positions,be,leverage,targetCount,sizing)}.getOrNull()else null
    Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(7.dp)){
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween){
            Text("Настройки сделки "+mode,modifier=Modifier.weight(1f),style=MaterialTheme.typography.titleLarge,fontWeight=FontWeight.Bold)
            StatusPill(mode,MaterialTheme.colorScheme.primary)
        }
        Text("Наглядная подготовка входа и сопровождения позиции",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        if(loaded==null){
            Text(error?:"Загрузка параметров",color=if(error!=null)Amber else MaterialTheme.colorScheme.onSurfaceVariant)
            return@Column
        }
        TradeVisualCard(""){
            if(snapshot!=null){
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween){
                    TradeGlyph("wallet")
                    Text("Баланс: "+(snapshot.wallet.toBigDecimalOrNull()?.stripTrailingZeros()?.toPlainString()?: "—")+" USDT",modifier=Modifier.weight(1f).padding(start=10.dp),style=MaterialTheme.typography.titleMedium,fontWeight=FontWeight.Bold)
                }
                if(stale)Text("Снимок баланса устарел",style=MaterialTheme.typography.labelSmall,color=Amber)
            }else Text("Баланс Binance · нет подтверждённых данных",style=MaterialTheme.typography.labelSmall,color=Amber)
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween){
                Text("Торговое плечо",style=MaterialTheme.typography.titleMedium,fontWeight=FontWeight.SemiBold)
                Surface(color=MaterialTheme.colorScheme.primary.copy(alpha=.13f),shape=RoundedCornerShape(12.dp),border=BorderStroke(1.dp,MaterialTheme.colorScheme.primary.copy(alpha=.35f))){
                    Text("×"+leverage,Modifier.padding(horizontal=16.dp,vertical=6.dp),style=MaterialTheme.typography.headlineLarge,color=MaterialTheme.colorScheme.primary,fontWeight=FontWeight.Bold)
                }
            }
            Slider(leverage.toFloat(),{leverage=kotlin.math.round(it).toInt().coerceIn(1,MAX_TRADING_LEVERAGE)},valueRange=1f..MAX_TRADING_LEVERAGE.toFloat(),steps=0,enabled=!busy)
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){listOf("1×","75×").forEach{Text(it,style=MaterialTheme.typography.labelSmall)}}
            Surface(color=MaterialTheme.colorScheme.surfaceVariant,shape=RoundedCornerShape(10.dp)){
                val matched=!stale&&visual!=null&&snapshot?.positions?.singleOrNull{it.symbol==visual.plan.symbol}?.leverage?.toIntOrNull()==leverage
                Row(Modifier.fillMaxWidth().padding(7.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(6.dp)){
                    TradeGlyph("link")
                    Text("Синхронизация плеча с Binance",modifier=Modifier.weight(1f),style=MaterialTheme.typography.labelSmall)
                    Text(if(matched)"✓" else "—",color=if(matched)Positive else Amber,style=MaterialTheme.typography.titleMedium)
                }
            }
        }
        if(editDetails)TradeVisualCard("Количество тейк-профитов"){
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(5.dp)){
                (0..3).forEach{n->
                    val selected=targetCount==n
                    Surface(onClick={targetCount=n},enabled=!busy,modifier=Modifier.weight(1f),shape=RoundedCornerShape(10.dp),
                        color=if(selected)Color(0xFF0879E8) else Color(0xFF172432),
                        contentColor=Color.White,
                        border=BorderStroke(1.dp,if(selected)MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline.copy(alpha=.45f))){
                        Box(Modifier.height(38.dp),contentAlignment=Alignment.Center){Text(if(n==0)"Авто" else n.toString()+" TP",style=MaterialTheme.typography.labelLarge,fontWeight=FontWeight.SemiBold)}
                    }
                }
            }
            Text(if(targetCount==0)"Прежний автоматический подбор целей." else "Ближайшие "+targetCount+" TP · объём проверяется по фильтрам биржи.",style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        }
        TradeVisualCard("Размер позиции"){
            CoreSegments(listOf("AMOUNT","FIXED_MARGIN","RISK"),sizing.name,listOf("По сумме","С лимитом риска","По риску"),enabled=!busy){sizing=PositionSizing.valueOf(it);if(sizing==PositionSizing.AMOUNT)targetCount=0}
            OutlinedTextField(value=margin,onValueChange={margin=it},label={Text(if(sizing.exact)"Маржа на вход, USDT" else "Макс. маржа, USDT")},singleLine=true,modifier=Modifier.fillMaxWidth(),keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Decimal),isError=m==null||m !in 1.0..1000000.0,enabled=!busy)
            Text(if(sizing.exact)"Номинал заявки: "+(m?.let{exactRiskValue(it*leverage)}?:"—")+" USDT. "+(if(sizing==PositionSizing.AMOUNT)"Риск рассчитывается по SL. " else "Действует процентный лимит. ")+"Дневной и биржевые лимиты сохраняются; лимит номинала 1000 USDT. IOC может исполниться частично." else "Автоматический объём в рамках риска и лимитов.",style=MaterialTheme.typography.bodySmall)
        }
        TradeVisualCard("Параметры позиции"){
            val p=visual?.plan
            val est=visual?.estimate()
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(5.dp)){
                TradeMetric(if(sizing.exact)"Маржа на вход" else "Предельная маржа",m?.let{exactRiskValue(it)}?:"—",Modifier.weight(1f))
                TradeMetric(if(p!=null)"Номинал плана" else "Лимит номинала",p?.notional?.stripTrailingZeros()?.toPlainString()?:m?.let{exactRiskValue(if(sizing.exact)it*leverage else minOf(1000.0,it*leverage))}?:"—",Modifier.weight(1f))
                TradeMetric("Комиссии ≈",est?.totalFees?.stripTrailingZeros()?.toPlainString()?:"—",Modifier.weight(1f))
            }
            Text(if(visual!=null)"USDT · "+visual.label() else "USDT · лимиты, не размер заявки. Комиссии после расчёта плана.",style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        }
        afterSummary(targetCount)
        OutlinedButton(onClick={editDetails=!editDetails},modifier=Modifier.fillMaxWidth()){Text(if(editDetails)"Скрыть лимиты риска" else "Маржа и лимиты риска")}
        if(editDetails)TradeVisualCard("Лимиты риска"){
            if(sizing!=PositionSizing.AMOUNT)OutlinedTextField(value=risk,onValueChange={risk=it},label={Text("Макс. риск на вход, % баланса")},singleLine=true,modifier=Modifier.fillMaxWidth(),keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Decimal),isError=rp==null||rp !in 0.1..10.0,enabled=!busy)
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
        }
        Column(verticalArrangement=Arrangement.spacedBy(4.dp)){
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
