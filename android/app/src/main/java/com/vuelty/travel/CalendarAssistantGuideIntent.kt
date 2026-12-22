package com.vuelty.travel

import java.util.Locale

private val activityGuidePrompt = Regex(
    """(?:(?:find|suggest|show)(?: me)? (?:some )?(?:activities|things to do)|""" +
        """search(?: online)? for (?:activities|things to do)|what (?:can|should) (?:i|we) do|""" +
        """(?:חפש(?:י)?|מצא(?:י)?|תמצא(?:י)?|תציע(?:י)?)(?: לי)? (?:פעילויות|דברים לעשות)|מה אפשר לעשות)""",
)
private val lodgingGuidePrompt = Regex(
    """(?:(?:search(?: online)? for|browse) (?:places to stay|lodging|hotels)|""" +
        """(?:find|suggest|show)(?: me)? (?:some |a )?(?:places to stay|place to stay|lodging|hotels?)|""" +
        """where (?:can|should|do) (?:i|we) (?:sleep|stay)|""" +
        """(?:חפש(?:י)?|מצא(?:י)?|תמצא(?:י)?|תציע(?:י)?)(?: לי)?(?: באינטרנט)? (?:מלון|מלונות|מקום לישון|מקומות לינה)|""" +
        """(?:איפה|היכן) (?:אפשר לישון|נישן))""",
)

/** Open destination-wide browsing only for unqualified prompts, never for a date or another city. */
internal fun calendarAssistantGuideIntent(prompt: String): TravelGuideKind? {
    if (prompt.length > 180 || prompt.any(Char::isISOControl)) return null
    val words = prompt.trim().trimEnd('?', '.', '!').trim()
        .lowercase(Locale.ROOT).replace(Regex("""\s+"""), " ")
    return when {
        activityGuidePrompt.matches(words) -> TravelGuideKind.Activities
        lodgingGuidePrompt.matches(words) -> TravelGuideKind.Lodging
        else -> null
    }
}
