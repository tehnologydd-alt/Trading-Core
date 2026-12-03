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
    var enabled by remember{mutableStateOf(store.enabled())}
    var active by remember{mutableStateOf(store.active())}
    var status by remember{mutableStateOf(store.status())}
    var cycle by remember{mutableStateOf(store.state()?.optString("phase"))}
    var confirm by remember{mutableStateOf(false)}
    var error by remember{mutableStateOf<String?>(null)}
    val scope=rememberCoroutineScope()
    LaunchedEffect(Unit){while(true){enabled=store.enabled();active=store.active();status=store.status();cycle=store.state()?.optString("phase");delay(1000)}}
    fun change(v:Boolean){scope.launch{try{withContext(Dispatchers.IO){store.enable(v)};enabled=v;error=null}catch(e:CancellationException){throw e}catch(e:Exception){error=e.message?:"Ошибка настройки"}}}
    Card(Modifier.fillMaxWidth()){
        Column(Modifier.padding(14.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween){
                Text("Авто DEMO",style=MaterialTheme.typography.titleMedium)
                Switch(checked=enabled,onCheckedChange={v->if(v)confirm=true else change(false)})
            }
            Text(status,color=if(active)Amber else MaterialTheme.colorScheme.onSurfaceVariant)
            cycle?.let{Text("Стадия: "+it,style=MaterialTheme.typography.labelSmall)}
            Text(if(monitor.running)"Фоновый сервис активен" else "Запустите наблюдение на Обзоре",color=if(monitor.running)Positive else Amber)
            Text("Тестовый пилот: один цикл на пустом One-way DEMO счёте. IOC вход, биржевой SL, до трёх reduce-only целей. Плечо, маржа, риск и дневной лимит берутся из настроек риска. После подтверждённого TP1 перенос SL с оценкой комиссий; исходный стоп сохраняется до подтверждения нового. Пока один цикл.",style=MaterialTheme.typography.bodySmall)
            Text("Выключение прекращает новые входы; текущий цикл продолжает сверку при работающем сервисе. При ошибке проверяйте позиции и ордера на самой DEMO-бирже.",style=MaterialTheme.typography.labelSmall)
            error?.let{Text(it,color=Negative)}
        }
    }
    if(confirm)AlertDialog(onDismissRequest={confirm=false},title={Text("Включить автоматический DEMO?")},text={Text("Только тестовый сервер Binance. Используйте отдельный пустой тестовый счёт. Автоматически будут отправляться новые ордера по рабочим прогнозам. Реальные средства не используются.")},confirmButton={TextButton(onClick={confirm=false;change(true)}){Text("Включить DEMO")}},dismissButton={TextButton(onClick={confirm=false}){Text("Отмена")}})
    return enabled||active
}
