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
            paper.configureRisk(RiskPolicy(leverage=20))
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
                assertEquals(7,db.version)
                db.rawQuery("SELECT COUNT(*) FROM virtual_deposit",null).use{c->assertTrue(c.moveToFirst());assertEquals(1,c.getInt(0))}
            }
            ledger.close();ledger=SqlLedger(context,dbName)
            assertEquals(150.0,PaperManager(ledger).snapshot().first.balance,0.000001)
            assertEquals(20,PaperManager(ledger).risk().leverage)
            ForecastTracker(ledger).gap(400)
            assertEquals(ForecastStatus.UNVERIFIED,ledger.trackingTransaction{tracked("eth")!!.status})
        }finally{ledger.close();copy.delete();SQLiteDatabase.deleteDatabase(dbFile)}
    }
}
