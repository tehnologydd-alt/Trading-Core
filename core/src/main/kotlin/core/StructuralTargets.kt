package core

import kotlin.math.abs

/** A deterministic alternative for paired observation, not a trading recommendation or an execution plan. */
object StructuralTargets{
    private const val FEE=.0005
    fun valid(base:Candidate,alt:Candidate):Boolean{
        val sign=if(base.key.side==Side.LONG)1 else -1
        val risk=abs(base.referencePrice-base.invalidation)
        val p=base.referencePrice
        if(risk<=0||alt.referencePrice!=p||alt.invalidation!=base.invalidation||alt.targets.size!=3)return false
        val d=alt.targets.map{sign*(it-p)/risk}
        return alt.targets.all{it.isFinite()&&it>0}&&d[0]>=.5&&d.last()<=4.0&&d.zipWithNext().all{(a,b)->b-a>=.25-1e-9}&&
            sign*(alt.targets.first()-p)>FEE*(alt.targets.first()+p)
    }
    fun propose(base:Candidate,m1:List<Candle>,higher:Map<Long,List<Candle>>,now:Long):Candidate?{
        val p=base.referencePrice
        val risk=abs(p-base.invalidation)
        if(!risk.isFinite()||risk<=0||now<base.time)return null
        val sign=if(base.key.side==Side.LONG)1 else -1
        val frames=mapOf(base.key.timeframeMs to m1)+higher.filterKeys{it in setOf(300_000L,900_000L,3_600_000L)}
        val distances=mutableListOf<Double>()
        for((tf,all) in frames){
            val b=all.filter{it.closeTime<=base.time}.takeLast(120)
            if(b.size<30||base.time-b.last().closeTime !in 0 until tf||b.zipWithNext().any{(a,z)->z.closeTime-a.closeTime!=tf})continue
            for(i in 2 until b.size-2){
                val v=if(sign>0)b[i].high else b[i].low
                val n=listOf(b[i-2],b[i-1],b[i+1],b[i+2])
                val swing=if(sign>0)n.all{v>it.high}else n.all{v<it.low}
                if(swing){val d=sign*(v-p)/risk;if(d.isFinite()&&d>0&&d<=4.05)distances.add(d)}
            }
        }
        val sorted=distances.sorted()
        val nearest=sorted.firstOrNull()?:return null
        // Do not jump over a nearby resistance/support with insufficient room.
        if(nearest-.05<.5)return null
        val selected=mutableListOf<Double>()
        for(d in sorted){
            val adjusted=d-.05
            if(adjusted>4)continue
            if(selected.lastOrNull()?.let{adjusted-it<.35}==true)continue
            selected.add(adjusted)
            if(selected.size==3)break
        }
        if(selected.size!=3)return null
        val alt=base.copy(targets=selected.map{p+sign*it*risk})
        return alt.takeIf{valid(base,it)}
    }
}

/** SL-only model: nearest confirmed protective swing, padded by observed M1 range.
 * Keep entry and all original targets; do not widen the original planned price risk. */
object StructuralStop {
    fun valid(base:Candidate,alt:Candidate):Boolean{
        val sign=if(base.key.side==Side.LONG)1 else -1
        val risk=sign*(base.referencePrice-base.invalidation)
        val next=sign*(base.referencePrice-alt.invalidation)
        return risk.isFinite()&&risk>0&&alt.invalidation.isFinite()&&alt.invalidation>0&&
            alt.referencePrice==base.referencePrice&&alt.targets==base.targets&&next>=risk*.5&&next<risk-1e-9&&
            next>0.0005*(base.referencePrice+alt.invalidation)
    }
    fun propose(base:Candidate,m1:List<Candle>,higher:Map<Long,List<Candle>>):Candidate?{
        val sign=if(base.key.side==Side.LONG)1 else -1
        val risk=sign*(base.referencePrice-base.invalidation)
        if(!risk.isFinite()||risk<=0)return null
        fun closed(all:List<Candle>,tf:Long):List<Candle>{
            val b=all.filter{it.closeTime<=base.time}.takeLast(120)
            return if(b.size>=30&&base.time-b.last().closeTime in 0 until tf&&b.zipWithNext().all{(a,z)->z.closeTime-a.closeTime==tf})b else emptyList()
        }
        val minute=closed(m1,base.key.timeframeMs)
        if(minute.isEmpty())return null
        val pad=minute.takeLast(20).map{it.high-it.low}.average()*.15
        if(!pad.isFinite()||pad<=0)return null
        val frames=mapOf(base.key.timeframeMs to minute)+higher.filterKeys{it in setOf(300_000L,900_000L,3_600_000L)}
        val candidates=mutableListOf<Double>()
        for((tf,all) in frames){
            val b=closed(all,tf)
            for(i in 2 until b.size-2){
                val level=if(sign>0)b[i].low else b[i].high
                val neighbors=listOf(b[i-2],b[i-1],b[i+1],b[i+2])
                val swing=if(sign>0)neighbors.all{level<it.low}else neighbors.all{level>it.high}
                // Reject a level already broken after the swing, including newer M1 evidence.
                if(!swing||b.drop(i+1).any{if(sign>0)it.low<level else it.high>level}||
                    minute.any{it.closeTime>b[i].closeTime&&if(sign>0)it.low<level else it.high>level})continue
                val stop=level-sign*pad
                if(valid(base,base.copy(invalidation=stop)))candidates.add(stop)
            }
        }
        return candidates.minByOrNull{abs(base.referencePrice-it)}?.let{base.copy(invalidation=it)}
    }
}
