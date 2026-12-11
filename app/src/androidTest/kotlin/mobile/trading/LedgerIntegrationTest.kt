package mobile.trading

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import core.*
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.Assert.*
import android.database.sqlite.SQLiteDatabase
import java.io.File

@RunWith(AndroidJUnit4::class)
class LedgerIntegrationTest {
    @Test fun qualityThresholdSeparatesWalletAndControlAndSurvivesRestore(){
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val name="integration-quality-entry.db";val file=context.getDatabasePath(name)
        SQLiteDatabase.deleteDatabase(file)
        val backup=File.createTempFile("quality-entry-",".db",context.cacheDir)
        var ledger=SqlLedger(context,name)
        try{
            val manager=PaperManager(ledger)
            manager.newAccount(100.0)
            manager.configureRisk(RiskPolicy(maxNotional=20.0,leverage=1,dailyLoss=30.0,sizing=PositionSizing.AMOUNT,targetCount=1))
            manager.setEnabled(true)
            assertEquals(0,ledger.qualityMinimum("VIRTUAL"))
            assertEquals(0,ledger.qualityMinimum("LIVE"))
            ledger.setQualityMinimum("VIRTUAL",60)
            ledger.setQualityMinimum("LIVE",70)
            val tracker=ForecastTracker(ledger)
            fun d(s:String)=s.toBigDecimal()
            val rules=VirtualSymbolRules(d("0.1"),d("0.1"),d("10000"),d("0.001"),d("0.001"),d("100"),d("0.001"),d("0.001"),d("50"),d("5"))
            fun candidate(id:String,asset:String)=Candidate("book:"+id,SignalKey(asset,60000,Setup.BREAKOUT,Phase.RANGE,Side.LONG),100,100.0,90.0,listOf(110.0,120.0,130.0))
            fun book(at:Long,bid:Double,ask:Double)=BookSnapshot(at,at,listOf(Level(bid,10.0)),listOf(Level(ask,10.0)))
            val low=candidate("quality-low","BTCUSDT")
            assertNotNull(tracker.publish(low,200))
            ledger.trackingTransaction{saveQuality(low.id,ForecastQuality(200,List(6){55.0}))}
            tracker.onTrade("BTCUSDT",MarketTrade(1,202,100.0,1.0,false),book(201,99.9,100.0),202,rules)
            assertEquals(55,ledger.qualityDecision(low.id)!!.score)
            assertEquals(CompactQuality(55,false),ledger.compactQualities(setOf(low.id))[low.id])
            assertFalse(ledger.liveAutoQualityAllows(low.id))
            assertEquals(VirtualEntryResult.QUALITY_CONTROL_OPENED,ledger.trackingTransaction{virtualEntry(low.id)})
            assertNotNull(ledger.trackingTransaction{(this as VirtualEvidenceTransaction).shadowPosition(low.id)})
            assertTrue(manager.snapshot().second.isEmpty())
            assertEquals(100.0,manager.snapshot().first.balance,0.000001)
            tracker.onBook("BTCUSDT",book(204,110.0,110.1),204,rules,MarketTrade(2,204,110.0,1.0,false))
            val job=checkNotNull(ledger.nextFundingJob(100000))
            assertEquals(low.id,job.position.id)
            ledger.settleFunding(job,emptyList(),100000)
            assertEquals(100.0,manager.snapshot().first.balance,0.000001)
            assertTrue(ledger.qualityCohorts().single().verified==1)
            assertTrue(ledger.qualityCohorts().single().controlNet>0)
            assertTrue(ledger.trackingTransaction{qualityExperience(low.key,Long.MAX_VALUE)}.any{it.outcome.id==low.id})
            tracker.onTrade("BTCUSDT",MarketTrade(3,205,130.0,1.0,false))
            val high=candidate("quality-high","ETHUSDT")
            assertNotNull(tracker.publish(high,300))
            ledger.trackingTransaction{saveQuality(high.id,ForecastQuality(300,List(6){75.0}))}
            tracker.onTrade("ETHUSDT",MarketTrade(4,302,100.0,1.0,false),book(301,99.9,100.0),302,rules)
            assertEquals(VirtualEntryResult.OPENED,ledger.trackingTransaction{virtualEntry(high.id)})
            assertNotNull(manager.snapshot().second.singleOrNull{it.id==high.id})
            assertTrue(ledger.qualityDecision(high.id)!!.virtualAllowed)
            assertTrue(ledger.liveAutoQualityAllows(high.id))
            ledger.setQualityMinimum("LIVE",80)
            assertFalse(ledger.liveAutoQualityAllows(high.id)) // changed policy never rewrites historical decisions
            val unknown=candidate("quality-unknown","SOLUSDT")
            assertNotNull(tracker.publish(unknown,400))
            tracker.onTrade("SOLUSDT",MarketTrade(5,402,100.0,1.0,false),book(401,99.9,100.0),402,rules)
            assertNull(ledger.qualityDecision(unknown.id)!!.score)
            assertEquals(VirtualEntryResult.QUALITY_CONTROL_OPENED,ledger.trackingTransaction{virtualEntry(unknown.id)})
            assertFalse(ledger.liveAutoQualityAllows(unknown.id))
            ledger.snapshotTo(backup)
            ledger.setQualityMinimum("VIRTUAL",90)
            ledger.restoreSnapshot(backup,setOf("BTCUSDT","ETHUSDT","SOLUSDT"))
            assertEquals(60,ledger.qualityMinimum("VIRTUAL"))
            assertEquals(80,ledger.qualityMinimum("LIVE"))
            assertEquals(55,ledger.qualityDecision(low.id)!!.score)
            ledger.close();ledger=SqlLedger(context,name)
            assertEquals(60,ledger.qualityMinimum("VIRTUAL"))
            assertEquals(3,ledger.qualityCohorts().sumOf{it.signals})
        }finally{ledger.close();backup.delete();SQLiteDatabase.deleteDatabase(file)}
    }

    @Test fun financialRejectionDoesNotEraseAnalyticalForecast(){
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val name="integration-forecast-without-trade.db";val file=context.getDatabasePath(name)
        SQLiteDatabase.deleteDatabase(file)
        val ledger=SqlLedger(context,name)
        try{
            val manager=PaperManager(ledger)
            manager.newAccount(0.01)
            val policy=RiskPolicy(maxNotional=100.0,leverage=1,dailyLoss=30.0,sizing=PositionSizing.AMOUNT,minNetRR=1.5)
            manager.configureRisk(policy)
            manager.setEnabled(true)
            val tracker=ForecastTracker(ledger)
            val c=Candidate("book:capital-independent",SignalKey("BTCUSDT",60000,Setup.BREAKOUT,Phase.RANGE,Side.LONG),100,100.0,90.0,listOf(101.0,102.0,103.0))
            fun d(s:String)=s.toBigDecimal()
            val rules=VirtualSymbolRules(d("0.1"),d("0.1"),d("10000"),d("0.001"),d("0.001"),d("100"),d("0.001"),d("0.001"),d("50"),d("5"))
            val estimate=checkNotNull(AmountCalculator.preview(c,policy,rules,d("0.0005"))).estimate
            assertTrue(checkNotNull(NetRewardRisk.ratio(estimate))<d("1.5"))
            assertNotNull(tracker.publish(c,200))
            val book=BookSnapshot(1,201,listOf(Level(99.9,10.0)),listOf(Level(100.0,10.0)))
            tracker.onTrade("BTCUSDT",MarketTrade(1,202,100.0,1.0,false),book,202,rules)
            assertEquals(VirtualEntryResult.INSUFFICIENT_BALANCE,ledger.trackingTransaction{virtualEntry(c.id)})
            assertEquals(ForecastStatus.ACTIVE,ledger.trackingTransaction{tracked(c.id)!!.status})
            tracker.onTrade("BTCUSDT",MarketTrade(2,203,103.0,1.0,false))
            val completed=ledger.trackingTransaction{tracked(c.id)!!}
            assertEquals(ForecastStatus.TARGETS,completed.status)
            assertEquals(3,completed.hits)
            assertNotNull(completed.netR)
            assertTrue(manager.snapshot().second.isEmpty())
            assertEquals(0.01,manager.snapshot().first.balance,0.000001)
            assertNotNull(ledger.transaction{outcome(c.id)})
        }finally{ledger.close();SQLiteDatabase.deleteDatabase(file)}
    }

