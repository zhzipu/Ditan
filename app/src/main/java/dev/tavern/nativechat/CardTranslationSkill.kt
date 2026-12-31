package dev.tavern.nativechat

// Only packaged instructions are trusted. Card data and model-supplied names stay in the user turn.
internal object CardTranslationSkill {
    private val sections by lazy {
        val path="/skills/translate-character-card/SKILL.md"
        val document=checkNotNull(javaClass.getResourceAsStream(path)).bufferedReader().use { it.readText() }
        document.split("\n## ").drop(1).associate { section->
            section.substringBefore('\n').trim() to section.substringAfter('\n').trim()
        }
    }

    val tags get()=sections.getValue("Tags")
    fun agent(options:TranslationOptions)=language(options)+"\n"+sections.getValue("Agent")

    private fun language(options:TranslationOptions)=buildString {
        append(sections.getValue("Language")
            .replace("%source%",options.source.ifBlank { "the detected language" }).replace("%target%",options.target))
        if(options.target.startsWith("zh",true))append("\n"+sections.getValue("Chinese names"))
    }

    fun prompt(options:TranslationOptions,card:Boolean,passage:Boolean,repair:Boolean)=buildList {
        add(language(options))
        if(card) {
            add(sections.getValue("Card"))
            add(sections.getValue(if(passage)"Passage" else "Batch"))
        } else add(sections.getValue("Preview"))
        if(repair)add(sections.getValue("Repair"))
    }.joinToString("\n")
}
