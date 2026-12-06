package mobile.trading

import android.os.Bundle
import android.content.Intent
import androidx.activity.result.contract.ActivityResultContracts
import kotlinx.coroutines.flow.MutableStateFlow
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.ScrollState
import androidx.compose.ui.Alignment
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import core.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.Lifecycle
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private lateinit var runtime: TradingRuntime
    private val notificationTarget=MutableStateFlow<String?>(null)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        runtime = TradingRuntime.get(applicationContext)
        val coordinator = ForecastCoordinator(runtime.ledger)
        val tracker = runtime.tracker
        val filters = FilterManager(runtime.ledger)
        val feed = runtime.portfolio
        notificationTarget.value=intent.getStringExtra(MarketMonitorService.FORECAST_ID)
        setContent { MaterialTheme(colorScheme = darkColorScheme(primary = Color(0xFF73B4FF), onPrimary = Color(0xFF08213C), background = Color(0xFF0B111B), surface = Color(0xFF151E2C), surfaceVariant = Color(0xFF202D40), onSurfaceVariant = Color(0xFFB3C0D2), secondaryContainer = Color(0xFF243E60), onSecondaryContainer = Color(0xFFB6D7FF), outline = Color(0xFF394A60))) { TradingShell(coordinator, feed, tracker, filters, PaperManager(runtime.ledger), StatisticsManager(runtime.ledger),runtime,notificationTarget) } }
    }
    override fun onResume() {
        super.onResume()
        if(!runtime.needsMonitoring())return
        val s=runtime.status.value
        if(!s.running&&!s.busy)runtime.startIfIdle(this,enableMonitoring=false)
        else lifecycleScope.launch{
            // Allow an old worker to finish stopping while the activity comes forward.
            kotlinx.coroutines.delay(1000)
            if(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)&&runtime.needsMonitoring())runtime.startIfIdle(this@MainActivity,enableMonitoring=false)
        }
    }
    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); setIntent(intent); notificationTarget.value=intent.getStringExtra(MarketMonitorService.FORECAST_ID) }
}
private enum class Screen(val title: String) {
    OVERVIEW("Обзор"), FORECASTS("Прогнозы"), TRADING("Торговля"), HISTORY("История")
}
@Composable private fun TradingShell(coordinator: ForecastCoordinator, feed: MarketPortfolio, tracker: ForecastTracker, filters: FilterManager, paper: PaperManager, stats: StatisticsManager, runtime:TradingRuntime, target:MutableStateFlow<String?>) {
    val targetId by target.collectAsState()
    val markets by feed.status.collectAsState()
    val favorites by feed.favorites.collectAsState()
    val demoMarkets by runtime.demoPortfolio.status.collectAsState()
    val demoFavorites by runtime.demoPortfolio.favorites.collectAsState()
    var marketSource by rememberSaveable{mutableStateOf("LIVE")}
    var forecastSource by rememberSaveable{mutableStateOf("LIVE")}
    val demoStats=remember(runtime){StatisticsManager(runtime.demoLedger)}
    val overviewFeed=if(marketSource=="DEMO")runtime.demoPortfolio else feed
    val overviewMarkets=if(marketSource=="DEMO")demoMarkets else markets
    val overviewFavorites=if(marketSource=="DEMO")demoFavorites else favorites
    var selected by rememberSaveable { mutableStateOf("BTCUSDT") }
    var selectAssets by rememberSaveable { mutableStateOf(false) }
    val overviewAsset=selected.takeIf{it in overviewFavorites}?:overviewFavorites.first()
    val market=overviewMarkets[overviewAsset]?:FeedStatus(symbol=overviewAsset,environment=AccountEnvironment.valueOf(marketSource))
    var tab by rememberSaveable { mutableStateOf(Screen.OVERVIEW.name) }
    var settings by rememberSaveable { mutableStateOf(false) }
    var historyMode by rememberSaveable { mutableStateOf("VIRTUAL") }
    var accountView by rememberSaveable { mutableStateOf("VIRTUAL") }
    var settingsTab by rememberSaveable { mutableIntStateOf(0) }
    var forecastTab by rememberSaveable { mutableIntStateOf(0) }
    var refresh by remember { mutableIntStateOf(0) }
    var summary by remember { mutableStateOf<LedgerSummary?>(null) }
    var demoSummary by remember{mutableStateOf<LedgerSummary?>(null)}
    var error by remember { mutableStateOf<String?>(null) }
    var account by remember { mutableStateOf<Triple<PaperAccount,List<PaperPosition>,Boolean>?>(null) }
    val scope=rememberCoroutineScope()
    var records by remember { mutableStateOf<List<TrackedForecast>>(emptyList()) }
    var positionForecasts by remember { mutableStateOf<Map<String,TrackedForecast>>(emptyMap()) }
    var execution by remember { mutableStateOf<Map<String,ForecastExecution>>(emptyMap()) }
    var executionNow by remember { mutableStateOf(System.currentTimeMillis()) }
    var quoteClock by remember { mutableStateOf(android.os.SystemClock.elapsedRealtime()) }
    LaunchedEffect(Unit){while(true){quoteClock=android.os.SystemClock.elapsedRealtime();kotlinx.coroutines.delay(1000)}}
    LaunchedEffect(refresh) {
        while(true) {
            try {
                val snapshot=withContext(Dispatchers.IO) {
                    val a=paper.snapshot()
                    val linked=runtime.ledger.trackingTransaction { a.second.filter{it.status!=PaperStatus.CLOSED}.mapNotNull{p->tracked(p.id)?.let{p.id to it}}.toMap() }
                    val demoIds=DemoAutoStore(runtime.context).activeStates().map{it.getString("signal")}
                    val pinned=runtime.ledger.trackingTransaction{demoIds.filter{AccountEnvironment.forForecast(it)==AccountEnvironment.LIVE}.mapNotNull{tracked(it)}}+runtime.demoLedger.trackingTransaction{demoIds.filter{AccountEnvironment.forForecast(it)==AccountEnvironment.DEMO}.mapNotNull{tracked(it)}}
                    val list=(pinned+tracker.list()+runtime.demoTracker.list()).distinctBy{it.candidate.id}
                    val info=loadForecastExecutions(runtime.context,runtime.ledger,(list.map{it.candidate.id}+listOfNotNull(target.value)).toSet())
                    Triple(Triple(coordinator.summary() to ForecastCoordinator(runtime.demoLedger).summary(),list,a),linked,info)
                }
                summary=snapshot.first.first.first;demoSummary=snapshot.first.first.second; records=snapshot.first.second; account=snapshot.first.third; positionForecasts=snapshot.second; execution=snapshot.third; executionNow=System.currentTimeMillis(); error=null
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) { error = "Не удалось прочитать локальную базу: ${e.javaClass.simpleName}" }
            kotlinx.coroutines.delay(2000)
        }
    }
    targetId?.let { id ->
        var record by remember(id) { mutableStateOf<TrackedForecast?>(null) }
        var loaded by remember(id) { mutableStateOf(false) }
        LaunchedEffect(id) {
            try { record=withContext(Dispatchers.IO){(if(AccountEnvironment.forForecast(id)==AccountEnvironment.DEMO)runtime.demoLedger else runtime.ledger).trackingTransaction { tracked(id) } } }
            catch(e:kotlinx.coroutines.CancellationException){throw e}
            catch(e:Exception){error=e.message?:"Не удалось открыть прогноз"}
            finally{loaded=true}
        }
        AlertDialog(onDismissRequest={target.value=null},title={Text("Прогноз из уведомления")},text={
            Column(Modifier.heightIn(max=480.dp).verticalScroll(ScrollState(0))){
                val f=record
                if(f!=null)ForecastCard(f,(if(AccountEnvironment.forForecast(f.candidate.id)==AccountEnvironment.DEMO)demoMarkets else markets)[f.candidate.key.asset]?.candles.orEmpty(),execution=execution[f.candidate.id],executionNow=executionNow) else Text(if(loaded)"Запись не найдена" else "Загрузка")
            }
        },confirmButton={TextButton(onClick={target.value=null}){Text("Закрыть")}})
    }
    BackHandler(settings || tab != Screen.OVERVIEW.name) { if (settings) settings = false else tab = Screen.OVERVIEW.name }
    Scaffold(containerColor = MaterialTheme.colorScheme.background, bottomBar = {
        if (!settings) NavigationBar(containerColor=MaterialTheme.colorScheme.surface, tonalElevation=0.dp) { Screen.entries.forEach { screen ->
            NavigationBarItem(selected = tab == screen.name, onClick = { tab = screen.name; refresh++ }, icon = { NavGlyph(screen.ordinal,tab==screen.name) }, label = { Text(screen.title,style=MaterialTheme.typography.labelSmall,maxLines=1) })
        } }
    }) { padding ->
        val scroll = remember(tab,settings,settingsTab,accountView) { ScrollState(0) }
        val compactLive=!settings&&tab==Screen.TRADING.name&&accountView=="LIVE"
        Column(Modifier.padding(padding).fillMaxSize().verticalScroll(scroll).padding(horizontal=if(compactLive)10.dp else 16.dp,vertical=if(compactLive)8.dp else 12.dp), verticalArrangement = Arrangement.spacedBy(if(compactLive)7.dp else 12.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) { Text(if(settings) "Настройки" else "TRADING CORE",style=MaterialTheme.typography.titleLarge); Text(if(settings) "Управление приложением" else Screen.valueOf(tab).title,style=MaterialTheme.typography.labelMedium,color=MaterialTheme.colorScheme.onSurfaceVariant) }
                OutlinedButton(onClick = { settings = !settings }) { Text(if(settings) "Назад" else "Настройки") }
            }
            if (error != null) { InfoCard("Хранилище", error!!); OutlinedButton(onClick = { refresh++ }) { Text("Повторить") } }
            if (settings) {
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)) { listOf("Фильтр","Риск","Система").forEachIndexed { i,label -> FilterChip(selected=settingsTab==i,onClick={settingsTab=i},label={Text(label)}) } }
                OutlinedButton(onClick={settingsTab=3},modifier=Modifier.fillMaxWidth()){Text("Уведомления")}
                when(settingsTab) {
                    0 -> FilterPanel(filters)
                    1 -> RiskPanel(paper)
                    3 -> NotificationSettingsPanel()
                    else -> { SystemPanel(runtime); InfoCard("Режимы","Virtual — локальная симуляция. DEMO — автоматический тестовый контур. LIVE — отдельное реальное исполнение с явным включением."); InfoCard("Trading Core","Версия 0.18.30 · Android 8+ · Математическое ядро без ИИ и самообучения.") }
                }
            } else when (Screen.valueOf(tab)) {
                Screen.OVERVIEW -> {
                    MonitorPanel(runtime)
                    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){listOf("LIVE","DEMO").forEach{source->FilterChip(selected=marketSource==source,onClick={marketSource=source},label={Text(source)})}}
                    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween){ Text("Избранное · ${overviewFavorites.size}/3",style=MaterialTheme.typography.titleMedium); TextButton(onClick={selectAssets=true}){Text("Выбрать активы")} }
                    overviewFavorites.forEach { asset -> AssetTile(asset,overviewMarkets[asset],market.symbol==asset){ selected=asset } }
                    if(selectAssets) key(marketSource){AssetPicker(overviewFeed,onClose={selectAssets=false})}
                    MarketDashboard(market,runtime,quoteClock)
                    if(marketSource=="LIVE")AccountDashboard(account?.first,account?.third)
                    val sourceSummary=if(marketSource=="DEMO")demoSummary else summary
                    SectionHeading("Прогнозы · "+marketSource,"Независимый журнал")
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                        MetricTile("Рабочие",sourceSummary?.working?.toString() ?: "—",Modifier.weight(1f))
                        MetricTile("Контроль",sourceSummary?.shadow?.toString() ?: "—",Modifier.weight(1f))
                        MetricTile("Результаты",sourceSummary?.completed?.toString() ?: "—",Modifier.weight(1f))
                    }
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                        Button(onClick={tab=Screen.FORECASTS.name},modifier=Modifier.weight(1f)){Text("Прогнозы")}
                        OutlinedButton(onClick={tab=Screen.TRADING.name},modifier=Modifier.weight(1f)){Text("Торговля")}
                    }
                    OutlinedButton(onClick = { refresh++ }) { Text("Обновить данные") }
                }
                Screen.FORECASTS -> {
                    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){listOf("LIVE","DEMO").forEach{source->FilterChip(selected=forecastSource==source,onClick={forecastSource=source},label={Text(source)})}}
                    val open=records.filter { f->(AccountEnvironment.forForecast(f.candidate.id).name==forecastSource || (forecastSource=="DEMO"&&execution[f.candidate.id]?.demo!=null))&&(f.open || execution[f.candidate.id]?.demo?.optString("phase")?.let{p->p!="DONE"}==true) }
                    SectionHeading("Актуальные прогнозы","Рабочий поток и незавершённые DEMO-циклы")
                    Row(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
                        listOf("Все","Ожидают","Активные").forEachIndexed { i,label -> FilterChip(selected=forecastTab==i,onClick={forecastTab=i},label={Text(label)}) }
                    }
                    val visible=open.filter { forecastTab==0 || (forecastTab==1 && it.status==ForecastStatus.WAITING) || (forecastTab==2 && (it.status==ForecastStatus.ACTIVE || execution[it.candidate.id]?.demo?.optString("phase")?.let{p->p!="DONE"}==true)) }
                    if(visible.isEmpty()) InfoCard("Нет прогнозов","Система ожидает подходящие рыночные условия.")
                    visible.forEach { f -> key(f.candidate.id){ForecastCard(f,(if(AccountEnvironment.forForecast(f.candidate.id)==AccountEnvironment.DEMO)demoMarkets else markets)[f.candidate.key.asset]?.candles.orEmpty(),execution=execution[f.candidate.id],executionNow=executionNow)} }
                    Text("Заблокированные сигналы не публикуются.",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Screen.TRADING -> {
                    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                        FilterChip(selected=accountView=="VIRTUAL",onClick={accountView="VIRTUAL"},label={Text("VIRTUAL")})
                        FilterChip(selected=accountView=="DEMO",onClick={accountView="DEMO"},label={Text("DEMO")})
                        FilterChip(selected=accountView=="LIVE",onClick={accountView="LIVE"},label={Text("LIVE")})
                    }
                    if(accountView!="VIRTUAL") {
                        androidx.compose.runtime.key(accountView){ DemoPanel(core.AccountEnvironment.valueOf(accountView),if(accountView=="DEMO")demoFavorites else favorites) }
                    } else {
                    SectionHeading("Виртуальная торговля","Без отправки ордеров на биржу")
                    AccountDashboard(account?.first,account?.third)
                    WalletPanel(paper,account?.first,onChanged={refresh++})
                    account?.let { (a,positions,enabled) ->
                        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically) {
                            Text("Автоматическое открытие",Modifier.weight(1f))
                            Switch(checked=enabled,onCheckedChange={ value -> scope.launch { try { withContext(Dispatchers.IO) { paper.setEnabled(value) }; refresh++ } catch(e:kotlinx.coroutines.CancellationException) { throw e } catch(e:Exception) { error=e.message ?: "Ошибка сохранения" } } })
                        }
                        SectionHeading("Позиции","Открыто ${a.open} · закрыто ${a.closed} · непроверено ${a.uncertain}")
                        if(a.uncertain>0) InfoCard("Разрыв данных", "Новые виртуальные входы заблокированы. Остаток зарезервирован до восстановления синхронного потока; затем закрывается по наблюдаемой цене.")
                        val live=positions.filter { it.status!=PaperStatus.CLOSED }
                        if(live.isEmpty()) InfoCard("Нет открытых позиций","Новые позиции появляются при допуске рабочего прогноза.")
                        live.forEach { p ->
                            val m=markets[p.asset]
                            val q=if(BookExecution.usesBook(p.id))m?.executionBook?.takeIf{freshQuote(m.price,m.depthAge,m.sampledElapsedMs,quoteClock)!=null&&m.depthAge!=null&&m.sampledElapsedMs!=null&&m.depthAge+(quoteClock-m.sampledElapsedMs).coerceAtLeast(0) in 0..1000}?.let{BookExecution.exitQuote(p,it)} else freshQuote(m?.price,m?.tradeAge,m?.sampledElapsedMs,quoteClock)
                            PositionTile(p,positionForecasts[p.id],q)
                        }
                        TextButton(onClick={historyMode="VIRTUAL";tab=Screen.HISTORY.name}){Text("История закрытых сделок")}
                    }
                    }
                    Text("DEMO: автоматический тестовый контур. LIVE: реальные входы только по разрешению.",style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Screen.HISTORY -> {
                    SectionHeading("История","Независимые результаты каждого режима")
                    Row(horizontalArrangement=Arrangement.spacedBy(6.dp)){
                        listOf("VIRTUAL","DEMO","LIVE").forEach{mode->FilterChip(selected=historyMode==mode,onClick={historyMode=mode},label={Text(mode)})}
                    }
                    FilterChip(selected=historyMode=="FORECAST",onClick={historyMode="FORECAST"},label={Text("Статистика и история прогнозов")})
                    key(historyMode){when(historyMode){
                        "VIRTUAL"->StatisticsPanel(stats)
                        "DEMO"->DemoClosedHistory(runtime.context)
                        "LIVE"->{
                            LiveIncomeHistory(runtime.context)
                            LiveVerifiedResults(runtime.context)
                            val observed=runtime.liveObserver.state.collectAsState().value
                            val symbols=(observed.snapshot?.positions.orEmpty().map{it.symbol}+favorites).filter{it.matches(Regex("[A-Z0-9]{1,20}USDT"))}.distinct().take(10)
                            key(observed.account){
                                LiveOrderJournalPanel(runtime.context,observed.account)
                                DemoJournalPanel(symbols,AccountEnvironment.LIVE)
                            }
                        }
                        else->{
                        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){listOf("LIVE","DEMO").forEach{source->FilterChip(selected=forecastSource==source,onClick={forecastSource=source},label={Text(source)})}}
                        ForecastStatisticsPanel(if(forecastSource=="DEMO")demoStats else stats)
                        val closed=records.filter{AccountEnvironment.forForecast(it.candidate.id).name==forecastSource}.filterNot { it.open || execution[it.candidate.id]?.demo?.optString("phase")?.let{p->p!="DONE"}==true }
                        if(closed.isEmpty()) InfoCard("История", "Нет завершённых рабочих прогнозов.")
                        closed.forEach { f -> key(f.candidate.id){ForecastCard(f,emptyList(),initiallyExpanded=false,execution=execution[f.candidate.id],executionNow=executionNow)} }
                    }}}
                }
            }
        }
    }
}
@Composable private fun InfoCard(title: String, text: String) {
    Card(Modifier.fillMaxWidth()) { Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) { Text(title, style = MaterialTheme.typography.titleMedium); Text(text, style = MaterialTheme.typography.bodyMedium) } }
}

