package com.kienhoang.dualsubreplay.listening

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class RecallCausesTest {
    private fun row(id:String,time:String,scope:String,tags:List<String>)=JSONObject()
        .put("id",id).put("type","recall_diagnosis").put("source_event_id","attempt")
        .put("created_at",time).put("target_key",scope).put("tags",JSONArray(tags))
    @Test fun latestSnapshotWinsIncludingClearAndScope() {
        val a="2026-12-01T12:00:00+08:00"
        val b="2026-12-01T12:00:01+08:00"
        val data=RecallCauses.latest(listOf(row("2",b,"across",emptyList()),
            row("1",a,"across",listOf("sound_confusion")),row("3",a,"",listOf("memory")),
            row("4",a,"driver",listOf("pronunciation")))).getValue("attempt")
        assertEquals(setOf("memory"),RecallCauses.combined(data,"across"))
        assertEquals(setOf("memory","pronunciation"),RecallCauses.combined(data,"driver"))
    }
    @Test fun tagsToggleIndependently() {
        val a=RecallCauses.changed(setOf("sound_confusion"),"pronunciation")
        assertEquals(setOf("sound_confusion","pronunciation"),a)
        assertEquals(setOf("pronunciation"),RecallCauses.changed(a,"sound_confusion"))
    }
}
