package core

import kotlin.math.abs
import kotlin.math.sqrt

enum class QualityComponent(val column:String,val label:String,val weight:Int){
    STRUCTURE("structure","Рыночная структура",20),HIGHER("higher","Старшие таймфреймы",15),
    LIQUIDITY("liquidity","Ликвидность",20),IMPULSE("impulse","Импульс цены",15),
    ENTRY("entry","Качество входа",15),EXPERIENCE("experience","Накопленный опыт",15)
}
/** Heuristic score only. Missing evidence is null, never a neutral or invented score. */
data class ForecastQuality(val measured:Long,val parts:List<Double?>,val sample:Int=0){
    init{require(measured>0&&parts.size==6&&parts.all{it==null||(it.isFinite()&&it in 0.0..100.0)}&&sample>=0)}
    val score:Double? get()=if(parts.any{it==null})null else parts.indices.sumOf{parts[it]!!*QualityComponent.entries[it].weight}/100
    val coverage get()=parts.count{it!=null}
    fun withExperience(outcomes:List<Outcome>):ForecastQuality{
        val rows=outcomes.filter{it.mode==OutcomeMode.WORKING&&it.time<measured}.takeLast(50)
        val v=if(rows.size<20)null else (50+50*rows.map{it.netR.coerceIn(-3.0,3.0)}.average()).coerceIn(0.0,100.0)
        return copy(parts=parts.take(5)+v,sample=rows.size)
    }
    companion object{
        const val MODEL=1
        private fun score(v:Double)=v.takeIf{it.isFinite()}?.coerceIn(0.0,100.0)
        fun higherScore(side:Side,setup:Setup,frames:Map<Long,List<Candle>>,now:Long):Double?{
            val sign=if(side==Side.LONG)1 else -1
            val values=listOf(300_000L,900_000L,3_600_000L).map{tf->
                val b=frames[tf].orEmpty().takeLast(30)
                if(b.size<30||now-b.last().closeTime !in 0 until tf||b.zipWithNext().any{(a,z)->z.closeTime-a.closeTime!=tf})return null
                val travel=b.zipWithNext().sumOf{(a,z)->abs(z.close-a.close)}
                val efficiency=if(travel>0)sign*(b.last().close-b.first().close)/travel else 0.0
                score(50+50*efficiency)?:return null
            }
            // Reversals/bounces require local support; longer trend is context, not a hard veto.
            return if(setup==Setup.REVERSAL||setup==Setup.RANGE_BOUNCE)values[0]*.6+values[1]*.3+values[2]*.1 else values.average()
        }
        fun measure(c:Candidate,state:MarketState,bars:List<Candle>,flow:Flow?,history:List<Flow>,frames:Map<Long,List<Candle>>,book:BookSnapshot?,now:Long):ForecastQuality{
            val sign=if(c.key.side==Side.LONG)1 else -1
            val b=bars.filter{it.closeTime<=c.time}.takeLast(60)
            val valid=b.size==60&&b.last().closeTime==c.time&&b.zipWithNext().all{(a,z)->z.closeTime-a.closeTime==c.key.timeframeMs}
            val range=if(valid)b.dropLast(1).takeLast(20).map{(it.high-it.low)/it.close}.average() else 0.0
            val x=b.lastOrNull()
            val structure=if(valid&&x!=null&&range>0){
                val body=sign*(x.close-x.open)/(x.high-x.low).coerceAtLeast(x.close*1e-12)
                val closePosition=if(sign>0)(x.close-x.low) else (x.high-x.close)
                score(50*body.coerceIn(0.0,1.0)+50*closePosition/(x.high-x.low).coerceAtLeast(x.close*1e-12))
            }else null
            val impulse=if(valid&&range>0)score(50+30*sign*state.velocity/range+20*sign*state.acceleration/range)else null
            val recent=history.filter{now-it.time in 0..60_000}.distinctBy{it.time}.sortedBy{it.time}
            val liquidity=if(flow!=null&&now-flow.time in 0..2000&&recent.size>=10&&recent.last().time-recent.first().time>=45_000&&recent.zipWithNext().all{(a,z)->z.time-a.time<=5000}){
                val strength=(sign*flow.imbalance+sign*flow.tradeDelta)/2
                val persistence=recent.count{it.confirms(c.key.side)}.toDouble()/recent.size
                score(50*strength.coerceIn(0.0,1.0)+50*persistence)
            }else null
            val entry=book?.takeIf{BookExecution.fresh(it,now)}?.let{bk->
                val bid=bk.bids.firstOrNull()?.price;val ask=bk.asks.firstOrNull()?.price
                val risk=abs(c.referencePrice-c.invalidation)
                if(bid==null||ask==null||ask<bid||risk<=0)null else{
                    val quote=if(sign>0)ask else bid
                    val drag=(ask-bid)+abs(quote-c.referencePrice)+.0005*(c.referencePrice+c.targets.first())
                    score(100*(1-drag/risk))
                }
            }
            return ForecastQuality(now,listOf(structure,higherScore(c.key.side,c.key.setup,frames,now),liquidity,impulse,entry,null))
        }
    }
}
