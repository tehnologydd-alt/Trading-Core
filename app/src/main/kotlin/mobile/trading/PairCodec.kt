package mobile.trading

import core.*
import org.json.JSONObject
import org.json.JSONArray

internal data class ExecutionPairStats(val setup:String,val variant:String,val total:Int,val verified:Int,val baseR:Double?,val altR:Double?,val better:Int,val unverified:Int,val pending:Int)
internal data class PairFundingJob(val id:String,val payload:String,val budget:Double,val left:VirtualFundingJob,val right:VirtualFundingJob)
internal object PairCodec{
    private fun leg(p:PaperPosition,fills:List<VirtualFill>)=JSONObject().apply{
        put("asset",p.asset);put("side",p.side.name);put("opened",p.openedAt);put("entry",p.entry);put("qty",p.quantity);put("feeRate",p.feeRate)
        put("remaining",p.remaining);put("realized",p.realized);put("fees",p.fees);put("status",p.status.name);put("ended",p.endedAt)
        put("fills",JSONArray(fills.map{f->JSONObject().apply{put("time",f.time);put("kind",f.kind);put("qty",f.quantity);put("price",f.price);put("fee",f.fee)}}))
    }
    fun encode(p:ExecutionPair)=JSONObject().apply{
        put("left",leg(p.left,p.leftFills));put("right",leg(p.right,p.rightFills))
        put("baseStop",p.base.invalidation);put("altStop",p.alt.invalidation);put("baseTargets",JSONArray(p.base.targets));put("altTargets",JSONArray(p.alt.targets))
    }.toString()
    fun decode(id:String,payload:String,budget:Double):PairFundingJob{
        val j=JSONObject(payload)
        fun read(k:String):VirtualFundingJob{
            val o=j.getJSONObject(k);val a=o.getJSONArray("fills")
            val p=PaperPosition(id,o.getString("asset"),Side.valueOf(o.getString("side")),o.getLong("opened"),o.getDouble("entry"),o.getDouble("qty"),o.getDouble("feeRate"),
                remaining=o.getDouble("remaining"),realized=o.getDouble("realized"),fees=o.getDouble("fees"),status=PaperStatus.valueOf(o.getString("status")),endedAt=o.getLong("ended"))
            val fills=(0 until a.length()).map{i->val f=a.getJSONObject(i);VirtualFill(f.getLong("time"),f.getString("kind"),f.getDouble("qty"),f.getDouble("price"),f.getDouble("fee"))}
            return VirtualFundingJob(p,OutcomeMode.SHADOW,fills)
        }
        return PairFundingJob(id,payload,budget,read("left"),read("right"))
    }
}
