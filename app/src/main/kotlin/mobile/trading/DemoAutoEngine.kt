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
internal class DemoAutoStore(private val context:Context){
    private val p=context.getSharedPreferences("demo_auto_v1",Context.MODE_PRIVATE)
    fun enabled()=p.getBoolean("enabled",false)
    fun armedAt()=p.getLong("armed",0)
    fun lastAttempt()=p.getLong("attempt",0)
    fun state():JSONObject?=p.getString("cycle",null)?.let{JSONObject(it)}
    fun active()=state()?.optString("phase")?.let{it!="DONE"}==true
    fun status()=p.getString("status","Автовход выключен")!!
    fun message(s:String){p.edit().putString("status",s).apply()}
    fun enable(v:Boolean){
        if(!v){check(p.edit().putBoolean("enabled",false).commit());return}
        synchronized(DemoExecutionLock){check(p.edit().putBoolean("enabled",true).putLong("armed",System.currentTimeMillis()).commit())}
    }
    fun save(s:JSONObject){check(p.edit().putString("cycle",s.toString()).commit()){"Не удалось сохранить состояние DEMO"}}
    fun begin(s:JSONObject,at:Long){
        // Archive the previous cycle before replacing the durable current intent.
        state()?.let{old->check(old.getString("phase")=="DONE");DemoExecutionArchive(context).use{it.save(old)}}
        check(p.edit().putString("cycle",s.toString()).putLong("attempt",at).commit()){"Не удалось сохранить намерение DEMO"}
    }
}
private class AutoApiError(val code:Int,val status:Int):IllegalStateException("DEMO HTTP "+status+" · Binance "+code)
private class DemoAutoApi(private val api:String,private val key:ByteArray){
    companion object {
        private val http=OkHttpClient.Builder().connectTimeout(8,TimeUnit.SECONDS).callTimeout(12,TimeUnit.SECONDS).retryOnConnectionFailure(false).followRedirects(false).followSslRedirects(false).build()
    }
    private fun raw(method:String,path:String,q:String="",signed:Boolean=true):String{
        val allowed=setOf("/fapi/v1/time","/fapi/v1/exchangeInfo","/fapi/v1/positionSide/dual","/fapi/v3/account","/fapi/v3/positionRisk","/fapi/v1/openOrders","/fapi/v1/openAlgoOrders","/fapi/v1/order","/fapi/v1/algoOrder")
        require(path in allowed)
        require(method=="GET"||(path in setOf("/fapi/v1/order","/fapi/v1/algoOrder")&&method in setOf("POST","DELETE")))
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
    fun positions()=list("/fapi/v3/positionRisk").filter{it.getString("positionAmt").toBigDecimal().signum()!=0}
    fun normal()=list("/fapi/v1/openOrders")
    fun algo()=list("/fapi/v1/openAlgoOrders")
    fun order(symbol:String,id:String)=obj("/fapi/v1/order","symbol="+symbol+"&origClientOrderId="+id)
    fun conditional(id:String)=obj("/fapi/v1/algoOrder","clientAlgoId="+id)
}
internal class DemoAutoEngine(private val runtime:TradingRuntime){
    private val context=runtime.context
    private val store=DemoAutoStore(context)
    private val vault=DemoVault(context,AccountEnvironment.DEMO)
    private val manual=DemoIntentJournal(context)
    private fun fingerprint(api:String)=MessageDigest.getInstance("SHA-256").digest(api.toByteArray()).joinToString(""){"%02x".format(it.toInt() and 255)}
    private fun opposite(side:String)=if(side=="BUY")"SELL" else "BUY"
    private fun plain(d:BigDecimal)=d.stripTrailingZeros().toPlainString()
    private fun phase(s:JSONObject,value:String){s.put("phase",value);store.save(s)}
    private fun id(s:JSONObject,suffix:String)=s.getString("base")+"-"+suffix
    private fun positions(api:DemoAutoApi,s:JSONObject):BigDecimal{
        val p=api.positions()
        check(p.all{it.getString("symbol")==s.getString("symbol")&&it.getString("positionSide")=="BOTH"}){"Обнаружена сторонняя позиция; требуется ручная проверка"}
        val amount=p.singleOrNull()?.getString("positionAmt")?.toBigDecimal()?:BigDecimal.ZERO
        check(amount.signum()==0||amount.signum()==if(s.getString("side")=="BUY")1 else -1){"Направление позиции изменено"}
        val filled=s.optString("filled","0").toBigDecimal()
        if(filled.signum()>0)check(amount.abs()<=filled){"Объём позиции изменён извне"}
        s.put("remaining",plain(amount.abs())).put("positionCheckedAt",System.currentTimeMillis())
        val row=p.singleOrNull()
        if(row!=null){s.put("positionPnl",row.optString("unRealizedProfit",""));s.put("positionEntry",row.optString("entryPrice",""));s.put("actualLeverage",row.optString("leverage",""))}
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
                // Error belongs only to the active durable cycle, not unrelated forecasts.
                withContext(Dispatchers.IO){synchronized(DemoExecutionLock){
                    store.state()?.takeIf{it.optString("phase")!="DONE"}?.let{it.put("lastError",message).put("errorAt",System.currentTimeMillis());store.save(it)}
                }}
            }
            delay(5000)
        }
    }
    private fun tick(){
        if(!store.enabled()&&!store.active())return
        if(!vault.exists()){store.message("Подключите тестовый API");return}
        val (apiKey,key)=vault.read()
        try{
            val api=DemoAutoApi(apiKey,key)
            val current=store.state()
            if(current!=null&&current.getString("phase")!="DONE"){
                check(current.getString("account")==fingerprint(apiKey)){"Ключ DEMO изменён; восстановите исходное подключение"}
                follow(api,current)
                return
            }
            if(!store.enabled()||!runtime.wantsMonitoring())return
            val previous=manual.read()
            check(previous==null||DemoOrderProtocol.terminal(previous.status)){"Сначала завершите ручной DEMO-ордер"}
            val now=System.currentTimeMillis()
            val f=runtime.tracker.list(limit=100).filter{it.status==ForecastStatus.ACTIVE&&it.stored.route==OutcomeMode.WORKING&&it.enteredAt!=null}.filter{
                val t=it.enteredAt!!;t>maxOf(store.armedAt(),store.lastAttempt())&&now-t in -2000..30_000&&it.hits==0
            }.maxByOrNull{it.enteredAt!!}
            if(f==null){store.message("Авто DEMO: ожидание нового рабочего входа");return}
            val m=runtime.portfolio.status.value[f.candidate.key.asset]
            if(m?.flow==null||freshQuote(m.price,m.tradeAge,m.sampledElapsedMs,android.os.SystemClock.elapsedRealtime())==null){store.message("Авто DEMO: нет свежего потока");return}
            // Dedicated empty DEMO account; no netting with any manual/external position.
            check(!api.obj("/fapi/v1/positionSide/dual").getBoolean("dualSidePosition")){"Требуется One-way"}
            check(api.positions().isEmpty()&&api.normal().isEmpty()&&api.algo().isEmpty()){"Перед новым циклом DEMO счёт должен быть без позиций и ордеров"}
            val account=api.obj("/fapi/v3/account")
            val assets=account.getJSONArray("assets")
            val usdt=(0 until assets.length()).map{assets.getJSONObject(it)}.first{it.getString("asset")=="USDT"}
            val available=usdt.getString("availableBalance").toBigDecimal();val balance=usdt.getString("walletBalance").toBigDecimal()
            check(available.signum()>0&&balance.signum()>0){"Нет доступной маржи DEMO"}
            val c=f.candidate;val long=c.key.side==Side.LONG
            val rules=api.rules(c.key.asset)
            val policy=PaperManager(runtime.ledger).risk()
            val entry=DemoAutoMath.round(BigDecimal.valueOf(f.entry!!),rules.tick,!long)
            val stop=DemoAutoMath.round(BigDecimal.valueOf(c.invalidation),rules.tick,long)
            val targets=c.targets.map{DemoAutoMath.round(BigDecimal.valueOf(it),rules.tick,!long)}
            check(if(long)stop<entry&&targets.first()>entry else stop>entry&&targets.first()<entry){"Уровни невалидны после округления"}
            val risk=(entry-stop).abs()+entry.multiply(BigDecimal("0.001"))
            // Conservative pilot: cap notional at the configured margin (1x basis), not at leverage.
            val notional=minOf(BigDecimal("1000"),BigDecimal.valueOf(policy.maxNotional),available.multiply(BigDecimal("0.95")))
            val riskQty=balance.multiply(BigDecimal.valueOf(policy.riskPercent/100)).divide(risk,18,RoundingMode.DOWN)
            val qty=DemoAutoMath.round(minOf(notional.divide(entry,18,RoundingMode.DOWN),riskQty,rules.maxQty),rules.step,false)
            val draft=DemoLimitDraft(c.key.asset,if(long)"BUY" else "SELL",qty,entry)
            rules.validate(draft)
            // Verify a feasible exit before recording the entry.
            DemoAutoMath.targets(qty,targets,rules.step,rules.minQty,rules.minNotional)
            val s=JSONObject().put("phase","ENTRY_PENDING").put("signal",c.id).put("base","ta-"+UUID.randomUUID().toString().replace("-","").take(26))
                .put("symbol",c.key.asset).put("side",draft.side).put("entry",plain(entry)).put("stop",plain(stop)).put("qty",plain(qty))
                .put("targets",JSONArray(targets.map{plain(it)})).put("step",plain(rules.step)).put("minQty",plain(rules.minQty)).put("minNotional",plain(rules.minNotional))
                .put("account",fingerprint(apiKey)).put("index",0)
            // Preflight can take time: recheck the same forecast immediately before recording/sending.
            if(!store.enabled()||!runtime.wantsMonitoring())return
            val still=runtime.ledger.trackingTransaction{tracked(c.id)}
            val fresh=runtime.portfolio.status.value[c.key.asset]
            if(still?.status!=ForecastStatus.ACTIVE||still.hits!=0||System.currentTimeMillis()-f.enteredAt!! !in -2000..30_000||fresh?.flow==null||freshQuote(fresh.price,fresh.tradeAge,fresh.sampledElapsedMs,android.os.SystemClock.elapsedRealtime())==null){store.message("DEMO: прогноз устарел до отправки");return}
            store.begin(s,f.enteredAt!!)
            store.message("DEMO: отправка IOC · "+c.key.asset)
            val order=api.post("/fapi/v1/order","symbol="+draft.symbol+"&side="+draft.side+"&positionSide=BOTH&type=LIMIT&timeInForce=IOC&quantity="+plain(qty)+"&price="+plain(entry)+"&newClientOrderId="+id(s,"e")+"&newOrderRespType=RESULT")
            entryResult(s,order)
            follow(api,s)
        }finally{key.fill(0)}
    }
    private fun entryResult(s:JSONObject,j:JSONObject){
        check(j.getString("clientOrderId")==id(s,"e")&&j.getString("symbol")==s.getString("symbol"))
        s.put("entryStatus",j.getString("status")).put("entryOrderId",j.getString("orderId")).put("avgPrice",j.optString("avgPrice","")).put("entryCheckedAt",System.currentTimeMillis())
        s.remove("lastError")
        val fill=j.getString("executedQty").toBigDecimal()
        check(fill.signum()>=0&&fill<=s.getString("qty").toBigDecimal())
        s.put("filled",plain(fill));store.save(s)
        if(!DemoOrderProtocol.terminal(j.getString("status")))return
        if(fill.signum()==0){phase(s,"DONE");store.message("DEMO: IOC не исполнен")}else phase(s,"NEED_STOP")
    }
    private fun stopResult(s:JSONObject,j:JSONObject){
        check(j.getString("clientAlgoId")==id(s,"s"))
        s.put("slStatus",j.getString("algoStatus")).put("slCheckedAt",System.currentTimeMillis()).put("slAlgoId",j.optString("algoId",""))
        j.optString("actualOrderId","").takeIf{it.isNotBlank()&&it!="0"}?.let{s.put("slOrderId",it)}
        store.save(s)
    }
    private fun rememberTarget(s:JSONObject,i:Int,j:JSONObject){
        check(j.getString("clientOrderId")==id(s,"t"+i)&&j.getString("symbol")==s.getString("symbol"))
        val rows=s.optJSONObject("targetResults")?:JSONObject()
        rows.put(i.toString(),JSONObject().put("orderId",j.getString("orderId")).put("status",j.getString("status")).put("filled",j.optString("executedQty","")).put("checkedAt",System.currentTimeMillis()))
        s.put("targetResults",rows);store.save(s)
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
                    if(qty.signum()==0){store.message("DEMO: вход исполнен, ожидается подтверждение позиции Binance");return}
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
                        val plans=try{DemoAutoMath.targets(s.getString("filled").toBigDecimal(),prices,s.getString("step").toBigDecimal(),s.getString("minQty").toBigDecimal(),s.getString("minNotional").toBigDecimal())}catch(_:Exception){phase(s,"EMERGENCY");return@repeat}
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
                    val stop=api.conditional(id(s,"s"));stopResult(s,stop)
                    if(stop.getString("algoStatus")!="NEW"){phase(s,"EMERGENCY");return@repeat}
                    val open=api.normal().filter{it.getString("symbol")==symbol}.associateBy{it.getString("clientOrderId")}
                    val count=s.getJSONArray("plan").length()
                    for(i in 0 until count){
                        val target=id(s,"t"+i)
                        val o=open[target]?:api.order(symbol,target)
                        rememberTarget(s,i,o)
                        if(target !in open&&o.getString("status")!="FILLED"){phase(s,"EMERGENCY");return@repeat}
                    }
                    s.remove("lastError");store.save(s)
                    store.message("DEMO "+symbol+" · SL и цели сверены")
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
                    if(positions(api,s).signum()!=0){phase(s,"EMERGENCY");return@repeat}
                    val prefix=s.getString("base")+"-"
                    api.normal().filter{it.getString("clientOrderId").startsWith(prefix)&&it.getString("symbol")==symbol}.forEach{
                        api.cancel("/fapi/v1/order","symbol="+symbol+"&origClientOrderId="+it.getString("clientOrderId"))
                    }
                    api.algo().filter{it.getString("clientAlgoId").startsWith(prefix)&&it.getString("symbol")==symbol}.forEach{
                        api.cancel("/fapi/v1/algoOrder","clientAlgoId="+it.getString("clientAlgoId"))
                    }
                    check(api.normal().none{it.getString("clientOrderId").startsWith(prefix)}&&api.algo().none{it.getString("clientAlgoId").startsWith(prefix)}){"Проверка отмены защитных ордеров"}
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
