package core

fun main(){
    check(QualityEntryFilter.allows(null,0))
    check(!QualityEntryFilter.allows(null,60))
    check(!QualityEntryFilter.allows(59,60))
    check(QualityEntryFilter.allows(60,60))
    check(QualityEntryFilter.displayScore(69.5)==70)
    check(QualityEntryFilter.displayScore(Double.NaN)==null)
    val decision=EntryQualityDecision(65,100L,60,70)
    check(decision.virtualAllowed&&!decision.liveAllowed)
    val now=200_000_000L
    val q=ForecastQuality(now,List(5){80.0}+null)
    check(q.score==null&&q.coverage==5)
    val partial=ForecastQuality(now,listOf(83.0,62.0,null,87.0,73.0,null))
    check(partial.score==null&&partial.weightCoverage==65&&kotlin.math.abs(partial.preliminaryScore!!-49.9/0.65)<1e-8)
    check(ForecastQuality(now,listOf(80.0,null,null,null,null,null)).preliminaryScore==null)
    val samples=(0..14).map{Flow(now-it*2000L,.5,.5)}
    check(ForecastQuality.liquidity(Side.LONG,samples.first(),samples.filterIndexed{i,_->i!=5},now).score!=null)
    check(ForecastQuality.liquidity(Side.LONG,null,samples,now).score==null)
    check(ForecastQuality.liquidity(Side.LONG,samples.first(),samples.take(3),now).score==null)
    check(ForecastQuality.liquidity(Side.LONG,Flow(now-3000,.5,.5),samples,now).score==null)
    val broad=(1..40).map{WeightedExperience(Outcome("b"+it,now-it,0.4,OutcomeMode.WORKING),.6)}
    check(q.withWeightedExperience(broad).score!=null)
    check(q.withWeightedExperience(broad.take(20)).score==null)
    check(q.withWeightedExperience(broad+broad).sample==40)
    check(q.withWeightedExperience(broad.map{it.copy(outcome=it.outcome.copy(time=now+1))}).sample==0)
    check(q.withWeightedExperience(broad.map{it.copy(outcome=it.outcome.copy(mode=OutcomeMode.SHADOW))}).sample==0)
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
    val sample=(0 until 140).map{i->
        val signal=(i%10)*10.0
        AdaptiveSample(1000L+i*10,1005L+i*10,listOf(signal,90-signal,90-signal,90-signal,90-signal,signal),signal/30-1.5)
    }
    val fit=AdaptiveQuality.fit(sample,3000)
    check(fit.training>=60&&fit.validation==40)
    check(kotlin.math.abs(fit.weights.sum()-1)<1e-9)
    check(fit.weights.all{it>0})
    check(!AdaptiveQuality.fit(sample.take(50),3000).accepted)
    check(AdaptiveQuality.fit(sample+sample.map{it.copy(measured=4000,closed=4001)},3000)==fit)
    check(!AdaptiveQuality.fit(sample.map{it.copy(netR=0.0)},3000).accepted)
    val strong=(0 until 200).map{i->
        val x=(i%20)*5.0
        val y=(i*7%19)*3.0
        AdaptiveSample(1000L+i*10,1005L+i*10,listOf(x,y,y,y,y,y),x/30-1.5)
    }
    val accepted=AdaptiveQuality.fit(strong,4000)
    check(accepted.accepted&&accepted.weights[0]>.20)
    check(AdaptiveQuality.fit(strong.map{if(it.measured<2600)it.copy(closed=3900)else it},4000).reason==AdaptiveReason.NOT_ENOUGH)
    val good=(0 until 60).map{i->Triple((i*7%19).toDouble(),(i%10).toDouble(),(i%10).toDouble())}
    check(AdaptiveDeployment.evaluate(good.take(59)).stage==DeploymentStage.PENDING)
    check(AdaptiveDeployment.evaluate(good).stage==DeploymentStage.ACTIVE)
    val bad=good.takeLast(30).map{Triple(it.second,it.first,it.third)}
    check(AdaptiveDeployment.evaluate(good+bad).stage==DeploymentStage.REJECTED)
    check(AdaptiveDeployment.evaluate(List(60){Triple(50.0,50.0,1.0)}).stage==DeploymentStage.REJECTED)
    val pairs=(1..60).map{i->PairEvidence("p"+i,100L+i*10,105L+i*10,0.1,0.2)}
    check(PairEvidenceReview.evaluate(pairs,1000).stage==PairReviewStage.CONSISTENT)
    check(PairEvidenceReview.evaluate(pairs.take(59),1000).stage==PairReviewStage.COLLECTING)
    check(PairEvidenceReview.evaluate(pairs+pairs,1000).n==60)
    check(PairEvidenceReview.evaluate(pairs.map{if(it.opened<410)it.copy(verified=800)else it},1000).stage==PairReviewStage.COLLECTING)
    check(PairEvidenceReview.evaluate(pairs.map{if(it.opened>=410)it.copy(alternative=0.0)else it},1000).stage==PairReviewStage.NOT_IMPROVED)
    check(PairEvidenceReview.evaluate(pairs,705).n==59)
    val prospective=strong.take(60).map{it.copy(measured=it.measured+4000,closed=it.closed+4000)}
    val weights=listOf(.8,.04,.04,.04,.04,.04)
    fun decision(rows:List<AdaptiveSample>,prior:DeploymentStage=DeploymentStage.PENDING)=PreEntryDeployment.evaluate(rows,4000,10000,weights,prior)
    check(decision(strong+prospective.take(59)).stage==DeploymentStage.PENDING)
    check(decision(prospective).stage==DeploymentStage.ACTIVE)
    check(decision(prospective.map{if(it.measured<5300)it.copy(closed=9000)else it}).stage==DeploymentStage.PENDING)
    check(decision(prospective.map{it.copy(netR=-it.netR)},DeploymentStage.ACTIVE).stage==DeploymentStage.REJECTED)
    check(decision(prospective,DeploymentStage.REJECTED).stage==DeploymentStage.REJECTED)
    println("PASS: quality, structural levels, expectation, chronological weighting, forward deployment and pair review")
}
