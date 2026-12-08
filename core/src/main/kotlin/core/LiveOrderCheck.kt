package core

import java.math.BigDecimal
import java.math.RoundingMode

/** A checked proposal, not an execution. Prices and quantities are production exchange units. */
data class LiveOrderPlan(val signal:String,val symbol:String,val side:String,val entry:BigDecimal,val stop:BigDecimal,
    val quantities:List<BigDecimal>,val targets:List<BigDecimal>,val leverage:Int,val fee:BigDecimal,val priorityTargets:Boolean=false,val minNetRR:Double=0.0,val coverInitialRisk:Boolean=false){
    val quantity get()=quantities.fold(BigDecimal.ZERO){a,b->a+b}
    val notional get()=entry*quantity
    val margin get()=notional.divide(BigDecimal(leverage),12,RoundingMode.CEILING)
    val risk get()=DemoAutoMath.reservedRisk(entry,stop,quantity,fee)
    fun numericEquals(other:LiveOrderPlan)=signal==other.signal&&symbol==other.symbol&&side==other.side&&leverage==other.leverage&&priorityTargets==other.priorityTargets&&minNetRR==other.minNetRR&&coverInitialRisk==other.coverInitialRisk&&entry.compareTo(other.entry)==0&&stop.compareTo(other.stop)==0&&fee.compareTo(other.fee)==0&&quantities.size==other.quantities.size&&targets.size==other.targets.size&&quantities.zip(other.quantities).all{(a,b)->a.compareTo(b)==0}&&targets.zip(other.targets).all{(a,b)->a.compareTo(b)==0}
}
object LiveOrderCheck{
    // Explicitly only a validation endpoint, not an order placement route.
    const val TEST_PATH="/fapi/v1/order/test"
    const val HOST="https://fapi.binance.com"
    fun plan(c:Candidate,policy:RiskPolicy,rules:VirtualSymbolRules,book:ExchangeTopQuote,last:BigDecimal,
        balance:BigDecimal,available:BigDecimal,fee:BigDecimal,dailyNet:BigDecimal,exchangeCap:BigDecimal,actualLeverage:Int):LiveOrderPlan{
        require(AccountEnvironment.forForecast(c.id)==AccountEnvironment.LIVE&&BookExecution.usesBook(c.id))
        require(policy.leverage==actualLeverage){"Плечо на Binance отличается от настроек LIVE"}
        require(balance.signum()>0&&available.signum()>0){"Недостаточно средств LIVE для проверки готовности реальной сделки. Для проверки API без средств используйте тест API."}
        require(exchangeCap.signum()>0&&fee.signum()>=0&&fee<BigDecimal("0.01")){"Недопустимый лимит контракта или комиссия Binance"}
        val normalized=checkNotNull(rules.normalize(c)){"Уровни не соответствуют фильтрам Binance"}
        val long=c.key.side==Side.LONG
        val entry=BigDecimal.valueOf(normalized.referencePrice)
        val stop=BigDecimal.valueOf(normalized.invalidation)
        val targets=normalized.targets.map{BigDecimal.valueOf(it)}
        val quote=if(long)book.ask else book.bid
        val depth=if(long)book.askQty else book.bidQty
        require(if(long)quote<=entry&&quote>stop else quote>=entry&&quote<stop){"Цена IOC вне допустимого диапазона"}
        require(if(long)last>stop&&last<targets.first() else last<stop&&last>targets.first()){"Рынок уже за SL или TP1"}
        val daily=DemoAutoMath.remainingDailyRisk(BigDecimal.valueOf(policy.dailyLoss),dailyNet)
        require(daily.signum()>0){"Дневной лимит исчерпан"}
        val budget=if(policy.sizing==PositionSizing.AMOUNT)daily else minOf(daily,balance*BigDecimal.valueOf(policy.riskPercent).movePointLeft(2))
        val lev=BigDecimal(actualLeverage)
        val cap=minOf(BigDecimal("1000"),BigDecimal.valueOf(policy.maxNotional)*lev,exchangeCap)
        val unitRisk=(entry-stop).abs()+(entry+stop)*fee
        val availableQty=available.multiply(BigDecimal("0.95")).divide(entry*(BigDecimal.ONE.divide(lev,24,RoundingMode.CEILING)+fee),18,RoundingMode.DOWN)
        val wanted=if(policy.sizing.exact){
            val nominal=BigDecimal.valueOf(policy.maxNotional)*lev
            val requested=nominal.divide(entry,18,RoundingMode.DOWN)
            require(nominal<=cap){"Фиксированная маржа: превышен лимит номинала (до 1000 USDT)"}
            require(requested*unitRisk<=budget){"Фиксированная маржа: превышен риск на вход или дневной лимит"}
            require(requested<=availableQty){"Фиксированная маржа: недостаточно свободной маржи с комиссиями"}
            require(requested<=depth){"Фиксированная маржа: недостаточно видимой ликвидности"}
            require(requested<=minOf(rules.maxQty,rules.marketMax)){"Фиксированная маржа: превышен лимит объёма"}
            requested
        }else minOf(cap.divide(entry,18,RoundingMode.DOWN),budget.divide(unitRisk,18,RoundingMode.DOWN),availableQty,depth)
        val q=checkNotNull(rules.allocation(wanted.toDouble(),entry.toDouble(),normalized.targets,policy.targetCount,if(policy.sizing==PositionSizing.AMOUNT)fee else null,stop,policy.minNetRR,policy.maxTradeLoss>0)){"Недостаточный объём для "+(if(policy.targetCount==0)"допустимого TP" else policy.targetCount.toString()+" выбранных TP")+" · фильтры Binance или лимит риска"}
            .map{BigDecimal.valueOf(it).stripTrailingZeros()}
        val result=LiveOrderPlan(c.id,c.key.asset,if(long)"BUY" else "SELL",entry,stop,q,targets.take(q.size),actualLeverage,fee,policy.sizing==PositionSizing.AMOUNT,policy.minNetRR,policy.maxTradeLoss>0)
        require(result.quantity<=wanted&&result.notional<=cap&&result.risk<=budget){"Округление превысило лимит"}
        require(NetRewardRisk.passes(long,entry,stop,result.quantities,result.targets,fee,policy.minNetRR)){"Чистое R:R ниже "+policy.minNetRR+" после комиссий и распределения TP"}
        val refusal=TradeBudget.refusal(long,entry,stop,result.quantities,result.targets,fee,policy)
        require(refusal==null){refusal?:"План не прошёл проверку"}
        return result
    }
    fun testQuery(p:LiveOrderPlan,time:Long,secret:ByteArray,clientId:String?=null,signer:(ByteArray,String)->String=DemoProtocol::hmac):String{
        require(p.symbol.matches(Regex("[A-Z0-9]{1,20}USDT"))&&p.side in setOf("BUY","SELL")&&p.quantity.signum()>0&&p.entry.signum()>0&&time>0)
        require(clientId==null||LiveIntentIdentity.valid(clientId))
        val q="symbol="+p.symbol+"&side="+p.side+"&positionSide=BOTH&type=LIMIT&timeInForce=IOC&quantity="+p.quantity.toPlainString()+"&price="+p.entry.toPlainString()+(clientId?.let{"&newClientOrderId="+it}?:"")+"&timestamp="+time+"&recvWindow=5000"
        return q+"&signature="+signer(secret,q)
    }
}

/** Stable identity of one entry intention. Validation never implies submission. */
object LiveIntentIdentity{
    fun valid(id:String)=id.matches(Regex("lv-[a-f0-9]{32}"))
    fun forSignal(account:String,signal:String):String{
        require(account.matches(Regex("[a-f0-9]{64}"))&&BookExecution.usesBook(signal)&&signal.length<=512)
        val bytes=java.security.MessageDigest.getInstance("SHA-256").digest(("LIVE:"+account+":"+signal).toByteArray(Charsets.UTF_8))
        return "lv-"+bytes.take(16).joinToString(""){"%02x".format(it.toInt() and 255)}
    }
}
enum class LiveValidationStatus { TEST_PENDING, TEST_ACCEPTED, TEST_UNCONFIRMED }
object LiveValidationLifecycle{
    fun transition(old:LiveValidationStatus,next:LiveValidationStatus)=old==LiveValidationStatus.TEST_PENDING&&next in setOf(LiveValidationStatus.TEST_ACCEPTED,LiveValidationStatus.TEST_UNCONFIRMED)
}
