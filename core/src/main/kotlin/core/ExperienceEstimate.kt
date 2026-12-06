package core

/** Recent executed VIRTUAL results only. Descriptive, not a probability or a trading gate. */
data class ExperienceEstimate(val n:Int,val mean:Double?,val avgWin:Double?,val avgLoss:Double?,val wins:Int,val losses:Int){
    val ready get()=n>=30
    companion object{
        fun of(values:List<Double>):ExperienceEstimate{
            val v=values.filter{it.isFinite()}.take(100)
            val w=v.filter{it>0};val l=v.filter{it<0}
            return ExperienceEstimate(v.size,v.takeIf{it.isNotEmpty()}?.average(),w.takeIf{it.isNotEmpty()}?.average(),l.takeIf{it.isNotEmpty()}?.average(),w.size,l.size)
        }
    }
}
