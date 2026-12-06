package core

fun main(){
    val now=200_000_000L
    val q=ForecastQuality(now,List(5){80.0}+null)
    check(q.score==null&&q.coverage==5)
    val rows=(1..20).map{Outcome("q"+it,now-it,0.4,OutcomeMode.WORKING)}
    check(q.withExperience(rows.take(19)).score==null)
    val full=q.withExperience(rows)
    check(full.sample==20&&kotlin.math.abs(full.score!!-78.5)<1e-8)
    check(q.withExperience(rows.map{it.copy(mode=OutcomeMode.SHADOW)}).score==null)
    check(q.withExperience(rows.map{it.copy(time=now+1)}).sample==0)
    val frames=listOf(300_000L,900_000L,3_600_000L).associateWith{tf->(1..30).map{i->val p=100.0+i;Candle(now-(30-i)*tf,p,p,p,p)}}
    check(ForecastQuality.higherScore(Side.LONG,Setup.CONTINUATION,frames,now)==100.0)
    check(ForecastQuality.higherScore(Side.SHORT,Setup.CONTINUATION,frames,now)==0.0)
    check(ForecastQuality.higherScore(Side.LONG,Setup.CONTINUATION,frames-300_000L,now)==null)
    check(ForecastQuality.higherScore(Side.LONG,Setup.CONTINUATION,frames,now+300_000L)==null)
    val base=Candidate("book:struct",SignalKey("BTCUSDT",60_000,Setup.BREAKOUT,Phase.RANGE,Side.LONG),now,100.0,90.0,listOf(110.0,120.0,130.0))
    val candles=(0..59).map{i->
        val high=when(i){10->108.0;20->116.0;30->124.0;else->100.0}
        Candle(now-(59-i)*60_000L,99.0,high,98.0,99.0)
    }
    val alt=checkNotNull(StructuralTargets.propose(base,candles,emptyMap(),now))
    check(alt.targets==listOf(107.5,115.5,123.5)&&alt.invalidation==base.invalidation)
    val future=candles+listOf(Candle(now+60_000,100.0,105.0,99.0,100.0))
    check(StructuralTargets.propose(base,future,emptyMap(),now)==alt)
    val blocked=candles.mapIndexed{i,c->if(i==40)c.copy(high=103.0)else c}
    check(StructuralTargets.propose(base,blocked,emptyMap(),now)==null)
    check(StructuralTargets.propose(base,candles.filterIndexed{i,_->i!=50},emptyMap(),now)==null)
    val stopBars=candles.mapIndexed{i,c->c.copy(low=if(i==40)92.0 else 98.0)}
    val sl=checkNotNull(StructuralStop.propose(base,stopBars,emptyMap()))
    check(sl.invalidation in 90.0..92.0&&sl.targets==base.targets&&StructuralStop.valid(base,sl))
    check(!StructuralStop.valid(base,base.copy(invalidation=89.0)))
    check(!StructuralStop.valid(base,base.copy(invalidation=99.0)))
    check(StructuralStop.propose(base,stopBars.filterIndexed{i,_->i!=50},emptyMap())==null)
    val e=ExperienceEstimate.of(listOf(1.5,-1.0,0.0,0.5))
    check(e.n==4&&e.mean==.25&&e.avgWin==1.0&&e.avgLoss== -1.0&&!e.ready)
    check(ExperienceEstimate.of(List(30){.2}).ready)
    check(ExperienceEstimate.of(emptyList()).mean==null)
    println("PASS: quality, structural targets, non-widening structural stop and expectation")
}
