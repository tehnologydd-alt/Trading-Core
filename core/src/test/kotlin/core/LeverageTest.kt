package core
import kotlin.math.abs

private class LeverageMemory:RiskTransaction {
    val positions=linkedMapOf<String,PaperPosition>()
    var cfg=RiskPolicy(maxNotional=100.0,riskPercent=10.0,leverage=20)
    var capital=100.0
    override fun paperPosition(id:String)=positions[id]
    override fun savePaperPosition(p:PaperPosition){positions[p.id]=p}
    override fun paperAccount()=PaperAccount(capital+positions.values.sumOf{it.realized},positions.values.sumOf{it.margin},positions.values.count{it.status==PaperStatus.OPEN},positions.values.count{it.status==PaperStatus.UNVERIFIED},positions.values.count{it.status==PaperStatus.CLOSED},positions.values.sumOf{it.fees})
    override fun paperAssetBusy(asset:String)=positions.values.any{it.asset==asset&&it.status!=PaperStatus.CLOSED}
    override fun paperPositions(limit:Int)=positions.values.take(limit)
    override fun paperEnabled()=true
    override fun setPaperEnabled(enabled:Boolean){}
    override fun riskPolicy()=cfg
    override fun saveRiskPolicy(value:RiskPolicy){cfg=value}
    override fun closedNetSince(time:Long)=0.0
    override fun uncertainPositions(asset:String)=positions.values.filter{it.asset==asset&&it.status==PaperStatus.UNVERIFIED}
}
fun main(){
    val db=LeverageMemory();val eng=PaperEngine();val life=ForecastLifecycle()
    val c=Candidate("leveraged",SignalKey("BTCUSDT",60000,Setup.BREAKOUT,Phase.RANGE,Side.LONG),100,100.0,99.8,listOf(100.2,100.4,100.6))
    val f=life.tick(life.start(StoredForecast(c,OutcomeMode.WORKING),200),MarketTrade(1,201,100.0,1.0,false))
    eng.transition(db,f,true);val p=db.positions.getValue(c.id)
    check(p.leverage==20 && p.quantity>1.0 && abs(p.margin-p.quantity*100/20)<1e-9 && db.paperAccount().available>=-1e-8)
    db.cfg=db.cfg.copy(leverage=1);check(db.positions.getValue(c.id).leverage==20)
    println("PASS: leveraged margin, risk and available cash cap, frozen leverage")
    check(runCatching{RiskPolicy(leverage=21)}.isFailure && runCatching{RiskPolicy(leverage=0)}.isFailure)
    check(validVirtualAmount(100.0)&&!validVirtualAmount(0.0)&&!validVirtualAmount(Double.NaN))
    println("PASS: input bounds")
    val threshold=modelLiquidationPrice(100.0,20,Side.LONG,0.0005)
    check(threshold in 95.0..96.0 && modelLiquidationPrice(100.0,20,Side.SHORT,0.0005) in 104.0..105.0)
    eng.onPrice(db,f,MarketTrade(2,202,94.0,1.0,false));check(db.positions.getValue(c.id).closeReason=="MODEL_LIQUIDATION"&&db.positions.getValue(c.id).remaining==0.0)
    println("PASS: simulated liquidation on observed price")
}
