package mobile.trading

import android.content.Context
import android.os.SystemClock
import core.*
import kotlinx.coroutines.*
import okhttp3.*
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.MediaType.Companion.toMediaType
import org.json.JSONObject
import org.json.JSONArray
import java.math.BigDecimal
import java.util.concurrent.TimeUnit

internal class LivePreparationStore(context:Context){
    private val prefs=context.applicationContext.getSharedPreferences("live_preparation_v1",Context.MODE_PRIVATE)
    fun mode()=prefs.getString("entry_mode","MANUAL")?.takeIf{it in setOf("MANUAL","AUTO")}?: "MANUAL"
    fun saveMode(value:String){require(value in setOf("MANUAL","AUTO"));LiveEntryControl.disarm();check(prefs.edit().putString("entry_mode",value).commit())}
    val risk=DemoRiskStore(context,{RiskPolicy(maxNotional=10.0,riskPercent=1.0,dailyLoss=10.0,maxPositions=1,leverage=1)}, "live_risk_v1")
}
internal data class LiveCheckResult(val plan:LiveOrderPlan,val checked:Long,val dailyNet:BigDecimal,val balance:BigDecimal,val available:BigDecimal,val intentId:String,val rules:VirtualSymbolRules,val profile:RiskPolicy)

/** Dedicated LIVE validator. Whitelist rejects every real order, cancellation and account mutation. */
internal data class LiveApiTestResult(val symbol:String,val balance:BigDecimal?,val available:BigDecimal?,val canTrade:Boolean,val accepted:Boolean,val detail:String,val time:Long)
internal class LivePreflight(private val runtime:TradingRuntime){
    private val http=OkHttpClient.Builder().callTimeout(12,TimeUnit.SECONDS).retryOnConnectionFailure(false)
        .followRedirects(false).followSslRedirects(false).build()
    private val public=setOf("/fapi/v1/time","/fapi/v1/exchangeInfo","/fapi/v1/ticker/bookTicker","/fapi/v2/ticker/price")
    private val signed=setOf("/fapi/v1/accountConfig","/fapi/v3/account","/fapi/v3/positionRisk","/fapi/v1/openOrders","/fapi/v1/openAlgoOrders","/fapi/v1/symbolConfig","/fapi/v1/commissionRate","/fapi/v1/income")
    private fun request(path:String,query:String="",api:String?=null,post:Boolean=false,authorizedLeverage:Boolean=false):String{
        require(if(post)(path==LiveOrderCheck.TEST_PATH||(authorizedLeverage&&path=="/fapi/v1/leverage"))&&api!=null else if(api==null)path in public else path in signed)
        val b=Request.Builder().url(LiveOrderCheck.HOST+path+if(!post&&query.isNotBlank())"?"+query else "")
        if(api!=null)b.header("X-MBX-APIKEY",api)
        if(post)b.post(query.toRequestBody("application/x-www-form-urlencoded".toMediaType()))else b.get()
        return http.newCall(b.build()).execute().use{r->
            val raw=checkNotNull(r.body).string()
            check(r.isSuccessful){BinanceSigning.error("LIVE",r.code,runCatching{JSONObject(raw).optInt("code")}.getOrDefault(0),path)}
            raw
        }
    }
    private fun rows(s:String):List<JSONObject>{val a=JSONArray(s);return List(a.length()){a.getJSONObject(it)}}
    /** Diagnostic only. Never creates a LiveOrderPlan, cycle, reservation or execution permission.
     * It uses exchange minimum LIMIT parameters, not hypothetical account funds.
     */
    suspend fun testApi(symbol:String,side:String="BUY"):LiveApiTestResult=withContext(Dispatchers.IO){
        require(symbol.matches(Regex("[A-Z0-9]{1,20}USDT"))&&side in setOf("BUY","SELL")){"Некорректный символ или направление"}
        val context=runtime.context
        check(!FullBackup.blocked(context)){"Сначала завершите откат"}
        val vault=DemoVault(context,AccountEnvironment.LIVE)
        val (api,secret)=vault.read()
        try{
            fun server()=JSONObject(request("/fapi/v1/time")).getLong("serverTime")
            fun signed(path:String,args:String=""):String{
                val q=(if(args.isBlank())"" else args+"&")+"timestamp="+server()+"&recvWindow=5000"
                return request(path,q+"&signature="+BinanceSigning.signature(secret,q),api)
            }
            val cfg=JSONObject(signed("/fapi/v1/accountConfig"))
            val account=JSONObject(signed("/fapi/v3/account"))
            val assets=account.getJSONArray("assets")
            val usdt=(0 until assets.length()).map{assets.getJSONObject(it)}.firstOrNull{it.optString("asset")=="USDT"}
            val balance=usdt?.optString("walletBalance")?.toBigDecimalOrNull()
            val available=usdt?.optString("availableBalance")?.toBigDecimalOrNull()
            val canTrade=cfg.getBoolean("canTrade")
            val instruments=JSONObject(request("/fapi/v1/exchangeInfo")).getJSONArray("symbols")
            val instrument=(0 until instruments.length()).map{instruments.getJSONObject(it)}.singleOrNull{it.optString("symbol")==symbol}
                ?:error("Контракт не найден в Binance LIVE")
            check(instrument.optString("status")=="TRADING"&&instrument.optString("contractType")=="PERPETUAL"&&instrument.optString("marginAsset")=="USDT"){"Контракт недоступен для теста"}
            val filters=instrument.getJSONArray("filters")
            val fs=(0 until filters.length()).map{filters.getJSONObject(it)}.associateBy{it.getString("filterType")}
            fun d(type:String,key:String)=checkNotNull(fs[type]){"Нет фильтра "+type}.getString(key).toBigDecimal()
            val quote=JSONObject(request("/fapi/v1/ticker/bookTicker","symbol="+symbol))
            check(quote.getString("symbol")==symbol){"Котировка другого символа"}
            val price=quote.getString(if(side=="BUY")"askPrice" else "bidPrice").toBigDecimal()
            val tick=d("PRICE_FILTER","tickSize")
            check(tick.signum()>0&&price.signum()>0&&price>=d("PRICE_FILTER","minPrice")&&price<=d("PRICE_FILTER","maxPrice")&&price.remainder(tick).signum()==0){"Цена не соответствует фильтру Binance"}
            val step=d("LOT_SIZE","stepSize")
            val min=d("LOT_SIZE","minQty")
            val max=d("LOT_SIZE","maxQty")
            val notional=d("MIN_NOTIONAL","notional")
            check(step.signum()>0&&min.signum()>0&&max>=min&&notional.signum()>=0){"Некорректные фильтры объёма Binance"}
            val qty=maxOf(min.divide(step,0,java.math.RoundingMode.CEILING),notional.divide(price*step,0,java.math.RoundingMode.CEILING))*step
            check(qty.signum()>0&&qty<=max){"Минимальный тестовый объём недоступен"}
            val current=vault.read()
            try{check(current.first==api&&current.second.contentEquals(secret)){"Ключ LIVE изменён"}}finally{current.second.fill(0)}
            val position=if(cfg.getBoolean("dualSidePosition"))if(side=="BUY")"LONG" else "SHORT" else "BOTH"
            val q="symbol="+symbol+"&side="+side+"&positionSide="+position+"&type=LIMIT&timeInForce=IOC&quantity="+qty.toPlainString()+"&price="+price.toPlainString()+"&timestamp="+server()+"&recvWindow=5000"
            // The sole POST allowed in this class is /fapi/v1/order/test.
            val result=try{
                val response=JSONObject(request(LiveOrderCheck.TEST_PATH,q+"&signature="+BinanceSigning.signature(secret,q),api,true))
                check(response.length()==0||response.optInt("code",0)==200){"Неожиданный ответ тестового метода"}
                true to "Binance приняла тестовую заявку. Ордер не создан."
            }catch(e:CancellationException){throw e}catch(e:Exception){
                false to (e.message?.take(350)?:"Тестовый метод не подтвердил заявку")
            }
            LiveApiTestResult(symbol,balance,available,canTrade,result.first,result.second,System.currentTimeMillis())
        }finally{secret.fill(0)}
    }
    suspend fun check(signal:String,beforeLeverageChange:(()->Unit)?=null):LiveCheckResult=withContext(Dispatchers.IO){
        val context=runtime.context
        check(!FullBackup.blocked(context)){"Сначала завершите откат"}
        val vault=DemoVault(context,AccountEnvironment.LIVE)
        val (api,secret)=vault.read()
        try{
            fun server()=JSONObject(request("/fapi/v1/time")).getLong("serverTime")
            fun get(path:String,args:String=""):String{
                val q=(if(args.isBlank())"" else args+"&")+"timestamp="+server()+"&recvWindow=5000"
                return request(path,q+"&signature="+BinanceSigning.signature(secret,q),api)
            }
            fun forecast():TrackedForecast{
                val f=checkNotNull(runtime.ledger.trackingTransaction{tracked(signal)}){"Прогноз отсутствует"}
                check(f.status==ForecastStatus.ACTIVE&&f.stored.route==OutcomeMode.WORKING&&f.hits==0&&f.enteredAt!=null&&System.currentTimeMillis()-f.enteredAt!! in 0..300_000){"Нужен свежий рабочий прогноз LIVE"}
                check(f.candidate.key.asset in runtime.portfolio.favorites.value)
                return f
            }
            val f=forecast();val c=f.candidate;val symbol=c.key.asset
            require(symbol.matches(Regex("[A-Z0-9]{1,20}USDT")))
            val profile=LivePreparationStore(context).risk.read()
            val cfg=JSONObject(get("/fapi/v1/accountConfig"))
            check(cfg.getBoolean("canTrade")&&!cfg.getBoolean("dualSidePosition")&&!cfg.getBoolean("multiAssetsMargin")){"Нужен торговый One-way / Single-Asset счёт"}
            // Initial validation only on an empty dedicated account. Never adopt existing positions.
            fun flat(){
                check(rows(get("/fapi/v3/positionRisk")).none{it.getString("positionAmt").toBigDecimal().signum()!=0}){"На LIVE есть позиции"}
                check(rows(get("/fapi/v1/openOrders")).isEmpty()&&rows(get("/fapi/v1/openAlgoOrders")).isEmpty()){"На LIVE есть открытые ордера"}
            }
            flat()
            val acc=JSONObject(get("/fapi/v3/account"))
            val ar=acc.getJSONArray("assets")
            val usdt=(0 until ar.length()).map{ar.getJSONObject(it)}.single{it.getString("asset")=="USDT"}
            val balance=usdt.getString("walletBalance").toBigDecimal();val available=usdt.getString("availableBalance").toBigDecimal()
            check(balance.signum()>0&&available.signum()>0){"Нет средств LIVE · для диагностики используйте тест API"}
            fun symbolConfig()=rows(get("/fapi/v1/symbolConfig","symbol="+symbol)).single{it.getString("symbol")==symbol}
            var config=symbolConfig()
            if(config.getInt("leverage")!=profile.leverage){
                check(beforeLeverageChange!=null){"Плечо Binance "+config.getInt("leverage")+"×; в приложении "+profile.leverage+"×. Синхронизация только при разрешённом входе."}
                flat()
                check(!LiveCycleDb(context).use{it.hasActive()}){"Есть управляемая позиция LIVE"}
                val current=vault.read()
                try{check(current.first==api&&current.second.contentEquals(secret)){"Ключ LIVE изменён"}}finally{current.second.fill(0)}
                check(forecast().candidate==c&&LivePreparationStore(context).risk.read()==profile){"Прогноз или настройки изменились"}
                val q="symbol="+symbol+"&leverage="+profile.leverage+"&timestamp="+server()+"&recvWindow=5000"
                beforeLeverageChange.invoke()
                val changed=JSONObject(request("/fapi/v1/leverage",q+"&signature="+BinanceSigning.signature(secret,q),api,true,true))
                check(changed.getString("symbol")==symbol&&changed.getInt("leverage")==profile.leverage){"Binance не подтвердила плечо"}
                config=symbolConfig()
            }
            val lev=config.getInt("leverage")
            check(lev==profile.leverage){"Плечо Binance не подтверждено"}
            val commission=JSONObject(get("/fapi/v1/commissionRate","symbol="+symbol))
            check(commission.getString("symbol")==symbol)
            val fee=maxOf(BigDecimal.ZERO,commission.getString("makerCommissionRate").toBigDecimal(),commission.getString("takerCommissionRate").toBigDecimal())
            val now=server()
            val incomes=rows(get("/fapi/v1/income","startTime="+(now/86_400_000*86_400_000)+"&endTime="+now+"&limit=1000"))
            check(incomes.size<1000){"Неполная дневная история"}
            val relevant=incomes.filter{it.getString("incomeType") in setOf("REALIZED_PNL","COMMISSION","FUNDING_FEE","INSURANCE_CLEAR")}
            check(relevant.all{it.getString("asset")=="USDT"})
            check(relevant.map{it.getString("incomeType") to it.getString("tranId")}.distinct().size==relevant.size){"Дубли доходов"}
            val daily=relevant.fold(BigDecimal.ZERO){s,j->s+j.getString("income").toBigDecimal()}
            val info=JSONObject(request("/fapi/v1/exchangeInfo")).getJSONArray("symbols")
            val instrument=(0 until info.length()).map{info.getJSONObject(it)}.single{it.getString("symbol")==symbol}
            check(instrument.getString("status")=="TRADING"&&instrument.getString("contractType")=="PERPETUAL"&&instrument.getString("marginAsset")=="USDT")
            val fa=instrument.getJSONArray("filters");val fs=(0 until fa.length()).map{fa.getJSONObject(it)}.associateBy{it.getString("filterType")}
            fun d(t:String,k:String)=checkNotNull(fs[t]).getString(k).toBigDecimal()
            val rules=VirtualSymbolRules(d("PRICE_FILTER","tickSize"),d("PRICE_FILTER","minPrice"),d("PRICE_FILTER","maxPrice"),
                d("LOT_SIZE","stepSize"),d("LOT_SIZE","minQty"),d("LOT_SIZE","maxQty"),d("MARKET_LOT_SIZE","stepSize"),d("MARKET_LOT_SIZE","minQty"),d("MARKET_LOT_SIZE","maxQty"),d("MIN_NOTIONAL","notional"))
            flat()
            val j=JSONObject(request("/fapi/v1/ticker/bookTicker","symbol="+symbol))
            val last=JSONObject(request("/fapi/v2/ticker/price","symbol="+symbol))
            check(j.getString("symbol")==symbol&&last.getString("symbol")==symbol)
            val book=ExchangeTopQuote(j.getString("bidPrice").toBigDecimal(),j.getString("bidQty").toBigDecimal(),j.getString("askPrice").toBigDecimal(),j.getString("askQty").toBigDecimal(),j.getLong("time"))
            val time=server();val anchor=SystemClock.elapsedRealtime()
            check(book.fresh(time)&&time-last.getLong("time") in 0..5000){"Котировки LIVE устарели"}
            val plan=LiveOrderCheck.plan(c,profile,rules,book,last.getString("price").toBigDecimal(),balance,available,fee,daily,config.getString("maxNotionalValue").toBigDecimal(),lev)
            check(forecast().candidate==c&&LivePreparationStore(context).risk.read()==profile){"Прогноз или настройки изменились"}
            val current=vault.read()
            try{check(current.first==api&&current.second.contentEquals(secret)){"Ключ LIVE изменён"}}finally{current.second.fill(0)}
            val account=demoFingerprint(api)
            val mode=LivePreparationStore(context).mode()
            val id=LiveIntentIdentity.forSignal(account,plan.signal)
            LiveValidationJournal(context).use{journal->
                // An immutable record precedes network I/O. A crash leaves TEST_PENDING, never a fill.
                val attempt=journal.begin(account,id,plan,mode,System.currentTimeMillis())
                try{
                    val elapsed=SystemClock.elapsedRealtime()-anchor
                    check(elapsed in 0..2000&&book.fresh(time+elapsed)){"Котировка устарела до теста"}
                    val response=JSONObject(request(LiveOrderCheck.TEST_PATH,LiveOrderCheck.testQuery(plan,time+elapsed,secret,id,BinanceSigning::signature),api,true))
                    check(response.length()==0||response.optInt("code",0)==200){"Неожиданный ответ тестового метода"}
                    val checked=System.currentTimeMillis()
                    journal.finish(attempt,LiveValidationStatus.TEST_ACCEPTED,checked,"Тест принят Binance; ордер не создан")
                    LiveCheckResult(plan,checked,daily,balance,available,id,rules,profile)
                }catch(e:Exception){
                    journal.finish(attempt,LiveValidationStatus.TEST_UNCONFIRMED,System.currentTimeMillis(),"Тест не подтверждён; реальные заявки не отправлялись")
                    throw e
                }
            }
        }finally{secret.fill(0)}
    }
}
