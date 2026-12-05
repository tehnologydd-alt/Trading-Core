package core

import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

enum class AccountEnvironment(val host:String,val hostname:String){
    DEMO("https://demo-fapi.binance.com","demo-fapi.binance.com"),
    LIVE("https://fapi.binance.com","fapi.binance.com");
    val wsHost:String get()=if(this==DEMO)"wss://demo-fstream.binance.com" else "wss://fstream.binance.com"
    fun forecastId(id:String):String=if(this==DEMO)"demo:"+id else id
    companion object { fun forForecast(id:String)=if(id.startsWith("demo:"))DEMO else LIVE }
}
/** Account reads only; explicit environment and fixed endpoint allowlist. */
object DemoProtocol {
    const val HOST="https://demo-fapi.binance.com"
    const val TIME="/fapi/v1/time"
    const val ACCOUNT="/fapi/v3/account"
    const val POSITIONS="/fapi/v3/positionRisk"
    const val ORDERS="/fapi/v1/openOrders"
    const val ALGO_ORDERS="/fapi/v1/openAlgoOrders"
    const val SYMBOL_CONFIG="/fapi/v1/symbolConfig"
    fun hmac(secret:ByteArray, query:String):String {
        require(secret.isNotEmpty())
        val mac=Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(secret,"HmacSHA256"))
        return mac.doFinal(query.toByteArray(Charsets.UTF_8)).joinToString(""){ "%02x".format(it.toInt() and 255) }
    }
    fun signedUrl(path:String,time:Long,secret:ByteArray):String = signedReadUrl(AccountEnvironment.DEMO,path,time,secret)
    fun signedReadUrl(environment:AccountEnvironment,path:String,time:Long,secret:ByteArray,signer:(ByteArray,String)->String=::hmac):String {
        require(path in setOf(ACCOUNT,POSITIONS,ORDERS,ALGO_ORDERS,SYMBOL_CONFIG))
        require(time>0)
        val query="timestamp=$time&recvWindow=5000"
        return "${environment.host}$path?$query&signature=${signer(secret,query)}"
    }
}

/** History GET routing is environment-specific; LIVE cannot enter DEMO cycle lookup paths. */
object HistoryReadProtocol {
    fun database(environment:AccountEnvironment)=if(environment==AccountEnvironment.LIVE)"live_history.db" else "demo_history.db"
    fun url(environment:AccountEnvironment,path:String,query:String,authenticated:Boolean):String {
        val allowed=setOf("/fapi/v1/userTrades","/fapi/v1/income","/fapi/v1/order","/fapi/v1/algoOrder")
        if(environment==AccountEnvironment.LIVE&&path in setOf("/fapi/v1/order","/fapi/v1/algoOrder")){
            val fields=query.split("&")
            val id=if(path.endsWith("/algoOrder"))"clientAlgoId=" else "origClientOrderId="
            require(fields.count{it.startsWith(id)}==1&&fields.single{it.startsWith(id)}.substringAfter("=").matches(Regex("lv-[a-f0-9]{28}(-[a-z0-9]{1,3}|[a-f0-9]{4})")))
        }
        require(if(authenticated)path in allowed&&query.isNotEmpty() else path=="/fapi/v1/time"&&query.isEmpty())
        require(query.none{it=='#'||it=='\n'||it=='\r'})
        return environment.host+path+if(query.isEmpty())"" else "?"+query
    }
}

/** Binance RSA signature: SHA-256/PKCS#1 v1.5, standard Base64, then percent encode. */
object RsaRequestSignature{
    fun sign(key:java.security.PrivateKey,query:String):String{
        require(key.algorithm=="RSA")
        val signer=java.security.Signature.getInstance("SHA256withRSA")
        signer.initSign(key)
        signer.update(query.toByteArray(Charsets.UTF_8))
        val raw=java.util.Base64.getEncoder().encodeToString(signer.sign())
        return java.net.URLEncoder.encode(raw,"UTF-8")
    }
}
