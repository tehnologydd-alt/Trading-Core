package mobile.trading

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

/** LIVE-only adapter. No credentials or transport from DEMO are reused. */
private class LiveExchangeError(val code:Int,val http:Int,path:String):IllegalStateException(BinanceSigning.error("LIVE",http,code,path))
private class LiveExchangeApi(private val runtime:TradingRuntime,private val api:String,private val secret:ByteArray){
    private val http=OkHttpClient.Builder().callTimeout(8,TimeUnit.SECONDS).connectTimeout(5,TimeUnit.SECONDS)
        .retryOnConnectionFailure(false).followRedirects(false).followSslRedirects(false).build()
    private var server=0L;private var anchor=0L
    private fun raw(method:String,path:String,q:String="",signed:Boolean=true):String{
        require(if(!signed)method=="GET"&&path in setOf("/fapi/v1/time","/fapi/v2/ticker/price","/fapi/v1/ticker/bookTicker") else
            if(method=="GET")path in setOf("/fapi/v3/positionRisk","/fapi/v1/openOrders","/fapi/v1/openAlgoOrders","/fapi/v1/order","/fapi/v1/algoOrder","/fapi/v1/accountConfig","/fapi/v1/symbolConfig") else
            method in setOf("POST","DELETE")&&path in setOf("/fapi/v1/order","/fapi/v1/algoOrder"))
        if(signed){
            val current=DemoVault(runtime.context,AccountEnvironment.LIVE).read()
            try{check(current.first==api&&current.second.contentEquals(secret)){"Ключ LIVE изменён"}}finally{current.second.fill(0)}
        }
        val b=Request.Builder().url(LiveOrderCheck.HOST+path+if(method!="POST"&&q.isNotEmpty())"?"+q else "")
        if(signed)b.header("X-MBX-APIKEY",api)
        when(method){"POST"->b.post(q.toRequestBody("application/x-www-form-urlencoded".toMediaType()));"DELETE"->b.delete();else->b.get()}
        return http.newCall(b.build()).execute().use{r->
            val body=checkNotNull(r.body).string()
            if(!r.isSuccessful)throw LiveExchangeError(runCatching{JSONObject(body).optInt("code")}.getOrDefault(0),r.code,path)
            body
        }
    }
    fun now():Long{
        val elapsed=SystemClock.elapsedRealtime()
        if(server==0L||elapsed-anchor>10_000){server=JSONObject(raw("GET","/fapi/v1/time",signed=false)).getLong("serverTime");anchor=SystemClock.elapsedRealtime()}
        return server+SystemClock.elapsedRealtime()-anchor
    }
    private fun signed(method:String,path:String,args:String=""):String{
        val q=(if(args.isBlank())"" else args+"&")+"timestamp="+now()+"&recvWindow=5000"
        return raw(method,path,q+"&signature="+BinanceSigning.signature(secret,q))
    }
    private fun obj(path:String,args:String="")=JSONObject(signed("GET",path,args))
    private fun list(path:String,args:String=""):List<JSONObject>{val a=JSONArray(signed("GET",path,args));return List(a.length()){a.getJSONObject(it)}}
    private fun lookup(path:String,args:String):JSONObject?=try{obj(path,args)}catch(e:LiveExchangeError){if(e.code in setOf(-2011,-2013))null else throw e}
    private fun normal(s:LiveCycleState,id:String)=lookup("/fapi/v1/order","symbol="+s.plan.symbol+"&origClientOrderId="+id)
    private fun algo(id:String)=lookup("/fapi/v1/algoOrder","clientAlgoId="+id)
    private fun parse(j:JSONObject)=LiveOrderObservation(j.getString("symbol"),j.getString("orderId"),j.getString("clientOrderId"),j.getString("side"),j.getString("positionSide"),j.getString("type"),j.getBoolean("reduceOnly"),j.getString("origQty").toBigDecimal(),j.getString("executedQty").toBigDecimal(),j.getString("status"),j.getLong("updateTime"))
    private fun ownIds(s:LiveCycleState)=setOf(s.entryId,s.child("x"),s.child("s0"),s.child("s1"),s.child("s2"),s.child("t0"),s.child("t1"),s.child("t2"))
    fun evidence(record:LiveCycleRecord):LiveCycleEvidence{
        val s=record.state;val symbol=s.plan.symbol;val allowed=ownIds(s)
        val config=obj("/fapi/v1/accountConfig")
        check(!config.getBoolean("dualSidePosition")&&!config.getBoolean("multiAssetsMargin")){"LIVE: режим счёта изменён"}
        val ordinary=list("/fapi/v1/openOrders");val conditional=list("/fapi/v1/openAlgoOrders")
        val owned=ordinary.all{it.getString("symbol")==symbol&&it.getString("clientOrderId") in allowed}&&conditional.all{it.getString("symbol")==symbol&&it.getString("clientAlgoId") in allowed}
        val open=ordinary.map{it.getString("clientOrderId")}+conditional.map{it.getString("clientAlgoId")}
        val entryRaw=if(s.phase==LiveCyclePhase.ENTRY_PENDING)normal(s,s.entryId)else null
        val entry=entryRaw?.let{j->
            check(j.getString("price").toBigDecimal().compareTo(s.plan.entry)==0&&j.getString("timeInForce")=="IOC")
            parse(j)
        }
        val stops=linkedMapOf<String,LiveProtectionOrder>();val missingStops=mutableSetOf<String>()
        for(id in listOfNotNull(s.activeStop,s.pendingStop).distinct()){
            val j=algo(id)
            if(j==null){missingStops.add(id);continue}
            check(j.getString("clientAlgoId")==id&&j.getString("algoType")=="CONDITIONAL"&&j.getString("orderType")=="STOP_MARKET"&&j.getString("workingType")=="CONTRACT_PRICE")
            stops[id]=LiveProtectionOrder(id,j.getString("triggerPrice").toBigDecimal(),j.getString("algoStatus"),j.getBoolean("closePosition"),j.getString("side"),j.getString("symbol"),j.getString("positionSide"))
        }
        val targets=linkedMapOf<String,LiveOrderObservation>();val missingTargets=mutableSetOf<String>()
        val n=(s.targetIndex+if(s.phase==LiveCyclePhase.TARGET_PENDING)1 else 0).coerceAtMost(s.allocation.size)
        for(i in 0 until n){
            val id=s.child("t"+i);val j=normal(s,id)
            if(j==null){missingTargets.add(id);continue}
            check(j.getString("price").toBigDecimal().compareTo(s.allocation[i].price)==0&&j.getString("type")=="LIMIT"&&j.getString("timeInForce")=="GTC")
            targets[id]=parse(j)
        }
        val exit=if(s.phase==LiveCyclePhase.EXIT_PENDING)normal(s,s.child("x"))?.let(::parse)else null
        val positions=list("/fapi/v3/positionRisk").filter{it.getString("positionAmt").toBigDecimal().signum()!=0}
        val row=positions.singleOrNull()?.takeIf{it.getString("symbol")==symbol&&it.getString("positionSide")=="BOTH"}
        val amount=if(positions.isEmpty())BigDecimal.ZERO else row?.getString("positionAmt")?.toBigDecimal()
        val quote=if(s.phase==LiveCyclePhase.MONITOR)JSONObject(raw("GET","/fapi/v2/ticker/price","symbol="+symbol,false)).also{check(it.getString("symbol")==symbol)}else null
        val price=quote?.getString("price")?.toBigDecimal()
        val time=now()
        // Persist already obtained exact-ID evidence; journal failures must not delay protection.
        if(record.account==demoFingerprint(api)&&owned)runCatching{
            LiveOrderJournal(runtime.context).use{journal->
                (listOfNotNull(entry,exit)+targets.values).forEach{v->
                    if(v.symbol==symbol&&v.clientId in allowed)runCatching{journal.save(record.account,v,System.currentTimeMillis())}
                }
            }
        }
        var reached=0
        if(price!=null&&quote!=null&&time-quote.getLong("time") in 0..2000L){
            val long=s.plan.side=="BUY"
            // Preserve observed executed target stages as well as fresh contract price touches.
            reached=s.plan.targets.take(2).count{if(long)price>=it else price<=it}
            for(i in 0 until minOf(2,s.allocation.size))if(targets[s.child("t"+i)]?.status=="FILLED")reached=maxOf(reached,i+1)
        }
        return LiveCycleEvidence(time,amount,owned&&amount!=null,entry,entryRaw?.optString("avgPrice")?.toBigDecimalOrNull(),stops,targets,exit,price,quote?.getLong("time"),reached,open.toSet(),true,missingStops,missingTargets,row?.getString("entryPrice")?.toBigDecimal())
    }
    fun entryQuote(s:LiveCycleState){
        val symbol=s.plan.symbol
        check(list("/fapi/v1/symbolConfig","symbol="+symbol).single{it.getString("symbol")==symbol}.getInt("leverage")==s.plan.leverage){"Плечо Binance изменилось до входа"}
        val j=JSONObject(raw("GET","/fapi/v1/ticker/bookTicker","symbol="+symbol,false))
        check(j.getString("symbol")==symbol)
        val long=s.plan.side=="BUY";val p=j.getString(if(long)"askPrice" else "bidPrice").toBigDecimal()
        val qty=j.getString(if(long)"askQty" else "bidQty").toBigDecimal()
        check(now()-j.getLong("time") in 0..2000L&&qty>=s.plan.quantity&&
            (if(long)p<=s.plan.entry&&p>s.plan.stop else p>=s.plan.entry&&p<s.plan.stop)){"LIVE: цена или ликвидность изменились"}
    }
    fun transport(beforeEntry:()->Unit):LiveCycleTransport=object:LiveCycleTransport{
        override fun supports(command:LiveCommand)=true
        override fun dispatch(record:LiveCycleRecord,command:LiveCommand){
            val s=record.state;val symbol=s.plan.symbol
            require(symbol.matches(Regex("[A-Z0-9]{1,20}USDT"))&&command.id in ownIds(s))
            val id=command.id
            fun qty()=checkNotNull(command.qty).also{require(it.signum()>0)}.toPlainString()
            fun price()=checkNotNull(command.price).also{require(it.signum()>0)}.toPlainString()
            fun post(path:String,args:String){signed("POST",path,args)}
            when(command.kind){
                LiveCommandKind.ENTER->{
                    beforeEntry()
                    post("/fapi/v1/order","symbol="+symbol+"&side="+s.plan.side+"&positionSide=BOTH&type=LIMIT&timeInForce=IOC&quantity="+qty()+"&price="+price()+"&newClientOrderId="+id+"&newOrderRespType=RESULT")
                }
                LiveCommandKind.STOP,LiveCommandKind.REPLACEMENT->post("/fapi/v1/algoOrder","algoType=CONDITIONAL&symbol="+symbol+"&side="+s.opposite+"&positionSide=BOTH&type=STOP_MARKET&triggerPrice="+price()+"&workingType=CONTRACT_PRICE&closePosition=true&clientAlgoId="+id)
                LiveCommandKind.TARGET->post("/fapi/v1/order","symbol="+symbol+"&side="+s.opposite+"&positionSide=BOTH&type=LIMIT&timeInForce=GTC&reduceOnly=true&quantity="+qty()+"&price="+price()+"&newClientOrderId="+id)
                LiveCommandKind.EXIT->post("/fapi/v1/order","symbol="+symbol+"&side="+s.opposite+"&positionSide=BOTH&type=MARKET&reduceOnly=true&quantity="+qty()+"&newClientOrderId="+id+"&newOrderRespType=RESULT")
                LiveCommandKind.CANCEL_STOP->signed("DELETE","/fapi/v1/algoOrder","clientAlgoId="+id)
                LiveCommandKind.CANCEL_OWNED->{
                    // Never cancel unrelated or entire-account orders. Verify the position is flat again.
                    check(list("/fapi/v3/positionRisk").none{it.getString("positionAmt").toBigDecimal().signum()!=0})
                    list("/fapi/v1/openOrders").filter{it.getString("symbol")==symbol&&it.getString("clientOrderId") in ownIds(s)}.forEach{signed("DELETE","/fapi/v1/order","symbol="+symbol+"&origClientOrderId="+it.getString("clientOrderId"))}
                    list("/fapi/v1/openAlgoOrders").filter{it.getString("symbol")==symbol&&it.getString("clientAlgoId") in ownIds(s)}.forEach{signed("DELETE","/fapi/v1/algoOrder","clientAlgoId="+it.getString("clientAlgoId"))}
                }
                LiveCommandKind.LOOKUP_ENTRY,LiveCommandKind.LOOKUP_TARGET,LiveCommandKind.LOOKUP_EXIT,LiveCommandKind.LOOKUP_STOP,LiveCommandKind.LOOKUP_CANCELLATION->Unit // fresh lookup in next evidence collection
            }
        }
    }
}
internal class LiveExchangeExecutor(private val runtime:TradingRuntime){
    private val context=runtime.context
    private val vault=DemoVault(context,AccountEnvironment.LIVE)
    suspend fun follow():Boolean=withContext(Dispatchers.IO){
        LiveCycleDb(context).use{db->
            val active=db.active()
            if(active.isEmpty())return@withContext false
            check(active.size==1){"LIVE: несколько незавершённых циклов"}
            val r=active.single()
            val (api,key)=vault.read()
            try{
                check(demoFingerprint(api)==r.account){"LIVE: восстановите исходный ключ"}
                val exchange=LiveExchangeApi(runtime,api,key)
                val driver=LiveCycleDriver(db,exchange.transport{error("Повторный вход при сопровождении запрещён")})
                // Prioritize protection immediately after fill; bounded work, no new entry on recovery.
                var current=r
                repeat(4){
                    val e=exchange.evidence(current)
                    val result=driver.step(current,e,false)
                    val next=checkNotNull(db.get(r.account,r.state.plan.signal))
                    TradingAlerts.liveProgress(context,current,next,e)
                    val review=LiveReconciliationCheck.assess(next.state,e)
                    LiveEntryControl.report(review.detail,review.status==LiveReconciliationStatus.VERIFIED,review.status==LiveReconciliationStatus.REVIEW)
                    if(next.state.phase==LiveCyclePhase.DONE)return@withContext true
                    if(result!=LiveDriverResult.DISPATCHED&&next.state.phase==current.state.phase)return@withContext true
                    if(next.state.phase==current.state.phase)return@withContext true
                    current=next
                }
                true
            }finally{key.fill(0)}
        }
    }
    suspend fun enter(account:String,signal:String,result:LiveCheckResult,selection:LiveEntrySelection,mode:String)=withContext(Dispatchers.IO){
        fun allowed(){
            check(LiveEntryControl.state.value.generation==selection.generation&&runtime.wantsMonitoring()&&runtime.status.value.running&&!FullBackup.blocked(context)&&LivePreparationStore(context).mode()==mode){"Разрешение входа отозвано"}
            check(System.currentTimeMillis()-result.checked in 0..10_000L&&LivePreparationStore(context).risk.read()==result.profile){"Проверка или профиль риска устарели"}
            val f=checkNotNull(runtime.ledger.trackingTransaction{tracked(signal)})
            check(LiveEntryQueuePolicy.eligible(f,System.currentTimeMillis(),selection.armedAt.takeIf{it>0})&&f.candidate.key.asset in runtime.portfolio.favorites.value){"Прогноз устарел"}
            check(mode!="AUTO"||runtime.ledger.liveAutoQualityAllows(signal)){"LIVE: порог качества не пройден или изменён"}
        }
        LiveCycleDb(context).use{db->
            check(!db.hasActive()){"LIVE: уже есть незавершённый цикл"}
            val r=checkNotNull(db.get(account,signal))
            check(r.state.phase==LiveCyclePhase.READY&&r.state.plan.numericEquals(result.plan)&&r.mode==mode)
            val (api,key)=vault.read()
            try{
                check(demoFingerprint(api)==account)
                allowed()
                val exchange=LiveExchangeApi(runtime,api,key)
                val e=exchange.evidence(r)
                exchange.entryQuote(r.state)
                allowed()
                val driver=LiveCycleDriver(db,exchange.transport{allowed()})
                check(driver.step(r,e,true)==LiveDriverResult.DISPATCHED){"LIVE: вход не разрешён"}
            }finally{key.fill(0)}
        }
    }
}
