package mobile.trading

import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.clickable
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*

internal fun android.content.Context.monitorActivity():ComponentActivity?{
    var c:android.content.Context=this
    while(c is android.content.ContextWrapper){
        if(c is ComponentActivity)return c
        val next=c.baseContext;if(next===c)break;c=next
    }
    return c as? ComponentActivity
}
@Composable internal fun MonitorPanel(runtime:TradingRuntime,initiallyExpanded:Boolean=false){
    val s by runtime.status.collectAsState()
    val context=LocalContext.current
    var expanded by rememberSaveable{mutableStateOf(initiallyExpanded)}
    CoreFrame(Modifier.fillMaxWidth()){
        Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
            Row(Modifier.fillMaxWidth().clickable{expanded=!expanded}.heightIn(min=44.dp),horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically){
                TradeGlyph("timeline")
                Spacer(Modifier.width(7.dp))
                Text("Фоновое наблюдение",style=MaterialTheme.typography.titleMedium,modifier=Modifier.weight(1f))
                StatusPill(if(s.running)"Активно" else if(s.busy)"Запуск" else "Остановлено",if(s.running)Positive else Amber)
                Text(if(expanded)"⌃" else "⌄",Modifier.padding(start=6.dp),color=CoreLightBlue,style=MaterialTheme.typography.titleMedium)
            }
            if(expanded){
            Text(s.detail,style=MaterialTheme.typography.bodySmall)
            if(s.running)runtime.lastStopReason()?.let{r->Text("Предыдущая остановка: "+r+" · "+java.text.SimpleDateFormat("dd.MM.yyyy HH:mm:ss",java.util.Locale.getDefault()).format(java.util.Date(runtime.lastStopTime())),style=MaterialTheme.typography.labelSmall)}
            if(s.running||s.busy) OutlinedButton(onClick={runtime.stop()},enabled=s.running){Text("Остановить")} else Button(onClick={context.monitorActivity()?.let{runtime.startIfIdle(it)}}){Text("Запустить")}
            Text("Остановка запрещает новые входы LIVE; активные циклы продолжают сопровождаться до завершения. Android 15+: dataSync — до 6 часов за 24 ч в фоне. При открытии приложения активные циклы восстанавливаются, авто LIVE остаётся выключенным после перезапуска.",style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
            }else if(!s.running)Text(s.detail,style=MaterialTheme.typography.labelSmall,color=Amber)
        }
    }
}
@Composable internal fun SystemPanel(runtime:TradingRuntime){
    val context=LocalContext.current
    val scope=rememberCoroutineScope()
    val monitor by runtime.status.collectAsState()
    var restoreUri by remember{mutableStateOf<android.net.Uri?>(null)}
    var busy by remember{mutableStateOf(false)}
    var message by remember{mutableStateOf<String?>(null)}
    var permitted by remember{mutableStateOf(Build.VERSION.SDK_INT<33||context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)==PackageManager.PERMISSION_GRANTED)}
    val permission=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()){permitted=it}
    val export=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")){uri->
        if(uri!=null){
            busy=true;message=null
            scope.launch{
                try{val bytes=LocalBackup.export(runtime,uri);message="Копия создана и проверена · ${bytes/1024} КиБ SQLite"}
                catch(e:CancellationException){throw e}
                catch(e:Exception){message="Ошибка копирования: "+(e.message?:e.javaClass.simpleName)}
                finally{busy=false}
            }
        }
    }
    val importFile=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->restoreUri=uri}
    restoreUri?.let{uri->
        AlertDialog(onDismissRequest={restoreUri=null},title={Text("Восстановить резервную копию?")},text={Text("Текущая локальная история и настройки будут заменены архивом. Сначала сохраните копию текущих данных. Автовход будет отключён.")},confirmButton={TextButton(onClick={
            restoreUri=null;busy=true;message=null
            scope.launch{
                try{LocalBackup.restore(runtime,uri);message="Архив восстановлен. Проверьте баланс и настройки перед запуском."}
                catch(e:CancellationException){throw e}
                catch(e:Exception){message="Ошибка восстановления: "+(e.message?:e.javaClass.simpleName)}
                finally{busy=false}
            }
        }){Text("Восстановить")}},dismissButton={TextButton(onClick={restoreUri=null}){Text("Отмена")}})
    }
    MonitorPanel(runtime,initiallyExpanded=true)
    CoreDetails("Уведомления","Выбор отдельных уведомлений — в разделе «Настройки → Уведомления».")
    CoreFrame(Modifier.fillMaxWidth()){
        Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
            Row(horizontalArrangement=Arrangement.spacedBy(8.dp),verticalAlignment=Alignment.CenterVertically){TradeGlyph("layers");Text("Резервная копия",style=MaterialTheme.typography.titleMedium)}
            Text("ZIP: девять баз VIRTUAL, DEMO и LIVE, прогнозы, исполнения, расчёты, завершённые циклы, риск, плечо и избранное. API-ключи не входят. SHA-256 для каждой части.")
            Text("Для полной копии и восстановления завершите управляемые DEMO/LIVE-циклы и остановите наблюдение. Копия не зашифрована.",style=MaterialTheme.typography.bodySmall)
            val recovery=FullBackup.blocked(runtime.context)
            if(recovery){Text("Прервано восстановление. Запуск наблюдения заблокирован.",color=Negative)
                Button(onClick={busy=true;scope.launch{try{FullBackup.recover(runtime);message="Откат завершён"}catch(e:Exception){message=e.message}finally{busy=false}}},enabled=!busy&&!monitor.running&&!monitor.busy){Text("Восстановить данные до импорта")}
            }
            Button(onClick={export.launch("trading-core-${System.currentTimeMillis()}.zip")},enabled=!busy&&!recovery&&!monitor.running&&!monitor.busy&&!runtime.wantsMonitoring()){Text("Создать резервную копию")}
            OutlinedButton(onClick={importFile.launch(arrayOf("application/zip","application/octet-stream"))},enabled=!busy&&!recovery&&!monitor.running&&!monitor.busy&&!runtime.wantsMonitoring()){Text("Восстановить из копии")}
            if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
            message?.let{Text(it)}
        }
    }
}
