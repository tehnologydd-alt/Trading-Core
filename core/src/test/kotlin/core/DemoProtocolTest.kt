package core

fun main(){
    check(AccountEnvironment.DEMO.forecastId("BTCUSDT:1")=="demo:BTCUSDT:1")
    check(AccountEnvironment.LIVE.forecastId("BTCUSDT:1")=="BTCUSDT:1")
    check(AccountEnvironment.forForecast("demo:BTCUSDT:1")==AccountEnvironment.DEMO)
    check(AccountEnvironment.forForecast("BTCUSDT:1")==AccountEnvironment.LIVE)
    check(AccountEnvironment.DEMO.wsHost!=AccountEnvironment.LIVE.wsHost)
    val secret=ByteArray(20){0x0b.toByte()}
    check(DemoProtocol.hmac(secret,"Hi There")=="b0344c61d8db38535ca8afceaf0bf12b881dc200c9833da726e9376c2e32cff7")
    println("PASS DEMO HMAC RFC 4231")
    val url=DemoProtocol.signedUrl(DemoProtocol.ACCOUNT,123456789,secret)
    check(url.startsWith("https://demo-fapi.binance.com/fapi/v3/account?timestamp=123456789&recvWindow=5000&signature="))
    check(url.substringAfter("signature=").length==64)
    check(runCatching{DemoProtocol.signedUrl("/fapi/v1/order",1,secret)}.isFailure)
    check(runCatching{DemoProtocol.signedUrl("https://fapi.binance.com",1,secret)}.isFailure)
    check(runCatching{DemoProtocol.signedUrl(DemoProtocol.ACCOUNT,0,secret)}.isFailure)
    println("PASS DEMO host isolation and signed GET allowlist")
    val live=DemoProtocol.signedReadUrl(AccountEnvironment.LIVE,DemoProtocol.ACCOUNT,123456789,secret)
    check(live.startsWith("https://fapi.binance.com/fapi/v3/account?"))
    check(AccountEnvironment.LIVE.hostname!=AccountEnvironment.DEMO.hostname)
    for(env in AccountEnvironment.entries){
        check(DemoProtocol.signedReadUrl(env,DemoProtocol.SYMBOL_CONFIG,1,secret).startsWith(env.host+"/fapi/v1/symbolConfig?"))
        check(runCatching{DemoProtocol.signedReadUrl(env,"/fapi/v1/order",1,secret)}.isFailure)
        check(runCatching{DemoProtocol.signedReadUrl(env,"https://example.com",1,secret)}.isFailure)
    }
    check(HistoryReadProtocol.database(AccountEnvironment.LIVE)=="live_history.db")
    check(HistoryReadProtocol.database(AccountEnvironment.DEMO)=="demo_history.db")
    for(env in AccountEnvironment.entries){
        check(HistoryReadProtocol.url(env,"/fapi/v1/time","",false)==env.host+"/fapi/v1/time")
        check(HistoryReadProtocol.url(env,"/fapi/v1/userTrades","symbol=BTCUSDT&signature=abc",true).startsWith(env.host+"/fapi/v1/userTrades?"))
        check(runCatching{HistoryReadProtocol.url(env,"/fapi/v1/userTrades","",false)}.isFailure)
        check(runCatching{HistoryReadProtocol.url(env,"/fapi/v1/order/test","x=1",true)}.isFailure)
    }
    check(runCatching{HistoryReadProtocol.url(AccountEnvironment.LIVE,"/fapi/v1/order","x=1",true)}.isFailure)
    check(runCatching{HistoryReadProtocol.url(AccountEnvironment.LIVE,"/fapi/v1/algoOrder","x=1",true)}.isFailure)
    check(HistoryReadProtocol.url(AccountEnvironment.LIVE,"/fapi/v1/order","symbol=BTCUSDT&origClientOrderId=lv-"+"a".repeat(32)+"&signature=x",true).startsWith(AccountEnvironment.LIVE.host))
    check(HistoryReadProtocol.url(AccountEnvironment.LIVE,"/fapi/v1/algoOrder","clientAlgoId=lv-"+"a".repeat(28)+"-s0&signature=x",true).startsWith(AccountEnvironment.LIVE.host))
    check(HistoryReadProtocol.url(AccountEnvironment.DEMO,"/fapi/v1/order","x=1",true).startsWith(AccountEnvironment.DEMO.host))
    println("PASS LIVE host isolation and read-only endpoint allowlist")
}
