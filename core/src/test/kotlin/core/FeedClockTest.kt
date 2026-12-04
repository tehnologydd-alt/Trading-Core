package core
fun main(){
    val clock=ExchangeClock.sample(100000,1000,1200)
    check(clock.now(1200)==100100L)
    check(runCatching{ExchangeClock.sample(100000,1000,5000)}.isFailure)
    val book=TopBook(2)
    fun s(id:Long,time:Long)=BookSnapshot(id,time,listOf(Level(99.0,2.0),Level(98.0,1.0)),listOf(Level(101.0,1.0),Level(102.0,2.0)))
    book.update(s(1,1000));check(book.totals(1001)==(296.0 to 305.0))
    book.update(s(100,2000));book.update(s(99,3000));check(book.time==2000L)
    check(book.totals(7001)==null)
    // Quiet trades must pause forecasting without tearing down healthy depth + kline traffic.
    check(!FeedWatchdog.tradeFresh(null));check(!FeedWatchdog.tradeFresh(7762));check(FeedWatchdog.tradeFresh(5000));check(!FeedWatchdog.tradeFresh(5001));check(!FeedWatchdog.tradeFresh(-1))
    check(FeedWatchdog.reconnectReason(120_000,653,250)==null)
    check(FeedWatchdog.reconnectReason(120_000,653,60_000)==null)
    check(FeedWatchdog.reconnectReason(120_000,653,60_001)=="STALE_MARKET")
    check(FeedWatchdog.reconnectReason(120_000,653,null)=="STALE_MARKET")
    check(FeedWatchdog.reconnectReason(120_000,15_001,250)=="STALE_DEPTH")
    check(FeedWatchdog.reconnectReason(45_000,null,null)==null)
    check(FeedWatchdog.reconnectReason(60_000,100,null)==null)
    check(FeedWatchdog.reconnectReason(60_001,100,null)=="STALE_MARKET")
    println("PASS: monotonic exchange clock, independent top-depth snapshots, stale snapshot rejection and quiet-market watchdog")
}
