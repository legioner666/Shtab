package app.kadr

enum class Template(val label:String, val timed:Boolean, val instruction:String) {
    SCRIPT("Сценарій", true, "Напиши оригінальний сценарій. Розбий його на сцени з таймкодами, дією, репліками й звуками. Додай короткі підказки для створення кадрів."),
    BOARD("Розкадрування", true, "Створи покадровий план. Вкажи час, композицію, рух камери, дію, перехід і звук для кожного плану."),
    VOICE("Озвучення", true, "Підготуй текст озвучення з таймкодами, паузами та інтонаціями. Залиши час для звукових ефектів."),
    COVER("Обкладинка", false, "Запропонуй три варіанти обкладинки. Опиши головний об’єкт, контраст, композицію та короткий текст. Додай промт для кожного варіанта."),
    META("Опис і теги", false, "Підготуй три варіанти назви для YouTube, короткий опис і до десяти доречних тегів через кому. Не вигадуй подій, яких немає в матеріалі. Поверни лише JSON з полями description (рядок), tags (масив рядків), titles (масив рядків)."),
    CUSTOM("Своє завдання", false, "")
}

val durations = listOf(15,30,45,60)

// Automatic inputs: the public title, the public description (if any), the channel and the selected options.
// Private notes, files and rights never leave the phone.
data class Brief(val template:Template=Template.SCRIPT, val seconds:Int=45,
    val executor:String="GPT", val heading:String?=null, val details:String?=null) {
    val edited get() = heading!=null || details!=null
    fun render(e:Episode):Order {
        val title = heading ?: if(template==Template.CUSTOM) e.title else "${template.label} · ${e.title}".take(200)
        val audience = if(e.channel==Channel.PIP)
            "Для англомовних дітей. Використовуй просту англійську, доброзичливий тон і безпечні ситуації. Герої — Pip і Cloud."
            else "Збережи кінематографічний стиль FulFilms. Мову матеріалу узгодь із мовою назви серії."
        val text = details ?: if(template==Template.CUSTOM) "" else buildString {
            appendLine("${e.channel.label} · «${e.title}»")
            if(template.timed) appendLine("Тривалість — $seconds с.")
            if(e.description.isNotBlank()) appendLine("Про що відео: ${e.description.trim().take(1500)}")
            appendLine(audience)
            appendLine(template.instruction)
            append("Запиши відповідь у поле «Результат» цієї задачі. Без публікації та платних дій.")
        }
        return Order(title,text,executor)
    }
}

enum class Group(val label:String) {
    INFO("Назва й канал"), MEDIA("Відео й обкладинка"), TEXT("Опис і теги"),
    RIGHTS("Права та джерела"), NOTES("Приватні примітки")
}

fun groupFor(index:Int) = when(index) {
    0 -> Group.INFO
    1,2 -> Group.TEXT
    3,4 -> Group.MEDIA
    5 -> Group.RIGHTS
    else -> error("Невідоме поле")
}
fun Episode.firstMissing():Group? =
    requirements.indexOfFirst { !it.second }.takeIf { it>=0 }?.let(::groupFor)

fun Episode.matches(channelFilter:Channel?,stageFilter:Stage?,query:String):Boolean =
    (channelFilter==null || channel==channelFilter) && (stageFilter==null || stage==stageFilter) &&
    (query.isBlank() || listOf(title,description,tags,notes).any { it.contains(query.trim(),ignoreCase=true) })
