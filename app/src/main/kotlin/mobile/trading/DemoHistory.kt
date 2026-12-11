package mobile.trading

import android.content.Context
import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import core.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.*
import org.json.JSONArray
import org.json.JSONObject
import java.math.BigDecimal
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

internal data class DemoFill(val symbol:String,val id:String,val orderId:String,val time:Long,val side:String,val price:String,val qty:String,val commission:String,val commissionAsset:String,val pnl:String,val maker:Boolean)
internal data class DemoFunding(val symbol:String,val id:String,val time:Long,val amount:String,val asset:String)
internal data class DemoJournalSnapshot(val fills:List<DemoFill>,val funding:List<DemoFunding>,val coverage:String,val truncated:Boolean,val syncedAt:Long)
internal class DemoHistoryDb(context:Context,environment:AccountEnvironment=AccountEnvironment.DEMO):SQLiteOpenHelper(context.applicationContext,HistoryReadProtocol.database(environment),null,1){
    override fun onCreate(db:SQLiteDatabase){
        db.execSQL("CREATE TABLE fills (account TEXT NOT NULL,symbol TEXT NOT NULL,id TEXT NOT NULL,order_id TEXT NOT NULL,time INTEGER NOT NULL,side TEXT NOT NULL,price TEXT NOT NULL,qty TEXT NOT NULL,fee TEXT NOT NULL,fee_asset TEXT NOT NULL,pnl TEXT NOT NULL,maker INTEGER NOT NULL,PRIMARY KEY(account,symbol,id))")
        db.execSQL("CREATE TABLE funding (account TEXT NOT NULL,symbol TEXT NOT NULL,id TEXT NOT NULL,time INTEGER NOT NULL,amount TEXT NOT NULL,asset TEXT NOT NULL,PRIMARY KEY(account,id))")
    }
    override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int)=error("Unsupported migration")
    @Synchronized fun cached(account:String,symbols:List<String>,from:Long):DemoJournalSnapshot{
        require(symbols.isNotEmpty()&&symbols.size<=10)
        val placeholders=symbols.joinToString(","){"?"}
        val args=(listOf(account,from.toString())+symbols).toTypedArray()
        val db=readableDatabase
        val fills=db.rawQuery("SELECT symbol,id,order_id,time,side,price,qty,fee,fee_asset,pnl,maker FROM fills WHERE account=? AND time>=? AND symbol IN ("+placeholders+") ORDER BY time DESC LIMIT 10000",args).use{c->buildList{
            while(c.moveToNext())add(DemoFill(c.getString(0),c.getString(1),c.getString(2),c.getLong(3),c.getString(4),c.getString(5),c.getString(6),c.getString(7),c.getString(8),c.getString(9),c.getInt(10)!=0))
        }}
        val funding=db.rawQuery("SELECT symbol,id,time,amount,asset FROM funding WHERE account=? AND time>=? AND symbol IN ("+placeholders+") ORDER BY time DESC LIMIT 10000",args).use{c->buildList{
            while(c.moveToNext())add(DemoFunding(c.getString(0),c.getString(1),c.getLong(2),c.getString(3),c.getString(4)))
        }}
        return DemoJournalSnapshot(fills,funding,symbols.joinToString(", "),true,0)
    }
    @Synchronized fun fillsForOrders(account:String,symbol:String,orders:Set<String>):List<DemoFill>{
        if(orders.isEmpty())return emptyList()
        require(orders.size<=16)
        val args=(listOf(account,symbol)+orders).toTypedArray()
        return readableDatabase.rawQuery("SELECT symbol,id,order_id,time,side,price,qty,fee,fee_asset,pnl,maker FROM fills WHERE account=? AND symbol=? AND order_id IN ("+orders.joinToString(","){"?"}+") ORDER BY time DESC",args).use{c->buildList{
            while(c.moveToNext())add(DemoFill(c.getString(0),c.getString(1),c.getString(2),c.getLong(3),c.getString(4),c.getString(5),c.getString(6),c.getString(7),c.getString(8),c.getString(9),c.getInt(10)!=0))
        }}
    }
    @Synchronized fun store(account:String,fills:List<DemoFill>,funding:List<DemoFunding>){
        val db=writableDatabase;db.beginTransaction()
        try{
            fills.forEach{f->db.insertWithOnConflict("fills",null,ContentValues().apply{
                put("account",account);put("symbol",f.symbol);put("id",f.id);put("order_id",f.orderId);put("time",f.time);put("side",f.side);put("price",f.price);put("qty",f.qty);put("fee",f.commission);put("fee_asset",f.commissionAsset);put("pnl",f.pnl);put("maker",if(f.maker)1 else 0)
            },SQLiteDatabase.CONFLICT_REPLACE)}
            funding.forEach{f->db.insertWithOnConflict("funding",null,ContentValues().apply{
                put("account",account);put("symbol",f.symbol);put("id",f.id);put("time",f.time);put("amount",f.amount);put("asset",f.asset)
            },SQLiteDatabase.CONFLICT_REPLACE)}
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
    }
}
internal class DemoHistoryClient(context:Context,private val environment:AccountEnvironment=AccountEnvironment.DEMO){
    private val vault=DemoVault(context,environment)
    private val db=DemoHistoryDb(context,environment)
    private val http=OkHttpClient.Builder().connectTimeout(10,TimeUnit.SECONDS).callTimeout(20,TimeUnit.SECONDS).followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false).build()
    private fun get(path:String,query:String="",api:String?=null):String{
        val url=HistoryReadProtocol.url(environment,path,query,api!=null)
        val req=Request.Builder().url(url).apply{if(api!=null)header("X-MBX-APIKEY",api)}.get().build()
        check(req.url.scheme=="https"&&req.url.host==environment.hostname)
        return try{http.newCall(req).execute().use{r->
            val raw=r.body?.string()?:error("Пустой ответ "+environment.name)
            check(r.isSuccessful){environment.name+" HTTP "+r.code+" · Binance "+runCatching{JSONObject(raw).optInt("code")}.getOrDefault(0)}
            raw
        }}catch(e:java.io.IOException){error("Сеть "+environment.name+": "+e.javaClass.simpleName)}
    }
    suspend fun cached(assets:List<String>):DemoJournalSnapshot=withContext(Dispatchers.IO){
        val (api,key)=vault.read()
        try{
            val account=MessageDigest.getInstance("SHA-256").digest(api.toByteArray()).joinToString(""){"%02x".format(it.toInt() and 255)}
            db.cached(account,assets.distinct(),System.currentTimeMillis()-24*60*60_000L)
        }finally{key.fill(0)}
    }
    suspend fun load(assets:List<String>):DemoJournalSnapshot=withContext(Dispatchers.IO){
        val symbols=assets.distinct()
        require(symbols.size in 1..10&&symbols.all{it.matches(Regex("[A-Z0-9]{1,20}USDT"))})
        val (api,key)=vault.read()
        try{
            val account=MessageDigest.getInstance("SHA-256").digest(api.toByteArray()).joinToString(""){"%02x".format(it.toInt() and 255)}
            val server=JSONObject(get("/fapi/v1/time")).getLong("serverTime");val anchor=android.os.SystemClock.elapsedRealtime()
            val from=server-24*60*60_000L
            fun signed(path:String,args:String):JSONArray{
                val q=args+"&timestamp="+(server+android.os.SystemClock.elapsedRealtime()-anchor)+"&recvWindow=5000"
                return JSONArray(get(path,q+"&signature="+BinanceSigning.signature(key,q),api))
            }
            var truncated=false
            val fills=mutableListOf<DemoFill>()
            for(symbol in symbols){
                val rows=signed("/fapi/v1/userTrades","symbol="+symbol+"&startTime="+from+"&endTime="+server+"&limit=1000")
                if(rows.length()>=1000)truncated=true
                for(i in 0 until rows.length()){
                    val j=rows.getJSONObject(i)
                    check(j.getString("symbol")==symbol)
                    fills.add(DemoFill(symbol,j.getString("id"),j.getString("orderId"),j.getLong("time"),j.getString("side"),j.getString("price"),j.getString("qty"),j.getString("commission"),j.getString("commissionAsset"),j.getString("realizedPnl"),j.getBoolean("maker")))
                }
            }
            val rows=signed("/fapi/v1/income","incomeType=FUNDING_FEE&startTime="+from+"&endTime="+server+"&limit=1000")
            if(rows.length()>=1000)truncated=true
            val funding=List(rows.length()){i->val j=rows.getJSONObject(i);DemoFunding(j.getString("symbol"),j.getString("tranId"),j.getLong("time"),j.getString("income"),j.getString("asset"))}.filter{it.symbol in symbols}
            val unique=fills.distinctBy{it.symbol to it.id}
            val uf=funding.distinctBy{it.id}
            if(environment==AccountEnvironment.LIVE){
                check(unique.size==fills.size&&uf.size==funding.size){"Дубли в ответе LIVE"}
                check(unique.all{it.time in from..server&&it.side in setOf("BUY","SELL")&&it.id.matches(Regex("[0-9]+"))&&it.orderId.matches(Regex("[0-9]+"))&&it.price.toBigDecimal().signum()>0&&it.qty.toBigDecimal().signum()>0})
                check(uf.all{it.time in from..server&&it.id.matches(Regex("[0-9]+"))})
                val current=vault.read()
                try{check(current.first==api&&current.second.contentEquals(key)){"Ключ LIVE изменён"}}finally{current.second.fill(0)}
            }
            db.store(account,unique,uf)
            DemoJournalSnapshot(unique.sortedByDescending{it.time},uf.sortedByDescending{it.time},symbols.joinToString(", "),truncated,System.currentTimeMillis())
        }finally{key.fill(0)}
    }
    // Read-only, targeted reconciliation independent of the rolling 24h journal.
    suspend fun settleLive(record:LiveCycleRecord):JSONObject{
        check(environment==AccountEnvironment.LIVE&&record.state.phase==LiveCyclePhase.DONE&&record.state.filled.signum()>0)
        val s=record.state
        val cycle=JSONObject().put("account",record.account).put("symbol",s.plan.symbol).put("side",s.plan.side)
            .put("base",s.identity).put("filled",s.filled.toPlainString())
        return settle(cycle,record)
    }
    suspend fun settle(cycle:JSONObject,live:LiveCycleRecord?=null):JSONObject=withContext(Dispatchers.IO){
        check((environment==AccountEnvironment.LIVE)==(live!=null)){"Неверный контур сверки"}
        val (api,key)=vault.read()
        try{
            val account=demoFingerprint(api)
            check(cycle.getString("account")==account){"Другой ключ "+environment.name}
            val symbol=cycle.getString("symbol");val base=cycle.getString("base")
            require(symbol.matches(Regex("[A-Z0-9]{1,20}USDT"))&&(if(live==null)base.matches(Regex("ta-[a-f0-9]{26}")) else LiveIntentIdentity.valid(base)))
            fun clientId(suffix:String)=if(live==null)base+"-"+suffix else if(suffix=="e")live.state.entryId else live.state.child(suffix)
            val server=JSONObject(get("/fapi/v1/time")).getLong("serverTime");val anchor=android.os.SystemClock.elapsedRealtime()
            fun signed(path:String,args:String):String{
                val q=args+"&timestamp="+(server+android.os.SystemClock.elapsedRealtime()-anchor)+"&recvWindow=5000"
                return get(path,q+"&signature="+BinanceSigning.signature(key,q),api)
            }
            fun order(suffix:String):JSONObject? {
                return try{JSONObject(signed("/fapi/v1/order","symbol="+symbol+"&origClientOrderId="+clientId(suffix))).also{
                    check(it.getString("symbol")==symbol&&it.getString("clientOrderId")==clientId(suffix))
                }}catch(e:IllegalStateException){
                    if(e.message?.endsWith("Binance -2013")==true)null else throw e
                }
            }
            fun actualStop(suffix:String):String? {
                return try{JSONObject(signed("/fapi/v1/algoOrder","clientAlgoId="+clientId(suffix))).let{
                    check(it.getString("clientAlgoId")==clientId(suffix)&&it.getString("symbol")==symbol)
                    if(live!=null)check(it.getString("orderType")=="STOP_MARKET"&&it.getBoolean("closePosition")&&it.getString("side")==live.state.opposite&&it.getString("positionSide")=="BOTH")
                    it.optString("actualOrderId").takeIf{v->v.matches(Regex("[0-9]+"))&&v!="0"}
                }}catch(e:IllegalStateException){
                    if(e.message?.endsWith("Binance -2013")==true||e.message?.endsWith("Binance -2011")==true)null else throw e
                }
            }
            val entry=if(live==null&&cycle.optBoolean("adopted")){
                val external=cycle.getString("entryOrderId")
                check(external.matches(Regex("[0-9]+"))&&external!="0")
                JSONObject(signed("/fapi/v1/order","symbol="+symbol+"&orderId="+external)).also{
                    check(it.getString("symbol")==symbol&&it.getString("orderId")==external&&it.getString("side")==cycle.getString("side")&&it.getString("positionSide")=="BOTH"&&!it.getBoolean("reduceOnly")&&it.getString("executedQty").toBigDecimal().compareTo(cycle.getString("filled").toBigDecimal())==0&&it.getString("avgPrice").toBigDecimal().compareTo(cycle.getString("avgPrice").toBigDecimal())==0){"Внешний вход DEMO не совпадает с принятой позицией"}
                }
            }else order("e")
            val entryId=entry?.getString("orderId")?:cycle.optString("entryOrderId")
            val executed=entry?.getString("executedQty")?.toBigDecimalOrNull()?:cycle.optString("filled").toBigDecimalOrNull()
            check(entryId.matches(Regex("[0-9]+"))&&entryId!="0"&&executed!=null&&executed.signum()>0){"Вход не подтверждён"}
            if(entry!=null)check(DemoOrderProtocol.terminal(entry.getString("status"))){"Вход ещё не завершён"}
            if(live!=null){
                check(entry!=null&&executed.compareTo(live.state.filled)==0&&entry.getString("side")==live.state.plan.side&&entry.getString("positionSide")=="BOTH"&&!entry.getBoolean("reduceOnly")&&entry.getString("timeInForce")=="IOC"){"Вход LIVE не совпадает с циклом"}
            }
            val exitIds=mutableSetOf<String>()
            for(k in listOf("exitOrderId","slOrderId","beOrderId","trailOrderId","stopOrder_r1","stopOrder_r2","stopOrder_f1","stopOrder_f2"))cycle.optString(k).takeIf{it.matches(Regex("[0-9]+"))&&it!="0"}?.let{exitIds.add(it)}
            val targets=cycle.optJSONObject("targetResults")
            targets?.keys()?.forEach{k->targets.optJSONObject(k)?.optString("orderId")?.takeIf{it.matches(Regex("[0-9]+"))&&it!="0"}?.let{exitIds.add(it)}}
            // Restore IDs of final fills that happened while the application was stopped.
            for(suffix in listOf("t0","t1","t2","x")){
                order(suffix)?.let{
                    if(live!=null)check(it.getBoolean("reduceOnly")&&it.getString("side")==live.state.opposite&&it.getString("positionSide")=="BOTH"&&DemoOrderProtocol.terminal(it.getString("status"))){"Выход LIVE не подтверждён"}
                    if(it.getString("executedQty").toBigDecimal().signum()>0)exitIds.add(it.getString("orderId"))
                }
            }
            for(suffix in (if(live==null)ProtectionPolicy.demoProtectionSuffixes()else live.state.protectionSuffixes()))actualStop(suffix)?.let{exitIds.add(it)}
            check(exitIds.isNotEmpty()&&exitIds.size<=12&&entryId !in exitIds){"Выходы не связаны с прогнозом"}
            fun trades(args:String):List<DemoFill>{
                val rows=JSONArray(signed("/fapi/v1/userTrades","symbol="+symbol+"&"+args+"&limit=1000"))
                check(rows.length()<1000){"История исполнений достигла лимита API"}
                return List(rows.length()){i->
                    val j=rows.getJSONObject(i)
                    check(j.getString("symbol")==symbol&&j.getString("positionSide")=="BOTH"){"Несовместимый режим позиции"}
                    DemoFill(symbol,j.getString("id"),j.getString("orderId"),j.getLong("time"),j.getString("side"),j.getString("price"),j.getString("qty"),j.getString("commission"),j.getString("commissionAsset"),j.getString("realizedPnl"),j.getBoolean("maker"))
                }
            }
            val fills=(setOf(entryId)+exitIds).flatMap{id->trades("orderId="+id).also{rows->check(rows.all{it.orderId==id})}}
            db.store(account,fills,emptyList())
            check(fills.isNotEmpty()){"Нет исполнений"}
            val from=fills.minOf{it.time};val to=fills.maxOf{it.time}
            check(to>=from&&server-to>=60_000&&server-from<80L*86_400_000L){"Ожидается окончательная история или истёк доступный период"}
            // Bound calls and require complete exchange interval; no unowned same-symbol fills.
            check(to-from<7L*86_400_000L){"Длинный цикл требует отдельной сверки"}
            val interval=trades("startTime="+from+"&endTime="+to)
            val fundRows=JSONArray(signed("/fapi/v1/income","symbol="+symbol+"&incomeType=FUNDING_FEE&startTime="+from+"&endTime="+to+"&limit=1000"))
            check(fundRows.length()<1000){"История funding достигла лимита"}
            val funding=List(fundRows.length()){i->
                val j=fundRows.getJSONObject(i);check(j.getString("symbol")==symbol&&j.getString("incomeType")=="FUNDING_FEE")
                DemoFunding(symbol,j.getString("tranId"),j.getLong("time"),j.getString("income"),j.getString("asset"))
            }
            db.store(account,interval,funding)
            fun convert(f:DemoFill)=SettlementFill(f.id,f.orderId,f.time,f.side,f.qty.toBigDecimal(),f.pnl.toBigDecimal(),f.commission.toBigDecimal(),f.commissionAsset)
            if(live!=null){
                val current=vault.read()
                try{check(current.first==api&&current.second.contentEquals(key)){"Ключ LIVE изменён"}}finally{current.second.fill(0)}
            }
            val result=DemoSettlementMath.calculate(entryId,exitIds,cycle.getString("side"),executed,fills.map(::convert),interval.map(::convert),funding.map{SettlementFunding(it.id,it.time,it.amount.toBigDecimal(),it.asset)})
                ?:error("Не совпали объёмы, валюты или принадлежность исполнений")
            JSONObject().put("status","VERIFIED").put("checked",System.currentTimeMillis()).put("symbol",symbol).put("pnl",result.pnl.toPlainString()).put("fees",result.fees.toPlainString()).put("funding",result.funding.toPlainString()).put("net",result.net.toPlainString()).put("opened",result.opened).put("closed",result.closed).put("fills",result.fills).put("entryOrderId",entryId).put("exitOrderIds",JSONArray(exitIds.toList()))
        }finally{key.fill(0)}
    }
    fun close()=db.close()
}
