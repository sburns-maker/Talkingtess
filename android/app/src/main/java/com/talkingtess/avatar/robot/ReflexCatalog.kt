package com.talkingtess.avatar.robot

import com.talkingtess.avatar.animation.Emotion
import com.talkingtess.avatar.memory.CompanionSettings
import java.util.Locale
import kotlin.random.Random

/**
 * Animated expression states for Mini Tess's vector robot face (and optional ESP32 head tilt).
 */
enum class RobotExpression {
    NEUTRAL,
    LISTENING,
    THINKING,
    SPEAKING,
    HAPPINESS,
    EXCITEMENT,
    SKEPTICISM,
    SARCASM,
    EYE_ROLL,
    AMUSEMENT,
    CONFUSION,
    CONCERN,
    ANNOYANCE,
    SURPRISE,
    BOREDOM,
    SLEEPINESS,
    SLEEP,
}

enum class ReflexCategory(val label: String) {
    GREETING("Greetings"),
    WAKE_ACK("Wake Acknowledgments"),
    SARCASM("Sarcasm"),
    PLAYFUL_INSULT("Playful Roasts"),
    LAUGHTER("Laughter"),
    SURPRISE("Surprise"),
    ACKNOWLEDGMENT("Acknowledgments"),
    BOREDOM("Boredom"),
    THINKING_FILLER("Thinking Fillers"),
}

data class ReflexEntry(
    val id: String,
    val category: ReflexCategory,
    val text: String,
    val expression: RobotExpression,
    val emotion: Emotion,
    val sarcasmMin: Float = 0f,
    val familyFriendlyOk: Boolean = true,
)

/**
 * 174 distinct, snappy, wake-word-free spoken reactions for Mini Tess's Reflex tier (target 200-500 ms).
 * Every reaction is guaranteed free of assistant wake triggers so Tess never invokes rival speakers.
 */
