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
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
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
        setContent { CoreDesignTheme { TradingShell(coordinator, feed, tracker, filters, PaperManager(runtime.ledger), StatisticsManager(runtime.ledger),runtime,notificationTarget) } }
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
    var overviewPage by rememberSaveable{mutableStateOf("market")}
    val shellContext=androidx.compose.ui.platform.LocalContext.current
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
    var historyRefresh by remember{mutableIntStateOf(0)}
    var accountView by rememberSaveable { mutableStateOf("VIRTUAL") }
    var tradingPage by rememberSaveable{mutableStateOf("control")}
    var tradeSelected by rememberSaveable{mutableStateOf<String?>(null)}
    var tradeRefresh by remember{mutableIntStateOf(0)}
    var settingsTab by rememberSaveable { mutableIntStateOf(0) }
    var forecastTab by rememberSaveable { mutableIntStateOf(0) }
    var detailId by rememberSaveable{mutableStateOf<String?>(null)}
    var refresh by remember { mutableIntStateOf(0) }
    var summary by remember { mutableStateOf<LedgerSummary?>(null) }
    var demoSummary by remember{mutableStateOf<LedgerSummary?>(null)}
    var error by remember { mutableStateOf<String?>(null) }
    var account by remember { mutableStateOf<Triple<PaperAccount,List<PaperPosition>,Boolean>?>(null) }
    val scope=rememberCoroutineScope()
    val marks=remember(runtime){ForecastMarks(runtime.context)}
    var marked by remember(marks){mutableStateOf(marks.read())}
    DisposableEffect(marks){
        val unsubscribe=marks.observe{marked=it}
        onDispose{unsubscribe()}
    }
    val toggleMark:(String)->Unit={id->scope.launch{
        try{withContext(Dispatchers.IO){marks.toggle(id)}}
        catch(e:kotlinx.coroutines.CancellationException){throw e}
        catch(e:Exception){error=e.message?:"Не удалось сохранить отметку"}
    }}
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
                    val recent=(pinned+tracker.list()+runtime.demoTracker.list()).distinctBy{it.candidate.id}
                    val missing=marks.read()-recent.map{it.candidate.id}.toSet()
                    val saved=runtime.ledger.trackingTransaction{missing.filter{AccountEnvironment.forForecast(it)==AccountEnvironment.LIVE}.mapNotNull{tracked(it)}}+
                        runtime.demoLedger.trackingTransaction{missing.filter{AccountEnvironment.forForecast(it)==AccountEnvironment.DEMO}.mapNotNull{tracked(it)}}
                    val list=recent+saved
                    val ids=(list.map{it.candidate.id}+listOfNotNull(target.value,detailId)).distinct()
                    val info=ids.chunked(400).flatMap{batch->loadForecastExecutions(runtime.context,runtime.ledger,batch.toSet()).entries}.associate{it.key to it.value}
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
                if(f!=null)ForecastCard(f,(if(AccountEnvironment.forForecast(f.candidate.id)==AccountEnvironment.DEMO)demoMarkets else markets)[f.candidate.key.asset]?.candles.orEmpty(),execution=execution[f.candidate.id],executionNow=executionNow,liveRules=markets[f.candidate.key.asset]?.displayRules,demoRules=demoMarkets[f.candidate.key.asset]?.displayRules,marked=f.candidate.id in marked,onMark={toggleMark(f.candidate.id)}) else Text(if(loaded)"Запись не найдена" else "Загрузка")
            }
        },confirmButton={TextButton(onClick={target.value=null}){Text("Закрыть")}})
    }
    BackHandler(detailId!=null || settings || tab != Screen.OVERVIEW.name || overviewPage!="market") { if(detailId!=null)detailId=null else if (settings&&settingsTab!=4) settingsTab=4 else if(settings) settings=false else if(tab==Screen.TRADING.name&&tradingPage!="control"){tradingPage="control";tradeSelected=null}else if(tab==Screen.OVERVIEW.name)overviewPage="market" else tab=Screen.OVERVIEW.name }
    Scaffold(containerColor = MaterialTheme.colorScheme.background, bottomBar = {
        if(!settings) CoreNavigation(Screen.entries.map{it.title},Screen.entries.indexOf(Screen.valueOf(tab))){i->detailId=null;tab=Screen.entries[i].name;refresh++}
    }) { padding ->
        val listScroll = remember(tab,settings,settingsTab,accountView,if(tab==Screen.TRADING.name)tradingPage else "",if(tab==Screen.OVERVIEW.name)overviewPage else "") { ScrollState(0) }
        val detailScroll=remember(detailId){ScrollState(0)}
        val scroll=if(detailId==null)listScroll else detailScroll
        Column(Modifier.padding(padding).fillMaxSize().verticalScroll(scroll).padding(horizontal=10.dp,vertical=8.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
            CoreHeader(if(detailId!=null)"Карточка прогноза" else if(settings)"Настройки" else Screen.valueOf(tab).title,settings||detailId!=null,onRefresh=if(!settings&&detailId==null&&tab==Screen.OVERVIEW.name){{refresh++}} else null){
                if(detailId!=null){detailId=null;return@CoreHeader}
                if(!settings){settingsTab=4;settings=true}else if(settingsTab!=4)settingsTab=4 else settings=false
            }
            if (error != null) { InfoCard("Хранилище", error!!); OutlinedButton(onClick = { refresh++ }) { Text("Повторить") } }
            if(detailId!=null){
                val id=checkNotNull(detailId)
                var saved by remember(id){mutableStateOf<TrackedForecast?>(null)}
                var loaded by remember(id){mutableStateOf(false)}
                LaunchedEffect(id){
                    try{saved=withContext(Dispatchers.IO){(if(AccountEnvironment.forForecast(id)==AccountEnvironment.DEMO)runtime.demoLedger else runtime.ledger).trackingTransaction{tracked(id)}}}
                    catch(e:kotlinx.coroutines.CancellationException){throw e}catch(e:Exception){error=e.message?: "Не удалось открыть прогноз"}finally{loaded=true}
                }
                val f=records.firstOrNull{it.candidate.id==id}?:saved
                if(f!=null)key(id){ForecastCard(f,(if(AccountEnvironment.forForecast(id)==AccountEnvironment.DEMO)demoMarkets else markets)[f.candidate.key.asset]?.candles.orEmpty(),initiallyExpanded=true,execution=execution[id],executionNow=executionNow,liveRules=markets[f.candidate.key.asset]?.displayRules,demoRules=demoMarkets[f.candidate.key.asset]?.displayRules,marked=id in marked,onMark={toggleMark(id)})}
                else Text(if(loaded)"Запись не найдена" else "Загрузка")
            } else if (settings) {
                if(settingsTab==4){
                    CoreSettingsItem("target","Фильтр прогнозов","Рабочие и контрольные модели"){settingsTab=0}
                    CoreSettingsItem("layers","Настройки торговли VIRTUAL","Капитал, сумма входа, плечо и калькулятор"){settingsTab=1}
                    CoreSettingsItem("timeline","Система и диагностика","Фоновая работа, резервное копирование"){settingsTab=2}
                    CoreSettingsItem("bell","Уведомления","События по режимам и типам"){settingsTab=3}
                    CoreSettingsItem("wallet","Подключения и торговые настройки","LIVE / DEMO"){settings=false;tab=Screen.TRADING.name}
                    InfoCard("Trading Core","Версия ${BuildConfig.VERSION_NAME} (сборка ${BuildConfig.VERSION_CODE}) · Android 8+")
                }else when(settingsTab) {
                    0 -> FilterPanel(filters)
                    1 -> RiskPanel(paper,account?.first,onChanged={refresh++})
                    3 -> NotificationSettingsPanel()
                    else -> { SystemPanel(runtime); InfoCard("Режимы","Virtual — локальная симуляция. DEMO — автоматический тестовый контур. LIVE — отдельное реальное исполнение с явным включением."); InfoCard("Trading Core","Версия ${BuildConfig.VERSION_NAME} (сборка ${BuildConfig.VERSION_CODE}) · Android 8+ · Локальное математическое ядро · адаптация оценок по проверенным VIRTUAL-результатам.") }
                }
            } else when (Screen.valueOf(tab)) {
                Screen.OVERVIEW -> {
                    val monitor by runtime.status.collectAsState()
                    CoreSegments(listOf("LIVE","DEMO"),marketSource){marketSource=it;selectAssets=false}
                    OverviewMonitorCard(monitor,marketSource,overviewFavorites,overviewMarkets,quoteClock){overviewPage="system"}
                    CoreSegments(listOf("market","system"),overviewPage,listOf("Рынок","Система")){overviewPage=it;selectAssets=false}
                    if(overviewPage=="market"){
                        val sourceSummary=if(marketSource=="DEMO")demoSummary else summary
                        OverviewForecasts(marketSource,sourceSummary){forecastSource=marketSource;tab=Screen.FORECASTS.name}
                        if(marketSource=="LIVE")OverviewWallet(account?.first,account?.third){accountView="VIRTUAL";tradingPage="control";tab=Screen.TRADING.name}
                        key(marketSource){OverviewFavorites(overviewFavorites,overviewMarkets,overviewAsset,monitor.running,quoteClock,{selected=it},{selectAssets=true})}
                        if(selectAssets)key(marketSource){AssetPicker(overviewFeed,onClose={selectAssets=false})}
                        key(marketSource,overviewAsset){OverviewMarketCards(market,monitor.running,quoteClock){overviewPage="system"}}
                    }else{
                        OverviewSystem(monitor,marketSource,overviewFavorites,overviewMarkets,quoteClock,runtime.lastStopReason(),runtime.lastStopTime(),
                            onToggle={if(monitor.running)runtime.stop() else shellContext.monitorActivity()?.let{runtime.startIfIdle(it)}},
                            onReturn={overviewPage="market"})
                    }
                }
                Screen.FORECASTS -> {
                    CoreSegments(listOf("LIVE","DEMO"),forecastSource){forecastSource=it}
                    val open=records.filter { f->(AccountEnvironment.forForecast(f.candidate.id).name==forecastSource || (forecastSource=="DEMO"&&execution[f.candidate.id]?.demo!=null))&&(f.open || execution[f.candidate.id]?.demo?.optString("phase")?.let{p->p!="DONE"}==true) }
                    SectionHeading("Актуальные прогнозы","Рабочий поток и незавершённые DEMO-циклы")
                    val forecastLabels=listOf("Все","Ожидают","Активные","Отмеченные")
                    CoreSegments(forecastLabels,forecastLabels[forecastTab]){forecastTab=forecastLabels.indexOf(it)}
                    val visible=if(forecastTab==3)records.filter{it.candidate.id in marked&&(AccountEnvironment.forForecast(it.candidate.id).name==forecastSource||(forecastSource=="DEMO"&&execution[it.candidate.id]?.demo!=null))}.sortedByDescending{it.publishedAt} else open.filter { forecastTab==0 || (forecastTab==1 && it.status==ForecastStatus.WAITING) || (forecastTab==2 && (it.status==ForecastStatus.ACTIVE || execution[it.candidate.id]?.demo?.optString("phase")?.let{p->p!="DONE"}==true)) }
                    if(visible.isEmpty()) InfoCard(if(forecastTab==3)"Нет отмеченных" else "Нет прогнозов",if(forecastTab==3)"Нажми звёздочку рядом с названием прогноза." else "Система ожидает подходящие рыночные условия.")
                    visible.forEach { f -> key(f.candidate.id){CompactForecastCard(f,execution[f.candidate.id],executionNow,marked=f.candidate.id in marked,onMark={toggleMark(f.candidate.id)}){detailId=f.candidate.id}} }
                    CoreDetails("Правила публикации","Заблокированные сигналы не публикуются.")
                }
                Screen.TRADING -> {
                    CoreSegments(listOf("VIRTUAL","DEMO","LIVE"),accountView){accountView=it;tradingPage="control";tradeSelected=null}
                    TradingNavigation(tradingPage){tradingPage=it;tradeSelected=null}
                    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                        StatusPill(accountView,if(accountView=="LIVE")Amber else CoreLightBlue)
                        Spacer(Modifier.width(6.dp))
                        Text(when(accountView){"VIRTUAL"->"Локальная симуляция";"DEMO"->"Тестовый счёт Binance";else->"Реальный счёт Binance"},Modifier.weight(1f),style=MaterialTheme.typography.labelSmall)
                        IconButton(onClick={refresh++;tradeRefresh++}){Text("↻",color=CoreLightBlue,style=MaterialTheme.typography.titleLarge)}
                    }
                    if(accountView!="VIRTUAL"){
                        key(accountView){DemoPanel(AccountEnvironment.valueOf(accountView),if(accountView=="DEMO")demoFavorites else favorites,tradingPage,tradeRefresh,{tradingPage=it})}
                    }else{
                        val (profile,minimum)=rememberTradingProfile("VIRTUAL",runtime.ledger){paper.risk()}
                        val a=account?.first
                        val live=account?.second.orEmpty().filter{it.status!=PaperStatus.CLOSED}
                        fun quote(p:PaperPosition):Double?{
                            val m=markets[p.asset]
                            return if(BookExecution.usesBook(p.id))m?.executionBook?.takeIf{freshQuote(m.price,m.depthAge,m.sampledElapsedMs,quoteClock)!=null&&m.depthAge!=null&&m.sampledElapsedMs!=null&&m.depthAge+(quoteClock-m.sampledElapsedMs).coerceAtLeast(0) in 0..1000}?.let{BookExecution.exitQuote(p,it)} else freshQuote(m?.price,m?.tradeAge,m?.sampledElapsedMs,quoteClock)
                        }
                        val valuations=live.associate{it.id to it.valuation(quote(it))}
                        val pnl=if(a!=null&&valuations.values.all{it!=null})valuations.values.filterNotNull().sumOf{it.floatingGross} else null
                        when(tradingPage){
                            "control"->{
                                TradingCapital("VIRTUAL",a?.balance,a?.available,a?.reserved,pnl){WalletPanel(paper,a,{refresh++},section="actions")}
                                TradingCard("Управление торговлей","target"){
                                    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                                        Column(Modifier.weight(1f)){Text("Автоматические входы",style=MaterialTheme.typography.titleSmall);Text(if(account?.third==true)"Включены" else if(account==null)"Загрузка" else "Остановлены",color=if(account?.third==true)Positive else MaterialTheme.colorScheme.onSurfaceVariant,style=MaterialTheme.typography.labelSmall)}
                                        Switch(checked=account?.third==true,enabled=account!=null,onCheckedChange={value->scope.launch{try{withContext(Dispatchers.IO){paper.setEnabled(value)};refresh++}catch(e:kotlinx.coroutines.CancellationException){throw e}catch(e:Exception){error=e.message?:"Ошибка сохранения"}}})
                                    }
                                    HorizontalDivider(color=CoreBorder)
                                    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){Column(Modifier.weight(1f)){Text("Автоматическое сопровождение");Text("TP, SL и ступенчатая защита",style=MaterialTheme.typography.labelSmall)};StatusPill(if(a?.uncertain==0)"По плану" else "Сверка",if(a?.uncertain==0)Positive else Amber)}
                                    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){Column(Modifier.weight(1f)){Text("Фильтр качества");Text(minimum?.let{if(it==0)"Порог выключен" else "Автовход от "+it+"/100"}?:"Загрузка",style=MaterialTheme.typography.labelSmall)};TextButton(onClick={tradingPage="settings"}){Text("›")}}
                                    Text("Остановка новых входов не прекращает сопровождение открытых позиций.",style=MaterialTheme.typography.labelSmall)
                                }
                                TradingProfile("VIRTUAL",profile,a?.open,minimum){tradingPage="settings"}
                                TradingCard("Открытые позиции","wallet"){
                                    if(live.isEmpty())Text(if(a==null)"Загрузка" else "Нет открытых позиций",style=MaterialTheme.typography.bodySmall)
                                    live.forEach{p->TradingPositionSummary(p.asset,p.side.name,p.leverage.toString(),p.margin,valuations[p.id]?.floatingGross,p.hits,p.targetCount){tradeSelected=p.id;tradingPage="positions"}}
                                    OutlinedButton(onClick={tradingPage="positions"},modifier=Modifier.fillMaxWidth()){Text("Все позиции и ордера  ›")}
                                }
                            }
                            "positions"->{
                                TradingPositionTotals(a?.open,a?.reserved,pnl,if(pnl!=null)valuations.values.count{(it?.floatingGross?:0.0)>0} else null)
                                if((a?.uncertain?:0)>0)InfoCard("Разрыв данных","Новые виртуальные входы заблокированы до восстановления синхронизации.")
                                if(live.isEmpty())InfoCard("Позиции",if(a==null)"Загрузка" else "Нет открытых позиций")
                                val ordered=live.sortedByDescending{it.id==tradeSelected}
                                ordered.forEach{p->key(a?.sessionId,p.id){PositionTile(p,positionForecasts[p.id],quote(p))}}
                                TextButton(onClick={historyMode="VIRTUAL";tab=Screen.HISTORY.name}){Text("История закрытых сделок")}
                            }
                            "settings"->{RiskPanel(paper,a,onChanged={refresh++},showWallet=false);QualityEntryPanel(runtime.ledger,"VIRTUAL");WalletPanel(paper,a,{refresh++},section="auto")}
                            else->{
                                val status by runtime.status.collectAsState()
                                TradingReadiness(listOf("Фоновое наблюдение" to status.running,"Локальное хранилище" to (account!=null),"Рыночные цены" to markets.values.any{freshQuote(it.price,it.tradeAge,it.sampledElapsedMs,quoteClock)!=null},"Стакан" to markets.values.any{it.executionBook!=null},"Виртуальный счёт" to (a!=null),"Сверка позиций" to a?.let{it.uncertain==0}))
                                MonitorPanel(runtime)
                                SystemPanel(runtime)
                            }
                        }
                    }
                }
                Screen.HISTORY -> {
                    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                        Text("История",Modifier.weight(1f),style=MaterialTheme.typography.titleLarge)
                        IconButton(onClick={historyRefresh++;refresh++}){
                            Text("↻",style=MaterialTheme.typography.headlineSmall,color=CoreLightBlue,modifier=Modifier.semantics{contentDescription="Обновить историю"})
                        }
                    }
                    CoreSegments(listOf("VIRTUAL","DEMO","LIVE","FORECAST"),historyMode,labels=listOf("VIRTUAL","DEMO","LIVE","Прогнозы")){historyMode=it}
                    key(historyMode){when(historyMode){
                        "VIRTUAL"->{
                            var quality by rememberSaveable{mutableStateOf(false)}
                            CoreSegments(listOf("Статистика","Качество стратегий"),if(quality)"Качество стратегий" else "Статистика"){quality=it=="Качество стратегий"}
                            if(quality)StrategyQualityPanel(runtime.ledger,historyRefresh) else StatisticsPanel(stats,historyRefresh){generation->VirtualQualityCohorts(runtime.ledger,generation)}
                        }
                        "DEMO"->DemoClosedHistory(runtime.context,historyRefresh)
                        "LIVE"->{
                            LiveVerifiedResults(runtime.context,historyRefresh)
                            LiveIncomeHistory(runtime.context,historyRefresh)
                            val observed=runtime.liveObserver.state.collectAsState().value
                            val symbols=(observed.snapshot?.positions.orEmpty().map{it.symbol}+favorites).filter{it.matches(Regex("[A-Z0-9]{1,20}USDT"))}.distinct().take(10)
                            key(observed.account){
                                LiveOrderJournalPanel(runtime.context,observed.account)
                                DemoJournalPanel(symbols,AccountEnvironment.LIVE)
                            }
                        }
                        else->{
                        CoreSegments(listOf("LIVE","DEMO"),forecastSource){forecastSource=it}
                        ForecastStatisticsPanel(if(forecastSource=="DEMO")demoStats else stats,if(forecastSource=="DEMO")runtime.demoLedger else runtime.ledger,historyRefresh)
                        val closed=records.filter{AccountEnvironment.forForecast(it.candidate.id).name==forecastSource}.filterNot { it.open || execution[it.candidate.id]?.demo?.optString("phase")?.let{p->p!="DONE"}==true }
                        if(closed.isEmpty()) InfoCard("История", "Нет завершённых рабочих прогнозов.")
                        closed.forEach { f -> key(f.candidate.id){CompactForecastCard(f,execution[f.candidate.id],executionNow,marked=f.candidate.id in marked,onMark={toggleMark(f.candidate.id)}){detailId=f.candidate.id}} }
                    }}}
                }
            }
        }
    }
}
@Composable private fun InfoCard(title: String, text: String) {
    TradeVisualCard(title){Text(text,style=MaterialTheme.typography.bodyMedium,color=MaterialTheme.colorScheme.onSurfaceVariant)}
}

