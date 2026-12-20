package app.kadr

import org.json.JSONObject
import org.json.JSONArray

data class Metadata(val description:String,val tags:String) {
    val valid get()=description.isNotBlank() && description.length<=10000 &&
        tags.split(',','\n').any { it.isNotBlank() } && tags.length<=1800
    companion object {
        // Never apply arbitrary output automatically. The fields remain editable until confirmation.
        fun parse(text:String):Metadata {
            val o=runCatching { JSONObject(text.substringAfter("```json").substringBefore("```").trim()) }.getOrNull()
            if(o!=null) {
                val tags=o.opt("tags")
                return Metadata((o.opt("description") as? String).orEmpty().trim(),
                    when(tags) {
                        is JSONArray -> (0 until tags.length()).mapNotNull { tags.opt(it) as? String }.joinToString(", ")
                        is String -> tags.trim()
                        else -> ""
                    })
            }
            val desc=Regex("(?m)^\\s*(?:опис|description)\\s*:\\s*",RegexOption.IGNORE_CASE).find(text)
            val tags=Regex("(?m)^\\s*(?:теги|tags)\\s*:\\s*",RegexOption.IGNORE_CASE).find(text)
            val body=if(desc!=null && tags!=null && tags.range.first>desc.range.last)
                text.substring(desc.range.last+1,tags.range.first).trim() else ""
            return Metadata(body,if(tags==null) "" else text.substring(tags.range.last+1).lineSequence().first().trim())
        }
    }
}
