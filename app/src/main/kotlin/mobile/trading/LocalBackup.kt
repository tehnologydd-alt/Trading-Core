package mobile.trading

import android.content.Context
import android.net.Uri
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import java.util.zip.ZipInputStream
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import org.json.JSONArray
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal object LocalBackup {
    private const val MAX_DB=512L*1024*1024
    private fun sha(file:File):String {
        val hash=MessageDigest.getInstance("SHA-256")
        file.inputStream().use{input->val buf=ByteArray(64*1024);while(true){val n=input.read(buf);if(n<0)break;hash.update(buf,0,n)}}
        return hash.digest().joinToString(""){"%02x".format(it.toInt() and 255)}
    }
    internal fun unpack(input:java.io.InputStream,db:File):List<String> {
        var manifest:JSONObject?=null
        var gotDb=false
        ZipInputStream(input.buffered()).use{zip->
            while(true){
                val e=zip.nextEntry?:break
                check(!e.isDirectory){"Недопустимая запись ZIP"}
                when(e.name){
                    "manifest.json"->{
                        check(manifest==null){"Повтор manifest"}
                        val out=java.io.ByteArrayOutputStream()
                        val buffer=ByteArray(4096)
                        while(true){val n=zip.read(buffer);if(n<0)break;check(out.size()+n<=65536){"Manifest слишком большой"};out.write(buffer,0,n)}
                        manifest=JSONObject(out.toString("UTF-8"))
                    }
                    "trading.db"->{
                        check(!gotDb){"Повтор базы"}
                        db.outputStream().use{out->
                            val buffer=ByteArray(64*1024);var count=0L
                            while(true){val n=zip.read(buffer);if(n<0)break;count+=n;check(count<=MAX_DB){"База превышает 512 МиБ"};out.write(buffer,0,n)}
                        }
                        gotDb=true
                    }
                    else->error("Неизвестная запись ZIP")
                }
                zip.closeEntry()
            }
        }
        val m=checkNotNull(manifest){"Отсутствует manifest"}
        check(gotDb && m.getString("format")=="trading-core-backup-v1" && m.getInt("schema") in 7..10){"Несовместимый архив"}
        check(db.length()==m.getLong("databaseBytes") && sha(db).equals(m.getString("sha256"),ignoreCase=true)){"Контрольная сумма не совпадает"}
        val array=m.getJSONArray("favorites")
        val assets=List(array.length()){array.getString(it)}
        check(assets.size in 1..3&&assets.distinct().size==assets.size&&assets.all{it.matches(Regex("[A-Z0-9]{1,20}USDT"))}){"Некорректное избранное"}
        return assets
    }
    suspend fun restore(runtime:TradingRuntime,source:Uri):Unit=withContext(Dispatchers.IO){
        runtime.monitorLock.withLock{
            check(!runtime.status.value.running&&!runtime.status.value.busy&&!runtime.wantsMonitoring()){"Сначала остановите наблюдение"}
            runtime.setStatus(MonitorStatus(busy=true,detail="Восстановление базы"))
            val file=File.createTempFile("trading-restore-",".db",runtime.context.cacheDir)
            val oldAssets=runtime.portfolio.favorites.value.toList()
            try{
                val input=checkNotNull(runtime.context.contentResolver.openInputStream(source)){"Не удалось открыть архив"}
                val assets=input.use{unpack(it,file)}
                synchronized(runtime.tracker){
                    try{
                        runtime.ledger.restoreSnapshot(file,assets.toSet()){runtime.portfolio.restoreSelection(assets)}
                    }catch(e:Exception){
                        if(runtime.portfolio.favorites.value!=oldAssets)runtime.portfolio.restoreSelection(oldAssets)
                        throw e
                    }
                }
                runtime.setStatus(MonitorStatus(detail="Копия восстановлена. Автовход выключен; запустите наблюдение вручную."))
            }catch(e:Exception){runtime.setStatus(MonitorStatus(detail="Восстановление не завершено"));throw e}
            finally{file.delete()}
        }
    }
    suspend fun export(runtime:TradingRuntime,destination:Uri):Long=withContext(Dispatchers.IO){
        val context=runtime.context
        val temp=File.createTempFile("trading-snapshot-",".db",context.cacheDir)
        try{
            val favorites=synchronized(runtime.tracker){runtime.ledger.snapshotTo(temp);runtime.portfolio.favorites.value.toList()}
            val hash=MessageDigest.getInstance("SHA-256")
            temp.inputStream().use{input->val buf=ByteArray(64*1024);while(true){val n=input.read(buf);if(n<0)break;hash.update(buf,0,n)}}
            val digest=hash.digest().joinToString(""){ "%02x".format(it.toInt() and 255) }
            val manifest=JSONObject().put("format","trading-core-backup-v1").put("schema",10).put("created",System.currentTimeMillis()).put("sha256",digest).put("favorites",JSONArray(favorites)).put("databaseBytes",temp.length())
            checkNotNull(context.contentResolver.openOutputStream(destination,"w")){"Не удалось открыть файл назначения"}.use{out->
                ZipOutputStream(out.buffered()).use{zip->
                    zip.putNextEntry(ZipEntry("manifest.json"));zip.write(manifest.toString(2).toByteArray(Charsets.UTF_8));zip.closeEntry()
                    zip.putNextEntry(ZipEntry("trading.db"));temp.inputStream().use{it.copyTo(zip)};zip.closeEntry()
                }
            }
            temp.length()
        }finally{temp.delete()}
    }
}
