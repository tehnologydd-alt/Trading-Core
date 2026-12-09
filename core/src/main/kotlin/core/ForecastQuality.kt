package core

import kotlin.math.abs

enum class QualityComponent(val column:String,val label:String,val weight:Int){
    STRUCTURE("structure","Рыночная структура",20),HIGHER("higher","Старшие таймфреймы",15),
    LIQUIDITY("liquidity","Ликвидность",20),IMPULSE("impulse","Импульс цены",15),
    ENTRY("entry","Качество входа",15),EXPERIENCE("experience","Накопленный опыт",15)
}
/** Heuristic score only. Missing evidence is null, never a neutral or invented score. */
data class WeightedExperience(val outcome:Outcome,val weight:Double)
data class LiquidityReading(val score:Double?,val detail:String)
data class ForecastQuality(val measured:Long,val parts:List<Double?>,val sample:Int=0,val liquidityDetail:String?=null,val experienceDetail:String?=null){
    init{require(measured>0&&parts.size==6&&parts.all{it==null||(it.isFinite()&&it in 0.0..100.0)}&&sample>=0)}
    val score:Double? get()=if(parts.any{it==null})null else parts.indices.sumOf{parts[it]!!*QualityComponent.entries[it].weight}/100
    val coverage get()=parts.count{it!=null}
    val weightCoverage get()=parts.indices.filter{parts[it]!=null}.sumOf{QualityComponent.entries[it].weight}
    // Display only: never substitute this for a full training or trading score.
    val preliminaryScore:Double? get()=if(coverage<3||weightCoverage<50)null else parts.indices.sumOf{(parts[it]?:0.0)*QualityComponent.entries[it].weight}/weightCoverage
    fun withWeightedExperience(outcomes:List<WeightedExperience>):ForecastQuality{
        val rows=outcomes.filter{it.outcome.mode==OutcomeMode.WORKING&&it.outcome.time<measured&&it.outcome.netR.isFinite()&&it.weight.isFinite()&&it.weight>0&&it.weight<=1}
            .sortedWith(compareByDescending<WeightedExperience>{it.weight}.thenByDescending{it.outcome.time}).distinctBy{it.outcome.id}.take(100)
        val weight=rows.sumOf{it.weight}
        val value=if(weight<20.0-1e-9)null else (50+50*rows.sumOf{it.weight*it.outcome.netR.coerceIn(-3.0,3.0)}/weight).coerceIn(0.0,100.0)
        val counts=listOf(1.0,.8,.6,.3).joinToString("/") { w->rows.count{it.weight==w}.toString() }
        return copy(parts=parts.take(5)+value,sample=rows.size,experienceDetail="Точный / актив+стратегия / стратегия / общий: "+counts+" · взвешенная выборка "+kotlin.math.round(weight*10)/10+" / 20")
    }
    fun withExperience(outcomes:List<Outcome>):ForecastQuality{
        val rows=outcomes.filter{it.mode==OutcomeMode.WORKING&&it.time<measured}.takeLast(50)
        val v=if(rows.size<20)null else (50+50*rows.map{it.netR.coerceIn(-3.0,3.0)}.average()).coerceIn(0.0,100.0)
        return copy(parts=parts.take(5)+v,sample=rows.size)
    }
    companion object{
        const val MODEL=2
        fun liquidity(side:Side,flow:Flow?,history:List<Flow>,now:Long):LiquidityReading{
            val valid=history.filter{now-it.time in 0..300_000L}.distinctBy{it.time}.sortedBy{it.time}
            // Bucket samples to avoid overrepresenting bursts. Missing buckets stay missing.
            val buckets=valid.groupBy{it.time/2000L}.values.map{it.last()}.sortedBy{it.time}
            val counts=listOf(30_000L,60_000L,300_000L).map{window->buckets.count{now-it.time in 0..window}}
            val info="30с / 1м / 5м: "+counts.joinToString("/")+" измерений"
            if(flow==null||now-flow.time !in 0..2000L)return LiquidityReading(null,"Нет свежего согласованного потока · "+info)
            val age=now-flow.time
            fun covered(window:Long,min:Int,span:Long):List<Flow>?{
                val rows=buckets.filter{now-it.time in 0..window}
                if(rows.size<min||rows.last().time-rows.first().time<span||now-rows.last().time>5000L||rows.zipWithNext().any{(a,b)->b.time-a.time>10_000L})return null
                return rows
            }
            val short=covered(30_000,8,18_000)
            val minute=covered(60_000,18,40_000)
            val long=covered(300_000,90,210_000)
            val usable=listOfNotNull(short?.let{it to .5},minute?.let{it to .35},long?.let{it to .15})
            if(usable.isEmpty())return LiquidityReading(null,"Прогрев или разрыв окна · "+info+" · возраст "+age+" мс")
            val persistence=usable.sumOf{(rows,w)->w*rows.count{it.confirms(side)}.toDouble()/rows.size}/usable.sumOf{it.second}
            val sign=if(side==Side.LONG)1 else -1
            val strength=(sign*flow.imbalance+sign*flow.tradeDelta)/2
            return LiquidityReading(score(50*strength.coerceIn(0.0,1.0)+50*persistence),"Согласовано · "+info+" · возраст "+age+" мс · окон "+usable.size+"/3")
        }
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
            val liquidity=liquidity(c.key.side,flow,history,now)
            val entry=book?.takeIf{BookExecution.fresh(it,now)}?.let{bk->
                val bid=bk.bids.firstOrNull()?.price;val ask=bk.asks.firstOrNull()?.price
                val risk=abs(c.referencePrice-c.invalidation)
                if(bid==null||ask==null||ask<bid||risk<=0)null else{
                    val quote=if(sign>0)ask else bid
                    val drag=(ask-bid)+abs(quote-c.referencePrice)+.0005*(c.referencePrice+c.targets.first())
                    score(100*(1-drag/risk))
                }
            }
            return ForecastQuality(now,listOf(structure,higherScore(c.key.side,c.key.setup,frames,now),liquidity.score,impulse,entry,null),liquidityDetail=liquidity.detail)
        }
    }
}


/** Frozen observation at the market entry, not a calibrated win probability. Zero means filter off. */
data class EntryQualityDecision(val score:Int?,val measured:Long?,val virtualMinimum:Int,val liveMinimum:Int){
    init{require(score==null||score in 0..100);require(virtualMinimum in 0..100&&liveMinimum in 0..100)}
    val virtualAllowed get()=QualityEntryFilter.allows(score,virtualMinimum)
    val liveAllowed get()=QualityEntryFilter.allows(score,liveMinimum)
}
object QualityEntryFilter{
    fun allows(score:Int?,minimum:Int):Boolean{
        require(minimum in 0..100)
        return minimum==0||(score!=null&&score>=minimum)
    }
    fun displayScore(full:Double?):Int?=full?.takeIf{it.isFinite()&&it in 0.0..100.0}?.let{kotlin.math.round(it+0.000000001).toInt()}
}
