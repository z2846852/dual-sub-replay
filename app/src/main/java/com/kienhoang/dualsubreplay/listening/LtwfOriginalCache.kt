package com.kienhoang.dualsubreplay.listening

import android.content.Context
import android.util.AtomicFile
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

internal const val LTWF_COURSE = "ltwf-original-360"
internal const val LTWF_INDEX = "ltwf-original-2000"
internal const val LTWF_SITE = "https://learnthesewordsfirst.com/"
private const val LESSON_URL = "https://learnthesewordsfirst.com/tools/NonCircularEnglish-LessonData.txt"
private const val INDEX_URL = "https://learnthesewordsfirst.com/tools/NonCircularEnglish-IndexData.txt"
internal fun isOriginalLtwfGoal(id: String) = id == LTWF_COURSE || id == LTWF_INDEX

internal data class LtwfRecord(val id: String, val title: String, val aliases: List<String>, val lesson: Int?, val text: String) {
    val displayText get() = text.replace('_',' ').replace("{","").replace("}","").replace(Regex(" +")," ").trim()
}
internal data class LtwfOriginal(val lessons: List<LtwfRecord>, val index: List<LtwfRecord>) {
    fun records(goal: String) = if (goal == LTWF_COURSE) lessons else index
    fun goals() = listOf(LTWF_COURSE to "Learn These Words First · Original 360", LTWF_INDEX to "Learn These Words First · Original 2000").map { (id,title) ->
        val words = records(id).map { it.title }.distinct()
        DictionaryGoal(id,title,"original",null,words,words.size,words.isEmpty())
    }
    fun lookup(query: String, goal: String): List<LtwfRecord> {
        val key = dictionaryWord(query)
        return (if (goal == LTWF_COURSE) lessons + index else index + lessons).filter { key in it.aliases }
    }
    companion object { val Empty = LtwfOriginal(emptyList(),emptyList()) }
}

private val lessonStart = Regex("""^(\d{1,2})-(\d{2})\.\s*(.*)$""")
private val indexStart = Regex("""^#\s*INDEX:\s*(.+?)\s*=\s*(.*)$""")
// Escape both braces: Android ICU rejects a bare closing brace (JVM accepts it).
private val markedWord = Regex("""\{([^{}]+)\}""")
private fun ltwfKey(text: String) = dictionaryWord(text.replace('_',' '))

internal fun parseLtwfOriginal(lessonText: String, indexText: String, strict: Boolean = true): LtwfOriginal {
    val lessons = ArrayList<LtwfRecord>()
    var number = ""
    var lesson = 0
    val buffer = StringBuilder()
    fun flush() {
        if (number.isEmpty()) return
        val raw = buffer.toString().trim()
        val head = raw.substringBefore('[').substringBefore('=')
        val aliases = markedWord.findAll(head).map { ltwfKey(it.groupValues[1]) }.filter { it.isNotBlank() }.distinct().toList()
        if (aliases.isNotEmpty()) lessons += LtwfRecord("ltwf-l-"+number,aliases.first(),aliases,lesson,raw)
        buffer.clear()
    }
    lessonText.lineSequence().forEach { line ->
        val m = lessonStart.matchEntire(line.trim())
        if (m != null) {
            flush()
            lesson = m.groupValues[1].toInt()
            number = m.groupValues[1]+"-"+m.groupValues[2]
            buffer.append(m.groupValues[3])
        } else if (number.isNotEmpty() && !line.trimStart().startsWith("#") && line.isNotBlank()) {
            buffer.append('\n').append(line.trim())
        }
    }
    flush()
    val index = ArrayList<LtwfRecord>()
    indexText.lineSequence().forEach { line ->
        val m = indexStart.matchEntire(line.trim()) ?: return@forEach
        val aliases = m.groupValues[1].split(',').map(::ltwfKey).filter { it.isNotBlank() }.distinct()
        val raw = m.groupValues[2].trim()
        if (aliases.isNotEmpty() && raw.isNotBlank()) index += LtwfRecord("ltwf-i-"+index.size,aliases.first(),aliases,null,raw)
    }
    if (strict) {
        require(lessonText.contains("NonCircularEnglish-LessonData") && indexText.contains("NonCircularEnglish-IndexData"))
        require(lessons.size in 300..500 && lessons.mapNotNull { it.lesson }.toSet() == (1..12).toSet())
        require(index.size in 1800..3500)
        require(lessons.map { it.id }.distinct().size == lessons.size)
    }
    return LtwfOriginal(lessons,index)
}

/** Author-hosted original source is device-only, never uploaded to English or bundled in an APK. */
internal class LtwfOriginalCache(context: Context) {
    private val file = AtomicFile(File(context.noBackupFilesDir,"ltwf-original-v1.json"))
    fun read(): LtwfOriginal {
        if (!file.baseFile.exists() && !File(file.baseFile.path+".bak").exists()) return LtwfOriginal.Empty
        val obj = JSONObject(file.openRead().bufferedReader(Charsets.UTF_8).use { it.readText() })
        return parseLtwfOriginal(obj.getString("lessons"),obj.getString("index"))
    }
    private fun download(address: String): String {
        require(address == LESSON_URL || address == INDEX_URL)
        val conn = URL(address).openConnection() as HttpURLConnection
        try {
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 15000
            conn.readTimeout = 30000
            conn.setRequestProperty("Accept","text/plain")
            require(conn.responseCode == 200) { "Source HTTP "+conn.responseCode }
            val bytes = ByteArrayOutputStream()
            conn.inputStream.use { input ->
                val buf = ByteArray(8192)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    require(bytes.size()+n <= 4*1024*1024)
                    bytes.write(buf,0,n)
                }
            }
            return bytes.toString(Charsets.UTF_8.name()).removePrefix("\uFEFF")
        } finally { conn.disconnect() }
    }
    fun install(): LtwfOriginal {
        val lessons = download(LESSON_URL)
        val index = download(INDEX_URL)
        val parsed = parseLtwfOriginal(lessons,index)
        val data = JSONObject().put("lessons",lessons).put("index",index)
        val out = file.startWrite()
        try {
            out.write(data.toString().toByteArray(Charsets.UTF_8))
            file.finishWrite(out)
        } catch (e: Exception) {
            file.failWrite(out)
            throw e
        }
        return parsed
    }
}
