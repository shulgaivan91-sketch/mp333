package com.example.minimalplayer.agent

/** Общий контекст разговора. */
object Session {
    var activeTask = ""
    var currentPackage = ""
    var lastEntity = ""
        private set
    private var entityAt = 0L
    var status = "IDLE"
    var target = ""
    private var until = 0L

    /** Запомнить человека, о котором идёт речь («ему», «ей» в следующей команде). */
    fun rememberEntity(name: String) {
        val clean = name.trim()
        if (clean.isEmpty()) return
        lastEntity = clean
        entityAt = System.currentTimeMillis()
    }

    /** Кто был в разговоре недавно; через 10 минут уже не подставляем. */
    fun recentEntity(ttlMs: Long = 10 * 60_000L): String =
        if (System.currentTimeMillis() - entityAt <= ttlMs) lastEntity else ""

    fun clearEntity() {
        lastEntity = ""
        entityAt = 0L
    }

    fun await(kind: String, what: String) { status = kind; target = what; until = System.currentTimeMillis() + 30_000 }
    fun pending(kind: String) = status == kind && System.currentTimeMillis() < until
    fun clear() { status = "IDLE"; target = "" }
    val dangerous = listOf("отправ", "send", "удал", "delete", "оплат", "купить", "перевести", "подтверд", "опубликов", "pay")
    fun risky(text: String) = dangerous.any { text.contains(it, ignoreCase = true) }

    /**
     * Приложения, где Егор сам не нажимает кнопки: банки, госуслуги, системные окна
     * (выдача разрешений, установщик) и магазины приложений.
     */
    fun blockedPackage(pkg: String): Boolean {
        val a = pkg.lowercase()
        if (a.isEmpty()) return false
        if (a == "android") return true
        return listOf(
            "bank", "sber", "tinkoff", "tcsbank", "alfa", "vtb", "wallet", "gosuslugi",
            "permissioncontroller", "packageinstaller", "com.android.systemui",
            "com.android.vending", "com.google.android.gms"
        ).any { it in a }
    }
}

/** Последние команды и ответы Егора — чтобы человек мог посмотреть, что и почему нажалось. */
object AgentLog {
    private const val MAX = 40
    private val lines = ArrayDeque<String>()
    private val time = java.text.SimpleDateFormat("HH:mm", java.util.Locale("ru"))

    @Synchronized
    fun add(line: String) {
        val text = line.trim()
        if (text.isEmpty()) return
        lines.addLast("${time.format(java.util.Date())} $text")
        while (lines.size > MAX) lines.removeFirst()
    }

    @Synchronized
    fun text(): String = lines.joinToString("\n")
}
