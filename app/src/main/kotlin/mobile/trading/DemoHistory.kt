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
internal class DemoHistoryDb(context:Context):SQLiteOpenHelper(context.applicationContext,"demo_history.db",null,1){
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
        require(orders.size<=10)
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
internal class DemoHistoryClient(context:Context){
    private val vault=DemoVault(context,AccountEnvironment.DEMO)
    private val db=DemoHistoryDb(context)
    private val http=OkHttpClient.Builder().connectTimeout(10,TimeUnit.SECONDS).callTimeout(20,TimeUnit.SECONDS).followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false).build()
    private fun get(path:String,query:String="",api:String?=null):String{
        require(path in setOf("/fapi/v1/time","/fapi/v1/userTrades","/fapi/v1/income"))
        val req=Request.Builder().url(DemoProtocol.HOST+path+if(query.isEmpty())"" else "?"+query).apply{if(api!=null)header("X-MBX-APIKEY",api)}.get().build()
        return try{http.newCall(req).execute().use{r->
            val raw=r.body?.string()?:error("Пустой ответ DEMO")
            check(r.isSuccessful){"DEMO HTTP "+r.code+" · Binance "+runCatching{JSONObject(raw).optInt("code")}.getOrDefault(0)}
            raw
        }}catch(e:java.io.IOException){error("Сеть DEMO: "+e.javaClass.simpleName)}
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
                return JSONArray(get(path,q+"&signature="+DemoProtocol.hmac(key,q),api))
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
            db.store(account,unique,uf)
            DemoJournalSnapshot(unique.sortedByDescending{it.time},uf.sortedByDescending{it.time},symbols.joinToString(", "),truncated,System.currentTimeMillis())
        }finally{key.fill(0)}
    }
    fun close()=db.close()
}
