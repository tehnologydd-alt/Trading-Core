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
        val feed = BinanceFeed()
        lifecycleScope.launch { repeatOnLifecycle(Lifecycle.State.STARTED) { feed.run("BTCUSDT") } }
        setContent { MaterialTheme(colorScheme = darkColorScheme(primary = Color(0xFF83B9FF), background = Color(0xFF10151F), surface = Color(0xFF1A2230))) { TradingShell(coordinator, feed) } }
    }
    override fun onDestroy() { super.onDestroy(); ledger.close() }
}
private enum class Screen(val title: String, val symbol: String) {
    OVERVIEW("Обзор", "▦"), FORECASTS("Прогнозы", "◎"), TRADING("Торговля", "↕"), HISTORY("История", "≡")
}
@Composable private fun TradingShell(coordinator: ForecastCoordinator, feed: BinanceFeed) {
    val market by feed.status.collectAsState()
    var tab by rememberSaveable { mutableStateOf(Screen.OVERVIEW.name) }
    var settings by rememberSaveable { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    var summary by remember { mutableStateOf<LedgerSummary?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(refresh) {
        summary = null; error = null
        try { summary = withContext(Dispatchers.IO) { coordinator.summary() } }
        catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Exception) { error = "Не удалось прочитать локальную базу: ${e.javaClass.simpleName}" }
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
                InfoCard("Фильтр эффективности", "2 убытка — наблюдение; 3 подряд либо 4 из 5 при отрицательном результате — блокировка. Минимум 24 часа; восстановление после 3 положительных контрольных результатов подряд и положительной контрольной серии. Настройки пока фиксированы.")
                InfoCard("Режимы", "Виртуальный — основа проекта. Демо и Live недоступны. Подключений и торговых ключей нет.")
                InfoCard("О программе", "Версия 0.3.0 · Android 8+ · Математическое ядро без ИИ и самообучения.")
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
                    InfoCard("Прогнозы", if (summary?.working == 0) "Рабочих прогнозов пока нет." else "Рабочих записей: ${summary?.working ?: "—"}. Карточки и сопровождение — этап 4.")
                    InfoCard("Фильтрация", "Контрольные сигналы не публикуются в рабочем потоке.")
                }
                Screen.TRADING -> {
                    InfoCard("Виртуальная торговля", "Исполнение ещё не реализовано. Сделки не отправляются.")
                    TradingMode.entries.forEach { mode -> InfoCard(mode.name, if(ModePolicy.available(mode)) "Запланированный локальный режим" else "Недоступен") }
                }
                Screen.HISTORY -> InfoCard("История результатов", summary?.let { "Записей закрытия: ${it.completed}. Детальная история — следующий этап интеграции." } ?: "Нет данных хранилища.")
            }
        }
    }
}
@Composable private fun InfoCard(title: String, text: String) {
    Card(Modifier.fillMaxWidth()) { Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) { Text(title, style = MaterialTheme.typography.titleMedium); Text(text, style = MaterialTheme.typography.bodyMedium) } }
}
