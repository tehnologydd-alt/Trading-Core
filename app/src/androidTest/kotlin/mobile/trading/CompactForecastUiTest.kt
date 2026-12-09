package mobile.trading

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import core.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.Assert.*

@RunWith(AndroidJUnit4::class)
class CompactForecastUiTest {
    @get:Rule val compose=createComposeRule()

    @Test fun twoForecastSummariesFitAndOpenDetails(){
        val first=Candidate("book:compact-first",SignalKey("SOLUSDT",60000,Setup.BREAKOUT,Phase.RANGE,Side.LONG),100,62.0,61.0,listOf(62.64,63.15,64.0))
        val second=Candidate("book:compact-second",SignalKey("BTCUSDT",60000,Setup.REVERSAL,Phase.RANGE,Side.SHORT),100,48000.0,48500.0,listOf(47500.0,47000.0,46500.0))
        val a=TrackedForecast(StoredForecast(first,OutcomeMode.WORKING),200,ForecastStatus.ACTIVE,202,62.0,1)
        val b=TrackedForecast(StoredForecast(second,OutcomeMode.WORKING),200)
        val p=PaperPosition(first.id,"SOLUSDT",Side.LONG,202,62.0,1.0,0.0005)
        val e=ForecastExecution(p,null,emptyList(),qualityDecision=EntryQualityDecision(70,200L,60,80))
        val other=ForecastExecution(null,null,emptyList(),compactQuality=CompactQuality(59,false))
        var opened=""
        compose.setContent{
            CoreDesignTheme{
                Column(Modifier.width(320.dp).height(380.dp).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)){
                    CompactForecastCard(a,e,203){opened=first.id}
                    CompactForecastCard(b,other,203){opened=second.id}
                }
            }
        }
        val one=compose.onNodeWithTag("forecast-"+first.id)
        val two=compose.onNodeWithTag("forecast-"+second.id)
        one.assertIsDisplayed();two.assertIsDisplayed()
        assertTrue(two.getUnclippedBoundsInRoot().bottom-one.getUnclippedBoundsInRoot().top<=380.dp)
        compose.onNodeWithText("Открыта").assertIsDisplayed()
        compose.onNodeWithText("Авто: отказ").assertIsDisplayed()
        two.performClick()
        compose.runOnIdle{assertEquals(second.id,opened)}
    }
}
