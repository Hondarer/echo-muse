package jp.nuits.echomuse.service

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class MuseIdentityTest {
    @Test fun onlyNamesTypesAndColorsAreTold() {
        val identity = JSONObject("""{"name":"secret","theme":{"bubble":"#8B8177","dark":true},"avatar":{"url":"https://example.com/#abcdef"}}""")
        assertEquals("identity {avatar:{url:string},name:string,theme:{bubble:string,dark:boolean}} theme.bubble=#8B8177",
            MuseIdentity.describe(identity))
    }
}
