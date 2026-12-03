package com.kienhoang.dualsubreplay.listening

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.util.Locale

internal fun dictionaryWord(text: String): String =
    text.trim().lowercase(Locale.ROOT).replace(Regex("\\s+"), " ")

internal data class DictionarySense(val id: String, val definition: String, val examples: List<String>, val collocations: List<String>)
internal data class DictionaryEntry(val id: String, val word: String, val pos: String, val ipa: String, val forms: List<String>, val senses: List<DictionarySense>)
internal data class DictionaryGoal(val id: String, val title: String, val kind: String, val target: Int?, val members: List<String>, val available: Int, val pending: Boolean)
internal data class DictionarySnapshot(val version: String, val entries: List<DictionaryEntry>, val goals: List<DictionaryGoal>) {
    val byWord = entries.groupBy { it.word }
    private val byForm = entries.flatMap { entry -> entry.forms.map { dictionaryWord(it) to entry } }.groupBy({ it.first }, { it.second })
    fun lookup(word: String): List<DictionaryEntry> =
        (byWord[dictionaryWord(word)] ?: byForm[dictionaryWord(word)].orEmpty()).distinctBy { it.id }
            .sortedWith(compareBy<DictionaryEntry> { if (it.pos == "simple") 0 else 1 }
                .thenBy { if (it.id.startsWith("easy-")) 0 else 1 }.thenBy { it.id })
    companion object { val Empty = DictionarySnapshot("", emptyList(), emptyList()) }
}
internal data class DictionaryShard(val path: String, val sha: String, val kind: String)
internal data class DictionaryManifest(val version: String, val count: Int, val headwords: Int, val files: List<DictionaryShard>) {
    companion object {
        fun parse(raw: String): DictionaryManifest {
            val obj = JSONObject(raw)
            require(obj.getInt("schema_version") == 1)
            val version = obj.getString("version")
            require(version.matches(Regex("[a-zA-Z0-9_-]{1,80}")))
            val count = obj.getInt("entry_count")
            val words = obj.getInt("headword_count")
            require(count in 1..100000 && words in 1..count)
            val files = dictionaryObjects(obj.getJSONArray("files"), 500).map { x ->
                val path = x.getString("path")
                val kind = x.getString("kind")
                val sha = x.getString("sha")
                require(path.matches(Regex("dictionary/published/(entries-[0-9]{3,5}|goals)\\.json")))
                require(sha.matches(Regex("[0-9a-f]{40}")))
                require(kind == if (path.endsWith("/goals.json")) "goals" else "entries")
                DictionaryShard(path, sha, kind)
            }
            require(files.map { it.path }.distinct().size == files.size && files.count { it.kind == "goals" } == 1)
            return DictionaryManifest(version, count, words, files)
        }
    }
}
private fun dictionaryObjects(a: JSONArray, max: Int): List<JSONObject> {
    require(a.length() <= max)
    return (0 until a.length()).map { a.getJSONObject(it) }
}
private fun dictionaryStrings(a: JSONArray, max: Int): List<String> {
    require(a.length() <= max)
    return (0 until a.length()).map { a.getString(it).also { s -> require(s.length <= 12000) } }
}
internal fun dictionaryBlobSha(raw: String): String {
    val bytes = raw.toByteArray(Charsets.UTF_8)
    val digest = MessageDigest.getInstance("SHA-1")
    digest.update(("blob " + bytes.size + "\u0000").toByteArray(Charsets.UTF_8))
    return digest.digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }
}
internal fun decodeDictionary(manifest: DictionaryManifest, bodies: Map<String, String>): DictionarySnapshot {
    val entries = ArrayList<DictionaryEntry>()
    val goals = ArrayList<DictionaryGoal>()
    for (f in manifest.files) {
        val raw = requireNotNull(bodies[f.path])
        require(raw.toByteArray(Charsets.UTF_8).size < 650000 && dictionaryBlobSha(raw) == f.sha)
        val obj = JSONObject(raw)
        require(obj.getInt("schema_version") == 1)
        if (f.kind == "entries") {
            entries += dictionaryObjects(obj.getJSONArray("entries"), 500).map { e ->
                val senses = dictionaryObjects(e.getJSONArray("senses"), 100).map { s ->
                    DictionarySense(s.getString("id"), s.getString("definition").also { require(it.isNotBlank()) },
                        dictionaryStrings(s.getJSONArray("examples"), 20), dictionaryStrings(s.getJSONArray("collocations"), 50))
                }
                require(senses.isNotEmpty() && senses.map { it.id }.distinct().size == senses.size)
                DictionaryEntry(e.getString("id"), e.getString("word"), e.getString("pos"), e.getString("ipa"),
                    dictionaryStrings(e.getJSONArray("forms"), 100), senses).also {
                    require(it.id.isNotBlank() && it.word.isNotBlank() && it.word == dictionaryWord(it.word))
                }
            }
        } else {
            goals += dictionaryObjects(obj.getJSONArray("goals"), 500).map { g ->
                val members = dictionaryStrings(g.getJSONArray("members"), 100000)
                require(members.distinct().size == members.size && members.all { it == dictionaryWord(it) })
                DictionaryGoal(g.getString("id"), g.getString("title"), g.getString("kind"),
                    if (g.isNull("target")) null else g.getInt("target"), members, g.getInt("available"), g.getBoolean("pending"))
            }
        }
    }
    val words = entries.map { it.word }.toSet()
    require(entries.size == manifest.count && entries.map { it.id }.distinct().size == entries.size && words.size == manifest.headwords)
    require(goals.map { it.id }.distinct().size == goals.size && goals.all { g ->
        g.available == g.members.count { it in words } && (g.target == null || g.target >= g.members.size)
    })
    return DictionarySnapshot(manifest.version, entries, goals)
}

