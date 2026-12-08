package mobile.trading

import android.content.Context
import core.RiskPolicy
import core.PositionSizing
import core.DEFAULT_MIN_NET_RR
import org.json.JSONObject

/** Independent DEMO policy. Copy the previous effective Virtual policy on first use. */
internal class DemoRiskStore(context:Context,private val initial:()->RiskPolicy,preferencesName:String="demo_risk_v1"){
    private val prefs=context.applicationContext.getSharedPreferences(preferencesName,Context.MODE_PRIVATE)
    companion object { private val lock=Any() }
    private fun readStored():RiskPolicy?=prefs.getString("policy",null)?.let{raw->
        val j=JSONObject(raw)
        RiskPolicy(j.getDouble("margin"),j.getDouble("riskPercent"),j.getDouble("dailyLoss"),j.getInt("maxPositions"),true,j.getInt("leverage"),j.optInt("targetCount",0),PositionSizing.valueOf(j.optString("sizing","RISK")),j.optDouble("minNetRR",DEFAULT_MIN_NET_RR).coerceAtLeast(DEFAULT_MIN_NET_RR),j.optDouble("maxTradeLoss",0.0)).also{require(it.maxPositions in 1..3)}
    }
    private fun write(p:RiskPolicy){
        require(p.maxPositions in 1..3)
        val j=JSONObject().put("margin",p.maxNotional).put("riskPercent",p.riskPercent).put("dailyLoss",p.dailyLoss).put("maxPositions",p.maxPositions).put("breakEven",p.breakEven).put("leverage",p.leverage).put("targetCount",p.targetCount).put("sizing",p.sizing.name).put("minNetRR",p.minNetRR.coerceAtLeast(DEFAULT_MIN_NET_RR)).put("maxTradeLoss",p.maxTradeLoss)
        check(prefs.edit().putString("policy",j.toString()).commit()){"Не удалось сохранить настройки DEMO"}
    }
    fun read():RiskPolicy=synchronized(lock){
        readStored()?:initial().let{it.copy(maxPositions=it.maxPositions.coerceIn(1,3),breakEven=true,minNetRR=it.minNetRR.coerceAtLeast(DEFAULT_MIN_NET_RR),sizing=if(it.sizing==PositionSizing.AMOUNT)PositionSizing.FIXED_MARGIN else it.sizing)}.also{write(it)}
    }
    // Serialize user policy commits with execution preflight. No network operation in this store.
    fun save(p:RiskPolicy)=synchronized(DemoExecutionLock){synchronized(lock){write(p.copy(breakEven=true))}}
}
