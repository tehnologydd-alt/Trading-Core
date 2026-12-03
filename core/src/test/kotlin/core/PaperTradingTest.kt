package core
import kotlin.math.abs
private class PaperMemory: PaperTransaction {
    val positions=linkedMapOf<String,PaperPosition>(); var enabled=true
    override fun paperPosition(id:String)=positions[id]
    override fun savePaperPosition(p:PaperPosition){positions[p.id]=p}
    override fun paperAccount()=PaperAccount(1000+positions.values.sumOf{it.realized},positions.values.sumOf{it.entry*it.remaining},positions.values.count{it.status==PaperStatus.OPEN},positions.values.count{it.status==PaperStatus.UNVERIFIED},positions.values.count{it.status==PaperStatus.CLOSED},positions.values.sumOf{it.fees})
    override fun paperAssetBusy(asset:String)=positions.values.any{it.asset==asset&&it.status!=PaperStatus.CLOSED}
    override fun paperPositions(limit:Int)=positions.values.take(limit)
    override fun paperEnabled()=enabled
    override fun setPaperEnabled(enabled:Boolean){this.enabled=enabled}
}
fun main(){
    val db=PaperMemory();val e=PaperEngine();val life=ForecastLifecycle()
    fun start(id:String, side:Side=Side.LONG, route:OutcomeMode=OutcomeMode.WORKING):TrackedForecast {
        val c=Candidate(id,SignalKey("BTCUSDT",60000,Setup.BREAKOUT,Phase.RANGE,side),100,100.0,if(side==Side.LONG)90.0 else 110.0,if(side==Side.LONG)listOf(110.0,120.0,130.0) else listOf(90.0,80.0,70.0))
        return life.tick(life.start(StoredForecast(c,route),200),MarketTrade(1,201,100.0,1.0,false))
    }
    fun tick(f:TrackedForecast,t:Long,p:Double)=life.tick(f,MarketTrade(t,t,p,1.0,false))
    val a=start("a");e.transition(db,a,true);e.transition(db,a,true)
    check(db.positions.size==1 && abs(db.paperAccount().balance-999.95)<1e-9 && db.paperAccount().reserved==100.0)
    e.transition(db,start("shadow",route=OutcomeMode.SHADOW),true);e.transition(db,start("busy"),true);check(db.positions.size==1)
    println("PASS: virtual entry, fee, deduplication, shadow and overlap exclusion")
    val part=tick(a,202,120.0);e.transition(db,part);val before=db.paperPosition("a");e.transition(db,part);check(before==db.paperPosition("a") && abs(before!!.remaining-1.0/3)<1e-9)
    val done=tick(part,203,130.0);e.transition(db,done);e.transition(db,done);check(db.paperAccount().closed==1 && db.paperAccount().reserved==0.0 && abs(db.paperPosition("a")!!.realized-19.89)<1e-9)
    println("PASS: partial targets, exact remaining amount and duplicate settlement")
    val short=start("s",Side.SHORT);e.transition(db,short,true);val hit=tick(short,202,90.0);e.transition(db,hit);val stop=tick(hit,203,111.0);e.transition(db,stop);check(db.paperPosition("s")!!.realized<0 && db.paperAccount().closed==2)
    println("PASS: short partial exit and observed stop")
    db.enabled=false;val no=start("no");e.transition(db,no,true);db.enabled=true;e.transition(db,tick(no,202,110.0));check(db.paperPosition("no")==null)
    val gap=start("gap");e.transition(db,gap,true);e.transition(db,life.gap(gap,202));check(db.paperAccount().uncertain==1 && db.paperAccount().reserved==100.0);e.transition(db,start("blocked"),true);check(db.paperPosition("blocked")==null)
    println("PASS: disabled entries, no retroactive fill and gap locks account")
}
