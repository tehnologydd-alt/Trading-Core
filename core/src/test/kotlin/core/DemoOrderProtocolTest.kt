package core
import java.math.BigDecimal
fun main(){
    val secret=ByteArray(32){1}
    val id="tc-"+"a".repeat(32)
    val d=DemoLimitDraft("BTCUSDT","BUY",BigDecimal("0.001"),BigDecimal("50000.00"))
    val rules=DemoSymbolRules(BigDecimal("0.001"),BigDecimal("100"),BigDecimal("0.001"),BigDecimal("0.01"),BigDecimal("1000000"),BigDecimal("0.01"),BigDecimal("5"))
    rules.validate(d)
    check(runCatching{rules.validate(d.copy(quantity=BigDecimal("0.0015")))}.isFailure)
    check(runCatching{rules.validate(d.copy(price=BigDecimal("50000.001")))}.isFailure)
    check(runCatching{d.copy(quantity=BigDecimal("1"))}.isFailure)
    check(runCatching{d.copy(symbol="BTCUSDT&side=SELL")}.isFailure)
    val q=DemoOrderProtocol.signedCreate(d,id,123456789,secret)
    check(q.contains("positionSide=BOTH&type=LIMIT&timeInForce=GTC")&&q.contains("newClientOrderId="+id))
    check(q.substringAfterLast("signature=")==DemoProtocol.hmac(secret,q.substringBeforeLast("&signature=")))
    check(DemoOrderProtocol.HOST=="https://demo-fapi.binance.com")
    check(DemoOrderProtocol.signedLookup("BTCUSDT",id,123456789,secret).contains("origClientOrderId="+id))
    check(!DemoOrderProtocol.terminal("PARTIALLY_FILLED")&&!DemoOrderProtocol.terminal("UNKNOWN")&&DemoOrderProtocol.terminal("FILLED"))
    println("PASS: DEMO limit validation, fixed host, signed intent and terminal states")
}
