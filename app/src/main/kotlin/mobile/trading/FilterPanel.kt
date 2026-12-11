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

@Composable internal fun FilterPanel(manager: FilterManager) {
    var draft by remember { mutableStateOf<FilterPolicy?>(null) }
    var saved by remember { mutableStateOf<FilterPolicy?>(null) }
    var rows by remember { mutableStateOf<List<FilterRow>>(emptyList()) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope=rememberCoroutineScope()
    suspend fun refresh() {
        val snapshot=withContext(Dispatchers.IO) { manager.policy() to manager.rows() }
        if(draft==null) draft=snapshot.first
        saved=snapshot.first; rows=snapshot.second
    }
    LaunchedEffect(manager) {
        while(true) {
            if(!busy) try { refresh() } catch(e: kotlinx.coroutines.CancellationException) { throw e } catch(e:Exception) { error=e.message?:e.javaClass.simpleName }
            kotlinx.coroutines.delay(3000)
        }
    }
    fun action(block: () -> Unit) {
        if(busy) return
        busy=true
        scope.launch {
            try { withContext(Dispatchers.IO) { block() }; refresh(); error=null }
            catch(e:kotlinx.coroutines.CancellationException) { throw e }
            catch(e:Exception) { error=e.message?:e.javaClass.simpleName }
            finally { busy=false }
        }
    }
    Text("Фильтр эффективности · VIRTUAL",style=MaterialTheme.typography.titleLarge)
    Text("Источник: подтверждённые сделки нового исполнительного контура v3, чистый результат после комиссий и Funding. Архив сохранён, но не участвует в новом фильтре. DEMO и расчётные исходы прогнозов не участвуют. Контроль скрытых методик не влияет на баланс.",style=MaterialTheme.typography.bodySmall)
    error?.let { Text(it,color=MaterialTheme.colorScheme.error) }
    val p=draft
    if(p!=null) {
        val c=p.config
        CoreFrame(Modifier.fillMaxWidth()) { Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) { Text("Автоматическая фильтрация"); Switch(p.enabled,{draft=p.copy(enabled=it)},enabled=!busy) }
            StepSetting("До наблюдения",c.watchLosses,1,c.blockLosses-1,!busy) { draft=p.copy(config=c.copy(watchLosses=it)) }
            StepSetting("Убытков подряд до блока",c.blockLosses,2,10,!busy) { draft=p.copy(config=c.copy(blockLosses=it,watchLosses=minOf(c.watchLosses,it-1))) }
            StepSetting("Минимум блокировки, ч",(c.minBlockMs/3600000).toInt(),1,168,!busy) { draft=p.copy(config=c.copy(minBlockMs=it*3600000L)) }
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) { Text("Автовосстановление"); Switch(c.autoRestore,{draft=p.copy(config=c.copy(autoRestore=it))},enabled=!busy) }
            StepSetting("Положительных подряд",c.restoreWins,2,10,!busy) { draft=p.copy(config=c.copy(restoreWins=it)) }
            Text("Также блокируем 4 отрицательных из 5 при сумме ниже нуля. Новые настройки пересчитывают допуск по подтверждённым результатам v3; опубликованные прогнозы не меняются.",style=MaterialTheme.typography.bodySmall)
            Button(onClick={action { manager.configure(p) }},enabled=!busy && p!=saved) { Text("Сохранить настройки") }
        } }
    }
    Text("Рабочие: ${rows.count { it.route==OutcomeMode.WORKING }} · скрытые: ${rows.count { it.route==OutcomeMode.SHADOW }}")
    if(rows.isEmpty())CoreListSection("Группы фильтра","",0,"target","Появятся после первых прогнозов.")
    rows.forEach { r ->
        val k=r.key; val s=r.state
        val reason=when {
            r.control.disabled -> "Отключён вручную"
            !r.policy.enabled -> "Автофильтр выключен"
            s.gate==Gate.BLOCKED && s.reason==GateReason.FOUR_OF_FIVE -> "4 убытка из 5, отрицательная сумма"
            s.gate==Gate.BLOCKED -> "Серия убытков"
            s.gate==Gate.WATCH -> "Под наблюдением"
            s.reason==GateReason.RECOVERED -> "Восстановлен"
            else -> "Допущен"
        }
        CoreFrame(Modifier.fillMaxWidth()) { Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
            Text("${k.asset} · ${k.timeframeMs/60000}m · ${k.side}",style=MaterialTheme.typography.titleMedium)
            Text("${k.setup} / ${k.phase} · ${k.version}")
            Text("$reason · ${if(r.route==OutcomeMode.SHADOW) "скрытый контроль" else "рабочий поток"}")
            Text("Сверенных модельных сделок: ${r.total} · серия R: ${"%.2f".format(s.working.sumOf { it.netR })} · контроль R: ${"%.2f".format(s.shadow.sumOf { it.netR })}")
            s.blockedAt?.let { Text("Минимум до: ${java.util.Date(it+r.policy.config.minBlockMs)}") }
            OutlinedButton(onClick={action { manager.disable(k,!r.control.disabled) }},enabled=!busy) { Text(if(r.control.disabled) "Включить методику" else "Отключить методику") }
            var confirm by remember(k) { mutableStateOf(false) }
            OutlinedButton(onClick={confirm=true},enabled=!busy) { Text("Сбросить серию") }
            if(confirm) AlertDialog(onDismissRequest={confirm=false},title={Text("Сбросить серию?")},text={Text("История сохранится. Фильтр начнёт новую серию с будущих завершённых результатов. Ручное отключение останется.")},confirmButton={TextButton(onClick={confirm=false;action { manager.reset(k) }}) { Text("Сбросить") }},dismissButton={TextButton(onClick={confirm=false}){Text("Отмена")}})
        } }
    }
}
@Composable private fun StepSetting(title:String,value:Int,min:Int,max:Int,enabled:Boolean,change:(Int)->Unit) {
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
        Text(title,Modifier.weight(1f))
        TextButton(onClick={change(value-1)},enabled=enabled && value>min) { Text("−") }
        Text(value.toString(),Modifier.padding(top=12.dp))
        TextButton(onClick={change(value+1)},enabled=enabled && value<max) { Text("+") }
    }
}
