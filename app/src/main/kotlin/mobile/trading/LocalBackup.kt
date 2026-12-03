package mobile.trading

import android.content.Context
import android.net.Uri
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.json.JSONObject
import org.json.JSONArray
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal object LocalBackup {
    suspend fun export(runtime:TradingRuntime,destination:Uri):Long=withContext(Dispatchers.IO){
        val context=runtime.context
        val temp=File.createTempFile("trading-snapshot-",".db",context.cacheDir)
        try{
            val favorites=synchronized(runtime.tracker){runtime.ledger.snapshotTo(temp);runtime.portfolio.favorites.value.toList()}
            val hash=MessageDigest.getInstance("SHA-256")
            temp.inputStream().use{input->val buf=ByteArray(64*1024);while(true){val n=input.read(buf);if(n<0)break;hash.update(buf,0,n)}}
            val digest=hash.digest().joinToString(""){ "%02x".format(it.toInt() and 255) }
            val manifest=JSONObject().put("format","trading-core-backup-v1").put("schema",7).put("created",System.currentTimeMillis()).put("sha256",digest).put("favorites",JSONArray(favorites)).put("databaseBytes",temp.length())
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
