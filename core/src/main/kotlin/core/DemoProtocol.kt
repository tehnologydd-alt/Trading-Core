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
    fun signedReadUrl(environment:AccountEnvironment,path:String,time:Long,secret:ByteArray):String {
        require(path in setOf(ACCOUNT,POSITIONS,ORDERS,ALGO_ORDERS,SYMBOL_CONFIG))
        require(time>0)
        val query="timestamp=$time&recvWindow=5000"
        return "${environment.host}$path?$query&signature=${hmac(secret,query)}"
    }
}