    @Test fun virtualWithdrawalPreservesHistoryAndStartsNewCycle(){
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val name="integration-capital-cycle.db";val file=context.getDatabasePath(name)
        SQLiteDatabase.deleteDatabase(file)
        var ledger=SqlLedger(context,name)
        val backup=File.createTempFile("capital-cycle-",".db",context.cacheDir)
        try{
            var manager=PaperManager(ledger)
            manager.newAccount(100.0)
            val c=Candidate("cycle-test",SignalKey("BTCUSDT",60000,Setup.BREAKOUT,Phase.RANGE,Side.LONG),100,100.0,90.0,listOf(110.0,120.0,130.0))
            ForecastCoordinator(ledger).register(c)
            ledger.trackingTransaction{(this as PaperTransaction).savePaperPosition(PaperPosition(c.id,c.key.asset,c.key.side,210,100.0,3.0,.0005,hits=3,remaining=0.0,realized=50.0,status=PaperStatus.CLOSED,endedAt=300,exit=130.0,closeReason="TARGETS"))}
            val before=StatisticsManager(ledger).snapshot()
            manager.configureAutoWithdrawal(AutoWithdrawal(true,50.0,50.0))
            assertTrue(manager.tryAutoWithdrawal())
            assertFalse(manager.tryAutoWithdrawal())
            assertEquals(100.0,manager.snapshot().first.balance,0.000001)
            assertEquals(2L,manager.cycle().number)
            assertEquals(0.0,manager.cycle().net,0.000001)
            assertEquals(50.0,manager.cycle().withdrawn,0.000001)
            assertEquals(before.trading.totals,StatisticsManager(ledger).snapshot().trading.totals)
            assertEquals(before.forecasts,StatisticsManager(ledger).snapshot().forecasts)
            manager.deposit(20.0);assertEquals(20.0,manager.cycle().deposits,0.000001)
            manager.withdraw(10.0)
            assertEquals(110.0,manager.snapshot().first.balance,0.000001)
            try{manager.withdraw(111.0);fail("overdraft")}catch(_:IllegalArgumentException){}
            ledger.snapshotTo(backup)
            ledger.close();ledger=SqlLedger(context,name);manager=PaperManager(ledger)
            assertEquals(3L,manager.cycle().number)
            assertEquals(60.0,manager.cycle().withdrawn,0.000001)
            assertEquals(110.0,manager.snapshot().first.balance,0.000001)
            assertTrue(manager.autoWithdrawal().enabled)
            ledger.restoreSnapshot(backup,setOf("BTCUSDT"))
            assertFalse(manager.autoWithdrawal().enabled)
            assertEquals(3L,manager.cycle().number)
            assertEquals(before.trading.totals,StatisticsManager(ledger).snapshot().trading.totals)
        }finally{ledger.close();backup.delete();SQLiteDatabase.deleteDatabase(file)}
    }