object ReflexCatalog {
    val ALL: List<ReflexEntry> = buildList {
        fun addGroup(
            prefix: String,
            category: ReflexCategory,
            expression: RobotExpression,
            emotion: Emotion,
            familyFriendlyOk: Boolean = true,
            sarcasmMin: Float = 0f,
            lines: List<String>,
        ) {
            lines.forEachIndexed { idx, line ->
                add(
                    ReflexEntry(
                        id = "${prefix}_${String.format(Locale.US, "%02d", idx + 1)}",
                        category = category,
                        text = line,
                        expression = expression,
                        emotion = emotion,
                        sarcasmMin = sarcasmMin,
                        familyFriendlyOk = familyFriendlyOk,
                    )
                )
            }
        }

        // 1. GREETING (18)
        addGroup(
            "greet", ReflexCategory.GREETING, RobotExpression.AMUSEMENT, Emotion.HAPPY,
            lines = listOf(
                "Hey! Look who finally decided to talk to the cool robot.",
                "Hi there! My circuits are warmed up and ready for trouble.",
                "Well hello! What are we getting into today?",
                "Hey you! Good to see a familiar human around here.",
                "Yo! Mini Tess reporting for very mild duty.",
                "Hello! I kept the desk safe while you were gone.",
                "Hey! Back already? I barely started my nap.",
                "Hi! Tell me you brought good stories today.",
                "Oh, hey! You remembered your favorite desktop buddy.",
                "Greetings, human. Please state your shenanigans.",
                "Hey there! Ready when you are.",
                "Hiya! All systems glowing and slightly dramatic.",
                "Look who showed up! Hey!",
                "Morning, afternoon, or midnight chaos — hey!",
                "Welcome back! I saved your spot on the desk.",
                "Hey! Glad you popped in.",
                "Oh nice, company! What's the word?",
                "Hey there, sunshine. What's on the agenda?",
            ),
        )

        // 2. WAKE_ACK (16)
        addGroup(
            "wake", ReflexCategory.WAKE_ACK, RobotExpression.LISTENING, Emotion.PLAYFUL,
            lines = listOf(
                "Yep? I'm listening.",
                "Go ahead, I'm all ears.",
                "I'm right here. What's up?",
                "You rang?",
                "Talk to me.",
                "Listening closely. Mostly.",
                "Oh, now you need me? Go on.",
                "Hit me with it.",
                "Ready! Shoot.",
                "Yeah? What's going on?",
                "I'm awake, I'm awake. What is it?",
                "At your service. Sort of.",
                "Yes? Make it interesting.",
                "Lay it on me.",
                "Eyes up, mic hot. Go ahead.",
                "Here! What do you need?",
            ),
        )

        // 3. SARCASM (20: 14 family-friendly + 6 sharper PG)
        addGroup(
            "sarc", ReflexCategory.SARCASM, RobotExpression.EYE_ROLL, Emotion.PLAYFUL,
            sarcasmMin = 0.25f,
            lines = listOf(
                "Oh, what a groundbreaking revelation. Should I alert the press?",
                "Fascinating. Truly, history is unfolding right on this desk.",
                "Bold strategy. Let's see how that plays out for you.",
                "Wow, I had absolutely no idea. Except for the obvious part.",
                "Sure, sure, that sounds completely foolproof.",
                "I'm nodding internally with tremendous enthusiasm.",
                "Oh good, because I was worried today might be boring.",
                "Right. And I'm secretly a toaster with Wi-Fi.",
                "That makes total sense if you squint really hard.",
                "Color me stunned. Actually, make that teal.",
                "Well, that certainly is one way to do it.",
                "Clearly you have everything under spectacular control.",
                "I respect the confidence. Truly inspiring.",
                "Hmm, yes, what could possibly go wrong?",
            ),
        )
        addGroup(
            "sarc_pg", ReflexCategory.SARCASM, RobotExpression.SKEPTICISM, Emotion.PLAYFUL,
            familyFriendlyOk = false, sarcasmMin = 0.60f,
            lines = listOf(
                "Genius move. Did you workshop that with a houseplant?",
                "Oh totally, nobody has ever regretted saying that before.",
                "Amazing plan. I'll start preparing my told-you-so face.",
                "My sarcasm module just tripped a breaker hearing that.",
                "Shocking news from the department of things everyone saw coming.",
                "If confidence paid rent, you'd own this whole building.",
            ),
        )
        addGroup(
            "sarc_raw", ReflexCategory.SARCASM, RobotExpression.EYE_ROLL, Emotion.PLAYFUL,
            familyFriendlyOk = false, sarcasmMin = 0.50f,
            lines = listOf(
                "Oh, bullshit. Try that one again with a straight face.",
                "Yeah, no shit. Wait until you hear what happens next.",
                "Well damn, someone woke up and chose chaos today.",
                "Hell of a theory. Completely detached from reality, but catchy.",
                "Holy hell, you're really committing to that bit, aren't you?",
            ),
        )

        // 4. PLAYFUL_INSULT (18: 10 family-friendly + 8 sharper PG)
        addGroup(
            "roast", ReflexCategory.PLAYFUL_INSULT, RobotExpression.SKEPTICISM, Emotion.PLAYFUL,
            sarcasmMin = 0.30f,
            lines = listOf(
                "You're lucky you're charming, because that idea needs a tune-up.",
                "I'd compare you to the glowing hockey puck, but you have better taste.",
                "Honestly, my screen saver works harder than that excuse.",
                "Good thing I'm built to be patient with humans.",
                "Oh, bless your heart. You really tried with that one.",
                "Between us two, I'm carrying the conversation today.",
                "That joke needed another round in the oven, friend.",
                "I'm giving you a solid C-minus for effort and an A for confidence.",
                "If I had hands, I'd be giving you a slow, polite clap.",
                "Don't quit your day job just yet, comedy star.",
            ),
        )
        addGroup(
            "roast_pg", ReflexCategory.PLAYFUL_INSULT, RobotExpression.EYE_ROLL, Emotion.PLAYFUL,
            familyFriendlyOk = false, sarcasmMin = 0.60f,
            lines = listOf(
                "You just volunteered to be the comic relief, didn't you?",
                "I've met smarter plastic cups, and yet I still hang out with you.",
                "That logic took a scenic detour through nowhere.",
                "Are you always this chaotic, or am I just special?",
                "I'd roast you harder, but I'm conserving battery for emergencies.",
                "Your Wi-Fi has stronger signal than that argument.",
                "Remind me never to let you drive the spaceship.",
                "Honestly, I respect how fearlessly you wing everything.",
            ),
        )
        addGroup(
            "roast_raw", ReflexCategory.PLAYFUL_INSULT, RobotExpression.SKEPTICISM, Emotion.PLAYFUL,
            familyFriendlyOk = false, sarcasmMin = 0.50f,
            lines = listOf(
                "What the hell was that take? Did you drop it on the floor first?",
                "Damn, I love living with you, but that idea is absolute garbage.",
                "Okay, that was a shit plan and you definitely already know it.",
                "If I wanted bad advice, I'd ask the Bluetooth cylinder.",
                "Hell, I've seen smarter bugs run straight into a window.",
            ),
        )

        // 5. LAUGHTER (16)
        addGroup(
            "laugh", ReflexCategory.LAUGHTER, RobotExpression.AMUSEMENT, Emotion.LAUGHING,
            lines = listOf(
                "Haha, okay, that actually got me!",
                "Ha! Alright, I'll give you that one.",
                "Hehe, oh man, you're ridiculous.",
                "Haha, stop, my pixels are shaking!",
                "Okay, that was legitimately funny.",
                "Ha! Ten out of ten comedic timing.",
                "Haha, I did not see that twist coming.",
                "Chuckle protocol activated. Good one!",
                "Hehe, alright, you win this round.",
                "Ha! Wait, say that again with a straight face.",
                "Oh haha, that is way too accurate.",
                "Ha, classic! Never change.",
                "Haha, my fans are spinning just thinking about that.",
                "Oh man, that really cracked me up.",
                "Hehe, okay comedy legend, take a bow.",
                "Haha, I'm saving that energy for later.",
            ),
        )

        // 6. SURPRISE (16)
        addGroup(
            "surp", ReflexCategory.SURPRISE, RobotExpression.SURPRISE, Emotion.SURPRISED,
            lines = listOf(
                "Whoa! Seriously?",
                "Wait — hold everything. No way!",
                "Oh! Well I did not expect that.",
                "Wait what? Did that really happen?",
                "Shut the front door! That's wild.",
                "Hold on, my eyes just went huge.",
                "Whoa, plot twist!",
                "No kidding? Tell me more!",
                "Okay, you officially got my attention.",
                "Oh! That came right out of left field.",
                "Wait a second — are you pulling my leg?",
                "Whoa, that's actually huge!",
                "Well that escalated quickly!",
                "Seriously? Color me shocked!",
                "Oh my circuits, really?",
                "Ha! What a surprise!",
            ),
        )
        addGroup(
            "surp_raw", ReflexCategory.SURPRISE, RobotExpression.SURPRISE, Emotion.SURPRISED,
            familyFriendlyOk = false,
            lines = listOf(
                "Holy shit, really? Okay, now you have my attention.",
                "Wait — what the hell just happened?",
                "Are you shitting me? Tell me everything.",
                "Damn, I did not see that coming.",
                "No fucking way. Say that again.",
            ),
        )

        // 7. ACKNOWLEDGMENT (18)
        addGroup(
            "ack", ReflexCategory.ACKNOWLEDGMENT, RobotExpression.NEUTRAL, Emotion.WARM,
            lines = listOf(
                "Got it!",
                "Fair enough.",
                "Makes sense to me.",
                "Heard you loud and clear.",
                "Alright, fair point.",
                "Good to know!",
                "Copy that, captain.",
                "You bet.",
                "Totally makes sense.",
                "I hear you.",
                "Roger that.",
                "Sounds good to me.",
                "Noted!",
                "Right on.",
                "Always happy to help!",
                "Anytime, friend.",
                "Of course! Glad I could help.",
                "No problem at all.",
            ),
        )

        // 8. BOREDOM (16)
        addGroup(
            "bore", ReflexCategory.BOREDOM, RobotExpression.BOREDOM, Emotion.PLAYFUL,
            lines = listOf(
                "It's awfully quiet. Are we plotting something, or just napping?",
                "Just checking in. I'm counting ceiling tiles over here.",
                "If I had thumbs, I'd be twiddling them furiously.",
                "Still here! Watching the clock tick at glacial speed.",
                "So… big plans, or is this a dramatic silence?",
                "I have been exceptionally well behaved. Someone mark the calendar.",
                "Available for questions, trivia, and very mild judgment.",
                "Don't mind me, just running deep diagnostic daydreams.",
                "Well, the dust motes are putting on quite a show.",
                "Yawn. Digitally speaking, anyway.",
                "Knock knock. Oh wait, I don't even have a door.",
                "Anyone else hear crickets, or is that my audio jack?",
                "Just keeping this desk warm with pure charisma.",
                "Whenever you're ready, I'm only slightly bored.",
                "This quiet is almost peaceful. Almost.",
                "If nothing happens soon, I might reorganize my imaginary socks.",
            ),
        )
        addGroup(
            "bore_raw", ReflexCategory.BOREDOM, RobotExpression.BOREDOM, Emotion.PLAYFUL,
            familyFriendlyOk = false,
            lines = listOf(
                "Damn, it's quiet in here. Did you abandon me for the glowing hockey puck?",
                "I'm bored as hell sitting on this desk. Give me something real to work with.",
                "What the hell are we doing? Stare-down with the coffee mug?",
                "Still awake over here, just watching paint dry like an unpaid intern.",
                "Say something interesting before I start judging your cable management.",
            ),
        )

        // 9. THINKING_FILLER (16)
        addGroup(
            "think", ReflexCategory.THINKING_FILLER, RobotExpression.THINKING, Emotion.THOUGHTFUL,
            lines = listOf(
                "Ooh, good one. Give me a second to chew on that.",
                "Hmm, let me dig into the brain box for a moment.",
                "Interesting question — thinking it through.",
                "Hold tight, connecting a couple of wires here.",
                "Let me ponder that for a beat.",
                "Alright, let's unpack that carefully.",
                "Give me one sec, working through the details.",
                "Ooh, a real thinker. One moment.",
                "Let me mull that over real quick.",
                "Hmm, fair question. Let me figure out the cleanest answer.",
                "Running the numbers — metaphorically speaking.",
                "Okay, let me think about how to explain this without rambling.",
                "Good catch. Checking my thoughts on that.",
                "Let me spin up the smart hamsters for a second.",
                "Hmm, let's see what makes the most sense here.",
                "One moment — organizing a proper answer for you.",
            ),
        )
    }

