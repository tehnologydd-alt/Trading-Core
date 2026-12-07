package core

import kotlin.math.sqrt

data class AdaptiveSample(val measured:Long,val closed:Long,val parts:List<Double>,val netR:Double){
    val valid get()=measured>0&&closed>measured&&parts.size==6&&parts.all{it.isFinite()&&it in 0.0..100.0}&&netR.isFinite()
}
enum class AdaptiveReason{NOT_ENOUGH,NO_VARIATION,NOT_IMPROVED,ACCEPTED}
data class AdaptiveFit(val weights:List<Double>,val training:Int,val validation:Int,val baselineCorrelation:Double?,val trialCorrelation:Double?,val accepted:Boolean,val reason:AdaptiveReason)
data class AdaptiveForward(val n:Int,val baseCorrelation:Double?,val adaptiveCorrelation:Double?)

/** Past-only, bounded exploratory weighting. Never used by order or signal admission. */
object AdaptiveQuality{
    const val MODEL=2
    val baseline get()=QualityComponent.entries.map{it.weight/100.0}
    fun score(parts:List<Double>,weights:List<Double>):Double{
        require(parts.size==6&&weights.size==6&&parts.all{it.isFinite()}&&weights.all{it.isFinite()&&it>=0})
        return parts.zip(weights).sumOf{(p,w)->p*w}.coerceIn(0.0,100.0)
    }
    private fun corr(x:List<Double>,y:List<Double>):Double?{
        if(x.size!=y.size||x.size<2||x.any{!it.isFinite()}||y.any{!it.isFinite()})return null
        val a=x.average();val b=y.average()
        var xx=0.0;var yy=0.0;var xy=0.0
        for(i in x.indices){val p=x[i]-a;val q=y[i]-b;xx+=p*p;yy+=q*q;xy+=p*q}
        if(xx<=1e-10||yy<=1e-10)return null
        return (xy/sqrt(xx*yy)).takeIf{it.isFinite()}?.coerceIn(-1.0,1.0)
    }
    fun fit(input:List<AdaptiveSample>,now:Long):AdaptiveFit{
        val rows=input.filter{it.valid&&it.closed<now&&it.measured<now}.sortedBy{it.measured}.takeLast(240)
        val valid=rows.takeLast(40)
        val split=valid.firstOrNull()?.measured?:now
        val train=rows.dropLast(valid.size).filter{it.closed<split}
        fun fallback(reason:AdaptiveReason,a:Double?=null,b:Double?=null)=AdaptiveFit(baseline,train.size,valid.size,a,b,false,reason)
        if(train.size<60||valid.size<40)return fallback(AdaptiveReason.NOT_ENOUGH)
        val outcomes=train.map{it.netR.coerceIn(-3.0,3.0)}
        val component=(0..5).map{i->corr(train.map{it.parts[i]},outcomes)}
        if(component.count{it!=null}<2)return fallback(AdaptiveReason.NO_VARIATION)
        val c=component.map{it?:0.0}
        val weighted=c.zip(baseline).sumOf{(r,w)->r*w}
        val weights=baseline.mapIndexed{i,w->w*(1+.2*(c[i]-weighted))}
        val y=valid.map{it.netR.coerceIn(-3.0,3.0)}
        val a=corr(valid.map{score(it.parts,baseline)},y)
        val b=corr(valid.map{score(it.parts,weights)},y)
        if(a==null||b==null)return fallback(AdaptiveReason.NO_VARIATION,a,b)
        if(b<=0||b-a<.05)return fallback(AdaptiveReason.NOT_IMPROVED,a,b)
        return AdaptiveFit(weights,train.size,valid.size,a,b,true,AdaptiveReason.ACCEPTED)
    }
    fun forward(rows:List<Triple<Double,Double,Double>>):AdaptiveForward{
        val v=rows.filter{it.first.isFinite()&&it.second.isFinite()&&it.third.isFinite()}
        val y=v.map{it.third.coerceIn(-3.0,3.0)}
        return AdaptiveForward(v.size,if(v.size>=30)corr(v.map{it.first},y)else null,if(v.size>=30)corr(v.map{it.second},y)else null)
    }
}


