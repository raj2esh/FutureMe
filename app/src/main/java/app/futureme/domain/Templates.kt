package app.futureme.domain

/** Writing prompts and starter templates. Nothing here is generated: they are fixed, editable text. */
object Prompts {
    val all = listOf(
        "What makes you happy today?",
        "What are you struggling with?",
        "What do you hope to achieve?",
        "Who matters most in your life?",
        "What would surprise your future self?",
        "What should you never forget?",
    )

    /** A different gentle question each day for the Home screen. */
    val daily = listOf(
        "What is one small thing you are grateful for right now?",
        "What are you looking forward to this week?",
        "What did you learn about yourself recently?",
        "Who made your day better lately?",
        "What would you like your future self to remember about today?",
        "What is something you are proud of, however small?",
        "What are you curious about at the moment?",
    )

    fun dailyFor(epochDay: Long): String = daily[Math.floorMod(epochDay, daily.size.toLong()).toInt()]
}

object Templates {
    data class Template(val kind: CapsuleKind, val label: String, val blurb: String, val title: String, val body: String)

    val all = listOf(
        Template(CapsuleKind.GENERAL, "Letter to future me", "A free-form letter.", "", ""),
        Template(
            CapsuleKind.BIRTHDAY, "Birthday letter", "For a birthday still to come.", "A birthday note to myself",
            "Happy birthday, future me!\n\n**This year I am…**\n\n**What I hope you celebrate:**\n- \n\n**One thing I want you to keep doing:**\n",
        ),
        Template(
            CapsuleKind.GRADUATION, "Graduation memories", "Preserve this chapter before it ends.", "Before I graduate",
            "**What I will miss most:**\n- \n\n**People who helped me get here:**\n- \n\n**My proudest moment so far:**\n\n**What I hope the next chapter holds:**\n",
        ),
        Template(
            CapsuleKind.RELATIONSHIP, "Relationship milestone", "A letter for a milestone you share.", "For our next milestone",
            "**What this relationship means to me today:**\n\n**Things I never want us to forget:**\n- \n\n**What I hope we have done by the time you read this:**\n",
        ),
    )

    fun forKind(kind: CapsuleKind) = all.first { it.kind == kind }
}
