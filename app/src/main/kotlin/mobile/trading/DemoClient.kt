package mobile.trading

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import core.DemoProtocol
import core.AccountEnvironment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyStore
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal class DemoVault(context:Context,private val environment:AccountEnvironment=AccountEnvironment.DEMO){
    private val prefs=context.getSharedPreferences(if(environment==AccountEnvironment.DEMO)"demo_secure" else "live_secure",Context.MODE_PRIVATE)
    private val alias=if(environment==AccountEnvironment.DEMO)"trading-core-demo-v1" else "trading-core-live-v1"
    private fun store()=KeyStore.getInstance("AndroidKeyStore").apply{load(null)}
    private fun key(create:Boolean):SecretKey {
        val ks=store()
        val existing=ks.getKey(alias,null) as? SecretKey
        if(existing!=null)return existing
        check(create){"Ключ хранилища отсутствует. Подключите ${environment.name} заново."}
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore").apply{
            init(KeyGenParameterSpec.Builder(alias,KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build())
        }.generateKey()
    }
    fun exists()=prefs.contains("ciphertext")&&prefs.contains("iv")
    fun authentication()=prefs.getString("authentication","HMAC")?:"HMAC"
    fun save(api:String,secret:String){
        require(api.length in 16..256 && secret.length in 16..256 && api.all{it.code in 33..126} && secret.all{it.code in 33..126}){"Некорректный формат HMAC-ключей"}
        saveEncrypted(api,secret,"HMAC")
    }
    fun saveRsa(api:String){
        require(environment==AccountEnvironment.LIVE&&api.length in 16..256&&api.all{it.code in 33..126})
        check(BinanceSigning.hasRsa()){"Сначала создайте RSA ключ"}
        saveEncrypted(api,BinanceSigning.RSA_REFERENCE,"RSA")
    }
    private fun saveEncrypted(api:String,secret:String,authentication:String){
        val cipher=Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE,key(true))
        val bytes=JSONObject().put("api",api).put("secret",secret).toString().toByteArray(Charsets.UTF_8)
        try{
            val encrypted=cipher.doFinal(bytes)
            check(prefs.edit().putString("ciphertext",Base64.encodeToString(encrypted,Base64.NO_WRAP)).putString("iv",Base64.encodeToString(cipher.iv,Base64.NO_WRAP)).putString("authentication",authentication).commit()){"Не удалось сохранить подключение"}
        }finally{bytes.fill(0)}
    }
    fun read():Pair<String,ByteArray>{
        check(exists()){"Сначала подключите ${environment.name}"}
        val cipher=Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE,key(false),GCMParameterSpec(128,Base64.decode(prefs.getString("iv",null)!!,Base64.NO_WRAP)))
        val raw=cipher.doFinal(Base64.decode(prefs.getString("ciphertext",null)!!,Base64.NO_WRAP))
        try{
            val j=JSONObject(raw.toString(Charsets.UTF_8))
            val secret=j.getString("secret")
            check(secret!=BinanceSigning.RSA_REFERENCE||environment==AccountEnvironment.LIVE)
            return j.getString("api") to secret.toByteArray(Charsets.UTF_8)
        }finally{raw.fill(0)}
    }
    fun clear(){check(prefs.edit().clear().commit());store().deleteEntry(alias)}
}
internal data class DemoPosition(val symbol:String,val side:String,val amount:String,val entry:String,val mark:String,val pnl:String,val liquidation:String,val positionSide:String="BOTH",val leverage:String="",val marginType:String="",val initialMargin:String="",val notional:String="",val breakEven:String="",val isolatedWallet:String="",val top:core.ExchangeTopQuote?=null,val topSampleElapsed:Long?=null,val topAgeMs:Long?=null)
internal data class DemoOrder(val symbol:String,val side:String,val type:String,val id:String,val price:String,val quantity:String,val status:String,val conditional:Boolean,val clientId:String="",val reduceOnly:Boolean=false,val closePosition:Boolean=false,val positionSide:String="BOTH",val executed:String="")
internal data class DemoSnapshot(val received:Long,val wallet:String,val available:String,val pnl:String,val positions:List<DemoPosition>,val orders:List<DemoOrder>,val conditionalOrders:List<DemoOrder>?,val conditionalError:String?)
internal class DemoClient(private val environment:AccountEnvironment=AccountEnvironment.DEMO){
    private val http=OkHttpClient.Builder().connectTimeout(10,TimeUnit.SECONDS).readTimeout(15,TimeUnit.SECONDS).callTimeout(20,TimeUnit.SECONDS).followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false).build()
    private fun get(url:String,api:String?=null):String{
        val request=Request.Builder().url(url).get().apply{if(api!=null)header("X-MBX-APIKEY",api)}.build()
        check(request.url.scheme=="https"&&request.url.host==environment.hostname)
        try{
            return http.newCall(request).execute().use{r->
                val body=r.body?.string()?:error("Пустой ответ ${environment.name}")
                if(!r.isSuccessful){
                    val code=runCatching{JSONObject(body).optInt("code",0)}.getOrDefault(0)
                    error(BinanceSigning.error(environment.name,r.code,code,request.url.encodedPath))
                }
                body
            }
        }catch(e:java.io.IOException){error("Сетевой сбой ${environment.name}: ${e.javaClass.simpleName}")}
    }
    private fun array(raw:String)=JSONArray(raw).let{a->List(a.length()){a.getJSONObject(it)}}
    suspend fun snapshot(api:String,secret:ByteArray):DemoSnapshot=withContext(Dispatchers.IO){
        val server=JSONObject(get(environment.host+DemoProtocol.TIME)).getLong("serverTime")
        val started=android.os.SystemClock.elapsedRealtime()
        fun signed(path:String)=get(DemoProtocol.signedReadUrl(environment,path,server+android.os.SystemClock.elapsedRealtime()-started,secret,BinanceSigning::signature),api)
        val account=JSONObject(signed(DemoProtocol.ACCOUNT))
        val assets=account.getJSONArray("assets")
        val usdt=(0 until assets.length()).map{assets.getJSONObject(it)}.firstOrNull{it.getString("asset")=="USDT"}
        val positionRows=array(signed(DemoProtocol.POSITIONS)).filter{it.getString("positionAmt").toBigDecimal().signum()!=0}
        val configs=if(positionRows.isEmpty())emptyMap()else try{array(signed(DemoProtocol.SYMBOL_CONFIG)).associateBy{it.getString("symbol")}}catch(e:kotlinx.coroutines.CancellationException){throw e}catch(_:Exception){emptyMap()}
        val positions=positionRows.map{
            DemoPosition(it.getString("symbol"),if(it.getString("positionAmt").toBigDecimal().signum()>0)"LONG" else "SHORT",it.getString("positionAmt"),it.getString("entryPrice"),it.getString("markPrice"),it.getString("unRealizedProfit"),it.optString("liquidationPrice","—"),it.getString("positionSide"),configs[it.getString("symbol")]?.optString("leverage").orEmpty().ifBlank{it.optString("leverage","")},configs[it.getString("symbol")]?.optString("marginType").orEmpty().ifBlank{it.optString("marginType","")},it.optString("positionInitialMargin",""),it.optString("notional",""),it.optString("breakEvenPrice",""),it.optString("isolatedWallet",""))
        }
        val orders=array(signed(DemoProtocol.ORDERS)).map{DemoOrder(it.getString("symbol"),it.getString("side"),it.getString("type"),it.getString("orderId"),it.optString("price","—"),it.getString("origQty"),it.getString("status"),false,it.optString("clientOrderId"),it.optBoolean("reduceOnly"),it.optBoolean("closePosition"),it.optString("positionSide","BOTH"),it.optString("executedQty",""))}
        val conditional=try{array(signed(DemoProtocol.ALGO_ORDERS)).map{DemoOrder(it.getString("symbol"),it.getString("side"),it.optString("orderType","ALGO"),it.getString("algoId"),it.optString("triggerPrice","—"),it.optString("quantity","—"),it.optString("algoStatus","—"),true,it.optString("clientAlgoId"),it.optBoolean("reduceOnly"),it.optBoolean("closePosition"),it.optString("positionSide","BOTH"),it.optString("executedQty",""))} to null}catch(e:kotlinx.coroutines.CancellationException){throw e}catch(e:Exception){null to (if(e is IllegalStateException)e.message else "Не удалось прочитать условные ордера")}
        // Fetch one public top-of-book snapshot per account environment, never substitute another host.
        val top=if(positions.isEmpty())emptyMap()else try{
            val symbols=positions.map{it.symbol}.toSet()
            array(get(environment.host+"/fapi/v1/ticker/bookTicker")).filter{it.optString("symbol") in symbols}.mapNotNull{j->
                runCatching{j.getString("symbol") to core.ExchangeTopQuote(j.getString("bidPrice").toBigDecimal(),j.getString("bidQty").toBigDecimal(),j.getString("askPrice").toBigDecimal(),j.getString("askQty").toBigDecimal(),j.getLong("time"))}.getOrNull()
            }.toMap()
        }catch(e:kotlinx.coroutines.CancellationException){throw e}catch(_:Exception){emptyMap()}
        val sample=android.os.SystemClock.elapsedRealtime()
        val exchangeNow=server+sample-started
        val withTop=positions.map{p->
            val q=top[p.symbol]?.takeIf{it.fresh(exchangeNow)}
            p.copy(top=q,topSampleElapsed=sample,topAgeMs=q?.let{exchangeNow-it.time})
        }
        DemoSnapshot(System.currentTimeMillis(),usdt?.optString("walletBalance","—")?:"—",usdt?.optString("availableBalance","—")?:"—",usdt?.optString("unrealizedProfit","—")?:"—",withTop,orders,conditional.first,conditional.second)
    }
}