internal fun price(value: Double): String = java.text.DecimalFormat("0.#####",java.text.DecimalFormatSymbols(java.util.Locale.US)).format(value)
private fun stamp(value: Long): String = java.text.SimpleDateFormat("dd.MM HH:mm:ss",java.util.Locale.getDefault()).format(java.util.Date(value))
@Composable private fun ForecastCard(f: TrackedForecast,liveBars:List<Candle> = emptyList(),initiallyExpanded:Boolean=true,execution:ForecastExecution?=null,executionNow:Long=0,liveRules:VirtualSymbolRules?=null,demoRules:VirtualSymbolRules?=null,marked:Boolean=false,onMark:(()->Unit)?=null) {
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
    CoreFrame(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp),verticalArrangement=Arrangement.spacedBy(10.dp)) {
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween) {
                Column(Modifier.weight(1f)) { Text(c.key.asset,style=MaterialTheme.typography.titleLarge); Text("${AccountEnvironment.forForecast(c.id).name} · M${c.key.timeframeMs/60000} · ${setupLabel(c.key.setup)}",style=MaterialTheme.typography.labelMedium,color=MaterialTheme.colorScheme.onSurfaceVariant) }
                if(onMark!=null)ForecastStar(c.id,marked,onMark)
                StatusPill(c.key.side.name,if(c.key.side==Side.LONG) Positive else Negative)
            }
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween) {
                StatusPill(status,color)
                Text(stamp(f.publishedAt),style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if(AccountEnvironment.forForecast(c.id)==AccountEnvironment.LIVE)ForecastQualityPanel(c)
            val planModes=if(AccountEnvironment.forForecast(c.id)==AccountEnvironment.DEMO)listOf("DEMO") else listOf("VIRTUAL","LIVE")+(if(execution?.demo!=null)listOf("DEMO")else emptyList())
            var planMode by rememberSaveable(c.id){mutableStateOf(planModes.first())}
            val selectedMode=planMode.takeIf{it in planModes}?:planModes.first()
            if(planModes.size>1)CoreSegments(planModes,selectedMode){planMode=it}
            ForecastCandlePanel(f,liveBars,initiallyExpanded,execution,selectedMode,if(selectedMode=="DEMO")demoRules else liveRules){candleAudit=it}
            if(execution?.demo!=null){
                Text("Локальный прогноз: касаний "+f.hits+" из 3 · не биржевые исполнения",style=MaterialTheme.typography.labelSmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
            }else{
                Text(if(conflict)"Сохранённые касания · расхождение M1, требуется сверка" else "Цели локального прогноза · по сделкам рынка",style=MaterialTheme.typography.labelSmall,color=if(conflict)Amber else MaterialTheme.colorScheme.onSurfaceVariant)
                if(conflict)Text("По сохранённым данным: "+f.hits+" / 3. Свечи допускают: "+(candleAudit?.possible?.size?:0)+" / 3.",color=Amber,style=MaterialTheme.typography.bodySmall)
                else TargetProgress(f.hits)
            }
            ForecastExecutionPanel(execution,executionNow,f,liveRules,demoRules,selectedMode)
            LiveForecastCheck(f)
            f.entry?.let { Text("Наблюдаемый вход: ${price(it)}",style=MaterialTheme.typography.bodySmall) }
            f.endedAt?.let { Text("Локальный прогноз завершён: ${stamp(it)}",style=MaterialTheme.typography.bodySmall) }
            f.exit?.let { Text("Последний выход: ${price(it)}",style=MaterialTheme.typography.bodySmall) }
            f.netR?.let { Text("Расчётный результат: ${price(it)} R",color=if(it>=0) Positive else Negative,style=MaterialTheme.typography.titleMedium); Text("Прогноз, не биржевая сделка",style=MaterialTheme.typography.labelSmall) }
        }
    }
}
