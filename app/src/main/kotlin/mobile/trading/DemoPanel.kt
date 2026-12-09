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
import core.LiveCycleRecord

@Composable internal fun DemoPanel(environment:AccountEnvironment=AccountEnvironment.DEMO,favorites:List<String> = listOf("BTCUSDT"),page:String="control",externalRefresh:Int=0,onPage:(String)->Unit={}){
    val mode=environment.name
    val live=environment==AccountEnvironment.LIVE
    val context=LocalContext.current
    val vault=remember(environment){DemoVault(context.applicationContext,environment)}
    val client=remember(environment){DemoClient(environment)}
    var configured by remember{mutableStateOf(vault.exists())}
    var api by remember{mutableStateOf("")}
    var secret by remember{mutableStateOf("")}
    var rsa by remember(environment){mutableStateOf(live&&vault.authentication()=="RSA")}
    var publicPem by remember{mutableStateOf("")}
    var snapshot by remember{mutableStateOf<DemoSnapshot?>(null)}
    var error by remember{mutableStateOf<String?>(null)}
    var busy by remember{mutableStateOf(false)}
    var autoRefresh by remember{mutableStateOf(true)}
    var refreshRequest by remember{mutableIntStateOf(0)}
    var stale by remember{mutableStateOf(false)}
    val scope=rememberCoroutineScope()
    val runtime=remember{TradingRuntime.get(context.applicationContext)}
    val observer=if(live)runtime.liveObserver else runtime.demoObserver
    val observed by observer.state.collectAsState()
    val monitor by runtime.status.collectAsState()
    val marketStatus by (if(live)runtime.portfolio else runtime.demoPortfolio).status.collectAsState()
    val privateStatus by observer.privateStatus.collectAsState()
    val demoBook by observer.book.state.collectAsState()
    val screenBook=remember(environment){ExchangeBookStream(environment)}
    val screenQuotes by screenBook.state.collectAsState()
    var accountFingerprint by remember{mutableStateOf("")}
    var cycles by remember{mutableStateOf<List<org.json.JSONObject>>(emptyList())}
    var liveCycles by remember{mutableStateOf<List<LiveCycleRecord>>(emptyList())}
    LaunchedEffect(live,configured,accountFingerprint){
        liveCycles=emptyList()
        if(live&&configured&&accountFingerprint.isNotBlank())while(true){
            liveCycles=withContext(Dispatchers.IO){runCatching{LiveCycleDb(context).use{it.active()}.filter{it.account==accountFingerprint}}.getOrDefault(emptyList())}
            delay(1000)
        }
    }
    LaunchedEffect(live,configured){if(!live&&configured){while(true){cycles=DemoAutoStore(context).states();delay(1000)}}}
    // One sequential refresh loop, cancelled when DEMO leaves composition.
    LaunchedEffect(configured,autoRefresh,refreshRequest,externalRefresh){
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
    val displayed=if(configured&&accountFingerprint.isNotBlank()&&observed.account==accountFingerprint&&(observed.snapshot?.received?:0)>(snapshot?.received?:0))observed.snapshot else snapshot
    val visualStale=stale||(displayed?.let{System.currentTimeMillis()-it.received !in 0..30_000}?:true)
    val riskStore=remember(environment){if(live)LivePreparationStore(context).risk else DemoRiskStore(context.applicationContext,{core.PaperManager(runtime.ledger).risk()})}
    val (profile,minimum)=rememberTradingProfile(mode,runtime.ledger){check(live||configured);riskStore.read()}
    val useServiceBook=monitor.running&&observed.account==accountFingerprint&&accountFingerprint.isNotBlank()
    val bookSymbols=if(configured&&autoRefresh&&!useServiceBook)displayed?.positions.orEmpty().map{it.symbol}.distinct().sorted().take(20).toSet()else emptySet()
    LaunchedEffect(environment,bookSymbols){screenBook.run(bookSymbols)}
    val bookState=if(useServiceBook)demoBook else screenQuotes
    val unknown=snapshot?.positions.orEmpty().any{p->snapshot?.let{observedOwner(p,it,cycles,accountFingerprint)}==null}
    val assets=(favorites+cycles.map{it.optString("symbol")}+snapshot?.positions.orEmpty().map{it.symbol}+snapshot?.orders.orEmpty().map{it.symbol}).filter{it.matches(Regex("[A-Z0-9]{1,20}USDT"))}.distinct().take(10)
    val a=displayed
    val margin=a?.positions?.map{it.initialMargin.toDoubleOrNull()}?.let{v->if(v.all{it!=null})v.filterNotNull().sum() else null}
    val pnl=a?.pnl?.toDoubleOrNull()
    var orderTab by remember(environment){mutableStateOf("positions")}
    var selectedPosition by remember(environment){mutableStateOf<String?>(null)}
    if(page=="control"){
        TradingCapital(mode,a?.wallet?.toDoubleOrNull(),a?.available?.toDoubleOrNull(),margin,pnl,visualStale)
        if(!configured)TradingCard("Подключение Binance","wallet"){Text("Счёт не подключён",color=Amber);Button(onClick={onPage("system")},modifier=Modifier.fillMaxWidth()){Text("Подключить счёт")}}
        if(live)LivePreparationPanel(displayed,visualStale,if(configured)accountFingerprint else "",page){onPage("settings")}
        else if(configured)DemoAutoPanel()
        TradingProfile(mode,profile,a?.positions?.size,minimum){onPage("settings")}
        TradingCard("Открытые позиции","wallet"){
            if(a==null||a.positions.isEmpty())Text(if(a==null)"Нет снимка счёта" else "Нет открытых позиций",style=MaterialTheme.typography.bodySmall)
            a?.positions.orEmpty().forEach{p->TradingPositionSummary(p.symbol,p.side,p.leverage.ifBlank{"—"},p.initialMargin.toDoubleOrNull(),p.pnl.toDoubleOrNull()?.takeUnless{visualStale},null,null){selectedPosition=p.symbol;orderTab="positions";onPage("positions")}}
            OutlinedButton(onClick={orderTab="positions";onPage("positions")},modifier=Modifier.fillMaxWidth()){Text("Все позиции и ордера  ›")}
        }
        if(visualStale&&error!=null)Text(error.orEmpty(),color=Amber,style=MaterialTheme.typography.labelSmall)
    }
    if(page=="settings"){
        if(live)LivePreparationPanel(displayed,visualStale,if(configured)accountFingerprint else "",page)
        else if(configured)DemoRiskPanel(riskStore,"DEMO",displayed,visualStale)
        else Text("Подключите DEMO для настройки сделок",color=Amber)
    }
    if(page=="system"){
        TradingReadiness(listOf("Фоновое наблюдение" to monitor.running,"Локальное хранилище" to (profile!=null),"Рыночные цены" to marketStatus.values.any{it.price!=null},"Стакан" to bookState.quotes.isNotEmpty(),"Авторизация Binance" to (configured&&a!=null&&!visualStale),"Сверка позиций" to a?.let{!visualStale&&it.conditionalOrders!=null}))
    SectionHeading("Binance $mode",if(live)"USDⓈ-M Futures · реальный счёт" else "USDⓈ-M Futures · тестовое исполнение")
    CoreFrame(Modifier.fillMaxWidth()){
        Column(Modifier.padding(14.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
            StatusPill(if(stale)"Данные устарели" else if(snapshot!=null)"Снимок получен" else if(busy)"Подключение" else if(configured)"Ключ сохранён" else "Не подключён",if(snapshot!=null&&!stale)Positive else Amber)
            Text(if(live)"Авторизация LIVE: HMAC или самостоятельно созданный RSA. Доступ к Futures должен быть разрешён в Binance. Реальные входы включаются отдельно." else "Вводите только HMAC API-ключи тестового счёта Binance.")
            Text("Хранение на телефоне с Android Keystore. Ключи не включаются в архив Trading Core.")
            if(!configured){
                if(live){
                    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                        FilterChip(selected=!rsa,onClick={rsa=false;secret=""},label={Text("HMAC")},enabled=!busy)
                        FilterChip(selected=rsa,onClick={rsa=true;secret=""},label={Text("RSA")},enabled=!busy)
                    }
                    if(rsa){
                        Text("RSA 2048 · закрытый ключ не экспортируется из Android Keystore.",style=MaterialTheme.typography.bodySmall)
                        OutlinedButton(enabled=!busy,onClick={busy=true;error=null;scope.launch{
                            try{publicPem=withContext(Dispatchers.IO){BinanceSigning.publicPem()}}
                            catch(e:CancellationException){throw e}
                            catch(e:Exception){error="RSA: "+e.javaClass.simpleName}
                            finally{busy=false}
                        }}){Text(if(publicPem.isBlank())"Создать / получить открытый RSA ключ" else "Показать открытый ключ")}
                        if(publicPem.isNotBlank()){
                            androidx.compose.foundation.text.selection.SelectionContainer{Text(publicPem,style=MaterialTheme.typography.bodySmall)}
                            OutlinedButton(onClick={
                                val clipboard=context.getSystemService(android.content.ClipboardManager::class.java)
                                clipboard.setPrimaryClip(android.content.ClipData.newPlainText("RSA public key",publicPem))
                            }){Text("Копировать открытый ключ")}
                            Text("Binance → API Management → Self-generated API key → вставьте открытый ключ. Полученный API key введите ниже.",style=MaterialTheme.typography.bodySmall)
                        }
                        Text("Для торговли без VPN проверьте в Binance Enable Futures и Unrestricted IP Access. Не включайте вывод средств.",style=MaterialTheme.typography.bodySmall)
                    }
                }
                OutlinedTextField(api,{api=it},label={Text("$mode API key")},singleLine=true,visualTransformation=PasswordVisualTransformation(),modifier=Modifier.fillMaxWidth(),enabled=!busy)
                if(!rsa)OutlinedTextField(secret,{secret=it},label={Text("$mode secret key")},singleLine=true,visualTransformation=PasswordVisualTransformation(),modifier=Modifier.fillMaxWidth(),enabled=!busy)
                Button(enabled=!busy&&api.isNotBlank()&&(if(rsa)publicPem.isNotBlank() else secret.isNotBlank()),onClick={
                    val key=api.trim();val useRsa=live&&rsa;val token=if(useRsa)BinanceSigning.RSA_REFERENCE else secret.trim();busy=true;error=null
                    scope.launch{
                        val bytes=token.toByteArray(Charsets.UTF_8)
                        try{
                            val data=client.snapshot(key,bytes)
                            withContext(Dispatchers.IO){
                                if(live)check(!LiveEntryControl.inFlight.value&&!LiveCycleDb(context).use{it.hasActive()}){"Сначала завершите активный цикл LIVE"}
                                if(useRsa)vault.saveRsa(key)else vault.save(key,token)
                            }
                            snapshot=data;accountFingerprint=demoFingerprint(key);stale=false;api="";secret="";configured=true
                        }catch(e:CancellationException){throw e}
                        catch(e:Exception){error=if(e is IllegalStateException)e.message?:"Ошибка $mode" else "Ошибка $mode: "+e.javaClass.simpleName}
                        finally{bytes.fill(0);busy=false}
                    }
                }){Text("Проверить и подключить")}
            }else{
                Text("Тип ключа: "+vault.authentication(),style=MaterialTheme.typography.labelMedium)
                Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    Button(onClick={refreshRequest++},enabled=!busy){Text("Обновить")}
                    OutlinedButton(onClick={busy=true;scope.launch{
                        try{withContext(Dispatchers.IO){synchronized(DemoExecutionLock){if(!live){val a=DemoAutoStore(context);check(!a.enabled()&&!a.handoffEnabled()&&!a.active()){"Сначала завершите авто DEMO"}}else {LiveEntryControl.disarm();check(!LiveEntryControl.inFlight.value&&!LiveCycleDb(context).use{it.hasActive()}){"Сначала завершите управляемый цикл LIVE"}};vault.clear()}};configured=false;snapshot=null;error=null;stale=false}
                        catch(e:CancellationException){throw e}
                        catch(e:Exception){error=e.message?:"Не удалось удалить ключ"}
                        finally{busy=false}
                    }},enabled=!busy){Text("Отключить")}
                }
            }
            if(configured){Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){Text("Автообновление · 5 сек",modifier=Modifier.weight(1f));Switch(checked=autoRefresh,onCheckedChange={autoRefresh=it},enabled=!busy)}}
            Box(Modifier.fillMaxWidth().height(4.dp)){if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())}
            Text(error?:" ",color=MaterialTheme.colorScheme.error,style=MaterialTheme.typography.labelSmall,minLines=2,maxLines=2,overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        }
    }

        if(configured){
            TradingCard("Связь с Binance","timeline"){
                TradingValue("Стакан",bookState.detail,Modifier.fillMaxWidth())
                Text(privateStatus,style=MaterialTheme.typography.labelSmall)
            }
            if(live)LivePreparationPanel(displayed,visualStale,accountFingerprint,page)
            else{
                val automatic=DemoAutoStore(context).let{it.enabled()||it.active()}
                if(!automatic&&!unknown)DemoExecutionPanel(favorites,onUpdated={refreshRequest++})
                else TradingCard("Ручной тест исполнения DEMO","target"){Text("Ручной тест недоступен при работающей автоматике или неподтверждённой позиции.",color=Amber,style=MaterialTheme.typography.bodySmall)}
            }
            DemoJournalPanel(assets,environment)
        }
    }
    if(page=="positions"){
        TradingPositionTotals(a?.positions?.size,margin,pnl,a?.positions?.map{it.pnl.toDoubleOrNull()}?.let{v->if(v.all{it!=null})v.count{(it?:0.0)>0} else null})
        CoreSegments(listOf("positions","orders","conditional"),orderTab,listOf("Позиции","Ордера","TP / SL")){orderTab=it}
    displayed?.let{s->
        if(orderTab=="positions"){
        CoreListSection("Позиции",if(live)"Реальный счёт" else "Тестовый счёт",s.positions.size,"wallet",
            if(s.positions.isEmpty())if(visualStale)"Последний снимок без позиций · требуется обновление" else "Открытых позиций нет" else if(visualStale)"Данные устарели · требуется обновление" else null,visualStale)
        s.positions.sortedByDescending{it.symbol==selectedPosition}.forEach{p->key(p.symbol,p.positionSide){
            val linked=if(live)liveCycles.singleOrNull{r->
                val c=r.state
                c.plan.symbol==p.symbol&&c.plan.side==(if(p.side=="LONG")"BUY" else "SELL")&&c.average?.compareTo(p.entry.toBigDecimalOrNull()?:java.math.BigDecimal.ZERO)==0&&
                    p.amount.toBigDecimalOrNull()?.abs()?.let{it<=c.filled}==true&&
                    (s.orders+s.conditionalOrders.orEmpty()).any{o->o.symbol==p.symbol&&o.clientId in (listOfNotNull(c.activeStop,c.pendingStop)+(0..2).map{c.child("t"+it)})}
            }?.state else null
            if(live&&linked==null){
                Text(if(visualStale)"LIVE · принадлежность позиции не проверена: снимок устарел" else "LIVE · связь с управляемым циклом не подтверждена. Автоматическое сопровождение этой позиции не подтверждено.",color=Amber,style=MaterialTheme.typography.labelSmall)
            }
            ExchangePositionCard(p,s,mode,if(live)null else observedOwner(p,s,cycles,accountFingerprint),stale||System.currentTimeMillis()-s.received>30_000,bookState.quotes[p.symbol],linked)
        }}
        if(live)LivePreparationPanel(displayed,visualStale,accountFingerprint,page)
        }
        if(orderTab=="orders"){
        CoreListSection("Обычные ордера","Binance $mode",s.orders.size,"layers",
            if(s.orders.isEmpty())if(visualStale)"Последний снимок без ордеров · требуется обновление" else "Нет открытых ордеров" else if(visualStale)"Данные устарели" else null,visualStale)
        s.orders.forEach{key(mode,it.symbol,it.id){DemoOrderCard(it)}}
        }
        if(orderTab=="conditional"){
        val conditional=s.conditionalOrders
        CoreListSection("Условные ордера","TP/SL и другие algo-ордера",conditional?.size,"target",
            when{conditional==null->s.conditionalError?:"Не проверены";conditional.isEmpty()->if(visualStale)"Последний снимок без условных ордеров · требуется обновление" else "Нет открытых условных ордеров";visualStale->"Данные устарели";else->null},visualStale||conditional==null)
        conditional?.forEach{key(mode,"algo",it.symbol,it.id){DemoOrderCard(it)}}
        }
    }
    if(displayed==null)CoreListSection("Позиции и ордера","Binance $mode",glyph="layers",empty=if(configured)"Ожидается снимок счёта" else "Подключите счёт для получения данных",warning=true)
    }
    if(page=="system")CoreDetails("Обновление и режим исполнения","$mode обновляется последовательно каждые 5 секунд после успешного запроса, при ошибках — с паузой до 60 секунд. Автообновление работает на открытом экране $mode. Данные не смешиваются с виртуальной статистикой. ${if(live)"Реальные заявки отправляются только после включения входов LIVE." else "DEMO: автоматический тестовый контур или ручная проверка при выключенной автоматике."} Virtual продолжает работать независимо.")
}
@Composable private fun DemoOrderCard(o:DemoOrder){
    CoreFrame(Modifier.fillMaxWidth()){Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(4.dp)){
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){Text(o.symbol,style=MaterialTheme.typography.titleMedium);Text(o.type,color=if(o.type.contains("STOP"))Negative else CoreLightBlue,style=MaterialTheme.typography.labelMedium)}
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)){
            TradingValue("Цена / триггер",o.price,Modifier.weight(1f))
            TradingValue("Объём",o.quantity,Modifier.weight(1f))
        }
        Text("ID "+o.id+" · "+o.side+" · "+o.status,style=MaterialTheme.typography.labelSmall)
    }}
}
