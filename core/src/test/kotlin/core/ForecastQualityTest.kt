package core

fun main(){
    val now=10_000_000L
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
    println("PASS: quality coverage, past-only experience, directional higher timeframe evidence")
}
