package mobile.trading

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import core.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable internal fun RiskPanel(manager: PaperManager) {
    var draft by remember { mutableStateOf<RiskPolicy?>(null) }
    var saved by remember { mutableStateOf<RiskPolicy?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope=rememberCoroutineScope()
    LaunchedEffect(manager) { try { val p=withContext(Dispatchers.IO){manager.risk()}; draft=p; saved=p } catch(e:kotlinx.coroutines.CancellationException){throw e} catch(e:Exception){error=e.message?:"Ошибка чтения"} }
    Text("Управление риском · Virtual",style=MaterialTheme.typography.titleLarge)
    error?.let { Text(it,color=MaterialTheme.colorScheme.error) }
    draft?.let { p ->
        Card(Modifier.fillMaxWidth()) { Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
            Text("Плечо: ${p.leverage}×",style=MaterialTheme.typography.titleMedium)
            Slider(p.leverage.toFloat(),{draft=p.copy(leverage=it.toInt().coerceIn(1,MAX_TRADING_LEVERAGE))},valueRange=1f..MAX_TRADING_LEVERAGE.toFloat(),steps=MAX_TRADING_LEVERAGE-2,enabled=!busy)
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){Text("1×");Text(MAX_TRADING_LEVERAGE.toString()+"×")}
            Text("Количество тейк-профитов")
            Row(horizontalArrangement=Arrangement.spacedBy(6.dp)){
                (0..3).forEach{n->FilterChip(selected=p.targetCount==n,onClick={draft=p.copy(targetCount=n)},label={Text(if(n==0)"Авто" else n.toString()+" TP")},enabled=!busy)}
            }
            Text("Максимальная маржа: ${p.maxNotional.toInt()} USDT")
            Text("Предельный номинал до ограничений риска: ${price(p.maxNotional*p.leverage)} USDT",style=MaterialTheme.typography.bodySmall)
            Slider(p.maxNotional.toFloat(),{draft=p.copy(maxNotional=it.toDouble())},valueRange=10f..1000f,enabled=!busy)
            Text("Риск на вход: ${String.format(java.util.Locale.US,"%.1f",p.riskPercent)}%")
            Slider(p.riskPercent.toFloat().coerceIn(0.1f,5f),{draft=p.copy(riskPercent=it.toDouble())},valueRange=0.1f..5f,enabled=!busy)
            Text("Лимит закрытого убытка UTC: ${p.dailyLoss.toInt()} USDT")
            Slider(p.dailyLoss.toFloat(),{draft=p.copy(dailyLoss=it.toDouble())},valueRange=5f..200f,enabled=!busy)
            Text("Макс. позиций: ${p.maxPositions}")
            Slider(p.maxPositions.toFloat(),{draft=p.copy(maxPositions=it.toInt().coerceIn(1,10))},valueRange=1f..10f,steps=8,enabled=!busy)
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) { Text("Ступенчатая защита"); Text("ВКЛ",color=Positive) }
            Text("TP1 → безубыток; TP2 → SL на TP1; TP3 → закрытие остатка.",style=MaterialTheme.typography.bodySmall)
            Text("Настройки для новых виртуальных позиций. Плечо фиксируется при входе. Ликвидация моделируется по упрощённой изолированной марже (0,5% поддерживающей маржи), без биржевых уровней и funding. Лимит убытка по закрытым сделкам, не по плавающему P&L. Цена стопа не гарантируется.",style=MaterialTheme.typography.bodySmall)
            Button(onClick={busy=true;scope.launch {try {withContext(Dispatchers.IO){manager.configureRisk(p)};saved=p;error=null} catch(e:kotlinx.coroutines.CancellationException){throw e} catch(e:Exception){error=e.message?:"Ошибка сохранения"} finally{busy=false}}},enabled=!busy&&p!=saved){Text("Сохранить риск")}
        } }
    }
}
