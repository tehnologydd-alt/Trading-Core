package mobile.trading

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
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
    private lateinit var ledger: SqlLedger
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ledger = SqlLedger(applicationContext)
        val coordinator = ForecastCoordinator(ledger)
        val tracker = ForecastTracker(ledger)
        val filters = FilterManager(ledger)
        val feed = BinanceFeed(tracker)
        lifecycleScope.launch { repeatOnLifecycle(Lifecycle.State.STARTED) { feed.run("BTCUSDT") } }
        setContent { MaterialTheme(colorScheme = darkColorScheme(primary = Color(0xFF83B9FF), background = Color(0xFF10151F), surface = Color(0xFF1A2230))) { TradingShell(coordinator, feed, tracker, filters, PaperManager(ledger), StatisticsManager(ledger)) } }
    }
    override fun onDestroy() { val job = lifecycleScope.coroutineContext[kotlinx.coroutines.Job]; job?.invokeOnCompletion { ledger.close() }; super.onDestroy() }
}
private enum class Screen(val title: String, val symbol: String) {
    OVERVIEW("Обзор", "▦"), FORECASTS("Прогнозы", "◎"), TRADING("Торговля", "↕"), HISTORY("История", "≡")
}
@Composable private fun TradingShell(coordinator: ForecastCoordinator, feed: BinanceFeed, tracker: ForecastTracker, filters: FilterManager, paper: PaperManager, stats: StatisticsManager) {
    val market by feed.status.collectAsState()
    var tab by rememberSaveable { mutableStateOf(Screen.OVERVIEW.name) }
    var settings by rememberSaveable { mutableStateOf(false) }
    var showStats by rememberSaveable { mutableStateOf(true) }
    var refresh by remember { mutableIntStateOf(0) }
    var summary by remember { mutableStateOf<LedgerSummary?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var account by remember { mutableStateOf<Triple<PaperAccount,List<PaperPosition>,Boolean>?>(null) }
    val scope=rememberCoroutineScope()
    var records by remember { mutableStateOf<List<TrackedForecast>>(emptyList()) }
    LaunchedEffect(refresh) {
        while(true) {
            try {
                val snapshot=withContext(Dispatchers.IO) { Triple(coordinator.summary(),tracker.list(),paper.snapshot()) }
                summary=snapshot.first; records=snapshot.second; account=snapshot.third; error=null
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) { error = "Не удалось прочитать локальную базу: ${e.javaClass.simpleName}" }
            kotlinx.coroutines.delay(2000)
        }
    }
    BackHandler(settings || tab != Screen.OVERVIEW.name) { if (settings) settings = false else tab = Screen.OVERVIEW.name }
    Scaffold(bottomBar = {
        if (!settings) NavigationBar { Screen.entries.forEach { screen ->
            NavigationBarItem(selected = tab == screen.name, onClick = { tab = screen.name; refresh++ }, icon = { Text(screen.symbol, style = MaterialTheme.typography.titleLarge) }, label = { Text(screen.title) })
        } }
    }) { padding ->
        Column(Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(if(settings) "Настройки" else "Trading Core", style = MaterialTheme.typography.headlineSmall)
                TextButton(onClick = { settings = !settings }) { Text(if(settings) "Назад" else "Настройки") }
            }
            if (error != null) { InfoCard("Хранилище", error!!); OutlinedButton(onClick = { refresh++ }) { Text("Повторить") } }
            if (settings) {
                FilterPanel(filters)
                RiskPanel(paper)
                InfoCard("Режимы", "Виртуальный — локальная симуляция. Демо и Live недоступны. Подключений и торговых ключей нет.")
                InfoCard("О программе", "Версия 0.8.0 · Android 8+ · Математическое ядро без ИИ и самообучения.")
            } else when (Screen.valueOf(tab)) {
                Screen.OVERVIEW -> {
                    InfoCard("Binance Futures · ${market.symbol}", market.message)
                    InfoCard("Цена · M1", "${market.price ?: "—"} · свечей ${market.bars}")
                    InfoCard("Стакан / поток сделок", market.flow?.let { "Дисбаланс ${it.imbalance} · дельта ${it.tradeDelta}" } ?: "Нет синхронизированных данных")
                    InfoCard("Ядро", "${market.phase ?: "—"} · ${market.reason}")
                    InfoCard("Рабочие записи прогнозов", summary?.working?.toString() ?: "—")
                    InfoCard("Контрольные записи", summary?.shadow?.toString() ?: "—")
                    InfoCard("Завершённые результаты", summary?.completed?.toString() ?: "—")
                    OutlinedButton(onClick = { refresh++ }) { Text("Обновить данные") }
                }
                Screen.FORECASTS -> {
                    val open=records.filter { it.open }
                    if(open.isEmpty()) InfoCard("Прогнозы", "Нет актуальных рабочих прогнозов.")
                    open.forEach { ForecastCard(it) }
                    InfoCard("Фильтрация", "Контрольные сигналы не публикуются в рабочем потоке.")
                }
                Screen.TRADING -> {
                    InfoCard("Виртуальная торговля", "Модельный счёт USDT; биржевые ордера не отправляются.")
                    account?.let { (a,positions,enabled) ->
                        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
                            Text("Открывать виртуальные позиции")
                            Switch(checked=enabled,onCheckedChange={ value -> scope.launch { try { withContext(Dispatchers.IO) { paper.setEnabled(value) }; refresh++ } catch(e:kotlinx.coroutines.CancellationException) { throw e } catch(e:Exception) { error=e.message ?: "Ошибка сохранения" } } })
                        }
                        InfoCard("Баланс USDT", "${price(a.balance)} · доступно ${price(a.available)} · резерв ${price(a.reserved)}")
                        InfoCard("Позиции", "Открыто ${a.open} · завершено ${a.closed} · непроверено ${a.uncertain} · комиссии ${price(a.fees)}")
                        if(a.uncertain>0) InfoCard("Разрыв данных", "Новые виртуальные входы заблокированы. Остаток зарезервирован до восстановления синхронного потока; затем закрывается по наблюдаемой цене.")
                        positions.forEach { p -> InfoCard("${p.asset} · ${p.side} · ${p.status}", "Вход ${price(p.entry)} · остаток ${price(p.remaining)} · TP ${p.hits}/3 · реализовано ${price(p.realized)} USDT · ${p.closeReason ?: if(p.breakEven) "Безубыток после TP1" else "Исходный стоп"}") }
                    }
                    InfoCard("DEMO / LIVE", "Недоступны; ключи и отправка ордеров не реализованы.")
                }
                Screen.HISTORY -> {
                    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                        FilterChip(selected=showStats,onClick={showStats=true},label={Text("Сделки и статистика")})
                        FilterChip(selected=!showStats,onClick={showStats=false},label={Text("Прогнозы")})
                    }
                    if(showStats) StatisticsPanel(stats) else {
                        val closed=records.filterNot { it.open }
                        if(closed.isEmpty()) InfoCard("История", "Нет завершённых рабочих прогнозов.")
                        closed.forEach { ForecastCard(it) }
                    }
                }
            }
        }
    }
}
@Composable private fun InfoCard(title: String, text: String) {
    Card(Modifier.fillMaxWidth()) { Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) { Text(title, style = MaterialTheme.typography.titleMedium); Text(text, style = MaterialTheme.typography.bodyMedium) } }
}

