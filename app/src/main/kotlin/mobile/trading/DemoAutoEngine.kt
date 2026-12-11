package mobile.trading

import android.content.Context
import core.*
import kotlinx.coroutines.*
import okhttp3.*
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.MediaType.Companion.toMediaType
import org.json.JSONObject
import org.json.JSONArray
import java.math.BigDecimal
import java.math.RoundingMode
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.TimeUnit

// All automatic and manual DEMO writes use this one process lock.
internal object DemoExecutionLock
internal class DemoAutoStore(private val context:Context,prefsName:String="demo_auto_v1"){
    private val p=context.getSharedPreferences(prefsName,Context.MODE_PRIVATE)
    fun enabled()=p.getBoolean("enabled",false)
    fun handoffEnabled()=p.getBoolean("handoff",false)
    fun enableHandoff(v:Boolean){
        if(!v){check(p.edit().putBoolean("handoff",false).commit());return}
        synchronized(DemoExecutionLock){check(p.edit().putBoolean("handoff",true).commit())}
    }
    fun armedAt()=p.getLong("armed",0)
    fun lastAttempt()=p.getLong("attempt",0)
    // Legacy single cycle remains readable until first successful atomic write of v2 state.
    fun states():List<JSONObject>{
        val raw=p.getString("cycles_v2",null)
        if(raw==null)return listOfNotNull(p.getString("cycle",null)?.let{JSONObject(it)})
        val rows=JSONArray(raw)
        return List(rows.length()){rows.getJSONObject(it)}
    }
    fun activeStates()=states().filter{it.getString("phase")!="DONE"}
    internal fun restoreCompleted(rows:List<JSONObject>,attempt:Long){
        check(!active()&&rows.all{it.getString("phase")=="DONE"}&&rows.size<=3)
        enable(false);enableHandoff(false);write(rows,attempt.coerceAtLeast(0));message("Автовход выключен после восстановления")
    }
    fun active()=activeStates().isNotEmpty()
    fun state()=states().lastOrNull()
    private fun write(rows:List<JSONObject>,at:Long?=null){
        check(rows.map{it.getString("signal")}.distinct().size==rows.size)
        val edit=p.edit().putString("cycles_v2",JSONArray(rows).toString()).remove("cycle")
        if(at!=null)edit.putLong("attempt",maxOf(at,lastAttempt()))
        check(edit.commit()){"Не удалось сохранить состояние DEMO"}
    }
    fun status()=p.getString("status","Автовход выключен")!!
    fun message(s:String){p.edit().putString("status",s).apply()}
    fun enable(v:Boolean){
        if(!v){check(p.edit().putBoolean("enabled",false).commit());return}
        synchronized(DemoExecutionLock){check(p.edit().putBoolean("enabled",true).putLong("armed",System.currentTimeMillis()).commit())}
    }
    fun save(s:JSONObject){
        val rows=states()
        check(rows.any{it.getString("signal")==s.getString("signal")}){"Цикл DEMO отсутствует"}
        val previous=rows.first{it.getString("signal")==s.getString("signal")}
        write(rows.map{if(it.getString("signal")==s.getString("signal"))s else it})
        TradingAlerts.demoProgress(context,previous,s)
    }
    fun begin(s:JSONObject,at:Long){
        if(s.optBoolean("adopted")){
            // An adopted position begins with protection, never an entry intent.
            require(s.getString("phase")=="NEED_STOP"&&s.getString("marketSource")=="DEMO")
            require(s.getString("entryOrderId").matches(Regex("[1-9][0-9]*"))&&s.getLong("entryExchangeTime")>0)
            require(s.getString("qty").toBigDecimal().signum()>0&&s.getString("qty").toBigDecimal().compareTo(s.getString("filled").toBigDecimal())==0)
            require(s.getString("avgPrice").toBigDecimal().signum()>0)
        }
        val rows=states()
        val active=rows.filter{it.getString("phase")!="DONE"}
        check(active.size<3&&active.none{it.getString("symbol")==s.getString("symbol")})
        check(rows.none{it.getString("signal")==s.getString("signal")})
        // Commit completed history before replacing it in the preference snapshot.
        DemoExecutionArchive(context).use{db->rows.filter{it.getString("phase")=="DONE"}.forEach{db.save(it)}}
        write(active+s,at)
    }
}
private class AutoApiError(val code:Int,val status:Int):IllegalStateException("DEMO HTTP "+status+" · Binance "+code)
private class DemoAutoApi(private val api:String,private val key:ByteArray){
    companion object {
        private val http=OkHttpClient.Builder().connectTimeout(8,TimeUnit.SECONDS).callTimeout(12,TimeUnit.SECONDS).retryOnConnectionFailure(false).followRedirects(false).followSslRedirects(false).build()
    }
    private fun raw(method:String,path:String,q:String="",signed:Boolean=true):String{
        val allowed=setOf("/fapi/v1/time","/fapi/v1/exchangeInfo","/fapi/v1/positionSide/dual","/fapi/v3/account","/fapi/v3/positionRisk","/fapi/v1/openOrders","/fapi/v1/openAlgoOrders","/fapi/v1/order","/fapi/v1/algoOrder","/fapi/v1/leverage","/fapi/v1/symbolConfig","/fapi/v1/commissionRate","/fapi/v1/income","/fapi/v2/ticker/price","/fapi/v1/klines","/fapi/v1/allOrders")
        require(path in allowed)
        require(method=="GET"||(path in setOf("/fapi/v1/order","/fapi/v1/algoOrder")&&method in setOf("POST","DELETE"))||(path=="/fapi/v1/leverage"&&method=="POST"))
        val url=DemoOrderProtocol.HOST+path+if(q.isNotEmpty()&&method!="POST")"?"+q else ""
        val b=Request.Builder().url(url)
        if(signed)b.header("X-MBX-APIKEY",api)
        when(method){"POST"->b.post(q.toRequestBody("application/x-www-form-urlencoded".toMediaType()));"DELETE"->b.delete();else->b.get()}
        return http.newCall(b.build()).execute().use{r->
            val body=r.body?.string()?:error("Пустой ответ DEMO")
            if(!r.isSuccessful)throw AutoApiError(runCatching{JSONObject(body).optInt("code")}.getOrDefault(0),r.code)
            body
        }
    }
    private var server=0L
    private var anchor=0L
    private fun signed(method:String,path:String,args:String=""):String{
        val elapsed=android.os.SystemClock.elapsedRealtime()
        if(server==0L||elapsed-anchor>20_000){server=JSONObject(raw("GET","/fapi/v1/time",signed=false)).getLong("serverTime");anchor=android.os.SystemClock.elapsedRealtime()}
        val q=(if(args.isEmpty())"" else args+"&")+"timestamp="+(server+android.os.SystemClock.elapsedRealtime()-anchor)+"&recvWindow=5000"
        return raw(method,path,q+"&signature="+DemoProtocol.hmac(key,q))
    }
    fun obj(path:String,args:String="")=JSONObject(signed("GET",path,args))
    fun list(path:String,args:String=""):List<JSONObject>{val a=JSONArray(signed("GET",path,args));return List(a.length()){a.getJSONObject(it)}}
    fun post(path:String,args:String)=JSONObject(signed("POST",path,args))
    fun cancel(path:String,args:String)=JSONObject(signed("DELETE",path,args))
    fun rules(symbol:String):DemoSymbolRules{
        val a=JSONObject(raw("GET","/fapi/v1/exchangeInfo",signed=false)).getJSONArray("symbols")
        val s=(0 until a.length()).map{a.getJSONObject(it)}.firstOrNull{it.getString("symbol")==symbol}?:error("Нет контракта DEMO")
        check(s.getString("status")=="TRADING"&&s.getString("contractType")=="PERPETUAL"&&s.getString("marginAsset")=="USDT")
        val filters=s.getJSONArray("filters")
        fun filter(type:String)=(0 until filters.length()).map{filters.getJSONObject(it)}.first{it.getString("filterType")==type}
        val l=filter("LOT_SIZE");val p=filter("PRICE_FILTER");val n=filter("MIN_NOTIONAL")
        fun d(j:JSONObject,k:String)=j.getString(k).toBigDecimal()
        return DemoSymbolRules(d(l,"minQty"),d(l,"maxQty"),d(l,"stepSize"),d(p,"minPrice"),d(p,"maxPrice"),d(p,"tickSize"),d(n,"notional"))
    }
    fun symbolConfig(symbol:String)=list("/fapi/v1/symbolConfig","symbol="+symbol).single{it.getString("symbol")==symbol}
    fun leverage(symbol:String,wanted:Int):JSONObject{
        require(wanted in 1..MAX_TRADING_LEVERAGE)
        val before=symbolConfig(symbol)
        if(before.getInt("leverage")!=wanted){
            val changed=post("/fapi/v1/leverage","symbol="+symbol+"&leverage="+wanted)
            check(changed.getString("symbol")==symbol&&changed.getInt("leverage")==wanted){"Биржа не подтвердила плечо"}
        }
        return symbolConfig(symbol).also{check(it.getInt("leverage")==wanted){"Не подтверждено плечо DEMO"}}
    }
    fun fee(symbol:String):BigDecimal{
        val f=obj("/fapi/v1/commissionRate","symbol="+symbol)
        check(f.getString("symbol")==symbol)
        val rate=maxOf(f.getString("makerCommissionRate").toBigDecimal(),f.getString("takerCommissionRate").toBigDecimal(),BigDecimal.ZERO)
        check(rate<BigDecimal("0.01")){"Неизвестная комиссия DEMO"}
        return rate
    }
    fun dailyNet():BigDecimal{
        val now=JSONObject(raw("GET","/fapi/v1/time",signed=false)).getLong("serverTime")
        val start=now/86_400_000L*86_400_000L
        val rows=list("/fapi/v1/income","startTime="+start+"&endTime="+now+"&limit=1000")
        check(rows.size<1000){"Дневная история достигла лимита; новые входы заблокированы"}
        val tradingTypes=setOf("REALIZED_PNL","COMMISSION","FUNDING_FEE","INSURANCE_CLEAR")
        val relevant=rows.filter{it.getString("incomeType") in tradingTypes}
        check(relevant.all{it.getString("asset")=="USDT"}){"Дневной P&L в нескольких валютах; новые входы заблокированы"}
        return relevant.distinctBy{it.getString("incomeType") to it.getString("tranId")}.fold(BigDecimal.ZERO){a,j->a+j.getString("income").toBigDecimal()}
    }
    fun demoTime()=JSONObject(raw("GET","/fapi/v1/time",signed=false)).getLong("serverTime")
    fun contractQuote(symbol:String):Pair<Long,BigDecimal>{
        require(symbol.matches(Regex("[A-Z0-9]{1,20}USDT")))
        val j=JSONObject(raw("GET","/fapi/v2/ticker/price","symbol="+symbol,signed=false))
        check(j.getString("symbol")==symbol)
        val t=j.getLong("time");val price=j.getString("price").toBigDecimal()
        check(price.signum()>0&&demoTime()-t in 0..5000){"DEMO: цена контракта устарела"}
        return t to price
    }
    fun targetCandles(symbol:String,from:Long,to:Long):JSONArray{
        require(symbol.matches(Regex("[A-Z0-9]{1,20}USDT"))&&from>0&&to>=from)
        return JSONArray(raw("GET","/fapi/v1/klines","symbol="+symbol+"&interval=1m&startTime="+from+"&endTime="+to+"&limit=500",signed=false))
    }
    fun positions()=list("/fapi/v3/positionRisk").filter{it.getString("positionAmt").toBigDecimal().signum()!=0}
    fun normal()=list("/fapi/v1/openOrders")
    fun algo()=list("/fapi/v1/openAlgoOrders")
    fun recentOrders(symbol:String,now:Long):List<JSONObject>{
        require(symbol.matches(Regex("[A-Z0-9]{1,20}USDT"))&&now>86_400_000L)
        val rows=list("/fapi/v1/allOrders","symbol="+symbol+"&startTime="+(now-86_400_000L)+"&endTime="+now+"&limit=1000")
        check(rows.size<1000){"DEMO: история достигла лимита"}
        return rows
    }
    fun order(symbol:String,id:String)=obj("/fapi/v1/order","symbol="+symbol+"&origClientOrderId="+id)
    fun conditional(id:String)=obj("/fapi/v1/algoOrder","clientAlgoId="+id)
}
internal class DemoAutoEngine(private val runtime:TradingRuntime){
    private val context=runtime.context
    private val store=DemoAutoStore(context)
    private val riskStore=DemoRiskStore(context,{PaperManager(runtime.ledger).risk()})
    private val vault=DemoVault(context,AccountEnvironment.DEMO)
    private val manual=DemoIntentJournal(context)
    private fun fingerprint(api:String)=MessageDigest.getInstance("SHA-256").digest(api.toByteArray()).joinToString(""){"%02x".format(it.toInt() and 255)}
    private fun opposite(side:String)=if(side=="BUY")"SELL" else "BUY"
    private fun plain(d:BigDecimal)=d.stripTrailingZeros().toPlainString()
    private fun phase(s:JSONObject,value:String){s.put("phase",value);store.save(s)}
    private fun id(s:JSONObject,suffix:String)=s.getString("base")+"-"+suffix
    private fun positions(api:DemoAutoApi,s:JSONObject):BigDecimal{
        val p=api.positions().filter{it.getString("symbol")==s.getString("symbol")}
        check(p.size<=1&&p.all{it.getString("positionSide")=="BOTH"}){"Неоднозначная позиция по активу; требуется ручная проверка"}
        val amount=p.singleOrNull()?.getString("positionAmt")?.toBigDecimal()?:BigDecimal.ZERO
        check(amount.signum()==0||amount.signum()==if(s.getString("side")=="BUY")1 else -1){"Направление позиции изменено"}
        val filled=s.optString("filled","0").toBigDecimal()
        if(filled.signum()>0)check(amount.abs()<=filled){"Объём позиции изменён извне"}
        val now=System.currentTimeMillis()
        if(amount.signum()!=0){s.put("seenPosition",true);s.remove("flatFirstAt")}
        else if(!s.has("flatFirstAt"))s.put("flatFirstAt",now)
        s.put("remaining",plain(amount.abs())).put("positionCheckedAt",now)
        val row=p.singleOrNull()
        if(row!=null&&s.optBoolean("adopted")){
            check(row.getString("entryPrice").toBigDecimal().compareTo(s.getString("avgPrice").toBigDecimal())==0){"DEMO: средняя цена принятой позиции изменилась"}
            val allowed=(ProtectionPolicy.demoProtectionSuffixes()+listOf("t0","t1","t2","x")).map{id(s,it)}.toSet()
            check(api.normal().filter{it.getString("symbol")==s.getString("symbol")}.all{it.getString("clientOrderId") in allowed}&&api.algo().filter{it.getString("symbol")==s.getString("symbol")}.all{it.getString("clientAlgoId") in allowed}){"DEMO: обнаружен сторонний ордер; сопровождение требует сверки"}
        }
        if(row!=null){s.put("positionPnl",row.optString("unRealizedProfit",""));s.put("positionEntry",row.optString("entryPrice",""));s.put("actualLeverage",row.optString("leverage",s.optString("actualLeverage")))}
        else{s.remove("positionPnl");s.remove("positionEntry")}
        store.save(s)
        return amount.abs()
    }
    suspend fun run(){
        while(currentCoroutineContext().isActive){
            try{
                withContext(Dispatchers.IO){synchronized(DemoExecutionLock){tick()}}
            }catch(e:CancellationException){throw e}
            catch(e:Exception){
                val message="DEMO: "+(if(e is IllegalStateException)e.message?.take(180) else e.javaClass.simpleName)
                store.message(message)
                // Account-level failure is not attributed to unrelated forecast cards.
            }
            // Wake on private order/account events; never overlap ticks or bypass REST preflight.
            delay(1000)
            runtime.demoObserver.awaitExecution()
        }
    }
    private fun tick(){
        if(!store.enabled()&&!store.active()&&!store.handoffEnabled())return
        if(!vault.exists()){store.message("Подключите тестовый API");return}
        val (apiKey,key)=vault.read()
        try{
            val api=DemoAutoApi(apiKey,key)
            val current=store.activeStates()
            check(current.all{it.getString("account")==fingerprint(apiKey)}){"Ключ DEMO изменён; восстановите исходное подключение"}
            // First service uncertain/unprotected entries, then regular monitoring. Isolate a cycle failure.
            var failed=false
            for(s in current.sortedBy{if(it.getString("phase")=="MONITOR")1 else 0}){
                try{follow(api,s)}catch(ex:Exception){
                    if(ex is CancellationException)throw ex
                    failed=true
                    val message="DEMO "+s.getString("symbol")+": "+(if(ex is IllegalStateException)ex.message?.take(160) else ex.javaClass.simpleName)
                    s.put("lastError",message).put("errorAt",System.currentTimeMillis());store.save(s);store.message(message)
                }
            }
            if(failed||!runtime.wantsMonitoring())return
            if(store.handoffEnabled()&&store.activeStates().isEmpty()&&adoptExisting(api,fingerprint(apiKey)))return
            if(!store.enabled())return
            val active=store.activeStates()
            val policy=riskStore.read()
            val maxPositions=minOf(3,policy.maxPositions,runtime.demoPortfolio.favorites.value.size)
            if(active.size>=maxPositions){store.message("DEMO: сопровождается "+active.size+" / "+maxPositions+" позиций");return}
            val checkTime=System.currentTimeMillis()
            if(active.any{it.getString("phase")!="MONITOR"||it.optString("moveState").isNotBlank()||it.optString("slStatus")!="NEW"||checkTime-it.optLong("slCheckedAt",0) !in 0..30_000||checkTime-it.optLong("positionCheckedAt",0) !in 0..30_000||it.optString("lastError").isNotBlank()}){
                store.message("DEMO: новые входы заблокированы до сверки защиты");return
            }
            // Reconcile actual account before selecting a new forecast, even if no signal is pending.
            verifyOwned(api,active)
            val occupied=active.map{it.getString("symbol")}.toSet()
            val seen=store.states().map{it.getString("signal")}.toSet()
            val previous=manual.read()
            check(previous==null||DemoOrderProtocol.terminal(previous.status)){"Сначала завершите ручной DEMO-ордер"}
            val now=System.currentTimeMillis()
            val f=runtime.demoTracker.list(limit=100).filter{it.status==ForecastStatus.ACTIVE&&it.stored.route==OutcomeMode.WORKING&&it.enteredAt!=null}.filter{
                val t=it.enteredAt!!;t>store.armedAt()&&now-t in -2000..30_000&&it.hits==0&&it.candidate.key.asset in runtime.demoPortfolio.favorites.value&&it.candidate.key.asset !in occupied&&it.candidate.id !in seen
            }.maxByOrNull{it.enteredAt!!}
            if(f==null){store.message("DEMO: "+active.size+" / "+maxPositions+" · ожидание нового входа");return}
            if(DemoExecutionArchive(context).use{it.read(setOf(f.candidate.id)).isNotEmpty()})return
            val m=runtime.demoPortfolio.status.value[f.candidate.key.asset]
            if(m?.flow==null||freshQuote(m.price,m.tradeAge,m.sampledElapsedMs,android.os.SystemClock.elapsedRealtime())==null){store.message("Авто DEMO: нет свежего потока");return}
            // Dedicated account: only positions and orders owned by existing cycles are allowed.
            check(!api.obj("/fapi/v1/positionSide/dual").getBoolean("dualSidePosition")){"Требуется One-way"}
            verifyOwned(api,active)
            val account=api.obj("/fapi/v3/account")
            val assets=account.getJSONArray("assets")
            val usdt=(0 until assets.length()).map{assets.getJSONObject(it)}.first{it.getString("asset")=="USDT"}
            val available=usdt.getString("availableBalance").toBigDecimal();val balance=usdt.getString("walletBalance").toBigDecimal()
            check(available.signum()>0&&balance.signum()>0){"Нет доступной маржи DEMO"}
            val c=f.candidate;check(AccountEnvironment.forForecast(c.id)==AccountEnvironment.DEMO){"DEMO: неверный источник прогноза"};val long=c.key.side==Side.LONG
            val rules=api.rules(c.key.asset)
            val daily=api.dailyNet()
            val reserved=active.fold(BigDecimal.ZERO){sum,s->sum+reservedRisk(s)}
            val remainingRisk=DemoAutoMath.remainingDailyRisk(BigDecimal.valueOf(policy.dailyLoss),daily,reserved)
            if(remainingRisk.signum()==0){store.message("DEMO: дневной лимит убытка достигнут · UTC");return}
            val fee=api.fee(c.key.asset)
            val config=api.leverage(c.key.asset,policy.leverage)
            val entry=DemoAutoMath.round(BigDecimal.valueOf(f.entry!!),rules.tick,!long)
            val stop=DemoAutoMath.round(BigDecimal.valueOf(c.invalidation),rules.tick,long)
            val targets=c.targets.map{DemoAutoMath.round(BigDecimal.valueOf(it),rules.tick,!long)}
            check(if(long)stop<entry&&targets.first()>entry else stop>entry&&targets.first()<entry){"Уровни невалидны после округления"}
            val qty=DemoAutoMath.riskQuantity(entry,stop,fee,balance,available,BigDecimal.valueOf(policy.maxNotional),BigDecimal.valueOf(policy.riskPercent),remainingRisk,policy.leverage,config.getString("maxNotionalValue").toBigDecimal(),rules,policy.sizing)
            val draft=DemoLimitDraft(c.key.asset,if(long)"BUY" else "SELL",qty,entry)
            rules.validate(draft)
            // Verify a feasible exit before recording the entry.
            val plannedTargets=if(policy.sizing==PositionSizing.AMOUNT)checkNotNull(PriorityTargets.allocate(qty,entry,targets,fee,long,rules.step,rules.minQty,rules.minNotional,policy.targetCount,stop,0.0,policy.maxTradeLoss>0)){"Недостаточный объём для прибыльного распределения TP"}
            else DemoAutoMath.targets(qty,targets,rules.step,rules.minQty,rules.minNotional,policy.targetCount)
            val refusal=TradeBudget.refusal(long,entry,stop,plannedTargets.map{it.qty},plannedTargets.map{it.price},fee,policy)
            check(refusal==null){refusal?:"План не прошёл проверку"}
            val s=JSONObject().put("phase","ENTRY_PENDING").put("signal",c.id).put("base","ta-"+UUID.randomUUID().toString().replace("-","").take(26))
                .put("symbol",c.key.asset).put("side",draft.side).put("entry",plain(entry)).put("stop",plain(stop)).put("qty",plain(qty))
                .put("priorityTargets",policy.sizing==PositionSizing.AMOUNT).put("minNetRR",0.0).put("coverInitialRisk",policy.maxTradeLoss>0).put("requestedTargets",policy.targetCount).put("targets",JSONArray(targets.map{plain(it)})).put("step",plain(rules.step)).put("minQty",plain(rules.minQty)).put("minNotional",plain(rules.minNotional))
                .put("account",fingerprint(apiKey)).put("marketSource","DEMO").put("index",0)
                .put("actualLeverage",config.getInt("leverage").toString()).put("marginType",config.optString("marginType"))
                .put("tick",plain(rules.tick)).put("feeRate",plain(fee)).put("breakEven",true)
                .put("dailyNetBefore",plain(daily)).put("beState","WAITING")
            // Preflight can take time: recheck the same forecast immediately before recording/sending.
            if(!store.enabled()||!runtime.wantsMonitoring())return
            val still=runtime.demoLedger.trackingTransaction{tracked(c.id)}
            val fresh=runtime.demoPortfolio.status.value[c.key.asset]
            if(still?.status!=ForecastStatus.ACTIVE||still.hits!=0||System.currentTimeMillis()-f.enteredAt!! !in -2000..30_000||fresh?.flow==null||freshQuote(fresh.price,fresh.tradeAge,fresh.sampledElapsedMs,android.os.SystemClock.elapsedRealtime())==null){store.message("DEMO: прогноз устарел до отправки");return}
            verifyOwned(api,active)
            // Recheck portfolio risk after the slower preflight. Existing exposure is conservatively reserved at original size.
            check(DemoAutoMath.remainingDailyRisk(BigDecimal.valueOf(policy.dailyLoss),api.dailyNet(),reserved)>=qty*((entry-stop).abs()+(entry+stop)*fee)){"Дневной резерв риска изменился"}
            if(!store.enabled()||!runtime.wantsMonitoring()||System.currentTimeMillis()-f.enteredAt!! !in -2000..30_000)return
            if(riskStore.read()!=policy){store.message("DEMO: настройки изменены, повторная оценка");return}
            store.begin(s,f.enteredAt!!)
            store.message("DEMO: отправка IOC · "+c.key.asset)
            val order=api.post("/fapi/v1/order","symbol="+draft.symbol+"&side="+draft.side+"&positionSide=BOTH&type=LIMIT&timeInForce=IOC&quantity="+plain(qty)+"&price="+plain(entry)+"&newClientOrderId="+id(s,"e")+"&newOrderRespType=RESULT")
            entryResult(s,order)
            follow(api,s)
        }finally{key.fill(0)}
    }
    /** Only the explicitly enabled DEMO handoff; never posts an entry or changes leverage. */
    private fun adoptExisting(api:DemoAutoApi,account:String):Boolean{
        val rows=api.positions()
        if(rows.isEmpty())return false
        val row=rows.singleOrNull()?:error("Перехват DEMO: требуется одна открытая позиция")
        check(row.getString("positionSide")=="BOTH"&&!api.obj("/fapi/v1/positionSide/dual").getBoolean("dualSidePosition")){"Перехват DEMO: требуется One-way"}
        check(api.normal().isEmpty()&&api.algo().isEmpty()){"Перехват DEMO: есть сторонние ордера; не изменяем их"}
        val intent=manual.read()
        check(intent==null||DemoOrderProtocol.terminal(intent.status)){"Перехват DEMO: ручная заявка ещё не завершена"}
        val symbol=row.getString("symbol")
        check(symbol in runtime.demoPortfolio.favorites.value&&symbol.matches(Regex("[A-Z0-9]{1,20}USDT"))){"Перехват DEMO: актив не в избранном"}
        val amount=row.getString("positionAmt").toBigDecimal()
        val qty=amount.abs();val average=row.getString("entryPrice").toBigDecimal();val long=amount.signum()>0
        val side=if(long)"BUY" else "SELL"
        val now=api.demoTime()
        val recent=api.recentOrders(symbol,now).filter{it.getString("executedQty").toBigDecimal().signum()>0}
        val latest=recent.maxWithOrNull(compareBy<JSONObject>{it.getLong("updateTime")}.thenBy{it.getString("orderId").toBigDecimal()})?:error("Перехват DEMO: нет подтверждённого входа")
        val orderId=latest.getString("orderId")
        val entryTime=latest.getLong("updateTime")
        check(orderId.matches(Regex("[0-9]+"))&&orderId!="0"&&latest.getString("symbol")==symbol&&latest.getString("positionSide")=="BOTH"&&latest.getString("side")==side&&!latest.getBoolean("reduceOnly")&&DemoOrderProtocol.terminal(latest.getString("status"))&&latest.getString("executedQty").toBigDecimal().compareTo(qty)==0&&latest.getString("avgPrice").toBigDecimal().compareTo(average)==0&&now-entryTime in 0..86_400_000L){"Перехват DEMO: фактический вход не совпадает с последним исполненным ордером"}
        val candidates=runtime.demoTracker.list(limit=100).filter{
            it.status==ForecastStatus.ACTIVE&&it.stored.route==OutcomeMode.WORKING&&it.hits==0&&it.candidate.key.asset==symbol&&
                it.candidate.key.side==(if(long)Side.LONG else Side.SHORT)&&AccountEnvironment.forForecast(it.candidate.id)==AccountEnvironment.DEMO&&it.enteredAt?.let{t->now-t in 0..300_000L}==true
        }
        val f=candidates.singleOrNull()?:error("Перехват DEMO: нужен один свежий подходящий прогноз без достигнутых TP")
        val c=f.candidate
        check(store.states().none{it.getString("signal")==c.id}&&DemoExecutionArchive(context).use{it.read(setOf(c.id)).isEmpty()}){"Перехват DEMO: прогноз уже использован"}
        val policy=riskStore.read()
        val rules=api.rules(symbol)
        val fee=api.fee(symbol)
        val config=api.symbolConfig(symbol)
        val lev=config.getInt("leverage")
        check(lev in 1..MAX_TRADING_LEVERAGE)
        val quote=api.contractQuote(symbol).second
        val levels=DemoHandoff.plan(symbol,long,qty,average,quote,BigDecimal.valueOf(c.invalidation),c.targets.map{BigDecimal.valueOf(it)},rules,policy.targetCount)
        val refreshed=api.positions().singleOrNull()?:error("Перехват DEMO: позиция изменилась")
        check(refreshed.getString("symbol")==symbol&&refreshed.getString("positionSide")=="BOTH"&&refreshed.getString("positionAmt").toBigDecimal().compareTo(amount)==0&&refreshed.getString("entryPrice").toBigDecimal().compareTo(average)==0&&api.normal().isEmpty()&&api.algo().isEmpty()){"Перехват DEMO: счёт изменился при проверке"}
        val still=runtime.demoLedger.trackingTransaction{tracked(c.id)}
        check(still?.status==ForecastStatus.ACTIVE&&still.hits==0&&riskStore.read()==policy&&store.handoffEnabled()&&runtime.wantsMonitoring()){"Перехват DEMO: параметры изменились"}
        val s=JSONObject().put("phase","NEED_STOP").put("signal",c.id).put("base","ta-"+UUID.randomUUID().toString().replace("-","").take(26))
            .put("symbol",symbol).put("side",side).put("entry",plain(average)).put("avgPrice",plain(average)).put("stop",plain(levels.stop))
            .put("qty",plain(qty)).put("filled",plain(qty)).put("entryStatus",latest.getString("status")).put("entryOrderId",orderId)
            .put("entryExchangeTime",entryTime).put("adopted",true).put("adoptedAt",now).put("trailCursor",(now/60_000L+1)*60_000L)
            .put("requestedTargets",policy.targetCount).put("targets",JSONArray(levels.targets.map{plain(it)})).put("step",plain(rules.step)).put("minQty",plain(rules.minQty)).put("minNotional",plain(rules.minNotional))
            .put("plan",JSONArray(levels.allocation.map{JSONObject().put("p",plain(it.price)).put("q",plain(it.qty))}))
            .put("account",account).put("marketSource","DEMO").put("index",0).put("actualLeverage",lev.toString()).put("marginType",config.optString("marginType"))
            .put("tick",plain(rules.tick)).put("feeRate",plain(fee)).put("breakEven",true).put("beState","WAITING")
        if(!store.handoffEnabled()||!runtime.wantsMonitoring())return true
        store.begin(s,now)
        store.message("DEMO: существующий вход "+symbol+" принят; выставляется защита")
        follow(api,s)
        return true
    }
    private fun reservedRisk(s:JSONObject):BigDecimal{
        val entry=s.getString("entry").toBigDecimal()
        val stop=s.getString("stop").toBigDecimal()
        val qty=s.getString("qty").toBigDecimal()
        val fee=s.optString("feeRate").toBigDecimalOrNull()?:error("Для старой позиции нет ставки комиссии; новые входы заблокированы")
        return DemoAutoMath.reservedRisk(entry,stop,qty,fee)
    }
    private fun verifyOwned(api:DemoAutoApi,active:List<JSONObject>){
        val bySymbol=active.associateBy{it.getString("symbol")}
        check(bySymbol.size==active.size)
        val positions=api.positions()
        check(positions.map{it.getString("symbol")}.distinct().size==positions.size)
        for(p in positions){
            val s=bySymbol[p.getString("symbol")]?:error("Сторонняя позиция DEMO; новые входы заблокированы")
            val amount=p.getString("positionAmt").toBigDecimal()
            val sign=if(s.getString("side")=="BUY")1 else -1
            check(p.getString("positionSide")=="BOTH"&&amount.signum()==sign&&amount.abs()<=s.getString("filled").toBigDecimal()){"Объём или направление изменены извне"}
        }
        // Missing position is not permission to reopen: finish its reconciliation first.
        check(positions.map{it.getString("symbol")}.toSet()==bySymbol.keys){"Ожидается сверка открытых позиций"}
        val normal=api.normal();val algo=api.algo()
        check(normal.all{o->bySymbol[o.getString("symbol")]?.let{s->o.getString("clientOrderId").startsWith(s.getString("base")+"-")}==true}){"Сторонний обычный ордер DEMO"}
        check(algo.all{o->bySymbol[o.getString("symbol")]?.let{s->o.getString("clientAlgoId").startsWith(s.getString("base")+"-")}==true}){"Сторонний защитный ордер DEMO"}
        for(s in active){
            val suffix=activeStop(s)
            check(algo.any{it.getString("symbol")==s.getString("symbol")&&it.getString("clientAlgoId")==id(s,suffix)}){"SL отсутствует в списке открытых ордеров"}
        }
    }
    private fun entryResult(s:JSONObject,j:JSONObject){
        check(j.getString("clientOrderId")==id(s,"e")&&j.getString("symbol")==s.getString("symbol"))
        s.put("entryStatus",j.getString("status")).put("entryOrderId",j.getString("orderId")).put("avgPrice",j.optString("avgPrice","")).put("entryCheckedAt",System.currentTimeMillis())
        j.optLong("updateTime",0).takeIf{it>0}?.let{s.put("entryExchangeTime",it)}
        s.remove("lastError")
        val fill=j.getString("executedQty").toBigDecimal()
        check(fill.signum()>=0&&fill<=s.getString("qty").toBigDecimal())
        s.put("filled",plain(fill));store.save(s)
        if(!DemoOrderProtocol.terminal(j.getString("status")))return
        if(fill.signum()==0){phase(s,"DONE");store.message("DEMO: IOC не исполнен")}else phase(s,"NEED_STOP")
    }
    private fun stopResult(s:JSONObject,j:JSONObject,suffix:String="s"){
        check(j.getString("clientAlgoId")==id(s,suffix))
        s.put("slStatus",j.getString("algoStatus")).put("slCheckedAt",System.currentTimeMillis()).put("slAlgoId",j.optString("algoId",""))
        j.optString("actualOrderId","").takeIf{it.isNotBlank()&&it!="0"}?.let{s.put(when(suffix){"b"->"beOrderId";"c"->"trailOrderId";"s"->"slOrderId";else->"stopOrder_"+suffix},it)}
        store.save(s)
    }
    private fun rememberTarget(s:JSONObject,i:Int,j:JSONObject){
        check(j.getString("clientOrderId")==id(s,"t"+i)&&j.getString("symbol")==s.getString("symbol"))
        val rows=s.optJSONObject("targetResults")?:JSONObject()
        rows.put(i.toString(),JSONObject().put("orderId",j.getString("orderId")).put("status",j.getString("status")).put("filled",j.optString("executedQty","")).put("origQty",j.optString("origQty","")).put("price",j.optString("price","")).put("exchangeUpdatedAt",j.optLong("updateTime",0)).put("source","REST").put("checkedAt",System.currentTimeMillis()))
        s.put("targetResults",rows);store.save(s)
    }
    // One logical SL. The sequential replacement is durable; no second closing stop is submitted before cancellation is confirmed.
    private fun activeStop(s:JSONObject)=s.optString("activeStopSuffix").ifBlank{
        if(s.optString("beState") in setOf("ACTIVE","CONFIRMED"))"b" else "s"
    }
    private fun migrateTrail(s:JSONObject){
        if(s.has("trailVersion"))return
        s.put("trailVersion",1).put("breakEven",true)
        val legacy=s.optString("beState")
        s.put("activeStopSuffix",activeStop(s))
        s.put("trailStage",if(legacy in setOf("ACTIVE","CONFIRMED","NOT_NEEDED"))1 else 0)
        if(legacy=="CONFIRMED")s.put("retireStop","s")
        if(legacy=="PENDING")s.put("trailPending","b").put("trailPendingStage",1).put("trailPendingPrice",s.optString("bePrice"))
        if(legacy=="REJECTED")s.put("trailRejected",1).put("trailRejected1",true)
        store.save(s)
    }
    private fun moveError(s:JSONObject,message:String){
        s.put("trailMessage",message);store.save(s)
    }
    private fun checkedStop(api:DemoAutoApi,s:JSONObject,suffix:String):JSONObject{
        val j=api.conditional(id(s,suffix))
        check(j.getString("clientAlgoId")==id(s,suffix)&&j.getString("symbol")==s.getString("symbol")){"SL не принадлежит циклу"}
        return j
    }
    private fun replaceStop(api:DemoAutoApi,s:JSONObject){
        val symbol=s.getString("symbol");val long=s.getString("side")=="BUY"
        val side=opposite(s.getString("side"))
        val old=s.getString("moveOld")
        val desired=s.getString("movePrice").toBigDecimal()
        val previous=s.getString("moveOldPrice").toBigDecimal()
        val stage=s.getInt("moveStage")
        if(positions(api,s).signum()==0){phase(s,"CLEANUP");return}
        var state=s.getString("moveState")
        if(state=="CANCEL"){
            val j=checkedStop(api,s,old)
            if(j.getString("algoStatus")=="NEW"){
                // Revalidate price and ownership before canceling. Cancel only this stop.
                if(!DemoAutoMath.placeable(long,api.contractQuote(symbol).second,desired)){
                    s.remove("moveState");moveError(s,"Цена откатилась; прежний SL сохранён");return
                }
                check(j.optString("orderType")=="STOP_MARKET"&&j.optBoolean("closePosition")&&j.optString("side")==side&&j.optString("positionSide")=="BOTH"&&j.optString("workingType")=="CONTRACT_PRICE"){"Тип или сторона SL не совпадают"}
                val open=api.algo().filter{it.getString("symbol")==symbol&&it.optString("orderType")=="STOP_MARKET"&&it.optString("side")==side}
                check(open.size==1&&open.single().getString("clientAlgoId")==id(s,old)){"Существуют другие стопы; автоматическая замена остановлена"}
                api.cancel("/fapi/v1/algoOrder","clientAlgoId="+id(s,old))
            }
            val canceled=checkedStop(api,s,old)
            if(canceled.getString("algoStatus")!="CANCELED"){
                moveError(s,"Отмена SL не подтверждена: "+canceled.optString("algoStatus"));return
            }
            s.put("moveState","PLACE").put("slStatus","CANCELED").put("slCheckedAt",System.currentTimeMillis())
            moveError(s,"Старый SL отменён; восстановление защиты")
            state="PLACE"
        }
        if(state=="PLACE"||state=="RESTORE"){
            if(positions(api,s).signum()==0){phase(s,"CLEANUP");return}
            // No placement if another stop exists (including an external/manual one).
            check(api.algo().none{it.getString("symbol")==symbol&&it.optString("orderType")=="STOP_MARKET"&&it.optString("side")==side}){"Найден другой SL; требуется сверка"}
            val quote=api.contractQuote(symbol).second
            val price=if(state=="RESTORE")previous.takeIf{DemoAutoMath.placeable(long,quote,it)} else DemoAutoMath.replacementPrice(long,quote,desired,previous)
            if(price==null){moveError(s,"Цена за обоими SL; аварийное закрытие остатка");phase(s,"EMERGENCY");return}
            val restore=price.compareTo(previous)==0
            val suffix=(if(restore)"f" else "r")+stage
            s.put("moveSuffix",suffix).put("moveActualPrice",plain(price)).put("moveRestoring",restore).put("moveState","VERIFY")
            moveError(s,"SL отсутствует до подтверждения размещения")
            try{
                val j=api.post("/fapi/v1/algoOrder","algoType=CONDITIONAL&symbol="+symbol+"&side="+side+"&positionSide=BOTH&type=STOP_MARKET&triggerPrice="+plain(price)+"&workingType=CONTRACT_PRICE&closePosition=true&priceProtect="+s.optBoolean("movePriceProtect",false)+"&clientAlgoId="+id(s,suffix))
                check(j.getString("clientAlgoId")==id(s,suffix))
            }catch(ex:AutoApiError){
                // Only a definite exchange rejection permits a new recovery intent.
                if(ex.status in 400..499&&ex.code in setOf(-1013,-1100,-1102,-1111,-2021,-2022,-2026,-4130,-4164,-4509)){
                    s.put("moveRejectCode",ex.code)
                    if(restore){s.put("moveState","FAILED");moveError(s,"Не удалось восстановить SL: "+ex.message);phase(s,"EMERGENCY")}
                    else{s.put("moveState","RESTORE");moveError(s,"Перенос отклонён: "+ex.message+"; восстанавливается прежний SL")}
                }else{moveError(s,"Неопределённый ответ при размещении: "+ex.message);throw ex}
                return
            }
            state="VERIFY"
        }
        if(state=="VERIFY"){
            val suffix=s.getString("moveSuffix")
            val j=try{checkedStop(api,s,suffix)}catch(ex:AutoApiError){
                moveError(s,"Новый SL не подтверждён: "+ex.message+"; повторный POST заблокирован");throw ex
            }
            val status=j.getString("algoStatus")
            if(status=="NEW"){
                check(j.getString("triggerPrice").toBigDecimal().compareTo(s.getString("moveActualPrice").toBigDecimal())==0&&j.optBoolean("closePosition")&&j.optString("side")==side){"Новый SL не совпадает с запросом"}
                val restore=s.optBoolean("moveRestoring")
                s.put("activeStopSuffix",suffix).put("activeStopPrice",j.getString("triggerPrice")).put("trailActivatedAt",System.currentTimeMillis())
                if(!restore)s.put("trailStage",stage)else s.put("moveFailedStage",stage)
                s.remove("moveState")
                s.put("trailMessage",if(restore)"Прежняя цена SL восстановлена; перенос не выполнен" else "SL перенесён · подтверждено Binance")
                stopResult(s,j,suffix)
            }else if(status in setOf("REJECTED","CANCELED","EXPIRED")){
                if(s.optBoolean("moveRestoring")){s.put("moveState","FAILED");moveError(s,"Восстановление SL отклонено: "+status);phase(s,"EMERGENCY")}
                else{s.put("moveState","RESTORE");moveError(s,"Новый SL отклонён: "+status+"; восстановление прежнего")}
            }else moveError(s,"Сверка SL: "+status)
        }
    }
    private fun trailRejected(s:JSONObject,stage:Int,message:String){
        s.put("trailRetryStage",stage).put("trailRetryAfter"+stage,System.currentTimeMillis()+ProtectionPolicy.RETRY_DELAY_MS)
        s.put("trailMessage",message);s.remove("trailPending");store.save(s)
    }
    private fun advanceTrail(api:DemoAutoApi,s:JSONObject){
        migrateTrail(s)
        val symbol=s.getString("symbol");val long=s.getString("side")=="BUY";val side=opposite(s.getString("side"))
        // Resolve an ambiguous POST before any other replacement. Never send it twice.
        val pending=s.optString("trailPending")
        if(pending.isNotBlank()){
            val j=try{api.conditional(id(s,pending))}catch(ex:AutoApiError){
                if(ex.code in setOf(-2011,-2013)){s.put("trailMessage","Ожидается сверка нового SL");store.save(s);return}
                throw ex
            }
            check(j.getString("clientAlgoId")==id(s,pending)&&j.getString("symbol")==symbol)
            when(j.getString("algoStatus")){
                "NEW"->{
                    check(j.getString("triggerPrice").toBigDecimal().compareTo(s.getString("trailPendingPrice").toBigDecimal())==0&&j.getBoolean("closePosition")&&j.getString("side")==side&&j.getString("positionSide")=="BOTH"&&j.getString("orderType")=="STOP_MARKET"&&j.getString("workingType")=="CONTRACT_PRICE"){"Новый SL не совпадает с намерением"}
                    val old=activeStop(s)
                    s.put("activeStopSuffix",pending).put("trailStage",s.getInt("trailPendingStage"))
                        .put("activeStopPrice",s.getString("trailPendingPrice")).put("trailActivatedAt",System.currentTimeMillis())
                    if(old!=pending)s.put("retireStop",old)
                    s.remove("trailPending");s.remove("trailMessage");s.remove("trailRetryAfter"+s.getInt("trailPendingStage"))
                    stopResult(s,j,pending)
                }
                "REJECTED","CANCELED","EXPIRED"->trailRejected(s,s.getInt("trailPendingStage"),"Новый SL не принят; исходный сохранён")
                else->{s.put("trailMessage","Новый SL требует сверки");store.save(s)}
            }
            return
        }
        val retire=s.optString("retireStop")
        if(retire.isNotBlank()){
            val current=api.conditional(id(s,activeStop(s)))
            check(current.getString("algoStatus")=="NEW"){"Новая защита не подтверждена"}
            val open=api.algo().filter{it.getString("symbol")==symbol}.map{it.getString("clientAlgoId")}
            if(id(s,retire) in open)api.cancel("/fapi/v1/algoOrder","clientAlgoId="+id(s,retire))
            val after=api.algo().filter{it.getString("symbol")==symbol}.map{it.getString("clientAlgoId")}
            if(id(s,retire) !in after&&id(s,activeStop(s)) in after){s.remove("retireStop");store.save(s)}
            return
        }
        val plan=s.getJSONArray("plan")
        val first=plan.getJSONObject(0).getString("p").toBigDecimal()
        val results=s.optJSONObject("targetResults")
        val observations=List(plan.length()){i->
            val q=plan.getJSONObject(i).getString("q").toBigDecimal()
            val o=results?.optJSONObject(i.toString())
            val executed=o?.optString("filled")?.toBigDecimalOrNull()
            val original=o?.optString("origQty")?.toBigDecimalOrNull()
            check(executed!=null&&original!=null&&original.compareTo(q)==0&&executed.signum()>=0&&executed<=q){"DEMO: объём цели не подтверждён"}
            executed to (o?.optString("status")=="FILLED"&&executed.compareTo(q)==0)
        }
        val remaining=positions(api,s)
        if(remaining.signum()==0){phase(s,"CLEANUP");return}
        if(s.getString("filled").toBigDecimal().subtract(observations.sumOf{it.first}).compareTo(remaining)!=0){
            s.put("trailMessage","Остаток и исполненные цели требуют сверки");store.save(s);return
        }
        val reached=ProtectionPolicy.confirmedStage(observations.map{it.second})
        s.put("trailReached",reached);store.save(s)
        val stage=s.optInt("trailStage",0)
        if(reached<=stage)return
        // Old cycles can lack the fee/tick metadata; refresh read-only configuration.
        val avg=s.optString("avgPrice").toBigDecimalOrNull()?.takeIf{it.signum()>0}
            ?:s.optString("positionEntry").toBigDecimalOrNull()?.takeIf{it.signum()>0}?:return
        val tick=s.optString("tick").toBigDecimalOrNull()?:api.rules(symbol).tick
        val fee=s.optString("feeRate").toBigDecimalOrNull()?:api.fee(symbol)
        val active=api.conditional(id(s,activeStop(s)))
        check(active.getString("algoStatus")=="NEW"&&active.getString("symbol")==symbol)
        val oldPrice=active.getString("triggerPrice").toBigDecimal()
        val fresh=api.contractQuote(symbol).second
        // If TP2 has been touched but TP1 cannot be placed as a stop anymore,
        // still install BE if possible. Never loosen the confirmed stop.
        var selectedStage=0
        var selectedPrice:BigDecimal?=null
        for(candidate in reached downTo (stage+1)){
            val price=DemoAutoMath.trailingPrice(long,candidate,avg,fee,tick,first)
            if(!DemoAutoMath.improves(long,price,oldPrice)){
                s.put("trailStage",candidate).put("activeStopPrice",plain(oldPrice)).put("trailMessage","Действующий SL не хуже");store.save(s);return
            }
            if(s.has("trailAttempt"+candidate)&&(s.optInt("trailAttempt"+candidate)>=ProtectionPolicy.MAX_RETRIES||System.currentTimeMillis()<s.optLong("trailRetryAfter"+candidate,0)))continue
            if(DemoAutoMath.placeable(long,fresh,price)){selectedStage=candidate;selectedPrice=price;break}
        }
        val target=selectedPrice
        if(target==null){
            s.put("trailMessage","Перенос пока недоступен: цена за новым уровнем или биржа отклонила SL. Действующая защита сохранена.");store.save(s);return
        }
        // New transfers never cancel a confirmed old stop before a verified replacement.
        // An exchange that rejects overlapping stops retains the existing protection.
        val attempt=if(s.has("trailAttempt"+selectedStage))s.optInt("trailAttempt"+selectedStage)+1 else 0
        val suffix="d"+selectedStage+attempt
        check(active.getString("clientAlgoId")==id(s,activeStop(s))&&active.getString("orderType")=="STOP_MARKET"&&active.getBoolean("closePosition")&&active.getString("side")==side&&active.getString("positionSide")=="BOTH"&&active.getString("workingType")=="CONTRACT_PRICE")
        s.put("trailPending",suffix).put("trailPendingStage",selectedStage).put("trailPendingPrice",plain(target))
            .put("trailRetryStage",selectedStage).put("trailAttempt"+selectedStage,attempt).put("trailMessage","Новый SL ожидает подтверждения; прежний сохранён")
        store.save(s)
        try{
            val j=api.post("/fapi/v1/algoOrder","algoType=CONDITIONAL&symbol="+symbol+"&side="+side+"&positionSide=BOTH&type=STOP_MARKET&triggerPrice="+plain(target)+"&workingType=CONTRACT_PRICE&closePosition=true&priceProtect="+active.optBoolean("priceProtect",false)+"&clientAlgoId="+id(s,suffix))
            check(j.getString("clientAlgoId")==id(s,suffix))
        }catch(ex:AutoApiError){
            if(ex.status in 400..499&&ex.code in setOf(-1013,-1100,-1102,-1111,-2021,-2022,-2026,-4130,-4164,-4509))
                trailRejected(s,selectedStage,"Биржа отклонила перенос; прежний SL сохранён")
            else throw ex
        }
    }
    private fun follow(api:DemoAutoApi,s:JSONObject){
        val symbol=s.getString("symbol");val side=opposite(s.getString("side"))
        // Bounded steps per tick; every POST has durable intent written first.
        repeat(12){
            val phase=s.getString("phase")
            store.message("DEMO "+symbol+" · "+phase)
            when(phase){
                "DONE"->return
                "ENTRY_PENDING"->{entryResult(s,api.order(symbol,id(s,"e")));if(s.getString("phase")=="ENTRY_PENDING")return}
                "NEED_STOP"->{
                    val qty=positions(api,s)
                    if(qty.signum()==0){
                        if(s.optBoolean("adopted")){phase(s,"CLEANUP");return@repeat}
                        store.message("DEMO: вход исполнен, ожидается подтверждение позиции Binance");return
                    }
                    if(s.optBoolean("adopted")){
                        check(qty.compareTo(s.getString("filled").toBigDecimal())==0){"DEMO: объём принятой позиции изменился до установки SL"}
                        check(api.normal().none{it.getString("symbol")==symbol}&&api.algo().none{it.getString("symbol")==symbol}){"DEMO: ордера появились до установки защиты"}
                        check(DemoAutoMath.placeable(s.getString("side")=="BUY",api.contractQuote(symbol).second,s.getString("stop").toBigDecimal())){"DEMO: цена уже за уровнем SL; требуется сверка"}
                    }
                    phase(s,"SL_PENDING")
                    try{
                        val j=api.post("/fapi/v1/algoOrder","algoType=CONDITIONAL&symbol="+symbol+"&side="+side+"&positionSide=BOTH&type=STOP_MARKET&triggerPrice="+s.getString("stop")+"&workingType=CONTRACT_PRICE&closePosition=true&clientAlgoId="+id(s,"s"))
                        stopResult(s,j)
                        if(j.getString("algoStatus")=="NEW")phase(s,"NEED_TARGET")
                    }catch(e:AutoApiError){if(e.status in 400..499 && e.code !in setOf(-1006,-1007,-1008))phase(s,"EMERGENCY") else throw e}
                }
                "SL_PENDING"->{
                    if(positions(api,s).signum()==0){phase(s,"CLEANUP");return@repeat}
                    try{
                        val j=api.conditional(id(s,"s"));stopResult(s,j)
                        if(j.getString("algoStatus")=="NEW")phase(s,"NEED_TARGET") else phase(s,"EMERGENCY")
                    }catch(e:AutoApiError){if(e.code in setOf(-2011,-2013))phase(s,"EMERGENCY") else throw e}
                }
                "NEED_TARGET"->{
                    val remaining=positions(api,s)
                    if(remaining.signum()==0){phase(s,"CLEANUP");return@repeat}
                    if(!s.has("plan")){
                        val p=s.getJSONArray("targets")
                        val prices=List(p.length()){p.getString(it).toBigDecimal()}
                        val plans=try{
                            val filled=s.getString("filled").toBigDecimal()
                            val step=s.getString("step").toBigDecimal()
                            val minQty=s.getString("minQty").toBigDecimal()
                            val minNotional=s.getString("minNotional").toBigDecimal()
                            val requested=s.optInt("requestedTargets",0)
                            if(s.optBoolean("priorityTargets",false))checkNotNull(PriorityTargets.allocate(filled,s.getString("avgPrice").toBigDecimal(),prices,s.getString("feeRate").toBigDecimal(),s.getString("side")=="BUY",step,minQty,minNotional,requested,s.getString("stop").toBigDecimal(),s.optDouble("minNetRR",0.0),s.optBoolean("coverInitialRisk",false)))
                            else DemoAutoMath.targets(filled,prices,step,minQty,minNotional,requested)
                        }catch(_:Exception){phase(s,"EMERGENCY");return@repeat}
                        s.put("plan",JSONArray(plans.map{JSONObject().put("p",plain(it.price)).put("q",plain(it.qty))}))
                        store.save(s)
                    }
                    val plan=s.getJSONArray("plan");val i=s.getInt("index")
                    if(i>=plan.length()){phase(s,"MONITOR");return@repeat}
                    val q=plan.getJSONObject(i).getString("q").toBigDecimal().min(remaining)
                    if(q.signum()<=0){phase(s,"CLEANUP");return@repeat}
                    phase(s,"TP_PENDING")
                    try{
                        val j=api.post("/fapi/v1/order","symbol="+symbol+"&side="+side+"&positionSide=BOTH&type=LIMIT&timeInForce=GTC&reduceOnly=true&quantity="+plain(q)+"&price="+plan.getJSONObject(i).getString("p")+"&newClientOrderId="+id(s,"t"+i))
                        targetResult(s,j)
                    }catch(e:AutoApiError){if(e.status in 400..499&&e.code !in setOf(-1006,-1007,-1008))phase(s,"EMERGENCY") else throw e}
                }
                "TP_PENDING"->{
                    if(positions(api,s).signum()==0){phase(s,"CLEANUP");return@repeat}
                    try{targetResult(s,api.order(symbol,id(s,"t"+s.getInt("index"))))}
                    catch(e:AutoApiError){if(e.code in setOf(-2011,-2013))phase(s,"EMERGENCY") else throw e}
                }
                "MONITOR"->{
                    if(positions(api,s).signum()==0){phase(s,"CLEANUP");return@repeat}
                    if(s.optString("moveState").isNotBlank()){replaceStop(api,s);return}
                    val suffix=activeStop(s)
                    val stop=api.conditional(id(s,suffix));stopResult(s,stop,suffix)
                    if(stop.getString("algoStatus")=="NEW"){stop.optString("triggerPrice").takeIf{it.toBigDecimalOrNull()?.signum()==1}?.let{s.put("activeStopPrice",it);store.save(s)}}
                    if(stop.getString("algoStatus")!="NEW"){phase(s,"EMERGENCY");return@repeat}
                    val open=api.normal().filter{it.getString("symbol")==symbol}.associateBy{it.getString("clientOrderId")}
                    val count=s.getJSONArray("plan").length()
                    for(i in 0 until count){
                        val target=id(s,"t"+i)
                        val o=open[target]?:api.order(symbol,target)
                        rememberTarget(s,i,o)
                        if(target !in open&&o.getString("status")!="FILLED"){phase(s,"EMERGENCY");return@repeat}
                    }
                    advanceTrail(api,s)
                    if(s.optString("moveState").isNotBlank()||s.getString("phase")!="MONITOR")return
                    s.remove("lastError");store.save(s)
                    store.message("DEMO "+symbol+" · SL и цели сверены · ступень "+s.optInt("trailStage",0))
                    return
                }
                "EMERGENCY"->{
                    val qty=positions(api,s)
                    if(qty.signum()==0){phase(s,"CLEANUP");return@repeat}
                    phase(s,"EXIT_PENDING")
                    val j=api.post("/fapi/v1/order","symbol="+symbol+"&side="+side+"&positionSide=BOTH&type=MARKET&reduceOnly=true&quantity="+plain(qty)+"&newClientOrderId="+id(s,"x")+"&newOrderRespType=RESULT")
                    check(j.getString("clientOrderId")==id(s,"x"));s.put("exitOrderId",j.getString("orderId"));store.save(s)
                }
                "EXIT_PENDING"->{
                    if(positions(api,s).signum()==0){phase(s,"CLEANUP");return@repeat}
                    val j=api.order(symbol,id(s,"x"));s.put("exitOrderId",j.getString("orderId"));store.save(s)
                    check(!DemoOrderProtocol.terminal(j.getString("status"))){"DEMO: остаток после защитного выхода, нужна ручная проверка"}
                    return
                }
                "CLEANUP"->{
                    if(positions(api,s).signum()!=0){store.message("DEMO "+symbol+" · позиция ещё открыта; повторная сверка");return}
                    // Do not discard protection on a single transient empty positionRisk result.
                    if(System.currentTimeMillis()-s.optLong("flatFirstAt",System.currentTimeMillis())<5000)return
                    // Collect final exchange IDs before removing leftover orders; absence never means a fill.
                    for(suffix in ProtectionPolicy.demoProtectionSuffixes()){
                        try{stopResult(s,api.conditional(id(s,suffix)),suffix)}catch(_:Exception){}
                    }
                    val prefix=s.getString("base")+"-"
                    api.normal().filter{it.getString("clientOrderId").startsWith(prefix)&&it.getString("symbol")==symbol}.forEach{
                        api.cancel("/fapi/v1/order","symbol="+symbol+"&origClientOrderId="+it.getString("clientOrderId"))
                    }
                    api.algo().filter{it.getString("clientAlgoId").startsWith(prefix)&&it.getString("symbol")==symbol}.forEach{
                        api.cancel("/fapi/v1/algoOrder","clientAlgoId="+it.getString("clientAlgoId"))
                    }
                    check(api.normal().none{it.getString("clientOrderId").startsWith(prefix)}&&api.algo().none{it.getString("clientAlgoId").startsWith(prefix)}){"Проверка отмены защитных ордеров"}
                    // Record final exchange order states after cancellation, never infer a fill from absence.
                    for(i in 0 until (s.optJSONArray("plan")?.length()?:0)){
                        try{rememberTarget(s,i,api.order(symbol,id(s,"t"+i)))}catch(ex:CancellationException){throw ex}catch(_:Exception){/* retain last evidence with timestamp */}
                    }
                    check(positions(api,s).signum()==0){"DEMO: позиция изменилась при очистке; требуется проверка"}
                    s.put("flatConfirmedAt",System.currentTimeMillis());s.remove("lastError");phase(s,"DONE");store.message("DEMO "+symbol+" · цикл завершён, сверка журнала")
                    return
                }
                else->error("Неизвестная стадия DEMO")
            }
        }
    }
    private fun targetResult(s:JSONObject,j:JSONObject){
        val i=s.getInt("index")
        rememberTarget(s,i,j)
        if(j.getString("status") in setOf("NEW","PARTIALLY_FILLED","FILLED")){s.put("index",i+1);phase(s,"NEED_TARGET")}else phase(s,"EMERGENCY")
    }
}
