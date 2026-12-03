package mobile.trading

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import java.util.Date
import core.AccountEnvironment

@Composable internal fun DemoPanel(environment:AccountEnvironment=AccountEnvironment.DEMO,favorites:List<String> = listOf("BTCUSDT")){
    val mode=environment.name
    val live=environment==AccountEnvironment.LIVE
    val context=LocalContext.current
    val vault=remember(environment){DemoVault(context.applicationContext,environment)}
    val client=remember(environment){DemoClient(environment)}
    var configured by remember{mutableStateOf(vault.exists())}
    var api by remember{mutableStateOf("")}
    var secret by remember{mutableStateOf("")}
    var snapshot by remember{mutableStateOf<DemoSnapshot?>(null)}
    var error by remember{mutableStateOf<String?>(null)}
    var busy by remember{mutableStateOf(false)}
    var autoRefresh by remember{mutableStateOf(true)}
    var refreshRequest by remember{mutableIntStateOf(0)}
    var stale by remember{mutableStateOf(false)}
    val scope=rememberCoroutineScope()
    val runtime=remember{TradingRuntime.get(context.applicationContext)}
    val observed by runtime.demoObserver.state.collectAsState()
    var accountFingerprint by remember{mutableStateOf("")}
    var cycles by remember{mutableStateOf<List<org.json.JSONObject>>(emptyList())}
    LaunchedEffect(live,configured){if(!live&&configured){while(true){cycles=DemoAutoStore(context).states();delay(1000)}}}
    // One sequential refresh loop, cancelled when DEMO leaves composition.
    LaunchedEffect(configured,autoRefresh,refreshRequest){
        if(!configured)return@LaunchedEffect
        var retry=5000L
        do{
            busy=true
            try{
                val pair=withContext(Dispatchers.IO){vault.read()}
                try{snapshot=client.snapshot(pair.first,pair.second);accountFingerprint=demoFingerprint(pair.first)}finally{pair.second.fill(0)}
                error=null;stale=false;retry=5000L
            }catch(e:CancellationException){throw e}
            catch(e:Exception){
                stale=true
                error=if(e is IllegalStateException)e.message?:"Ошибка $mode" else "Ошибка $mode: "+e.javaClass.simpleName
                retry=(retry*2).coerceAtMost(60_000L)
            }finally{busy=false}
            if(autoRefresh)delay(retry)
        }while(autoRefresh && isActive)
    }
    SectionHeading("Binance $mode",if(live)"USDⓈ-M Futures · реальный счёт · только чтение" else "USDⓈ-M Futures · ручное тестовое исполнение")
    Card(Modifier.fillMaxWidth()){
        Column(Modifier.padding(14.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
            StatusPill(if(stale)"Данные устарели" else if(snapshot!=null)"Снимок получен" else if(busy)"Подключение" else if(configured)"Ключ сохранён" else "Не подключён",if(snapshot!=null&&!stale)Positive else Amber)
            Text(if(live)"Используйте отдельный HMAC API-ключ реального счёта с разрешением чтения, без вывода средств и торговых разрешений. LIVE пока не выставляет ордера." else "Вводите только HMAC API-ключи тестового счёта Binance.")
            Text("Хранение на телефоне с Android Keystore. Ключи не включаются в архив Trading Core.")
            if(!configured){
                OutlinedTextField(api,{api=it},label={Text("$mode API key")},singleLine=true,visualTransformation=PasswordVisualTransformation(),modifier=Modifier.fillMaxWidth(),enabled=!busy)
                OutlinedTextField(secret,{secret=it},label={Text("$mode secret key")},singleLine=true,visualTransformation=PasswordVisualTransformation(),modifier=Modifier.fillMaxWidth(),enabled=!busy)
                Button(enabled=!busy&&api.isNotBlank()&&secret.isNotBlank(),onClick={
                    val key=api.trim();val token=secret.trim();busy=true;error=null
                    scope.launch{
                        val bytes=token.toByteArray(Charsets.UTF_8)
                        try{
                            val data=client.snapshot(key,bytes)
                            withContext(Dispatchers.IO){vault.save(key,token)}
                            snapshot=data;accountFingerprint=demoFingerprint(key);stale=false;api="";secret="";configured=true
                        }catch(e:CancellationException){throw e}
                        catch(e:Exception){error=if(e is IllegalStateException)e.message?:"Ошибка $mode" else "Ошибка $mode: "+e.javaClass.simpleName}
                        finally{bytes.fill(0);busy=false}
                    }
                }){Text("Проверить и подключить")}
            }else{
                Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    Button(onClick={refreshRequest++},enabled=!busy){Text("Обновить")}
                    OutlinedButton(onClick={busy=true;scope.launch{
                        try{withContext(Dispatchers.IO){synchronized(DemoExecutionLock){if(!live){val a=DemoAutoStore(context);check(!a.enabled()&&!a.active()){"Сначала завершите авто DEMO"}};vault.clear()}};configured=false;snapshot=null;error=null;stale=false}
                        catch(e:CancellationException){throw e}
                        catch(e:Exception){error=e.message?:"Не удалось удалить ключ"}
                        finally{busy=false}
                    }},enabled=!busy){Text("Отключить")}
                }
            }
            if(configured){Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){Text("Автообновление · 5 сек",modifier=Modifier.weight(1f));Switch(checked=autoRefresh,onCheckedChange={autoRefresh=it},enabled=!busy)}}
            if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
            error?.let{Text(it,color=MaterialTheme.colorScheme.error)}
        }
    }
    if(!live && configured) {
        val automatic=DemoAutoPanel()
        val unknown=snapshot?.positions.orEmpty().any{p->snapshot?.let{observedOwner(p,it,cycles,accountFingerprint)}==null}
        if(!automatic&&!unknown)DemoExecutionPanel(favorites,onUpdated={refreshRequest++})
        val assets=(favorites+DemoAutoStore(context).states().map{it.optString("symbol")}+snapshot?.positions.orEmpty().map{it.symbol}+snapshot?.orders.orEmpty().map{it.symbol}).filter{it.matches(Regex("[A-Z0-9]{1,20}USDT"))}.distinct().take(10)
        DemoJournalPanel(assets)
    }
    val displayed=if(!live&&configured&&accountFingerprint.isNotBlank()&&observed.account==accountFingerprint&&(observed.snapshot?.received?:0)>(snapshot?.received?:0))observed.snapshot else snapshot
    displayed?.let{s->
        Card(Modifier.fillMaxWidth()){
            Column(Modifier.padding(14.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
                Text("$mode · баланс USDT",style=MaterialTheme.typography.titleMedium)
                Text(s.wallet,style=MaterialTheme.typography.headlineMedium)
                Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){MetricTile("Доступно",s.available,Modifier.weight(1f));MetricTile("Плавающий P&L",s.pnl,Modifier.weight(1f))}
                Text((if(stale)"Последние сохранённые данные: " else "Последний снимок: ")+Date(s.received).toString(),style=MaterialTheme.typography.bodySmall,color=if(stale)Amber else MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        SectionHeading("Позиции · ${s.positions.size}",if(live)"Все активы реального счёта" else "Все активы тестового счёта")
        if(s.positions.isEmpty())Text(if(stale||System.currentTimeMillis()-s.received>30_000) "Последний снимок без позиций · требуется обновление" else "Открытых позиций нет")
        s.positions.forEach{p->Card(Modifier.fillMaxWidth()){Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(4.dp)){
            Text("${p.symbol} · ${p.side}",style=MaterialTheme.typography.titleMedium)
            if(!live){
                val owner=observedOwner(p,s,cycles,accountFingerprint)
                Text(if(owner!=null)"Связанный DEMO-цикл · "+owner.optString("phase") else "Позиция Binance · связь с циклом не подтверждена",color=if(owner!=null)Positive else Amber,style=MaterialTheme.typography.labelMedium)
                val opposite=if(p.side=="LONG")"SELL" else "BUY"
                val sl=s.conditionalOrders?.filter{it.symbol==p.symbol&&it.side==opposite&&it.positionSide==p.positionSide&&it.type=="STOP_MARKET"&&(it.closePosition||it.reduceOnly)}
                Text(if(sl==null)"SL: не удалось проверить" else if(sl.isEmpty())"SL: не подтверждён" else "SL на бирже: "+sl.joinToString{it.price},color=if(!sl.isNullOrEmpty())Positive else Amber,style=MaterialTheme.typography.bodySmall)
                if(owner==null)Text("Наблюдение по данным Binance; исходные ордера не изменяются. Новые автоматические входы блокируются до сверки.",style=MaterialTheme.typography.bodySmall,color=Amber)
            }
            Text("Объём ${p.amount} · вход ${p.entry}")
            Text("Mark ${p.mark} · P&L ${p.pnl} USDT")
            Text("Ликвидация ${p.liquidation}")
        }}}
        SectionHeading("Обычные ордера · ${s.orders.size}","Данные Binance $mode")
        if(s.orders.isEmpty())Text("Нет открытых ордеров")
        s.orders.forEach{DemoOrderCard(it)}
        SectionHeading("Условные ордера","TP/SL и другие algo-ордера")
        if(s.conditionalOrders==null)Text(s.conditionalError?:"Не проверены",color=Amber)
        else if(s.conditionalOrders.isEmpty())Text("Нет открытых условных ордеров")
        else s.conditionalOrders.forEach{DemoOrderCard(it)}
    }
    Text("$mode обновляется последовательно каждые 5 секунд после успешного запроса, при ошибках — с паузой до 60 секунд. Автообновление работает на открытом экране $mode. Данные не смешиваются с виртуальной статистикой. ${if(live)"Отправка ордеров LIVE отключена." else "DEMO: автоматический тестовый контур или ручная проверка при выключенной автоматике."} Virtual продолжает работать независимо.",style=MaterialTheme.typography.bodySmall)
}
@Composable private fun DemoOrderCard(o:DemoOrder){
    Card(Modifier.fillMaxWidth()){Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(4.dp)){
        Text("${o.symbol} · ${o.side} · ${o.type}",style=MaterialTheme.typography.titleMedium)
        Text("Цена/триггер ${o.price} · объём ${o.quantity}")
        Text("ID ${o.id} · ${o.status}",style=MaterialTheme.typography.bodySmall)
    }}
}