    @Test fun pairedBookExecutionPersistsAndSettlesWithoutWalletChanges(){
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val name="integration-execution-pair.db";val file=context.getDatabasePath(name)
        SQLiteDatabase.deleteDatabase(file)
        var ledger=SqlLedger(context,name)
        try{
            val c=Candidate("book:pair",SignalKey("BTCUSDT",60_000,Setup.BREAKOUT,Phase.RANGE,Side.LONG),100,100.0,90.0,listOf(110.0,120.0,130.0))
            val alt=c.copy(targets=listOf(107.5,115.5,123.5))
            val stored=ForecastCoordinator(ledger).register(c)
            val f=ForecastLifecycle().start(stored,200).copy(status=ForecastStatus.ACTIVE,enteredAt=210,entry=100.0)
            fun d(v:String)=v.toBigDecimal()
            val rules=VirtualSymbolRules(d("0.1"),d("0.1"),d("100000"),d("0.001"),d("0.001"),d("100"),d("0.001"),d("0.001"),d("100"),d("5"))
            val before=ledger.trackingTransaction{val tx=this as RiskTransaction;tx.setPaperEnabled(true);tx.paperAccount()}
            val book=BookSnapshot(1,220,listOf(Level(99.9,10.0)),listOf(Level(100.0,10.0)))
            val pair=ledger.trackingTransaction{
                val p=checkNotNull(PairedExecution.open(this as RiskTransaction,f,alt,book,220,rules,PaperEngine()))
                saveExecutionPair(p)
                assertEquals(before,(this as RiskTransaction).paperAccount())
                p
            }
            assertEquals("TP",pair.variant)
            assertEquals(pair.left.entry,pair.right.entry,0.0)
            val done=PairedExecution.advance(pair,BookSnapshot(2,300,listOf(Level(130.0,10.0)),listOf(Level(130.1,10.0))),300)
            assertEquals("PENDING",done.state)
            ledger.trackingTransaction{saveExecutionPair(done)}
            assertEquals(0,ledger.executionPairStats(0)[Setup.BREAKOUT.name]!!.single().verified)
            assertEquals(0,ledger.pairReviews(600_001)[Setup.BREAKOUT.name]!!.single().review.n)
            ledger.close();ledger=SqlLedger(context,name)
            val job=checkNotNull(ledger.pendingPair(600_000))
            ledger.settlePair(job,emptyList(),emptyList(),600_000)
            val stats=ledger.executionPairStats(0)[Setup.BREAKOUT.name]!!.single()
            assertEquals(1,stats.verified)
            val review=ledger.pairReviews(600_001)[Setup.BREAKOUT.name]!!.single().review
            assertEquals(1,review.n)
            assertEquals(PairReviewStage.COLLECTING,review.stage)
            assertEquals(stats.altR!!-stats.baseR!!,checkNotNull(review.secondDelta),0.000001)
            assertEquals(0,ledger.pairReviews(600_000)[Setup.BREAKOUT.name]!!.single().review.n)
            assertEquals(done.left.realized/pair.budget,stats.baseR!!,0.000001)
            assertEquals(done.right.realized/pair.budget,stats.altR!!,0.000001)
            assertEquals(before,ledger.trackingTransaction{(this as RiskTransaction).paperAccount()})
            assertNull(ledger.pendingPair(700_000))
        }finally{ledger.close();SQLiteDatabase.deleteDatabase(file)}
    }
    @Test fun verifiedTradeBreakdownUsesActualTranchesAndSeparateNeutralOutcomes(){
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val name="integration-outcome-breakdown.db";val file=context.getDatabasePath(name)
        SQLiteDatabase.deleteDatabase(file)
        var ledger=SqlLedger(context,name)
        try{
            val key=SignalKey("DOGEUSDT",60_000,Setup.BREAKOUT,Phase.RANGE,Side.LONG)
            fun forecast(suffix:String):Candidate{
                val c=Candidate("book:breakdown:"+suffix,key,100,100.0,90.0,listOf(110.0,120.0,130.0))
                assertNotNull(ForecastTracker(ledger).publish(c,200))
                return c
            }
            fun closed(suffix:String,hits:Int,net:Double,plan:List<Double>,reason:String){
                val c=forecast(suffix)
                ledger.trackingTransaction{
                    (this as PaperTransaction).savePaperPosition(PaperPosition(c.id,key.asset,key.side,210,100.0,3.0,.0005,hits=hits,remaining=0.0,realized=net,status=PaperStatus.CLOSED,endedAt=300,exit=100.0,closeReason=reason,targetPlan=plan))
                }
                // Descriptive statistics fixture: seed the known settlement independently.
                ledger.writableDatabase.execSQL("INSERT INTO virtual_filter_result(id,closed,net_r,mode) VALUES(?,?,?,?)",arrayOf<Any>(c.id,300L,net,"WORKING"))
            }
            closed("partial-profit",1,2.0,listOf(1.0,1.0,1.0),"BREAK_EVEN")
            closed("zero",0,0.0,listOf(1.0,1.0,1.0),"STOP")
            closed("loss",0,-2.0,listOf(1.0,1.0,1.0),"STOP")
            closed("one-target",1,3.0,listOf(3.0),"TARGETS")
            closed("all-targets",3,6.0,listOf(1.0,1.0,1.0),"TARGETS")
            val archived=forecast("no-position")
            ledger.writableDatabase.execSQL("INSERT INTO virtual_filter_result(id,closed,net_r,mode) VALUES(?,?,?,?)",arrayOf<Any>(archived.id,System.currentTimeMillis(),-.1,"WORKING"))
            val pending=forecast("pending-funding")
            ledger.trackingTransaction{
                val tx=this as PaperTransaction
                val p=PaperPosition(pending.id,key.asset,key.side,210,100.0,3.0,.0005,targetPlan=listOf(1.0,1.0,1.0))
                tx.savePaperPosition(p)
                tx.savePaperPosition(p.copy(status=PaperStatus.CLOSED,remaining=0.0,hits=3,realized=8.0,endedAt=300,exit=130.0,closeReason="TARGETS"))
            }
            forecast("no-execution")
            ledger.close();ledger=SqlLedger(context,name)
            for(model in listOf(null,1,2)){
                val row=ledger.qualityStats(0,model=model).single()
                assertEquals(8,row.forecasts)
                assertEquals(6,row.results)
                assertEquals(3,row.wins)
                assertEquals(2,row.losses)
                assertEquals(1,row.neutral)
                assertEquals(5,row.knownTargets)
                assertEquals(listOf(3,1,1),row.targetHits)
                assertEquals(listOf(5,4,4),row.targetEligible)
            }
        }finally{ledger.close();SQLiteDatabase.deleteDatabase(file)}
    }
    @Test fun strategyQualityHistoryIncludesV1AndV2AndPartialScores(){
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val name="integration-strategy-quality-archive.db";val file=context.getDatabasePath(name)
        SQLiteDatabase.deleteDatabase(file)
        var ledger=SqlLedger(context,name)
        try{
            Setup.entries.forEach{setup->
                val key=SignalKey("DOGEUSDT",60_000,setup,Phase.RANGE,Side.LONG)
                fun add(suffix:String,q:ForecastQuality?):String{
                    val c=Candidate("archive:"+setup.name+":"+suffix,key,100,100.0,90.0,listOf(110.0,120.0,130.0))
                    assertNotNull(ForecastTracker(ledger).publish(c,200,q))
                    return c.id
                }
                val old=add("v1",ForecastQuality(200,listOf(83.0,62.0,null,87.0,73.0,null)))
                ledger.writableDatabase.execSQL("UPDATE forecast_quality SET model=1 WHERE id=?",arrayOf(old))
                val recent=add("v2",ForecastQuality(200,listOf(50.0,50.0,50.0,50.0,50.0,null)))
                add("unmeasured",null)
                ledger.trackingTransaction{saveCurrentQuality(recent,ForecastQuality(210,List(6){60.0},20))}
                ledger.writableDatabase.execSQL("INSERT INTO virtual_filter_result(id,closed,net_r,mode) VALUES(?,?,?,?)",arrayOf<Any>(old,300L,.4,"WORKING"))
            }
            ledger.close();ledger=SqlLedger(context,name)
            val all=ledger.qualityStats(0)
            assertEquals(Setup.entries.size,all.size)
            all.forEach{row->
                assertEquals(3,row.forecasts)
                assertEquals(2,row.measured)
                assertEquals(1,row.v1)
                assertEquals(1,row.v2)
                assertEquals(0,row.complete)
                assertNull(row.score)
                assertEquals(2,row.partial)
                assertEquals((4990.0/65.0+50.0)/2,checkNotNull(row.partialScore),0.00001)
                assertEquals(75.0,checkNotNull(row.weightCoverage),0.00001)
                assertEquals(listOf(2,2,1,2,2,0),row.coverage)
                assertEquals(1,row.refreshed)
                assertEquals(1,row.results)
            }
            val old=ledger.qualityStats(0,model=1)
            val recent=ledger.qualityStats(0,model=2)
            old.forEach{assertEquals(1,it.measured);assertEquals(1,it.results);assertEquals(4990.0/65.0,checkNotNull(it.partialScore),0.00001)}
            recent.forEach{assertEquals(1,it.measured);assertEquals(1,it.results);assertEquals(50.0,checkNotNull(it.partialScore),0.00001)}
            assertEquals(1,ledger.qualityStats(0,"asset",Setup.BREAKOUT).size)
            assertTrue(ledger.qualityStats(201).isEmpty())
        }finally{ledger.close();SQLiteDatabase.deleteDatabase(file)}
    }
    @Test fun compatibleExperienceSurvivesV18MigrationAndExcludesIneligibleRows(){
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val name="integration-experience-v18.db";val file=context.getDatabasePath(name)
        SQLiteDatabase.deleteDatabase(file)
        var ledger=SqlLedger(context,name)
        try{
            val key=SignalKey("DOGEUSDT",60_000,Setup.BREAKOUT,Phase.RANGE,Side.LONG)
            fun add(i:Int,k:SignalKey,closed:Long=1000L,mode:OutcomeMode=OutcomeMode.WORKING){
                val c=Candidate("old:"+i,k,100,100.0,90.0,listOf(110.0,120.0,130.0))
                ledger.transaction{insertForecast(StoredForecast(c,mode))}
                ledger.writableDatabase.execSQL("INSERT INTO virtual_filter_result(id,closed,net_r,mode) VALUES(?,?,?,?)",arrayOf<Any>(c.id,closed,.4,mode.name))
            }
            add(0,key)
            add(1,key.copy(side=Side.SHORT))
            for(i in 2..41)add(i,key.copy(asset="BTCUSDT"))
            add(42,key.copy(setup=Setup.REVERSAL))
            add(43,key.copy(version="other"))
            add(44,key,3000)
            add(45,key,1000,OutcomeMode.SHADOW)
            ledger.writableDatabase.execSQL("DROP TRIGGER execution_epoch_new")
            ledger.writableDatabase.execSQL("DROP TRIGGER execution_profile_epoch_new")
            ledger.writableDatabase.execSQL("DROP VIEW current_virtual_result")
            ledger.writableDatabase.execSQL("DROP TABLE execution_profile_epoch")
            ledger.writableDatabase.execSQL("DROP TABLE execution_epoch")
            ledger.writableDatabase.execSQL("DROP TABLE quality_entry_decision")
            ledger.writableDatabase.execSQL("DROP TABLE quality_entry_policy")
            ledger.writableDatabase.execSQL("DROP TABLE virtual_auto_withdrawal")
            ledger.writableDatabase.execSQL("DROP TABLE virtual_withdrawal")
            ledger.writableDatabase.execSQL("DROP TABLE risk_trade_loss")
            ledger.writableDatabase.execSQL("DROP TABLE risk_net_rr")
            ledger.writableDatabase.execSQL("DROP TABLE risk_amount_mode")
            ledger.writableDatabase.execSQL("DROP TABLE risk_sizing")
            ledger.writableDatabase.execSQL("DROP TABLE preentry_score")
            ledger.writableDatabase.execSQL("DROP TABLE preentry_profile")
            ledger.writableDatabase.execSQL("DROP TABLE preentry_fit")
            ledger.writableDatabase.execSQL("DROP TABLE quality_context")
            ledger.writableDatabase.version=18
            ledger.close();ledger=SqlLedger(context,name)
            assertTrue(ledger.trackingTransaction{qualityExperience(key,2000)}.isEmpty())
            assertEquals(46 to 0,ledger.executionEvidenceCounts())
            // Preserve the historical weighting regression on new-epoch fixtures only.
            add(100,key);add(101,key.copy(side=Side.SHORT))
            for(i in 102..141)add(i,key.copy(asset="BTCUSDT"))
            add(142,key.copy(setup=Setup.REVERSAL));add(143,key.copy(version="other"));add(144,key,3000);add(145,key,1000,OutcomeMode.SHADOW)
            val rows=ledger.trackingTransaction{qualityExperience(key,2000)}
            assertEquals(43,rows.size)
            assertEquals(1.0,rows.first().weight,0.00001)
            assertEquals(0.8,rows[1].weight,0.00001)
            assertEquals(0.3,rows.last().weight,0.00001)
            val q=ForecastQuality(2000,List(5){80.0}+null).withWeightedExperience(rows)
            assertNotNull(q.score)
            assertEquals(43,q.sample)
            assertEquals(28,ledger.writableDatabase.version)
        }finally{ledger.close();SQLiteDatabase.deleteDatabase(file)}
    }
    @Test fun prospectivePreEntryScoreUsesFrozenProfileAndRollsBack(){
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val name="integration-preentry-profile.db";val file=context.getDatabasePath(name)
        SQLiteDatabase.deleteDatabase(file)
        var ledger=SqlLedger(context,name)
        val key=SignalKey("BTCUSDT",60_000,Setup.BREAKOUT,Phase.RANGE,Side.LONG)
        val weights=listOf(.8,.04,.04,.04,.04,.04)
        try{
            val db=ledger.writableDatabase
            db.execSQL("INSERT INTO preentry_profile(setup,tf,version,created,reviewed,weights,stage,samples) VALUES(?,?,?,?,?,?,?,?)",arrayOf<Any>(key.setup.name,key.timeframeMs,key.version,100L,100L,weights.joinToString(","),"PENDING",0))
            fun add(id:String,at:Long):String{
                val c=Candidate(id,key,at,100.0,90.0,listOf(110.0,120.0,130.0))
                val f=ForecastLifecycle().start(StoredForecast(c,OutcomeMode.WORKING),at)
                ledger.trackingTransaction{
                    insertForecast(f.stored);saveTracked(f)
                    saveQuality(c.id,ForecastQuality(at,List(5){50.0}+null))
                    saveCurrentQuality(c.id,ForecastQuality(at+1,listOf(90.0,10.0,10.0,10.0,10.0,10.0),20))
                }
                return c.id
            }
            val pending=add("book:pending-profile",200)
            val first=checkNotNull(ledger.preEntryScore(pending))
            assertEquals(first.baseline,first.effective,0.000001)
            db.execSQL("UPDATE preentry_profile SET stage='ACTIVE',reviewed=300,samples=60")
            val active=add("book:active-profile",400)
            val second=checkNotNull(ledger.preEntryScore(active))
            assertEquals(second.trial,second.effective,0.000001)
            assertTrue(second.trial>second.baseline)
            db.execSQL("UPDATE preentry_profile SET stage='REJECTED',reviewed=500")
            val rejected=add("book:rejected-profile",600)
            assertNull(ledger.preEntryScore(rejected))
            ledger.close();ledger=SqlLedger(context,name)
            assertEquals(first,ledger.preEntryScore(pending))
            assertEquals(second,ledger.preEntryScore(active))
            assertEquals(DeploymentStage.REJECTED,ledger.preEntryStudies(700,evaluate=false)[Setup.BREAKOUT.name]!!.single().profile?.stage)
        }finally{ledger.close();SQLiteDatabase.deleteDatabase(file)}
    }
    @Test fun preEntryLearningUsesOnlyFrozenCompletePreEntryEvidence(){
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val name="integration-preentry-learning.db";val file=context.getDatabasePath(name)
        SQLiteDatabase.deleteDatabase(file)
        var ledger=SqlLedger(context,name)
        val start=System.currentTimeMillis()-120_000L
        val key=SignalKey("BTCUSDT",60_000,Setup.BREAKOUT,Phase.RANGE,Side.LONG)
        val parts=List(6){60.0}
        try{
            fun add(suffix:String,measured:Long?,partialAfter:Boolean=false,archive:Boolean=false,pending:Boolean=false,model:Int=2):String{
                val c=Candidate("book:preentry:"+suffix,key,start,100.0,90.0,listOf(110.0,120.0,130.0))
                val f=ForecastLifecycle().start(StoredForecast(c,OutcomeMode.WORKING),start+1000)
                ledger.trackingTransaction{
                    insertForecast(f.stored)
                    saveTracked(f)
                    saveQuality(c.id,ForecastQuality(start+1000,List(5){60.0}+null))
                    if(measured!=null)saveCurrentQuality(c.id,ForecastQuality(measured,parts,20))
                    if(partialAfter)saveCurrentQuality(c.id,ForecastQuality(start+49_000,List(5){50.0}+null))
                    saveTracked(f.copy(status=ForecastStatus.ACTIVE,enteredAt=start+50_000,entry=100.0))
                    // A refresh after the model entry must not replace evidence.
                    saveCurrentQuality(c.id,ForecastQuality(start+51_000,List(6){99.0},20))
                    val tx=this as PaperTransaction
                    val p=PaperPosition(c.id,key.asset,key.side,start+50_100,100.0,3.0,.0005)
                    if(pending)tx.savePaperPosition(p)
                    tx.savePaperPosition(p.copy(status=PaperStatus.CLOSED,remaining=0.0,realized=2.0,hits=1,endedAt=start+60_000,exit=100.0,closeReason="BREAK_EVEN"))
                }
                if(!pending)ledger.writableDatabase.execSQL("INSERT INTO virtual_filter_result(id,closed,net_r,mode) VALUES(?,?,?,?)",arrayOf<Any>(c.id,start+61_000,0.2,"WORKING"))
                if(archive)ledger.writableDatabase.execSQL("DELETE FROM quality_context WHERE id=? AND kind='PRE_ENTRY_FULL'",arrayOf(c.id))
                if(model!=2)ledger.writableDatabase.execSQL("UPDATE forecast_quality SET model=? WHERE id=?",arrayOf(model,c.id))
                return c.id
            }
            val good=add("good",start+45_000,partialAfter=true)
            add("old",start+5_000)
            add("missing",null)
            add("archive",start+45_000,archive=true)
            add("pending",start+45_000,pending=true)
            add("v1",start+45_000,model=1)
            ledger.close();ledger=SqlLedger(context,name)
            assertNull(ledger.quality(good)!!.score)
            assertNull(ledger.qualityContext(good,"CURRENT")!!.score)
            assertEquals(60.0,ledger.qualityContext(good,"PRE_ENTRY_FULL")!!.score!!,0.000001)
            val study=ledger.preEntryStudies(System.currentTimeMillis()+1000)[Setup.BREAKOUT.name]!!.single()
            assertEquals(1,study.sample)
            assertEquals(1,study.counts["ELIGIBLE"])
            assertEquals(1,study.counts["INVALID_TIME"])
            assertEquals(1,study.counts["NO_FULL_PREENTRY"])
            assertEquals(1,study.counts["ARCHIVE_CURRENT"])
            assertEquals(1,study.counts["FUNDING"])
            assertEquals(1,study.counts["LEGACY_MODEL"])
            assertEquals(5,study.issues.size)
            assertEquals(1,study.fit.validation)
            assertEquals(0,study.fit.training)
            assertEquals(0,ledger.analyticsProgress(System.currentTimeMillis()+1000)[Setup.BREAKOUT.name]!!.single().verified)
            val before=ledger.preEntryStudies(System.currentTimeMillis()+1000,evaluate=false)[Setup.BREAKOUT.name]!!.single()
            assertEquals(0L,before.evaluated)
            assertEquals(0,before.sample)
            val now=System.currentTimeMillis()+1000
            assertEquals(1,ledger.refreshPreEntryFits(now))
            ledger.close();ledger=SqlLedger(context,name)
            val saved=ledger.preEntryStudies(now+1,evaluate=false)[Setup.BREAKOUT.name]!!.single()
            assertEquals(now,saved.evaluated)
            assertEquals(1,saved.sample)
            assertEquals(study.fit,saved.fit)
            assertEquals(ledger.verifiedWorkingSequence(),saved.sourceSeq)
            assertNull(ledger.quality(good)!!.score)
        }finally{ledger.close();SQLiteDatabase.deleteDatabase(file)}
    }
    @Test fun adaptiveSnapshotKeepsBaselineWhenTrainingIsUnavailable(){
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val name="integration-adaptive-quality.db";val file=context.getDatabasePath(name)
        SQLiteDatabase.deleteDatabase(file)
        var ledger=SqlLedger(context,name)
        try{
            val c=Candidate("book:adaptive",SignalKey("BTCUSDT",60_000,Setup.BREAKOUT,Phase.RANGE,Side.LONG),100,100.0,90.0,listOf(110.0,120.0,130.0))
            ForecastCoordinator(ledger).register(c)
            val q=ForecastQuality(200,listOf(80.0,70.0,60.0,50.0,90.0,40.0),20)
            ledger.trackingTransaction{saveQuality(c.id,q)}
            val snapshot=checkNotNull(ledger.adaptiveQuality(c.id))
            assertEquals(AdaptiveReason.NOT_ENOUGH,snapshot.reason)
            assertFalse(snapshot.accepted)
            assertEquals(DeploymentStage.BASELINE,snapshot.deployment?.stage)
            assertEquals(snapshot.baseline,checkNotNull(snapshot.deployment).score,0.000001)
            assertEquals(q.score!!,snapshot.baseline,0.000001)
            assertEquals(snapshot.baseline,snapshot.adjusted,0.000001)
            ledger.close();ledger=SqlLedger(context,name)
            assertEquals(snapshot,ledger.adaptiveQuality(c.id))
            assertEquals(snapshot,ledger.adaptiveOverview()[Setup.BREAKOUT.name])
            val progress=ledger.analyticsProgress(1000)[Setup.BREAKOUT.name]!!.single()
            assertEquals(1,progress.measured)
            assertEquals(1,progress.complete)
            assertEquals(0,progress.verified)
            assertEquals(AdaptiveReason.NOT_ENOUGH,progress.fit.reason)
            assertTrue(ledger.adaptiveForward(0).isEmpty())
        }finally{ledger.close();SQLiteDatabase.deleteDatabase(file)}
    }
    @Test fun qualityAndStructuralTrialPersistWithoutTradingSideEffects(){
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val name="integration-quality.db";val file=context.getDatabasePath(name)
        SQLiteDatabase.deleteDatabase(file)
        var ledger=SqlLedger(context,name)
        try{
            val c=Candidate("book:quality-test",SignalKey("BTCUSDT",60_000,Setup.BREAKOUT,Phase.RANGE,Side.LONG),100,100.0,90.0,listOf(110.0,120.0,130.0))
            val alt=c.copy(targets=listOf(107.5,115.5,123.5))
            val tracker=ForecastTracker(ledger)
            val quality=ForecastQuality(200,listOf(80.0,70.0,null,60.0,90.0,null))
            assertNotNull(tracker.publish(c,200,quality,alt))
            assertNull(tracker.publish(c,201,quality,alt))
            assertEquals(quality,ledger.quality(c.id))
            assertNull(ledger.adaptiveQuality(c.id))
            val initial=checkNotNull(ledger.qualityContext(c.id,"INITIAL"))
            tracker.refreshQuality("BTCUSDT",201){quality.copy(measured=201,parts=listOf(80.0,70.0,65.0,60.0,90.0,null),liquidityDetail="test")}
            assertEquals(initial,ledger.qualityContext(c.id,"INITIAL"))
            assertEquals(65.0,checkNotNull(ledger.qualityContext(c.id,"CURRENT")).parts[2]!!,0.00001)
            assertEquals(alt.targets,ledger.structuralTrial(c.id)?.targets)
            tracker.onTrade("BTCUSDT",MarketTrade(1,201,100.0,1.0,false))
            tracker.refreshQuality("BTCUSDT",202){quality.copy(measured=202)}
            assertEquals(201L,checkNotNull(ledger.qualityContext(c.id,"CURRENT")).measured)
            tracker.onTrade("BTCUSDT",MarketTrade(2,202,124.0,1.0,false))
            assertEquals("TARGETS",ledger.structuralTrial(c.id)?.status)
            assertEquals(0,ledger.structuralStats(0).single().paired)
            tracker.onTrade("BTCUSDT",MarketTrade(3,203,89.0,1.0,false))
            val pair=ledger.structuralStats(0).single()
            assertEquals(1,pair.paired)
            assertNotNull(pair.baseline)
            assertNotNull(pair.alternative)
            assertEquals(0,ledger.qualityStats(0).single().results)
            val c2=c.copy(id="book:quality-gap",time=300)
            assertNotNull(tracker.publish(c2,400,quality.copy(measured=400),alt.copy(id=c2.id,time=300)))
            tracker.gap(500,"BTCUSDT")
            assertEquals("UNVERIFIED",ledger.structuralTrial(c2.id)?.status)
            ledger.close();ledger=SqlLedger(context,name)
            assertEquals(1,ledger.structuralStats(0).single().paired)
            assertEquals(1,ledger.structuralStats(0).single().unverified)
            assertEquals(quality,ledger.quality(c.id))
        }finally{ledger.close();SQLiteDatabase.deleteDatabase(file)}
    }
    @Test fun liveCycleLegacyMigrationKeepsOnlyKnownRevision(){
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val name="integration-live-cycle-migration.db";val file=context.getDatabasePath(name)
        SQLiteDatabase.deleteDatabase(file)
        fun d(v:String)=v.toBigDecimal()
        val rules=VirtualSymbolRules(d("0.1"),d("0.1"),d("100000"),d("0.1"),d("0.1"),d("100"),d("0.1"),d("0.1"),d("100"),d("5"))
        val p=LiveOrderPlan("book:migration","BTCUSDT","BUY",d("100"),d("90"),listOf(d("1"),d("1"),d("1")),listOf(d("110"),d("120"),d("130")),1,d("0.0005"))
        val account="a".repeat(64)
        val state=LiveCycleState(p,LiveIntentIdentity.forSignal(account,p.signal),rules)
        val original=LiveCycleRecord(account,"MANUAL",0,state)
        try{
            LiveCycleDb(context,name).use{db->
                assertTrue(db.prepare(original,1000))
                val pending=LiveCycle.decide(state,LiveCycleEvidence(1000,d("0"),true,openOwned=emptySet()),true).next
                assertTrue(db.commit(original,pending))
            }
            SQLiteDatabase.openDatabase(file.absolutePath,null,SQLiteDatabase.OPEN_READWRITE).use{db->
                db.execSQL("DROP TABLE cycle_revisions")
                db.version=2
            }
            LiveCycleDb(context,name).use{db->
                val migrated=checkNotNull(db.get(account,p.signal))
                assertEquals(1L,migrated.revision)
                assertEquals(LiveCyclePhase.ENTRY_PENDING,migrated.state.phase)
                val row=db.revisions(account,p.signal).single()
                assertEquals(1L,row.revision)
                assertEquals(migrated.state,row.state)
                assertEquals(3,db.readableDatabase.version)
                assertFalse(db.prepare(original,2000))
                assertEquals(1,db.revisions(account,p.signal).size)
            }
        }finally{SQLiteDatabase.deleteDatabase(file)}
    }
    @Test fun liveCycleCompareAndSetSurvivesReopen(){
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val name="integration-live-cycle.db";val file=context.getDatabasePath(name)
        SQLiteDatabase.deleteDatabase(file)
        fun d(v:String)=v.toBigDecimal()
        val rules=VirtualSymbolRules(d("0.1"),d("0.1"),d("100000"),d("0.1"),d("0.1"),d("100"),d("0.1"),d("0.1"),d("100"),d("5"))
        val p=LiveOrderPlan("book:integration","BTCUSDT","BUY",d("100"),d("90"),listOf(d("1"),d("1"),d("1")),listOf(d("110"),d("120"),d("130")),1,d("0.0005"))
        val account="a".repeat(64)
        val state=LiveCycleState(p,LiveIntentIdentity.forSignal(account,p.signal),rules)
        val original=LiveCycleRecord(account,"MANUAL",0,state)
        try{
            LiveCycleDb(context,name).use{db->
                assertTrue(db.prepare(original,1000))
                assertFalse(db.prepare(original,1001))
                assertEquals(original,db.get(account,p.signal))
                val pending=LiveCycle.decide(state,LiveCycleEvidence(1000,d("0"),true,openOwned=emptySet()),true).next
                assertTrue(db.commit(original,pending))
                assertFalse(db.commit(original,pending))
                assertEquals(listOf(0L,1L),db.revisions(account,p.signal).map{it.revision})
            }
            LiveCycleDb(context,name).use{db->
                val current=checkNotNull(db.get(account,p.signal))
                assertEquals(1L,current.revision)
                val journal=db.revisions(account,p.signal)
                assertEquals(listOf(0L,1L),journal.map{it.revision})
                assertEquals(original.state,journal.first().state)
                assertEquals(current.state,journal.last().state)
                assertTrue(db.revisions("b".repeat(64),p.signal).isEmpty())
                assertEquals(LiveCyclePhase.ENTRY_PENDING,current.state.phase)
                assertEquals(LiveCommandKind.LOOKUP_ENTRY,LiveCycle.decide(current.state,LiveCycleEvidence(2000,d("0"),true),true).command?.kind)
                assertNull(db.get("b".repeat(64),p.signal))
                assertFalse(db.commit(original,state))
            }
        }finally{SQLiteDatabase.deleteDatabase(file)}
    }
    @Test fun virtualTargetPlanPersists(){
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val name="integration-target-plan.db";val file=context.getDatabasePath(name)
        SQLiteDatabase.deleteDatabase(file)
        var ledger=SqlLedger(context,name)
        try{
            val c=Candidate("book:plan",SignalKey("BTCUSDT",60000,Setup.BREAKOUT,Phase.RANGE,Side.LONG),100,100.0,90.0,listOf(110.0,120.0,130.0))
            ForecastCoordinator(ledger).register(c)
            val p=PaperPosition(c.id,c.key.asset,Side.LONG,200,100.0,3.0,0.0005,targetPlan=listOf(1.0,2.0))
            ledger.trackingTransaction{(this as PaperTransaction).savePaperPosition(p)}
            ledger.trackingTransaction{
                val tx=this as VirtualEvidenceTransaction
                val b=BookSnapshot(1,300,listOf(Level(110.0,0.5)),listOf(Level(110.1,1.0)))
                tx.savePaperPosition(BookExecution.advance(p,c,b,300){tx.appendVirtualFill(p.id,it)})
            }
            ledger.close();ledger=SqlLedger(context,name)
            val actual=ledger.trackingTransaction{(this as PaperTransaction).paperPosition(c.id)!!}
            assertEquals(listOf(1.0,2.0),actual.targetPlan)
            assertEquals(0,actual.stopStage)
            assertEquals(0,actual.hits)
            assertEquals(2.5,actual.remaining,0.000001)
        }finally{ledger.close();SQLiteDatabase.deleteDatabase(file)}
    }
    @Test fun virtualFundingAtomicAndIdempotent(){
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val name="integration-funding.db";val file=context.getDatabasePath(name)
        SQLiteDatabase.deleteDatabase(file)
        val ledger=SqlLedger(context,name)
        try{
            val c=Candidate("book:funding",SignalKey("BTCUSDT",60000,Setup.BREAKOUT,Phase.RANGE,Side.LONG),10000,100.0,90.0,listOf(110.0,120.0,130.0))
            ForecastCoordinator(ledger).register(c)
            val p=PaperPosition(c.id,c.key.asset,Side.LONG,20000,100.0,3.0,0.0005)
            ledger.trackingTransaction{
                val tx=this as VirtualEvidenceTransaction
                tx.savePaperPosition(p)
                val b=BookSnapshot(1,40000,listOf(Level(110.0,1.0)),listOf(Level(110.1,1.0)))
                val next=BookExecution.advance(p,c,b,40000){tx.appendVirtualFill(p.id,it)}
                tx.savePaperPosition(next)
                val stop=BookSnapshot(2,80000,listOf(Level(99.0,2.0)),listOf(Level(99.1,2.0)))
                tx.savePaperPosition(BookExecution.advance(next,c,stop,80000){tx.appendVirtualFill(p.id,it)})
            }
            val before=PaperManager(ledger).snapshot().first.balance
            assertEquals(0,FilterManager(ledger).rows().single().total)
            val job=checkNotNull(ledger.nextFundingJob(500000))
            val rates=listOf(FundingRateRow(60000,0.001,100.0))
            ledger.settleFunding(job,rates,500000)
            assertEquals(before-0.2,PaperManager(ledger).snapshot().first.balance,0.000001)
            assertEquals(1,FilterManager(ledger).rows().single().total)
            val history=StatisticsManager(ledger).executionHistory(listOf(c.id)).getValue(c.id)
            assertEquals("VERIFIED",history.state)
            val closed=ledger.trackingTransaction{(this as PaperTransaction).paperPosition(c.id)!!}
            assertEquals(closed.realized,VirtualFundingMath.reconciledNet(closed,history),0.000001)
            assertEquals(0 to 1,ledger.executionEvidenceCounts())
            ledger.settleFunding(job,rates,600000)
            assertEquals(before-0.2,PaperManager(ledger).snapshot().first.balance,0.000001)
            assertNull(ledger.nextFundingJob(600000))
        }finally{ledger.close();SQLiteDatabase.deleteDatabase(file)}
    }
    @Test fun ambiguousFundingTerminatesWithoutInventedProfit(){
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val name="integration-funding-uncertain.db";val file=context.getDatabasePath(name)
        SQLiteDatabase.deleteDatabase(file)
        val ledger=SqlLedger(context,name)
        try{
            val c=Candidate("book:uncertain-funding",SignalKey("BTCUSDT",60000,Setup.BREAKOUT,Phase.RANGE,Side.LONG),10000,100.0,90.0,listOf(110.0,120.0,130.0))
            ForecastCoordinator(ledger).register(c)
            val p=PaperPosition(c.id,c.key.asset,Side.LONG,20000,100.0,1.0,.0005,targetPlan=listOf(1.0))
            ledger.trackingTransaction{
                val tx=this as VirtualEvidenceTransaction
                tx.savePaperPosition(p)
                val b=BookSnapshot(1,40000,listOf(Level(110.0,1.0)),listOf(Level(110.1,1.0)))
                tx.savePaperPosition(BookExecution.advance(p,c,b,40000){tx.appendVirtualFill(p.id,it)})
            }
            val manager=PaperManager(ledger)
            val before=manager.snapshot().first.balance
            val job=checkNotNull(ledger.nextFundingJob(500000))
            ledger.fundingFailure(job,500000,"HTTP temporary")
            assertNull(ledger.nextFundingJob(510000))
            val retry=checkNotNull(ledger.nextFundingJob(600000))
            ledger.settleFunding(retry,listOf(FundingRateRow(40000,0.001,110.0)),600000)
            val history=StatisticsManager(ledger).executionHistory(listOf(c.id)).getValue(c.id)
            assertEquals("UNVERIFIED",history.state)
            assertNull(history.funding)
            assertEquals(before,manager.snapshot().first.balance,0.000001)
            assertEquals(0,FilterManager(ledger).rows().single().total)
            assertNull(ledger.nextFundingJob(800000))
            assertFalse(manager.cycle().settled)
            manager.configureAutoWithdrawal(AutoWithdrawal(true,1.0,1.0))
            assertFalse(manager.tryAutoWithdrawal())
            manager.withdraw(1.0)
            assertEquals(before-1.0,manager.snapshot().first.balance,0.000001)
            assertFalse(manager.cycle().settled)
        }finally{ledger.close();SQLiteDatabase.deleteDatabase(file)}
    }
    @Test fun virtualGateUsesOnlyFinancialSettlementsAndIsolatedShadow(){
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val name="integration-virtual-gate.db";val file=context.getDatabasePath(name)
        SQLiteDatabase.deleteDatabase(file)
        val ledger=SqlLedger(context,name)
        try{
            val coordinator=ForecastCoordinator(ledger);val manager=FilterManager(ledger)
            val k=SignalKey("BTCUSDT",60000,Setup.BREAKOUT,Phase.RANGE,Side.LONG)
            fun candidate(n:Int)=Candidate("book:gate-"+n,k,n*100L,100.0,90.0,listOf(110.0,120.0,130.0))
            fun close(c:Candidate,net:Double,reason:String="STOP")=PaperPosition(c.id,k.asset,k.side,c.time+1,100.0,1.0,0.0005,remaining=0.0,realized=net,status=PaperStatus.CLOSED,endedAt=c.time+2,exit=90.0,closeReason=reason)
            fun execute(c:Candidate,shadow:Boolean){
                val p=PaperPosition(c.id,k.asset,k.side,c.time+1,100.0,1.0,.0005,targetPlan=listOf(1.0))
                ledger.trackingTransaction{
                    val tx=this as VirtualEvidenceTransaction
                    if(shadow)tx.saveShadowPosition(p)else tx.savePaperPosition(p)
                    val quote=if(shadow)110.0 else 90.0
                    val b=BookSnapshot(c.time+2,c.time+2,listOf(Level(quote,1.0)),listOf(Level(quote+.1,1.0)))
                    val next=BookExecution.advance(p,c,b,c.time+2){tx.appendVirtualFill(p.id,it)}
                    if(shadow)tx.saveShadowPosition(next)else tx.savePaperPosition(next)
                }
                val job=checkNotNull(ledger.nextFundingJob(System.currentTimeMillis()+600_000))
                assertEquals(c.id,job.position.id)
                ledger.settleFunding(job,emptyList(),System.currentTimeMillis()+600_000)
                ledger.settleFunding(job,emptyList(),System.currentTimeMillis()+600_001)
            }
            manager.configure(FilterPolicy(FilterConfig(minBlockMs=0)))
            for(n in 1..3){val c=candidate(n);assertEquals(OutcomeMode.WORKING,coordinator.register(c).route);coordinator.settle(c.id,c.time+2,-1.0)}
            assertEquals(Gate.ACTIVE,coordinator.state(k).gate)
            for(n in 4..6){
                val c=candidate(n);coordinator.register(c)
                execute(c,false)
            }
            assertEquals(Gate.BLOCKED,coordinator.state(k).gate)
            assertEquals(3,manager.rows().single().total)
            val balance=PaperManager(ledger).snapshot().first.balance
            for(n in 7..9){
                val c=candidate(n);assertEquals(OutcomeMode.SHADOW,coordinator.register(c).route)
                execute(c,true)
            }
            assertEquals(balance,PaperManager(ledger).snapshot().first.balance,0.000001)
            assertEquals(Gate.ACTIVE,coordinator.state(k).gate)
            val bad=candidate(10);coordinator.register(bad)
            ledger.trackingTransaction{(this as VirtualEvidenceTransaction).savePaperPosition(close(bad,-1.0,"BOOK_RECOVERY_GAP_RECOVERY"))}
            assertEquals(6,manager.rows().single().total)
            manager.reset(k);assertEquals(Gate.ACTIVE,coordinator.state(k).gate)
            assertEquals(6,manager.rows().single().total)
        }finally{ledger.close();SQLiteDatabase.deleteDatabase(file)}
    }
    @Test fun virtualRetryAuditTransitionsAndRepairsLegacyRows(){
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val name="integration-entry-audit-"+java.util.UUID.randomUUID()+".db"
        val file=context.getDatabasePath(name)
        var ledger=SqlLedger(context,name)
        val now=System.currentTimeMillis()
        fun candidate(id:String)=Candidate("book:"+id,SignalKey("BTCUSDT",60_000,Setup.BREAKOUT,Phase.RANGE,Side.LONG),now-90_000L,100.0,90.0,listOf(110.0,120.0,130.0))
        try{
            fun seed(id:String,hits:Int=0,entered:Long=now-60_000L):TrackedForecast{
                val c=candidate(id)
                val stored=ForecastCoordinator(ledger).register(c)
                val f=ForecastLifecycle().start(stored,now-80_000L).copy(status=ForecastStatus.ACTIVE,enteredAt=entered,entry=100.0,hits=hits)
                ledger.trackingTransaction{saveTracked(f);saveVirtualEntry(c.id,VirtualEntryResult.WAITING_RETRY)}
                return f
            }
            val expired=seed("expiry")
            ledger.trackingTransaction{
                saveVirtualEntry(expired.candidate.id,VirtualEntryResult.RETRY_EXPIRED)
                assertEquals(VirtualEntryResult.RETRY_EXPIRED,virtualEntry(expired.candidate.id))
                saveVirtualEntry(expired.candidate.id,VirtualEntryResult.WAITING_RETRY)
                saveVirtualEntry(expired.candidate.id,VirtualEntryResult.OPENED)
                assertEquals(VirtualEntryResult.RETRY_EXPIRED,virtualEntry(expired.candidate.id))
            }
            val missed=seed("legacy-hit",2)
            val old=seed("legacy-timeout")
            val opened=seed("legacy-filled",1)
            val pending=seed("valid-wait",entered=now)
            ledger.trackingTransaction{
                (this as PaperTransaction).savePaperPosition(PaperPosition(opened.candidate.id,"BTCUSDT",Side.LONG,now-59_000L,100.0,0.3,.0005,targetPlan=listOf(0.1,0.1,0.1)))
                assertEquals(VirtualEntryResult.WAITING_RETRY,virtualEntry(opened.candidate.id))
            }
            ledger.close()
            ledger=SqlLedger(context,name)
            ledger.trackingTransaction{
                assertEquals(VirtualEntryResult.RETRY_CANCELLED,virtualEntry(missed.candidate.id))
                assertEquals(VirtualEntryResult.RETRY_EXPIRED,virtualEntry(old.candidate.id))
                assertEquals(VirtualEntryResult.OPENED,virtualEntry(opened.candidate.id))
                assertEquals(VirtualEntryResult.WAITING_RETRY,virtualEntry(pending.candidate.id))
                assertNotNull((this as PaperTransaction).paperPosition(opened.candidate.id))
                assertNull(paperPosition(missed.candidate.id))
                assertNull(paperPosition(old.candidate.id))
            }
        }finally{ledger.close();SQLiteDatabase.deleteDatabase(file)}
    }
    @Test fun adoptedDemoCycleSurvivesRestartAndDisarming(){
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val name="integration-demo-handoff-"+java.util.UUID.randomUUID().toString()
        val prefs=context.getSharedPreferences(name,android.content.Context.MODE_PRIVATE)
        try{
            val store=DemoAutoStore(context,name)
            assertFalse(store.handoffEnabled())
            assertFalse(store.enabled())
            store.enableHandoff(true)
            assertTrue(store.handoffEnabled())
            assertFalse(store.enabled())
            val cycle=org.json.JSONObject().put("adopted",true).put("phase","NEED_STOP")
                .put("marketSource","DEMO").put("signal","test:adopted").put("symbol","BTCUSDT")
                .put("account","a".repeat(64)).put("base","ta-"+"b".repeat(26))
                .put("entryOrderId","123456").put("entryExchangeTime",100L)
                .put("qty","0.125").put("filled","0.125").put("avgPrice","100.25")
            val wrong=org.json.JSONObject(cycle.toString()).put("phase","ENTRY_PENDING")
            assertTrue(runCatching{store.begin(wrong,200L)}.isFailure)
            assertTrue(store.states().isEmpty())
            store.begin(cycle,200L)
            val reopened=DemoAutoStore(context,name)
            assertTrue(reopened.active())
            assertEquals("NEED_STOP",reopened.activeStates().single().getString("phase"))
            assertEquals("123456",reopened.activeStates().single().getString("entryOrderId"))
            reopened.enable(false)
            reopened.enableHandoff(false)
            val restored=DemoAutoStore(context,name)
            assertFalse(restored.enabled())
            assertFalse(restored.handoffEnabled())
            assertTrue(restored.active())
            assertEquals(cycle.toString(),restored.activeStates().single().toString())
            assertTrue(runCatching{restored.begin(cycle,201L)}.isFailure)
            assertEquals(1,restored.activeStates().size)
        }finally{prefs.edit().clear().commit()}
    }
    @Test fun demoRiskMigrationAndIndependence(){
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val name="integration-demo-risk"
        val prefs=context.getSharedPreferences(name,android.content.Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        try{
            var virtual=RiskPolicy(maxNotional=125.0,riskPercent=2.0,dailyLoss=35.0,maxPositions=8,breakEven=false,leverage=12)
            val store=DemoRiskStore(context,{virtual},name)
            assertEquals(virtual.copy(maxPositions=3,breakEven=true,minNetRR=DEFAULT_MIN_NET_RR),store.read())
            virtual=RiskPolicy(leverage=3)
            assertEquals(12,store.read().leverage)
            val saved=store.read().copy(leverage=20,maxNotional=30.5,riskPercent=0.5,dailyLoss=12.0,maxPositions=2,breakEven=true,targetCount=2,sizing=PositionSizing.FIXED_MARGIN,minNetRR=2.0)
            store.save(saved)
            assertEquals(saved.copy(minNetRR=0.0),DemoRiskStore(context,{virtual},name).read())
            assertEquals(3,virtual.leverage)
        }finally{prefs.edit().clear().commit()}
    }
    @Test fun walletPersistenceOutboxAndBackup(){
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        // Isolated test database: never operate on the user database.
        val dbName="integration-test-trading.db"
        val dbFile=context.getDatabasePath(dbName)
        SQLiteDatabase.deleteDatabase(dbFile)
        val copy=File.createTempFile("backup-integration-",".db",context.cacheDir)
        var ledger=SqlLedger(context,dbName)
        try{
            val paper=PaperManager(ledger)
            paper.newAccount(100.0);paper.deposit(50.0)
            assertEquals(150.0,paper.snapshot().first.balance,0.000001)
            paper.configureRisk(RiskPolicy(leverage=75,targetCount=2))
            val tracker=ForecastTracker(ledger)
            tracker.configureAssets(setOf("BTCUSDT","ETHUSDT"))
            fun candidate(asset:String,id:String)=Candidate(id,SignalKey(asset,60000,Setup.BREAKOUT,Phase.RANGE,Side.LONG),100,100.0,90.0,listOf(110.0,120.0,130.0))
            tracker.publish(candidate("BTCUSDT","btc"),200)
            tracker.publish(candidate("ETHUSDT","eth"),200)
            assertEquals(2,ledger.pendingEvents().size)
            tracker.gap(300,"BTCUSDT")
            assertEquals(ForecastStatus.UNVERIFIED,ledger.trackingTransaction{tracked("btc")!!.status})
            assertEquals(ForecastStatus.WAITING,ledger.trackingTransaction{tracked("eth")!!.status})
            val first=ledger.pendingEvents().first();ledger.markEventHandled(first.seq)
            assertFalse(ledger.pendingEvents().any{it.seq==first.seq})
            ledger.snapshotTo(copy)
            SQLiteDatabase.openDatabase(copy.absolutePath,null,SQLiteDatabase.OPEN_READONLY).use{db->
                assertEquals(28,db.version)
                db.rawQuery("SELECT COUNT(*) FROM virtual_deposit",null).use{c->assertTrue(c.moveToFirst());assertEquals(1,c.getInt(0))}
            }
            ledger.close();ledger=SqlLedger(context,dbName)
            assertEquals(150.0,PaperManager(ledger).snapshot().first.balance,0.000001)
            assertEquals(75,PaperManager(ledger).risk().leverage)
            assertEquals(2,PaperManager(ledger).risk().targetCount)
            ForecastTracker(ledger).gap(400)
            assertEquals(ForecastStatus.UNVERIFIED,ledger.trackingTransaction{tracked("eth")!!.status})
        }finally{ledger.close();copy.delete();SQLiteDatabase.deleteDatabase(dbFile)}
    }
    @Test fun restoreSnapshotReplacesAccountAndDisablesAutoEntry(){
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val name="integration-restore.db";val file=context.getDatabasePath(name)
        SQLiteDatabase.deleteDatabase(file)
        val copy=File.createTempFile("restore-test-",".db",context.cacheDir)
        val ledger=SqlLedger(context,name)
        try{
            val manager=PaperManager(ledger)
            manager.newAccount(100.0);manager.deposit(25.0);manager.configureRisk(RiskPolicy(leverage=17,targetCount=1,maxNotional=50.0,sizing=PositionSizing.AMOUNT,minNetRR=3.0,maxTradeLoss=2.5))
            // A pre-upgrade saved threshold must not be reactivated by backup restoration.
            ledger.writableDatabase.execSQL("INSERT OR REPLACE INTO risk_net_rr(id,minimum) VALUES(1,5.0)")
            assertEquals(0.0,manager.risk().minNetRR,0.0)
            manager.setEnabled(true);ledger.snapshotTo(copy)
            manager.deposit(500.0)
            assertEquals(625.0,manager.snapshot().first.balance,0.000001)
            ledger.restoreSnapshot(copy,setOf("BTCUSDT"))
            assertEquals(125.0,manager.snapshot().first.balance,0.000001)
            assertEquals(17,manager.risk().leverage)
            assertEquals(PositionSizing.AMOUNT,manager.risk().sizing)
            assertEquals(0.0,manager.risk().minNetRR,0.0)
            assertEquals(2.5,manager.risk().maxTradeLoss,0.0)
            assertEquals(50.0,manager.risk().maxNotional,0.00001)
            assertEquals(1,manager.risk().targetCount)
            assertFalse(manager.snapshot().third)
            manager.deposit(1.0)
            try{ledger.restoreSnapshot(copy,setOf("BTCUSDT")){error("test rollback")};fail("Expected rollback")}catch(_:IllegalStateException){}
            assertEquals(126.0,manager.snapshot().first.balance,0.000001)
        }finally{ledger.close();copy.delete();SQLiteDatabase.deleteDatabase(file)}
    }
    @Test fun migrationFromSixPreservesWalletAndAddsOutbox(){
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val name="integration-migration.db"
        val file=context.getDatabasePath(name)
        SQLiteDatabase.deleteDatabase(file)
        var ledger=SqlLedger(context,name)
        try{
            PaperManager(ledger).newAccount(100.0)
            PaperManager(ledger).deposit(25.0)
            PaperManager(ledger).configureRisk(RiskPolicy(leverage=12))
            ledger.close()
            // Reconstruct the exact v6 schema from v7 (only event table, index, triggers were added).
            SQLiteDatabase.openDatabase(file.absolutePath,null,SQLiteDatabase.OPEN_READWRITE).use{db->
                val names=db.rawQuery("SELECT name FROM sqlite_master WHERE type='trigger' AND name LIKE 'event_%'",null).use{c->buildList{while(c.moveToNext())add(c.getString(0))}}
                names.forEach{db.execSQL("DROP TRIGGER "+it)}
                db.execSQL("DROP TRIGGER execution_epoch_new")
                db.execSQL("DROP TRIGGER execution_profile_epoch_new")
                db.execSQL("DROP VIEW current_virtual_result")
                db.execSQL("DROP TABLE execution_profile_epoch")
                db.execSQL("DROP TABLE execution_epoch")
                db.execSQL("DROP TABLE quality_entry_decision")
                db.execSQL("DROP TABLE quality_entry_policy")
                db.execSQL("DROP TABLE virtual_auto_withdrawal")
                db.execSQL("DROP TABLE virtual_withdrawal")
                db.execSQL("DROP TABLE risk_trade_loss")
                db.execSQL("DROP TABLE risk_net_rr")
                db.execSQL("DROP TABLE risk_amount_mode")
                db.execSQL("DROP TABLE risk_sizing")
                db.execSQL("DROP TABLE preentry_score")
                db.execSQL("DROP TABLE preentry_profile")
                db.execSQL("DROP TABLE preentry_fit")
                db.execSQL("DROP TABLE monitor_event")
                db.execSQL("DROP TABLE virtual_entry_audit")
                db.execSQL("DROP TABLE risk_target_count")
                db.execSQL("DROP TABLE forecast_quality")
                db.execSQL("DROP TABLE structural_trial")
                db.execSQL("DROP TABLE stop_trial")
                db.execSQL("DROP TABLE quality_context")
                db.execSQL("DROP TABLE adaptive_deployment")
                db.execSQL("DROP TABLE adaptive_quality")
                db.execSQL("DROP TABLE execution_pair")
                db.execSQL("DROP TABLE virtual_target_plan")
                db.execSQL("DROP TABLE virtual_funding_charge")
                db.execSQL("DROP TABLE virtual_fill")
                db.execSQL("DROP TABLE virtual_funding_state")
                db.execSQL("DROP TABLE virtual_filter_result")
                db.execSQL("DROP TABLE shadow_position")
                db.version=6
            }
            ledger=SqlLedger(context,name)
            val manager=PaperManager(ledger)
            assertEquals(125.0,manager.snapshot().first.balance,0.000001)
            assertEquals(12,manager.risk().leverage)
            assertEquals(DEFAULT_MIN_NET_RR,manager.risk().minNetRR,0.0)
            assertTrue(ledger.pendingEvents().isEmpty())
            val tracker=ForecastTracker(ledger)
            val key=SignalKey("BTCUSDT",60000,Setup.BREAKOUT,Phase.RANGE,Side.LONG)
            FilterManager(ledger).disable(key,true)
            val f=tracker.publish(Candidate("shadow",key,100,100.0,90.0,listOf(110.0,120.0,130.0)),200)
            assertEquals(OutcomeMode.SHADOW,f!!.stored.route)
            assertTrue(ledger.pendingEvents().isEmpty())
        }finally{ledger.close();SQLiteDatabase.deleteDatabase(file)}
    }
}
