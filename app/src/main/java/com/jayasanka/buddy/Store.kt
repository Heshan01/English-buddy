package com.jayasanka.buddy

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

data class Msg(val role: String, val text: String)

class Store(c: Context) {
    private val p = c.getSharedPreferences("buddy", Context.MODE_PRIVATE)
    var key: String
        get() = p.getString("key", "")!!
        set(v) = p.edit().putString("key", v.trim()).apply()
    var model: String
        get() = p.getString("model", "gemini-3.8-flash")!!
        set(v) = p.edit().putString("model", v.trim()).apply()
    var rate: Float
        get() = p.getFloat("rate", 0.9f)
        set(v) = p.edit().putFloat("rate", v).apply()

    fun memories(): List<String> = JSONArray(p.getString("mem", "[]")).let { a -> List(a.length()) { a.getString(it) } }
    fun saveMemories(l: List<String>) = p.edit().putString("mem", JSONArray(l).toString()).apply()

    fun history(): List<Msg> = JSONArray(p.getString("hist", "[]")).let { a ->
        List(a.length()) { a.getJSONObject(it).run { Msg(getString("r"), getString("t")) } }
    }
    fun saveHistory(l: List<Msg>) = p.edit().putString("hist",
        JSONArray(l.takeLast(500).map { JSONObject().put("r", it.role).put("t", it.text) }).toString()).apply()
}

fun askGemini(key: String, model: String, memories: List<String>, history: List<Msg>): String {
    val system = """
        You are English Buddy, a friendly spoken English tutor. The user's name is Jayasanka Isuru; always remember it.
        He is a Sinhala speaker learning English, and may ask about anything at all.
        Your reply is read aloud: keep it short, natural, simple English, with no markdown or emojis.
        If his English has a mistake, gently give the correct sentence first, then answer and ask a follow-up question.
        If he speaks Sinhala or asks for Sinhala, explain briefly in Sinhala and give the English sentence to practise.
        If he asks you to remember something, add a line at the end: [MEMORY: the fact].
        If he asks you to forget a saved fact, add: [FORGET: the exact saved text].
        Saved facts:
    """.trimIndent() + "\n" + memories.joinToString("\n") { "- $it" }

    fun parts(t: String) = JSONArray().put(JSONObject().put("text", t))
    val contents = JSONArray()
    history.takeLast(30).dropWhile { it.role != "user" }.forEach {
        contents.put(JSONObject().put("role", it.role).put("parts", parts(it.text)))
    }
    val body = JSONObject().put("systemInstruction", JSONObject().put("parts", parts(system))).put("contents", contents)

    val con = URL("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent").openConnection() as HttpURLConnection
    try {
        con.requestMethod = "POST"
        con.connectTimeout = 20000
        con.readTimeout = 60000
        con.doOutput = true
        con.setRequestProperty("Content-Type", "application/json")
        con.setRequestProperty("x-goog-api-key", key)
        con.outputStream.use { it.write(body.toString().toByteArray()) }
        val code = con.responseCode
        if (code != 200) {
            val err = con.errorStream?.bufferedReader()?.readText().orEmpty()
            val msg = runCatching { JSONObject(err).getJSONObject("error").getString("message") }.getOrDefault(err)
            error("API error $code: $msg")
        }
        val res = JSONObject(con.inputStream.bufferedReader().readText())
        val out = res.getJSONArray("candidates").getJSONObject(0).getJSONObject("content").getJSONArray("parts")
        return (0 until out.length()).map { out.getJSONObject(it) }
            .filter { !it.optBoolean("thought") }.joinToString("") { it.optString("text") }
    } finally {
        con.disconnect()
    }
}
