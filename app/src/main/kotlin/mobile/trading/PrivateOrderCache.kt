package mobile.trading

import android.os.SystemClock
import core.ExchangeOrderUpdate
import org.json.JSONObject

/** Volatile display evidence only. REST remains the execution and settlement authority. */
internal class PrivateOrderCache{
    private data class Item(val order:ExchangeOrderUpdate,val received:Long,val elapsed:Long)
    private val lock=Any()
    private var session=0L
    private var account=""
    private val rows=linkedMapOf<String,Item>()
    fun begin(owner:String):Long=synchronized(lock){session++;account=owner;rows.clear();session}
    fun end(token:Long)=synchronized(lock){if(session==token){session++;account="";rows.clear()}}
    fun accept(token:Long,root:JSONObject){
        val o=root.getJSONObject("o")
        val event=ExchangeOrderUpdate(o.getString("s"),o.getString("c"),o.getString("i"),o.getString("S"),
            o.getString("ps"),o.getBoolean("R"),o.getString("o"),o.getString("q"),o.getString("z"),o.getString("p"),
            o.getString("X"),o.optLong("T",root.optLong("T",0)))
        if(!event.clientId.matches(Regex("ta-[a-f0-9]{26}-t[0-2]"))||event.updatedAt<=0)return
        synchronized(lock){
            if(token!=session||account.isBlank())return
            val old=rows[event.clientId]
            if(old!=null&&!event.canReplace(old.order))return
            rows[event.clientId]=Item(event,System.currentTimeMillis(),SystemClock.elapsedRealtime())
            while(rows.size>256)rows.remove(rows.keys.first())
        }
    }
    fun overlay(s:JSONObject):JSONObject=synchronized(lock){
        if(account.isBlank()||account!=s.optString("account")||s.optString("phase")=="DONE")return@synchronized s
        val targets=s.optJSONObject("targetResults")?:return@synchronized s
        val base=s.optString("base")
        val copy=JSONObject(s.toString())
        val result=copy.getJSONObject("targetResults")
        for(i in 0..2){
            val row=targets.optJSONObject(i.toString())?:continue
            val item=rows[base+"-t"+i]?:continue
            if(SystemClock.elapsedRealtime()-item.elapsed !in 0..30_000||item.received<=row.optLong("checkedAt",0))continue
            val updated=row.optLong("exchangeUpdatedAt",0)
            if(updated<=0)continue // wait for a REST baseline after upgrade
            val before=ExchangeOrderUpdate(s.optString("symbol"),base+"-t"+i,row.optString("orderId"),
                if(s.optString("side")=="BUY")"SELL" else "BUY","BOTH",true,"LIMIT",
                row.optString("origQty"),row.optString("filled"),row.optString("price"),row.optString("status"),updated)
            val event=item.order
            if(!event.canReplace(before))continue
            result.getJSONObject(i.toString()).put("status",event.status).put("filled",event.executed)
                .put("checkedAt",item.received).put("exchangeUpdatedAt",event.updatedAt).put("source","WS")
        }
        copy
    }
}
