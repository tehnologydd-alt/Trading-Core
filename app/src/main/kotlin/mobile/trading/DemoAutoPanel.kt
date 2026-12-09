package mobile.trading
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*

@Composable internal fun DemoAutoPanel():Boolean{
    val context=LocalContext.current.applicationContext
    val store=remember{DemoAutoStore(context)}
    val runtime=remember{TradingRuntime.get(context)}
    val monitor by runtime.status.collectAsState()
    val observed by runtime.demoObserver.state.collectAsState()
    val privateStatus by runtime.demoObserver.privateStatus.collectAsState()
    var enabled by remember{mutableStateOf(store.enabled())}
    var handoff by remember{mutableStateOf(store.handoffEnabled())}
    var confirmHandoff by remember{mutableStateOf(false)}
    var active by remember{mutableStateOf(store.active())}
    var status by remember{mutableStateOf(store.status())}
    var cycles by remember{mutableStateOf(store.states())}
    var confirm by remember{mutableStateOf(false)}
    var error by remember{mutableStateOf<String?>(null)}
    val scope=rememberCoroutineScope()
    LaunchedEffect(Unit){while(true){enabled=store.enabled();handoff=store.handoffEnabled();active=store.active();status=store.status();cycles=store.states();delay(1000)}}
    fun change(v:Boolean){scope.launch{try{withContext(Dispatchers.IO){store.enable(v)};enabled=v;error=null}catch(e:CancellationException){throw e}catch(e:Exception){error=e.message?:"Ошибка настройки"}}}
    fun changeHandoff(v:Boolean){scope.launch{try{withContext(Dispatchers.IO){store.enableHandoff(v)};handoff=v;error=null}catch(e:CancellationException){throw e}catch(e:Exception){error=e.message?:"Ошибка настройки перехвата"}}}
    CoreFrame(Modifier.fillMaxWidth()){
        Column(Modifier.padding(14.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween){
                Column(Modifier.weight(1f)){Text("Управление торговлей",style=MaterialTheme.typography.titleMedium);Text("Автоматические входы",style=MaterialTheme.typography.labelMedium);Text(if(enabled)"Включены" else "Остановлены",color=if(enabled)Positive else MaterialTheme.colorScheme.onSurfaceVariant,style=MaterialTheme.typography.labelSmall)}
                Switch(checked=enabled,onCheckedChange={v->if(v)confirm=true else change(false)})
            }
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween){
                Text("Перехват ручной позиции DEMO",modifier=Modifier.weight(1f),style=MaterialTheme.typography.bodyMedium)
                Switch(checked=handoff,onCheckedChange={v->if(v)confirmHandoff=true else changeHandoff(false)})
            }
            Text("Только существующая тестовая позиция без сторонних ордеров и с одним подходящим прогнозом; новые входы этим переключателем не включаются.",style=MaterialTheme.typography.labelSmall)
            Text(status,color=if(active)Amber else MaterialTheme.colorScheme.onSurfaceVariant)
            Text("Активные циклы: "+cycles.count{it.optString("phase")!="DONE"}+" / 3",style=MaterialTheme.typography.labelMedium)
            observed.snapshot?.let{s->Text("Binance: "+s.positions.size+" открытых позиций · "+java.util.Date(s.received),style=MaterialTheme.typography.labelSmall)}
            Text(privateStatus,style=MaterialTheme.typography.labelSmall)
            observed.error?.let{Text("Сверка Binance: "+it,color=Amber,style=MaterialTheme.typography.labelSmall)}
            cycles.forEach{c->Text(c.optString("symbol")+" · "+(if(c.optBoolean("adopted"))"ПЕРЕХВАТ · " else "")+c.optString("phase"),style=MaterialTheme.typography.labelSmall);c.optString("lastError").takeIf{it.isNotBlank()}?.let{Text(it,color=Negative,style=MaterialTheme.typography.labelSmall)}}
            Text(if(monitor.running)"Фоновый сервис активен" else "Запустите наблюдение на Обзоре",color=if(monitor.running)Positive else Amber)
            Text("Автоматическое сопровождение · TP, SL и ступенчатая защита",style=MaterialTheme.typography.labelMedium)
            Text("Фильтр качества · тестовый контур без порога",style=MaterialTheme.typography.labelSmall,color=CoreLightBlue)
            Text("Выключение прекращает новые входы; текущий цикл продолжает сверку при работающем сервисе. При ошибке проверяйте позиции и ордера на самой DEMO-бирже.",style=MaterialTheme.typography.labelSmall)
            error?.let{Text(it,color=Negative)}
        }
    }
    if(confirm)AlertDialog(onDismissRequest={confirm=false},title={Text("Включить автоматический DEMO?")},text={Text("Только тестовый сервер Binance. Используйте отдельный тестовый счёт без сторонних позиций и ордеров. Автоматически будут отправляться новые ордера по рабочим прогнозам. Реальные средства не используются.")},confirmButton={TextButton(onClick={confirm=false;change(true)}){Text("Включить DEMO")}},dismissButton={TextButton(onClick={confirm=false}){Text("Отмена")}})
    if(confirmHandoff)AlertDialog(onDismissRequest={confirmHandoff=false},title={Text("Перехват DEMO?")},text={Text("Только тестовый счёт. Если обнаружена одна открытая позиция с подтверждённым входом и подходящим прогнозом, приложение установит SL и цели, не отправляя новый вход и не меняя плечо. При выключении уже принятый цикл продолжит сопровождение.")},confirmButton={TextButton(onClick={confirmHandoff=false;changeHandoff(true)}){Text("Включить перехват")}},dismissButton={TextButton(onClick={confirmHandoff=false}){Text("Отмена")}})
    return enabled||active
}