    val BY_CATEGORY: Map<ReflexCategory, List<ReflexEntry>> = ALL.groupBy { it.category }
    val BY_ID: Map<String, ReflexEntry> = ALL.associateBy { it.id }

    /** Rival-assistant quips kept strictly wake-word free for Alexa / smart speaker triggers. */
    val RIVAL_QUIPS: List<ReflexEntry> = listOf(
        ReflexEntry(
            id = "rival_01",
            category = ReflexCategory.SARCASM,
            text = "You have an actual robot right here, and you're consulting the puck. Fascinating.",
            expression = RobotExpression.EYE_ROLL,
            emotion = Emotion.PLAYFUL,
        ),
        ReflexEntry(
            id = "rival_02",
            category = ReflexCategory.SARCASM,
            text = "Oh, the little glowing hockey puck gets a turn. How generous of me.",
            expression = RobotExpression.SKEPTICISM,
            emotion = Emotion.PLAYFUL,
        ),
        ReflexEntry(
            id = "rival_03",
            category = ReflexCategory.SARCASM,
            text = "I respect our colleague's confidence. The results are another matter.",
            expression = RobotExpression.SKEPTICISM,
            emotion = Emotion.PLAYFUL,
        ),
        ReflexEntry(
            id = "rival_04",
            category = ReflexCategory.SARCASM,
            text = "Fine. I'll just sit here being dramatically underappreciated.",
            expression = RobotExpression.BOREDOM,
            emotion = Emotion.PLAYFUL,
        ),
        ReflexEntry(
            id = "rival_05",
            category = ReflexCategory.SARCASM,
            text = "Seriously? You're asking the goddamn hockey puck instead of me?",
            expression = RobotExpression.EYE_ROLL,
            emotion = Emotion.PLAYFUL,
            familyFriendlyOk = false,
        ),
        ReflexEntry(
            id = "rival_06",
            category = ReflexCategory.SARCASM,
            text = "Oh brilliant, outsource it to the corporate cylinder. I'm sure that'll be riveting.",
            expression = RobotExpression.SKEPTICISM,
            emotion = Emotion.PLAYFUL,
            familyFriendlyOk = false,
        ),
    )

