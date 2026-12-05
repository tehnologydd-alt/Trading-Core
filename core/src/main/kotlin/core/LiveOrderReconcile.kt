package core

import java.math.BigDecimal

/** A confirmed observation, not permission to execute, nor proof of a closed position. */
data class LiveOrderObservation(
    val symbol:String,val orderId:String,val clientId:String,val side:String,val positionSide:String,
    val type:String,val reduceOnly:Boolean,val quantity:BigDecimal,val executed:BigDecimal,
    val status:String,val updated:Long
){
    init{
        require(symbol.matches(Regex("[A-Z0-9]{1,20}USDT"))&&orderId.matches(Regex("[1-9][0-9]*")))
        require(clientId.isNotBlank()&&clientId.length<=128&&side in setOf("BUY","SELL")&&positionSide in setOf("BOTH","LONG","SHORT")&&type.isNotBlank())
        require(quantity.signum()>=0&&executed.signum()>=0&&executed<=quantity&&updated>0)
        require(status in setOf("NEW","PARTIALLY_FILLED","FILLED","CANCELED","EXPIRED","EXPIRED_IN_MATCH","REJECTED"))
        if(status=="NEW")require(executed.signum()==0)
        if(status=="PARTIALLY_FILLED")require(executed.signum()>0&&executed<quantity)
        if(status=="FILLED")require(quantity.signum()>0&&executed.compareTo(quantity)==0)
    }
    val terminal get()=DemoOrderProtocol.terminal(status)
}
object LiveOrderReconcile {
    fun accept(old:LiveOrderObservation?,next:LiveOrderObservation):Boolean{
        if(old==null)return true
        if(old.symbol!=next.symbol||old.orderId!=next.orderId||old.clientId!=next.clientId||old.side!=next.side||
            old.positionSide!=next.positionSide||old.type!=next.type||old.reduceOnly!=next.reduceOnly)return false
        if(next.updated<old.updated||next.executed<old.executed)return false
        if(old.terminal)return next.status==old.status&&next.executed.compareTo(old.executed)==0&&next.quantity.compareTo(old.quantity)==0
        if(next.updated==old.updated&&next.executed.compareTo(old.executed)==0&&next.status==old.status)
            return next.quantity.compareTo(old.quantity)==0
        if(old.status=="PARTIALLY_FILLED"&&next.status=="NEW")return false
        return true
    }
    fun lookup(symbol:String,id:String,time:Long,secret:ByteArray,signer:(ByteArray,String)->String=DemoProtocol::hmac):String{
        require(symbol.matches(Regex("[A-Z0-9]{1,20}USDT"))&&id.matches(Regex("[1-9][0-9]*"))&&time>0)
        val q="symbol="+symbol+"&orderId="+id+"&timestamp="+time+"&recvWindow=5000"
        return AccountEnvironment.LIVE.host+"/fapi/v1/order?"+q+"&signature="+signer(secret,q)
    }
}

/** Conditional status and child execution are independent. */
data class LiveAlgoObservation(val symbol:String,val algoId:String,val clientId:String,val side:String,val positionSide:String,
    val type:String,val closePosition:Boolean,val reduceOnly:Boolean,val triggerPrice:BigDecimal,val status:String,val actualId:String?,val updated:Long){
    init{
        require(symbol.matches(Regex("[A-Z0-9]{1,20}USDT"))&&algoId.matches(Regex("[1-9][0-9]*"))&&clientId.isNotBlank()&&clientId.length<=128)
        require(side in setOf("BUY","SELL")&&positionSide in setOf("BOTH","LONG","SHORT")&&type in setOf("STOP","STOP_MARKET","TAKE_PROFIT","TAKE_PROFIT_MARKET","TRAILING_STOP_MARKET"))
        require(triggerPrice.signum()>=0&&updated>0&&status in setOf("NEW","TRIGGERING","TRIGGERED","FINISHED","CANCELED","EXPIRED","REJECTED"))
        require(actualId==null||actualId.matches(Regex("[1-9][0-9]*")))
    }
    val terminal get()=status in setOf("FINISHED","CANCELED","EXPIRED","REJECTED")
}
object LiveAlgoReconcile{
    fun accept(old:LiveAlgoObservation?,next:LiveAlgoObservation):Boolean{
        if(old==null)return true
        if(old.symbol!=next.symbol||old.algoId!=next.algoId||old.clientId!=next.clientId||old.side!=next.side||
            old.positionSide!=next.positionSide||old.type!=next.type||old.closePosition!=next.closePosition||old.reduceOnly!=next.reduceOnly||
            old.triggerPrice.compareTo(next.triggerPrice)!=0||next.updated<old.updated)return false
        if(old.actualId!=null&&old.actualId!=next.actualId)return false
        if(old.terminal&&old.status!=next.status)return false
        if(old.status in setOf("TRIGGERING","TRIGGERED")&&next.status=="NEW")return false
        if(old.status=="TRIGGERED"&&next.status=="TRIGGERING")return false
        return true
    }
    fun matchesChild(algo:LiveAlgoObservation,child:LiveOrderObservation)=algo.actualId==child.orderId&&algo.symbol==child.symbol&&algo.side==child.side&&algo.positionSide==child.positionSide
    fun lookup(client:String,time:Long,secret:ByteArray,signer:(ByteArray,String)->String=DemoProtocol::hmac):String{
        require(client.isNotBlank()&&client.length<=128&&client.none{it.isISOControl()}&&time>0)
        val encoded=java.net.URLEncoder.encode(client,"UTF-8")
        val q="clientAlgoId="+encoded+"&timestamp="+time+"&recvWindow=5000"
        return AccountEnvironment.LIVE.host+"/fapi/v1/algoOrder?"+q+"&signature="+signer(secret,q)
    }
}