internal fun price(value: Double): String = java.text.DecimalFormat("0.#####",java.text.DecimalFormatSymbols(java.util.Locale.US)).format(value)
private fun stamp(value: Long): String = java.text.SimpleDateFormat("dd.MM HH:mm:ss",java.util.Locale.getDefault()).format(java.util.Date(value))
@Composable private fun ForecastCard(f: TrackedForecast,liveBars:List<Candle> = emptyList(),initiallyExpanded:Boolean=true,execution:ForecastExecution?=null,executionNow:Long=0) {
    val c=f.candidate
    var candleAudit by remember(c.id){mutableStateOf<TargetObservation.CandleAudit?>(null)}
    val conflict=candleAudit?.conflict==true
    val status=when(f.status) {
        ForecastStatus.WAITING -> "Ожидает входа"
        ForecastStatus.ACTIVE -> if(f.hits>0)"TP"+f.hits+" · прогноз активен" else "Вход прогноза подтверждён"
        ForecastStatus.TARGETS -> if(conflict)"Цели · расхождение M1" else if(f.hits==3)"Все цели · по тикам" else "Несогласованный результат"
        ForecastStatus.STOP -> if(f.hits>0) "Частично / стоп" else "Стоп"
        ForecastStatus.EXPIRED -> "Истёк срок входа"
        ForecastStatus.CANCELLED -> "Отменён до входа"
        ForecastStatus.UNVERIFIED -> "Результат не подтверждён"
    }
    val color=when { conflict||(f.status==ForecastStatus.TARGETS&&f.hits!=3) -> Amber; f.status==ForecastStatus.TARGETS -> Positive; f.status==ForecastStatus.STOP && f.hits>0 -> Amber; f.status==ForecastStatus.STOP -> Negative; !f.open -> MaterialTheme.colorScheme.onSurfaceVariant; else -> MaterialTheme.colorScheme.primary }
    Card(Modifier.fillMaxWidth(),colors=CardDefaults.cardColors(containerColor=MaterialTheme.colorScheme.surface)) {
        Column(Modifier.padding(14.dp),verticalArrangement=Arrangement.spacedBy(10.dp)) {
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween) {
                Column(Modifier.weight(1f)) { Text(c.key.asset,style=MaterialTheme.typography.titleLarge); Text("${AccountEnvironment.forForecast(c.id).name} · M${c.key.timeframeMs/60000} · ${setupLabel(c.key.setup)}",style=MaterialTheme.typography.labelMedium,color=MaterialTheme.colorScheme.onSurfaceVariant) }
                StatusPill(c.key.side.name,if(c.key.side==Side.LONG) Positive else Negative)
            }
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween) {
                StatusPill(status,color)
                Text(stamp(f.publishedAt),style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
            }
            ForecastExecutionPanel(execution,executionNow,f.candidate)
            LiveForecastCheck(f)
            ForecastCandlePanel(f,liveBars,initiallyExpanded,execution){candleAudit=it}
            if(execution?.demo!=null){
                Text("Локальный прогноз: касаний "+f.hits+" из 3 · не биржевые исполнения",style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
            }else{
                Text(if(conflict)"Сохранённые касания · расхождение M1, требуется сверка" else "Цели локального прогноза · по сделкам рынка",style=MaterialTheme.typography.labelSmall,color=if(conflict)Amber else MaterialTheme.colorScheme.onSurfaceVariant)
                if(conflict)Text("По сохранённым данным: "+f.hits+" / 3. Свечи допускают: "+(candleAudit?.possible?.size?:0)+" / 3.",color=Amber,style=MaterialTheme.typography.bodySmall)
                else TargetProgress(f.hits)
            }
            f.entry?.let { Text("Наблюдаемый вход: ${price(it)}",style=MaterialTheme.typography.bodySmall) }
            f.endedAt?.let { Text("Локальный прогноз завершён: ${stamp(it)}",style=MaterialTheme.typography.bodySmall) }
            f.exit?.let { Text("Последний выход: ${price(it)}",style=MaterialTheme.typography.bodySmall) }
            f.netR?.let { Text("Расчётный результат: ${price(it)} R",color=if(it>=0) Positive else Negative,style=MaterialTheme.typography.titleMedium); Text("Прогноз, не биржевая сделка",style=MaterialTheme.typography.labelSmall) }
        }
    }
}
