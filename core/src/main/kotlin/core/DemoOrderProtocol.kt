package core

import java.math.BigDecimal

/** Separate from the read-only LIVE connector. This protocol has no configurable host. */
data class DemoLimitDraft(val symbol:String,val side:String,val quantity:BigDecimal,val price:BigDecimal){
    init {
        require(symbol.matches(Regex("[A-Z0-9]{1,20}USDT")))
        require(side in setOf("BUY","SELL"))
        require(quantity.signum()>0 && price.signum()>0 && quantity.scale() in 0..12 && price.scale() in 0..12)
        require(quantity.precision()<=20 && price.precision()<=20)
        require(quantity*price<=BigDecimal("1000")){"Тестовый лимит номинала — 1000 USDT"}
    }
    val notional get()=quantity*price
}
data class DemoSymbolRules(val minQty:BigDecimal,val maxQty:BigDecimal,val step:BigDecimal,val minPrice:BigDecimal,val maxPrice:BigDecimal,val tick:BigDecimal,val minNotional:BigDecimal){
    fun validate(d:DemoLimitDraft){
        require(step.signum()>0 && tick.signum()>0){"Некорректные фильтры биржи"}
        require(d.quantity>=minQty && d.quantity<=maxQty && d.quantity.remainder(step).signum()==0){"Объём не соответствует LOT_SIZE / stepSize"}
        require((minPrice.signum()==0 || d.price>=minPrice) && (maxPrice.signum()==0 || d.price<=maxPrice) && d.price.remainder(tick).signum()==0){"Цена не соответствует PRICE_FILTER / tickSize"}
        require(d.notional>=minNotional){"Номинал меньше минимума Binance"}
    }
}
object DemoOrderProtocol {
    const val HOST="https://demo-fapi.binance.com"
    const val PATH="/fapi/v1/order"
    fun validId(id:String)=id.matches(Regex("tc-[a-f0-9]{32}"))
    fun signedCreate(d:DemoLimitDraft,id:String,time:Long,secret:ByteArray):String {
        require(validId(id)&&time>0)
        val q="symbol="+d.symbol+"&side="+d.side+"&positionSide=BOTH&type=LIMIT&timeInForce=GTC&quantity="+d.quantity.toPlainString()+"&price="+d.price.toPlainString()+"&newClientOrderId="+id+"&newOrderRespType=RESULT&timestamp="+time+"&recvWindow=5000"
        return q+"&signature="+DemoProtocol.hmac(secret,q)
    }
    fun signedLookup(symbol:String,id:String,time:Long,secret:ByteArray):String {
        require(symbol.matches(Regex("[A-Z0-9]{1,20}USDT"))&&validId(id)&&time>0)
        val q="symbol="+symbol+"&origClientOrderId="+id+"&timestamp="+time+"&recvWindow=5000"
        return q+"&signature="+DemoProtocol.hmac(secret,q)
    }
    fun terminal(status:String)=status in setOf("FILLED","CANCELED","EXPIRED","EXPIRED_IN_MATCH","REJECTED")
}
