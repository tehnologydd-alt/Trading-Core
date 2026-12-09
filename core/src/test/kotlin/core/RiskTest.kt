package core
import kotlin.math.abs
private class RiskMemory: RiskTransaction {
    val pos=linkedMapOf<String,PaperPosition>(); var cfg=RiskPolicy(); var net=0.0; var reserve=0.0
    override fun riskPolicy()=cfg
    override fun saveRiskPolicy(value:RiskPolicy){cfg=value}
    override fun closedNetSince(time:Long)=net
    override fun reservedOpenRisk()=reserve
    override fun uncertainPositions(asset:String)=pos.values.filter{it.asset==asset&&it.status==PaperStatus.UNVERIFIED}
    override fun paperPosition(id:String)=pos[id]
    override fun savePaperPosition(p:PaperPosition){pos[p.id]=p}
    override fun paperAccount()=PaperAccount(1000.0,0.0,pos.values.count{it.status==PaperStatus.OPEN},pos.values.count{it.status==PaperStatus.UNVERIFIED},pos.values.count{it.status==PaperStatus.CLOSED},0.0)
    override fun paperAssetBusy(asset:String)=pos.values.any{it.asset==asset&&it.status!=PaperStatus.CLOSED}
    override fun paperPositions(limit:Int)=pos.values.take(limit)
    override fun paperEnabled()=true
    override fun setPaperEnabled(enabled:Boolean){}
}
fun main(){
    val db=RiskMemory(); val e=PaperEngine(); val l=ForecastLifecycle()
    fun start(id:String, side:Side=Side.LONG,asset:String="BTCUSDT"):TrackedForecast {
        val c=Candidate(id,SignalKey(asset,60000,Setup.BREAKOUT,Phase.RANGE,side),100,100.0,if(side==Side.LONG)90.0 else 110.0,if(side==Side.LONG)listOf(110.0,120.0,130.0) else listOf(90.0,80.0,70.0))
        return l.tick(l.start(StoredForecast(c,OutcomeMode.WORKING),200),MarketTrade(1,201,100.0,1.0,false))
    }
    fun tick(f:TrackedForecast,t:Long,p:Double)=l.tick(f,MarketTrade(t,t,p,1.0,false))
    val f=start("a");e.transition(db,f,true);check(db.pos.getValue("a").quantity<1.0)
    db.cfg=db.cfg.copy(maxPositions=1);e.transition(db,start("busy",asset="ETHUSDT"),true);check("busy" !in db.pos)
    println("PASS: risk sized notional and position cap")
    val hit=tick(f,202,110.0);e.transition(db,hit);val stop=feeAdjustedEntry(100.0,0.0005,Side.LONG);e.onPrice(db,hit,MarketTrade(203,203,stop,1.0,false));check(db.pos.getValue("a").status==PaperStatus.CLOSED&&db.pos.getValue("a").closeReason=="BREAK_EVEN")
    val prior=db.pos.getValue("a");e.transition(db,tick(hit,204,130.0));check(prior==db.pos.getValue("a"))
    println("PASS: independent fee-adjusted long stop and no duplicate close")
    val s=start("s",Side.SHORT);e.transition(db,s,true);val sh=tick(s,202,90.0);e.transition(db,sh);e.onPrice(db,sh,MarketTrade(203,203,feeAdjustedEntry(100.0,0.0005,Side.SHORT),1.0,false));check(db.pos.getValue("s").closeReason=="BREAK_EVEN")
    db.net=-30.0;e.transition(db,start("daily"),true);check("daily" !in db.pos);db.net=0.0
    println("PASS: short stop and UTC daily closed loss gate")
    val long2=start("long2")
    e.transition(db,long2,true)
    val l2=tick(long2,202,120.0);e.transition(db,l2)
    check(virtualProtectiveStop(db.pos.getValue("long2"),l2.candidate)==110.0)
    e.onPrice(db,l2,MarketTrade(203,203,115.0,1.0,false))
    check(db.pos.getValue("long2").status==PaperStatus.OPEN)
    e.onPrice(db,l2,MarketTrade(204,204,109.5,1.0,false))
    val lp=db.pos.getValue("long2");check(lp.closeReason=="TRAIL_TP1"&&lp.exit==109.5&&lp.remaining==0.0)
    e.onPrice(db,l2,MarketTrade(205,205,108.0,1.0,false));check(db.pos.getValue("long2")==lp)
    val short2=start("short2",Side.SHORT)
    e.transition(db,short2,true)
    val s2=tick(short2,202,80.0);e.transition(db,s2)
    // Old saved positions may have breakEven=false. New mandatory protection applies to them too.
    db.pos["short2"]=db.pos.getValue("short2").copy(breakEven=false)
    check(virtualProtectiveStop(db.pos.getValue("short2"),s2.candidate)==90.0)
    e.onPrice(db,s2,MarketTrade(203,203,91.0,1.0,false))
    check(db.pos.getValue("short2").closeReason=="TRAIL_TP1"&&db.pos.getValue("short2").exit==91.0)
    println("PASS: mandatory step protection LONG/SHORT, observed exit, no duplicate settlement")
    val g=start("gap");e.transition(db,g,true);e.transition(db,l.gap(g,202));e.recover(db,"BTCUSDT",MarketTrade(1,201,99.0,1.0,false));check(db.pos.getValue("gap").status==PaperStatus.UNVERIFIED);e.recover(db,"BTCUSDT",MarketTrade(2,203,97.0,1.0,false));val recovered=db.pos.getValue("gap");check(recovered.closeReason=="GAP_RECOVERY"&&recovered.exit==97.0&&recovered.remaining==0.0);e.recover(db,"BTCUSDT",MarketTrade(3,204,98.0,1.0,false));check(recovered==db.pos.getValue("gap"))
    println("PASS: gap recovery only at subsequent observed trade, idempotent")
    val fixed=RiskMemory();fixed.cfg=RiskPolicy(maxNotional=50.0,leverage=2,riskPercent=2.0,sizing=PositionSizing.FIXED_MARGIN)
    val b=start("book:fixed")
    val rules=VirtualSymbolRules("0.1".toBigDecimal(),"0.1".toBigDecimal(),"10000".toBigDecimal(),"0.001".toBigDecimal(),"0.001".toBigDecimal(),"100".toBigDecimal(),"0.001".toBigDecimal(),"0.001".toBigDecimal(),"100".toBigDecimal(),"5".toBigDecimal())
    fun snapshot(q:Double)=BookSnapshot(201,201,listOf(Level(99.9,q)),listOf(Level(100.0,q)))
    check(e.openFromBook(fixed,b,snapshot(0.5),201,rules)==VirtualEntryResult.FIXED_LIQUIDITY)
    fixed.cfg=fixed.cfg.copy(riskPercent=0.1)
    check(e.openFromBook(fixed,b,snapshot(5.0),201,rules)==VirtualEntryResult.FIXED_RISK_LIMIT)
    fixed.cfg=fixed.cfg.copy(riskPercent=2.0);fixed.net=-25.0
    check(e.openFromBook(fixed,b,snapshot(5.0),201,rules)==VirtualEntryResult.FIXED_DAILY_LIMIT)
    fixed.net=0.0
    check(e.openFromBook(fixed,b,snapshot(5.0),201,rules)==VirtualEntryResult.OPENED)
    check(abs(fixed.pos.getValue(b.candidate.id).margin-50.0)<1e-8)
    val amount=RiskMemory()
    amount.cfg=RiskPolicy(maxNotional=20.0,leverage=2,riskPercent=0.1,dailyLoss=30.0,sizing=PositionSizing.AMOUNT)
    val amountSignal=start("book:amount")
    check(e.openFromBook(amount,amountSignal,snapshot(5.0),201,rules)==VirtualEntryResult.OPENED)
    check(abs(amount.pos.getValue(amountSignal.candidate.id).margin-20.0)<1e-8)
    val blocked=RiskMemory();blocked.cfg=amount.cfg.copy(dailyLoss=1.0)
    check(e.openFromBook(blocked,amountSignal,snapshot(5.0),201,rules)==VirtualEntryResult.FIXED_DAILY_LIMIT)
    val low=RiskMemory()
    low.cfg=amount.cfg.copy(targetCount=1,minNetRR=1.5)
    check(e.openFromBook(low,amountSignal,snapshot(5.0),201,rules)==VirtualEntryResult.OPENED)
    check(low.pos.getValue(amountSignal.candidate.id).targetCount==1)
    check(abs(low.pos.getValue(amountSignal.candidate.id).margin-20.0)<1e-8)
    low.pos.clear()
    val good=amountSignal.copy(stored=amountSignal.stored.copy(candidate=amountSignal.candidate.copy(targets=listOf(130.0,140.0,150.0))))
    check(e.openFromBook(low,good,snapshot(5.0),201,rules)==VirtualEntryResult.OPENED)
    check(abs(low.pos.getValue(good.candidate.id).margin-20.0)<1e-8)
    // Coverage is informational, while a real monetary loss limit remains binding.
    val uncovered=RiskMemory();uncovered.cfg=amount.cfg.copy(targetCount=1,maxTradeLoss=5.0)
    check(e.openFromBook(uncovered,amountSignal,snapshot(5.0),201,rules)==VirtualEntryResult.OPENED)
    val actual=uncovered.pos.getValue(amountSignal.candidate.id)
    check(actual.targetCount==1)
    val limit=RiskMemory();limit.cfg=uncovered.cfg.copy(maxTradeLoss=3.0)
    check(e.openFromBook(limit,amountSignal,snapshot(5.0),201,rules)==VirtualEntryResult.TRADE_LOSS_LIMIT)
    check(limit.pos.isEmpty())
    val portfolio=RiskMemory();portfolio.cfg=amount.cfg.copy(dailyLoss=6.0)
    check(e.openFromBook(portfolio,amountSignal,snapshot(5.0),201,rules)==VirtualEntryResult.OPENED)
    val first=portfolio.pos.getValue(amountSignal.candidate.id)
    portfolio.reserve=VirtualRiskBudget.initialLoss(first,amountSignal.candidate)
    val other=start("book:other",asset="ETHUSDT")
    check(e.openFromBook(portfolio,other,snapshot(5.0),201,rules)==VirtualEntryResult.PORTFOLIO_RISK)
    portfolio.reserve=0.0
    portfolio.pos[first.id]=first.copy(status=PaperStatus.CLOSED,remaining=0.0)
    check(e.openFromBook(portfolio,other,snapshot(5.0),201,rules)==VirtualEntryResult.OPENED)
    val liquid=RiskMemory();liquid.cfg=amount.cfg.copy(maxNotional=2.0,leverage=20)
    check(e.openFromBook(liquid,amountSignal,snapshot(5.0),201,rules)==VirtualEntryResult.LIQUIDATION_BEFORE_STOP)
    check(liquid.pos.isEmpty())
    check(VirtualRiskBudget.remaining(10.0,3.0,4.0)==6.0)
    check(VirtualRiskBudget.remaining(10.0,-3.0,4.0)==3.0)
    check(VirtualRiskBudget.remaining(10.0,0.0,Double.POSITIVE_INFINITY)==0.0)
    println("PASS: fixed margin, daily/depth/risk checks, portfolio reserve and liquidation rejection")
}