private fun price(value: Double): String = java.text.DecimalFormat("0.#####",java.text.DecimalFormatSymbols(java.util.Locale.US)).format(value)
private fun stamp(value: Long): String = java.text.SimpleDateFormat("dd.MM HH:mm:ss",java.util.Locale.getDefault()).format(java.util.Date(value))
@Composable private fun ForecastCard(f: TrackedForecast) {
    val c=f.candidate
    val status=when(f.status) {
        ForecastStatus.WAITING -> "Ожидает входа"
        ForecastStatus.ACTIVE -> "Активен"
        ForecastStatus.TARGETS -> "Все цели"
        ForecastStatus.STOP -> "Стоп"
        ForecastStatus.EXPIRED -> "Истёк срок входа"
        ForecastStatus.CANCELLED -> "Отменён до входа"
        ForecastStatus.UNVERIFIED -> "Разрыв данных — результат не подтверждён"
    }
    val color=when { f.status==ForecastStatus.TARGETS -> Color(0xFF4ADE80); f.status==ForecastStatus.STOP && f.hits>0 -> Color(0xFFFACC15); f.status==ForecastStatus.STOP -> Color(0xFFF87171); !f.open -> Color.Gray; c.key.side==Side.LONG -> Color(0xFF4ADE80); else -> Color(0xFFF87171) }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
            Text("${c.key.asset} · ${c.key.timeframeMs/60000}m · ${c.key.side}",color=color,style=MaterialTheme.typography.titleMedium)
            Text("${stamp(f.publishedAt)} · $status")
            Text("${c.key.setup} / ${c.key.phase}")
            Text("Вход: ${price(c.referencePrice)}" + (f.entry?.let { " · наблюдаемый: ${price(it)}" } ?: ""))
            c.targets.forEachIndexed { i,v -> Text("TP${i+1}: ${price(v)}" + if(f.hits>i) " ✓" else "",color=if(f.hits>i) Color(0xFF4ADE80) else MaterialTheme.colorScheme.onSurface) }
            Text("SL: ${price(c.invalidation)}")
            f.endedAt?.let { Text("Завершён: ${stamp(it)}") }
            f.exit?.let { Text("Последний выход: ${price(it)}") }
            f.netR?.let { Text("Расчётный результат: ${price(it)} R (не биржевая сделка)",color=if(it>=0) Color(0xFF4ADE80) else Color(0xFFF87171)) }
        }
    }
}