/** The dictionary is replaceable content. User learning data is never stored in these tables. */
internal class OfflineDictionaryCache(context: Context) : SQLiteOpenHelper(context.applicationContext, "english-dictionary-v1.db", null, 1) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE meta (name TEXT PRIMARY KEY, body TEXT NOT NULL)")
        db.execSQL("CREATE TABLE shards (path TEXT PRIMARY KEY, sha TEXT NOT NULL, body TEXT NOT NULL)")
        db.execSQL("CREATE INDEX shards_sha ON shards(sha)")
    }
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
    private fun meta(db: SQLiteDatabase): String? =
        db.rawQuery("SELECT body FROM meta WHERE name = 'manifest'", null).use { if (it.moveToFirst()) it.getString(0) else null }
    private fun body(db: SQLiteDatabase, sha: String): String? =
        db.rawQuery("SELECT body FROM shards WHERE sha = ?", arrayOf(sha)).use { if (it.moveToFirst()) it.getString(0) else null }

    fun readSnapshot(): DictionarySnapshot {
        val db = readableDatabase
        // A single read transaction pins all rows to the same committed snapshot.
        db.beginTransactionNonExclusive()
        try {
            val manifest = meta(db)?.let(DictionaryManifest::parse) ?: return DictionarySnapshot.Empty
            val bodies = manifest.files.associate { it.path to requireNotNull(body(db, it.sha)) }
            val result = decodeDictionary(manifest, bodies)
            db.setTransactionSuccessful()
            return result
        } finally { db.endTransaction() }
    }

    /** Fetch and validate before transaction; failure or cancellation leaves the old snapshot intact. */
    fun install(rawManifest: String, fetch: (String) -> String): Int {
        val manifest = DictionaryManifest.parse(rawManifest)
        val db = writableDatabase
        if (meta(db) == rawManifest) {
            val current = runCatching { readSnapshot() }.getOrNull()
            if (current != null) return current.byWord.size
        }
        val bodies = manifest.files.associate { f ->
            val cached = body(db, f.sha)?.takeIf { dictionaryBlobSha(it) == f.sha }
            f.path to (cached ?: fetch(f.path))
        }
        val parsed = decodeDictionary(manifest, bodies)
        db.beginTransaction()
        try {
            db.delete("shards", null, null)
            for (f in manifest.files) {
                val cv = ContentValues().apply { put("path", f.path); put("sha", f.sha); put("body", bodies.getValue(f.path)) }
                db.insertOrThrow("shards", null, cv)
            }
            db.delete("meta", null, null)
            db.insertOrThrow("meta", null, ContentValues().apply { put("name", "manifest"); put("body", rawManifest) })
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
        return parsed.byWord.size
    }
}
