package dev.tavern.nativechat

import org.json.JSONObject

/** Display-only projection. Never use this for stored messages, scripts or model history. */
object ReplyBody {
    fun enabled(preset:JSONObject?):Boolean {
        if(preset==null || !preset.optBoolean("_rulesOn",true))return false
        if(preset.has("_bodyOnly"))return preset.optBoolean("_bodyOnly")
        if(preset.str("name").contains("三人逆行") || BundledPreset.isMeow(preset))return true
        val rules=Presets.rules(preset)
        return rules.any{it.str("findRegex").contains("meow_FM",true)} &&
            rules.any{it.str("findRegex").contains("think",true)}
    }

    private val control=Regex(
        """(?i)<\s*(/?)\s*(think(?:ing)?|think_nya~?|report_nya~?|cot|reasoning|analysis|game|options|comment|content|now_plot|正文|output_contract|time_format|meow_FM|branches|aftertalk|parallel_world|snow|shiosai|quote|(?:角色)?状态面板|variablecheck|updatevariable|math|q|wf|script|style|iframe|details|summary|html|head|body|p|div|span|br|ruby|rt|b|i|em|strong)\s*(?:\s[^<>]*)?/?>|<!--|-->|#{2,6}[ \t]*正文[ \t]*[:：]?"""
    )
    private val thoughts=setOf("think","thinking","think_nya","think_nya~","report_nya","report_nya~","cot","reasoning","analysis")
    private val bodies=setOf("game","content","now_plot","正文")
    private val extras=setOf("options","comment","time_format","meow_fm","branches","aftertalk","parallel_world","snow","shiosai",
        "quote","状态面板","角色状态面板","variablecheck","updatevariable","math","q","script","style","iframe","head","details")
    private val endThought=Regex("""(?i)</\s*(?:think(?:ing)?|think_nya~?|report_nya~?|cot|reasoning|analysis)\s*>""")
    private val partialHeading=Regex("""(?m)^[ \t]*#{1,6}[ \t]*正?\z""")
    private val gaps=Regex("""\n{3,}""")
    private val fence=Regex("""(?m)^[ \t]*`{3,}(?:html|xml|text|markdown)?[ \t]*\r?$""",RegexOption.IGNORE_CASE)

    fun extract(raw:String,streaming:Boolean=false):String {
        var source=raw
        if(streaming){
            // A tag or a comment may be split across network packets.
            val start=source.lastIndexOf('<')
            if(start>source.lastIndexOf('>'))source=source.substring(0,start)
        }
        val lastEnd=if(streaming)Int.MAX_VALUE else endThought.findAll(source).lastOrNull()?.range?.first ?: -1
        val result=StringBuilder()
        var pos=0
        var insideComment=false
        var thinking=false
        var extra=""
        var explicit=false
        var inBody=false
        var outer=""
        var boundary=false
        fun showing()=!insideComment && !thinking && extra.isEmpty() && (!explicit || inBody)
        for(match in control.findAll(source)){
            if(showing())result.append(source,pos,match.range.first)
            pos=match.range.last+1
            val tag=match.groupValues[2].lowercase()
            val close=match.groupValues[1].isNotEmpty()
            when{
                insideComment -> if(match.value=="-->")insideComment=false
                match.value=="<!--" -> insideComment=true
                extra.isNotEmpty() -> if(close && (tag==extra || (tag=="wf" && extra=="q")))extra=""
                // A model sometimes mentions the output format inside its own planning notes.
                thinking && match.range.first<lastEnd && !(close && tag in thoughts) -> Unit
                tag in thoughts -> {
                    if(close){
                        // Some providers omit the opening tag and send only the terminator.
                        if(!thinking && !explicit && !boundary)result.clear()
                        thinking=false
                        boundary=true
                    } else thinking=true
                }
                match.value.startsWith('#') -> {
                    if(!explicit)result.clear()
                    thinking=false
                    boundary=true
                }
                tag in bodies -> {
                    if(close){
                        if(!explicit && tag=="content")explicit=true
                        if(tag==outer || tag=="content")inBody=false
                    }else{
                        if(!explicit)result.clear() else if(!inBody)result.append('\n')
                        if(!inBody)outer=tag
                        explicit=true
                        inBody=true
                        thinking=false
                        boundary=true
                    }
                }
                !close && tag in extras && !thinking -> extra=tag
                showing() && (tag=="br" || close && (tag=="p" || tag=="div")) -> result.append('\n')
                showing() && tag=="rt" -> result.append(if(close)"）" else "（")
            }
        }
        if(showing())result.append(source,pos,source.length)
        if(streaming && !boundary)return ""
        val body=result.toString().replace(fence,"").replace(gaps,"\n\n")
        return (if(streaming)body.replace(partialHeading,"") else body).trim()
    }
}
