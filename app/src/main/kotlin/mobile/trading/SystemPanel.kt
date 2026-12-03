package mobile.trading

import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*

@Composable internal fun MonitorPanel(runtime:TradingRuntime){
    val s by runtime.status.collectAsState()
    val context=LocalContext.current
    Card(Modifier.fillMaxWidth()){
        Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically){
                Text("Фоновое наблюдение",style=MaterialTheme.typography.titleMedium,modifier=Modifier.weight(1f))
                StatusPill(if(s.running)"Активно" else if(s.busy)"Запуск" else "Остановлено",if(s.running)Positive else Amber)
            }
            Text(s.detail,style=MaterialTheme.typography.bodySmall)
            if(s.running||s.busy) OutlinedButton(onClick={runtime.stop()},enabled=s.running){Text("Остановить")} else Button(onClick={(context as? ComponentActivity)?.let{runtime.startIfIdle(it)}}){Text("Запустить")}
            Text("Android 15+: системный лимит dataSync — до 6 часов за 24 ч в фоне. После принудительной остановки нужен запуск из приложения.",style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
@Composable internal fun SystemPanel(runtime:TradingRuntime){
    val context=LocalContext.current
    val scope=rememberCoroutineScope()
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
    MonitorPanel(runtime)
    Card(Modifier.fillMaxWidth()){
        Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
            Text("Уведомления",style=MaterialTheme.typography.titleMedium)
            Text("Новые рабочие прогнозы, вход, TP1–TP3, завершение, открытие и закрытие виртуальных позиций. Нажатие открывает карточку прогноза.")
            if(Build.VERSION.SDK_INT>=33&&!permitted) Button(onClick={permission.launch(android.Manifest.permission.POST_NOTIFICATIONS)}){Text("Разрешить уведомления")}
            OutlinedButton(onClick={context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE,context.packageName))}){Text("Каналы уведомлений")}
        }
    }
    Card(Modifier.fillMaxWidth()){
        Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
            Text("Резервная копия",style=MaterialTheme.typography.titleMedium)
            Text("ZIP: проверенный снимок SQLite, прогнозы, фильтр, виртуальные счета, настройки риска и плеча, избранные активы и SHA-256. Файл сохраняется в выбранное место.")
            Text("Экспорт доступен сейчас. Импорт архива пока не реализован; копия не зашифрована.",style=MaterialTheme.typography.bodySmall)
            Button(onClick={export.launch("trading-core-${System.currentTimeMillis()}.zip")},enabled=!busy){Text("Создать резервную копию")}
            if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
            message?.let{Text(it)}
        }
    }
}