/** Forward-only deployment of one immutable candidate profile. No order routing. */
enum class DeploymentStage { BASELINE, PENDING, ACTIVE, REJECTED }
data class DeploymentDecision(val stage:DeploymentStage,val samples:Int)
object AdaptiveDeployment {
    const val WINDOW=30
    fun evaluate(rows:List<Triple<Double,Double,Double>>):DeploymentDecision {
        val valid=rows.filter{it.first.isFinite()&&it.second.isFinite()&&it.third.isFinite()}
        val n=valid.size
        if(n<2*WINDOW)return DeploymentDecision(DeploymentStage.PENDING,n)
        val recent=valid.takeLast(2*WINDOW)
        fun improves(block:List<Triple<Double,Double,Double>>):Boolean {
            val r=AdaptiveQuality.forward(block)
            val a=r.baseCorrelation?:return false
            val b=r.adaptiveCorrelation?:return false
            return b>0&&b-a>=.05
        }
        val ok=improves(recent.take(WINDOW))&&improves(recent.takeLast(WINDOW))
        return DeploymentDecision(if(ok)DeploymentStage.ACTIVE else DeploymentStage.REJECTED,n)
    }
}


/** Read-only evidence for an existing paired variant; neither creates nor changes orders. */
data class PairEvidence(val id:String,val opened:Long,val verified:Long,val baseline:Double,val alternative:Double){
    val valid get()=id.isNotBlank()&&opened>0&&verified>=opened&&baseline.isFinite()&&alternative.isFinite()&&(alternative-baseline).isFinite()
}
enum class PairReviewStage{COLLECTING,NOT_IMPROVED,CONSISTENT}
data class PairReview(val n:Int,val firstCount:Int,val secondCount:Int,val firstDelta:Double?,val secondDelta:Double?,val stage:PairReviewStage)
object PairEvidenceReview{
    const val WINDOW=30
    fun evaluate(input:List<PairEvidence>,now:Long):PairReview{
        val rows=input.filter{it.valid&&it.verified<now}.sortedWith(compareBy<PairEvidence>{it.opened}.thenBy{it.id}).distinctBy{it.id}.takeLast(240)
        val second=rows.takeLast(WINDOW)
        val split=second.firstOrNull()?.opened?:now
        // No outcome confirmed in the second observation window may enter the first.
        val first=rows.dropLast(second.size).filter{it.verified<split}.takeLast(WINDOW)
        fun delta(v:List<PairEvidence>)=v.takeIf{it.isNotEmpty()}?.map{it.alternative-it.baseline}?.average()?.takeIf{it.isFinite()}
        val a=delta(first);val b=delta(second)
        val stage=if(first.size<WINDOW||second.size<WINDOW)PairReviewStage.COLLECTING
            else if(a!=null&&b!=null&&a>0&&b>0)PairReviewStage.CONSISTENT else PairReviewStage.NOT_IMPROVED
        return PairReview(rows.size,first.size,second.size,a,b,stage)
    }
}


/** Frozen candidate, assessed solely on subsequent observations. */
object PreEntryDeployment {
    const val WINDOW=30
    fun validWeights(w:List<Double>)=w.size==6&&w.all{it.isFinite()&&it>0}&&kotlin.math.abs(w.sum()-1.0)<1e-8
    fun evaluate(input:List<AdaptiveSample>,created:Long,now:Long,weights:List<Double>,prior:DeploymentStage):DeploymentDecision{
        require(validWeights(weights)&&created>0&&now>=created)
        val rows=input.filter{it.valid&&it.measured>created&&it.closed<now}.sortedBy{it.measured}.takeLast(240)
        if(prior==DeploymentStage.REJECTED)return DeploymentDecision(prior,rows.size)
        val second=rows.takeLast(WINDOW)
        val split=second.firstOrNull()?.measured?:now
        val first=rows.dropLast(second.size).filter{it.closed<split}.takeLast(WINDOW)
        val n=first.size+second.size
        if(first.size<WINDOW||second.size<WINDOW)return DeploymentDecision(if(prior==DeploymentStage.ACTIVE)prior else DeploymentStage.PENDING,n)
        val scored=(first+second).map{Triple(AdaptiveQuality.score(it.parts,AdaptiveQuality.baseline),AdaptiveQuality.score(it.parts,weights),it.netR)}
        return AdaptiveDeployment.evaluate(scored)
    }
}
