package dev.tavern.nativechat

import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File

class BackupTest {
    @get:Rule val folder=TemporaryFolder()
    private val prefs=PreferencesSnapshot(NightMode.DARK,Palette.ROSE,true)
    private fun data():JSONObject {
        val cfg=JSONObject().put("user","测试").put("url","https://example.org/v1").put("model","example")
            .put("secret","do-not-export").put("presets",JSONArray().put(BundledPreset.create())).put("activePreset",0)
        val role=Cards.parse("""{"name":"测试角色","first_mes":"私有开场白","description":"故事"}""".encodeToByteArray(),"测试")
        role.getJSONArray("scripts").put(JSONObject().put("enabled",true).put("content","demo()"))
        role.current().getJSONObject("vars").put("score",4)
        role.current().rows().put(JSONObject().put("role","user").put("content","隐私消息"))
        val book=WorldBooks.newBook(JSONObject().put("entries",JSONArray()),"独立世界书")
        WorldBooks.add(cfg,role,book,false)
        return JSONObject().put("settings",cfg).put("roles",JSONArray().put(role))
    }
    private fun save(db:JSONObject,parts:Set<Part>):Backup {
        val out=ByteArrayOutputStream()
        Backup.write(out,db,parts,prefs){File(folder.root,it)}
        return Backup.read(out.toByteArray().inputStream(),folder.root)
    }
    @Test fun roleWithoutChatSurvivesBackupAndStaysOutOfRecent(){
        val original=data()
        original.list("roles").single().put("chats",JSONArray()).put("favorite",true)
        val backup=save(original,Part.entries.toSet())
        val restored=backup.restore(data().put("roles",JSONArray()),backup.parts)
        val role=restored.list("roles").single()
        assertNull(role.currentOrNull())
        val cfg=restored.getJSONObject("settings")
        fun library(tab:LibraryTab)=libraryRows(listOf(role),cfg,tab,LibraryFilter.ALL,"测试角色")
        assertTrue(library(LibraryTab.RECENT).isEmpty())
        assertNull(library(LibraryTab.ROLES).single().chat)
        assertNull(library(LibraryTab.FAVORITES).single().chat)
        assertEquals(1,WorldBooks.boundBooks(role,cfg).size)
    }
    @Test fun roundTripAndSecrets(){
        val original=data()
        val backup=save(original,Part.entries.toSet())
        assertEquals(prefs,backup.preferences)
        assertFalse(backup.data.toString().contains("do-not-export"))
        val other=data()
        val role=original.list("roles").single()
        val result=backup.restore(other,backup.parts)
        assertEquals(2,result.list("roles").size)
        val first=result.list("roles").first()
        assertEquals(role.str("id"),first.str("id"))
        assertEquals(4,first.current().getJSONObject("vars").getInt("score"))
        assertEquals(1,WorldBooks.boundBooks(first,result.getJSONObject("settings")).size)
        assertFalse(first.list("scripts").first().getBoolean("enabled"))
        assertEquals("do-not-export",result.getJSONObject("settings").str("secret"))
        assertEquals(1,other.list("roles").size)
    }
    @Test fun settingsOnlyNeverExportChatOrKeys(){
        val original=data()
        val backup=save(original,setOf(Part.MODEL,Part.APP))
        assertTrue(backup.roles.isEmpty())
        for(s in listOf("私有开场白","隐私消息","do-not-export","独立世界书","测试角色","默认预设"))assertFalse(backup.data.toString().contains(s))
        val local=original.copyJson()
        local.getJSONObject("settings").put("url","https://example.com/v1")
        val result=backup.restore(local,setOf(Part.MODEL))
        assertFalse(result.getJSONObject("settings").has("secret"))
        assertEquals(local.getJSONArray("roles").toString(),result.getJSONArray("roles").toString())
        assertThrows(IllegalArgumentException::class.java){backup.restore(local,setOf(Part.CHATS))}
    }
    @Test fun independentRestorePreservesUnselectedData(){
        val original=data()
        val backup=save(original,setOf(Part.CHATS))
        assertFalse(backup.data.toString().contains("demo()"))
        val local=original.copyJson()
        val role=local.list("roles").single()
        role.profile().put("name","本地名称")
        role.current().put("messages",JSONArray())
        val restored=backup.restore(local,backup.parts).list("roles").single()
        assertEquals("本地名称",restored.name())
        assertEquals(2,restored.current().rows().length())
        assertTrue(restored.list("scripts").single().getBoolean("enabled"))
    }
    @Test fun rejectsCorruptionAndUnsafeIds(){
        assertThrows(IllegalArgumentException::class.java){Backup.read("incomplete".byteInputStream(),folder.root)}
        val db=data()
        db.list("roles").first().put("id","../invalid")
        assertThrows(IllegalArgumentException::class.java){save(db,Part.entries.toSet())}
        assertEquals(0,folder.root.list()!!.size)
    }
    @Test fun officialReleaseCheckIsAnonymousAndUsesNumericVersions(){
        val url="https://github.com/zhzipu/Ditan/releases/download/v0.0.10/Ditan-0.0.10.apk"
        val body=JSONObject().put("tag_name","v0.0.10").put("assets",JSONArray().put(
            JSONObject().put("browser_download_url",url).put("state","uploaded").put("size",42)))
        val client=OkHttpClient.Builder().addInterceptor { chain ->
            val request=chain.request()
            assertEquals(ReleaseInfo.endpoint,request.url.toString())
            assertNull(request.header("Authorization"))
            Response.Builder().request(request).code(200).message("OK").protocol(Protocol.HTTP_1_1).body(body.toString().toResponseBody()).build()
        }.build()
        val release=ReleaseInfo.fetch(client)
        assertTrue(release.newerThan("0.0.9-dev"))
        assertFalse(release.newerThan("0.0.10"))
        assertFalse(release.newerThan("0.1.0"))
        assertEquals(url,release.url)
        body.getJSONArray("assets").getJSONObject(0).put("browser_download_url","https://example.org/untrusted.apk")
        assertNull(ReleaseInfo.parse(body).url)
        assertThrows(IllegalArgumentException::class.java){ReleaseInfo.parse(body.put("draft",true))}
    }
}
