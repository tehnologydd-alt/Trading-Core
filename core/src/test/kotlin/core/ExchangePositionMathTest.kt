package core
fun main(){
    fun d(s:String)=s.toBigDecimal()
    check(ExchangePositionMath.entryNotional("-0.0018","53073.6")!!.compareTo(d("95.53248"))==0)
    check(ExchangePositionMath.remaining("0.0018","0.0006")!!.compareTo(d("0.0012"))==0)
    check(ExchangePositionMath.remaining("0.0018","")==null)
    check(ExchangePositionMath.remaining("1","2")==null)
    check(ExchangePositionMath.share(d("0.0018"),d("0.0018"))!!.compareTo(d("100"))==0)
    check(ExchangePositionMath.share(d("0.0018"),d("0"))==null)
    check(ExchangePositionMath.grossAtExit(false,d("53073.6"),d("51167.4"),d("0.0018"))!!.compareTo(d("3.43116"))==0)
    println("PASS exchange position display and exit allocation")
}