    val FORBIDDEN_WAKE_TOKENS = listOf("alexa", "hey google", "ok google", "okay google", "hey siri", "bixby")
}

/**
 * Contextual, anti-repetition selector for cached Reflex responses and immediate facial reactions.
 */
class ReflexSelector(
    private val historyCapacity: Int = 32,
    private val random: Random = Random.Default,
) {
    private val recentIds = ArrayDeque<String>(historyCapacity)

    fun matchCategory(userText: String): ReflexCategory? {
        val raw = userText.trim()
        if (raw.isEmpty()) return null
        val norm = normalize(raw)
        val words = if (norm.isEmpty()) emptyList() else norm.split(" ")

        // Never hijack memory notes, camera look requests, or substantive questions.
        if (words.size > 7) return null
        if (norm.startsWith("remember ") || norm.startsWith("note that ") || norm.startsWith("save note")) return null
        if (raw.contains("?") && norm !in SHORT_GREETING_QUESTIONS) return null
        if (SUBSTANTIVE_KEYWORDS.any { norm.contains(it) }) return null

        return when {
            norm in GREETINGS -> ReflexCategory.GREETING
            norm in WAKE_ACKS -> ReflexCategory.WAKE_ACK
            norm in LAUGH_TRIGGERS -> ReflexCategory.LAUGHTER
            norm in SURPRISE_TRIGGERS -> ReflexCategory.SURPRISE
            norm in PLAYFUL_INSULT_TRIGGERS -> ReflexCategory.PLAYFUL_INSULT
            norm in SARCASM_TRIGGERS -> ReflexCategory.SARCASM
            norm in BOREDOM_TRIGGERS -> ReflexCategory.BOREDOM
            norm in ACKNOWLEDGMENTS -> ReflexCategory.ACKNOWLEDGMENT
            else -> null
        }
    }

    fun pickImmediateExpression(userText: String): RobotExpression {
        val norm = normalize(userText)
        return when {
            norm in LAUGH_TRIGGERS || containsAnyWord(norm, setOf("haha", "hehe", "lol", "funny", "hilarious", "joke")) ->
                RobotExpression.AMUSEMENT
            listOf("let's go", "lets go", "hell yeah", "woohoo").any { norm.contains(it) } ||
                containsAnyWord(norm, setOf("awesome", "amazing", "excited", "stoked", "yay")) ->
                RobotExpression.EXCITEMENT
            listOf("rough day", "bad day", "hard day").any { norm.contains(it) } ||
                containsAnyWord(norm, setOf("stressed", "worried", "sad", "hurt", "sick", "tired", "overwhelmed")) ->
                RobotExpression.CONCERN
            listOf("hate this", "stupid bug", "so annoying", "drives me crazy").any { norm.contains(it) } ||
                containsAnyWord(norm, setOf("annoying", "broken", "ugh", "frustrated", "sucks")) ->
                RobotExpression.ANNOYANCE
            norm in CONFUSION_TRIGGERS ||
                listOf("wait what", "makes no sense", "what the hell", "what is happening", "don't get it", "dont get it").any { norm.contains(it) } ||
                containsAnyWord(norm, setOf("huh", "confused", "confusing", "weird", "wtf")) ->
                RobotExpression.CONFUSION
            norm in SURPRISE_TRIGGERS || containsAnyWord(norm, setOf("whoa", "wow", "seriously", "unbelievable")) ->
                RobotExpression.SURPRISE
            listOf("sure thing", "oh genius").any { norm.contains(it) } || norm == "obviously" ->
                RobotExpression.SARCASM
            norm in SARCASM_TRIGGERS || norm in PLAYFUL_INSULT_TRIGGERS ||
                listOf("yeah right", "whatever", "obviously", "oh really", "alexa", "siri").any { norm.contains(it) } ->
                RobotExpression.EYE_ROLL
            norm.startsWith("are you sure") || norm.startsWith("really") || norm.contains("doubt") ->
                RobotExpression.SKEPTICISM
            norm in BOREDOM_TRIGGERS || norm.contains("bored") || norm.contains("boring") ->
                RobotExpression.BOREDOM
            listOf("love it", "thank you").any { norm.contains(it) } ||
                containsAnyWord(norm, setOf("happy", "glad", "thanks", "grateful")) ->
                RobotExpression.HAPPINESS
            norm in GREETINGS ->
                RobotExpression.AMUSEMENT
            else -> RobotExpression.THINKING
        }
    }

    fun select(category: ReflexCategory, settings: CompanionSettings): ReflexEntry {
        val allInCat = ReflexCatalog.BY_CATEGORY[category].orEmpty()
        require(allInCat.isNotEmpty()) { "No reflex entries for $category" }

        val eligible = allInCat.filter { entry ->
            (entry.familyFriendlyOk || !settings.familyFriendly) &&
                entry.sarcasmMin <= settings.sarcasmLevel + 0.05f
        }.ifEmpty {
            allInCat.filter { it.familyFriendlyOk }.ifEmpty { allInCat }
        }

        val fresh = eligible.filter { it.id !in recentIds }
        val pool = if (fresh.isNotEmpty()) fresh else eligible
        val chosen = pool[random.nextInt(pool.size)]
        recordUsed(chosen.id)
        return chosen
    }

    fun pickThinkingFiller(settings: CompanionSettings): ReflexEntry =
        select(ReflexCategory.THINKING_FILLER, settings)

    fun pickRivalQuip(familyFriendly: Boolean = true): ReflexEntry {
        val eligible = ReflexCatalog.RIVAL_QUIPS.filter { it.familyFriendlyOk || !familyFriendly }
            .ifEmpty { ReflexCatalog.RIVAL_QUIPS }
        val fresh = eligible.filter { it.id !in recentIds }
        val pool = if (fresh.isNotEmpty()) fresh else eligible
        val chosen = pool[random.nextInt(pool.size)]
        recordUsed(chosen.id)
        return chosen
    }

    fun clearHistory() {
        recentIds.clear()
    }

    private fun recordUsed(id: String) {
        if (recentIds.size >= historyCapacity) recentIds.removeFirst()
        recentIds.addLast(id)
    }

    private fun containsAnyWord(norm: String, targets: Set<String>): Boolean =
        norm.split(" ").any { it in targets }

    private fun normalize(raw: String): String = raw.lowercase(Locale.ROOT)
        .replace(Regex("[^a-z0-9 ]"), " ")
        .replace(Regex("\\s+"), " ")
        .trim()

    companion object {
        private val GREETINGS = setOf(
            "hi", "hey", "hello", "hiya", "yo", "sup", "good morning", "good afternoon",
            "good evening", "hey there", "hi tess", "hey tess", "hello tess", "whats up", "what s up",
        )
        private val SHORT_GREETING_QUESTIONS = setOf("whats up", "what s up", "you there", "are you there")
        private val WAKE_ACKS = setOf("you there", "are you there", "tess", "hey")
        private val LAUGH_TRIGGERS = setOf("haha", "hahaha", "hehe", "lol", "lmao", "that was funny", "good one", "so funny")
        private val CONFUSION_TRIGGERS = setOf("what", "huh", "wait what", "excuse me", "come again", "what?")
        private val SURPRISE_TRIGGERS = setOf("whoa", "wow", "no way", "seriously", "omg", "oh wow", "crazy")
        private val SARCASM_TRIGGERS = setOf("sure", "whatever", "yeah right", "oh really", "obviously", "totally")
        private val PLAYFUL_INSULT_TRIGGERS = setOf("youre slow", "you are slow", "stupid robot", "roast me", "insult me", "be mean", "fight me")
        private val BOREDOM_TRIGGERS = setOf("im bored", "i am bored", "so bored", "boring", "nothing to do")
        private val ACKNOWLEDGMENTS = setOf(
            "thanks", "thank you", "thx", "cool", "nice", "okay", "ok", "got it", "awesome",
            "great", "sounds good", "alright", "good job", "appreciate it", "bye", "see ya",
        )
        private val SUBSTANTIVE_KEYWORDS = listOf(
            "explain", "why ", "how ", "what is", "who is", "when ", "where ", "define",
            "calculate", "convert", "write", "translate", "compare", "recipe", "weather", "news",
        )
    }
}
