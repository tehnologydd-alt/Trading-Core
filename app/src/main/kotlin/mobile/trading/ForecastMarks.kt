package mobile.trading

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray

/** User bookmarks only. Not used by strategy, execution, or risk code. */
internal class ForecastMarks(context:Context,name:String="forecast_marks_v1"){
    private val prefs=context.applicationContext.getSharedPreferences(name,Context.MODE_PRIVATE)
    fun read():Set<String> = prefs.getStringSet("ids",emptySet()).orEmpty().toSet()
    fun toggle(id:String):Set<String> = synchronized(lock){
        require(id.isNotBlank())
        val next=read().toMutableSet()
        if(!next.add(id))next.remove(id)
        save(next)
        next.toSet()
    }
    private fun save(ids:Set<String>){
        check(prefs.edit().putStringSet("ids",ids.toSet()).commit()){"Не удалось сохранить отметки"}
    }
    fun observe(onChange:(Set<String>)->Unit):()->Unit{
        val listener=SharedPreferences.OnSharedPreferenceChangeListener{_,key->
            if(key=="ids"||key==null)onChange(read())
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        onChange(read())
        return {prefs.unregisterOnSharedPreferenceChangeListener(listener)}
    }
    fun export():JSONArray=JSONArray(read().sorted())
    fun restore(values:JSONArray)=synchronized(lock){save(decode(values))}
    companion object{
        private val lock=Any()
        fun decode(values:JSONArray):Set<String>{
            return (0 until values.length()).map{values.getString(it).also{id->require(id.isNotBlank())}}.toSet()
        }
    }
}
