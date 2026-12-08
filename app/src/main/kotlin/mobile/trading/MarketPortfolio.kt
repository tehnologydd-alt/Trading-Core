package mobile.trading

import android.content.Context
import core.ForecastTracker
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import okhttp3.*
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/** A single tracker and independent public feeds; a reconnect affects only its asset. */
internal class MarketPortfolio(context:Context, private val tracker:ForecastTracker,private val environment:core.AccountEnvironment=core.AccountEnvironment.LIVE,initial:List<String> = listOf("BTCUSDT")){
    private val appContext=context.applicationContext
    private val prefs=context.getSharedPreferences(if(environment==core.AccountEnvironment.DEMO)"demo_market_portfolio" else "market_portfolio",Context.MODE_PRIVATE)
    private val chosen=MutableStateFlow(prefs.getString("favorites",initial.joinToString(","))!!.split(",").filter{it.matches(Regex("[A-Z0-9]{1,20}USDT"))}.distinct().take(3).ifEmpty{listOf("BTCUSDT")})
    val favorites=chosen.asStateFlow()
    private val statuses=MutableStateFlow<Map<String,FeedStatus>>(emptyMap())
    val status=statuses.asStateFlow()
    private val catalogClient=OkHttpClient.Builder().connectTimeout(10,TimeUnit.SECONDS).readTimeout(15,TimeUnit.SECONDS).build()
    init { tracker.configureAssets(chosen.value.toSet()) }
    suspend fun save(next:List<String>)=withContext(Dispatchers.IO){
        val clean=next.distinct()
        tracker.configureAssets(clean.toSet()){
            check(prefs.edit().putString("favorites",clean.joinToString(",")).commit()){"Не удалось сохранить избранное"}
            chosen.value=clean
        }
    }
    internal fun restoreSelection(next:List<String>){
        tracker.restoreAssetSelection(next.toSet()){
            check(prefs.edit().putString("favorites",next.joinToString(",")).commit()){"Не удалось восстановить избранное"}
            chosen.value=next.toList()
        }
    }
    suspend fun catalog():List<String> = withContext(Dispatchers.IO){
        val req=Request.Builder().url(environment.host+"/fapi/v1/exchangeInfo").build()
        catalogClient.newCall(req).execute().use{r->
            check(r.isSuccessful){"HTTP ${r.code}"}
            val a=JSONObject(checkNotNull(r.body).string()).getJSONArray("symbols")
            buildList { for(i in 0 until a.length()){
                val v=a.getJSONObject(i);val symbol=v.getString("symbol")
                if(v.optString("status")=="TRADING" && v.optString("contractType")=="PERPETUAL" && v.optString("quoteAsset")=="USDT" && v.optString("marginAsset")=="USDT" && symbol.matches(Regex("[A-Z0-9]{1,20}USDT"))) add(symbol)
            } }.distinct().sorted().also{check(it.isNotEmpty()){"Нет доступных контрактов"}}
        }
    }
    suspend fun run(): Unit = coroutineScope {
        val jobs=mutableMapOf<String,Job>()
        try{
            chosen.collect { assets ->
                for(asset in jobs.keys.toList().filter{it !in assets}){jobs.remove(asset)?.cancelAndJoin();statuses.update{it-asset}}
                for(asset in assets.filter{it !in jobs}){
                    val feed=BinanceFeed(tracker,environment){
                        val runtime=TradingRuntime.get(appContext)
                        val virtual=core.PaperManager(runtime.ledger).risk()
                        if(environment==core.AccountEnvironment.DEMO)listOf(DemoRiskStore(appContext,{virtual}).read())
                        else listOf(virtual,LivePreparationStore(appContext).risk.read())
                    }
                    jobs[asset]=launch {
                        coroutineScope {
                            val observer=launch { feed.status.collect{v->statuses.update{it+(asset to v.copy(symbol=asset))}} }
                            try{feed.run(asset)}finally{observer.cancel()}
                        }
                    }
                }
            }
        }finally{withContext(NonCancellable){jobs.values.forEach{it.cancel()};jobs.values.forEach{it.join()};statuses.value=emptyMap()}}
    }
}
