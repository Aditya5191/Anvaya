package com.androidmcp.companion.anvaya.onboarding

import com.androidmcp.companion.anvaya.context.MemoryStore

data class OnboardingStep(
    val key: String,
    val question: String,
    val hint: String,
    val validator: (String) -> Boolean = { it.isNotBlank() },
)

class OnboardingFlow(private val memoryStore: MemoryStore) {

    private val steps = listOf(
        OnboardingStep(
            key = "name",
            question = "Hey there! I'm your personal voice assistant. What's your name?",
            hint = "Your name",
        ),
        OnboardingStep(
            key = "language",
            question = "Nice to meet you, {name}! What language do you prefer? English, Hindi, or both?",
            hint = "English, Hindi, or both",
            validator = { it.isNotBlank() },
        ),
        OnboardingStep(
            key = "speech_pace",
            question = "How fast should I speak? Normal, slow, or fast?",
            hint = "Normal, slow, or fast",
            validator = { it.lowercase() in listOf("normal", "slow", "fast") || it.isNotBlank() },
        ),
        OnboardingStep(
            key = "accessibility_needs",
            question = "Do you have any accessibility needs I should know about? For example: visual, motor, or none.",
            hint = "Visual, motor, or none",
        ),
        OnboardingStep(
            key = "agent_name",
            question = "Last thing — what would you like to call me?",
            hint = "Give me a name!",
        ),
    )

    private var currentStepIndex = 0
    private val collectedValues = mutableMapOf<String, String>()

    fun isComplete(): Boolean = currentStepIndex >= steps.size

    fun getCurrentStep(): OnboardingStep? {
        if (isComplete()) return null
        return steps[currentStepIndex]
    }

    fun getCurrentQuestion(): String {
        val step = getCurrentStep() ?: return ""
        var q = step.question
        for ((k, v) in collectedValues) {
            q = q.replace("{$k}", v)
        }
        return q
    }

    fun processAnswer(answer: String): String? {
        val step = getCurrentStep() ?: return null
        val cleaned = answer.trim()

        if (!step.validator(cleaned)) {
            return "I didn't quite get that. ${step.hint}"
        }

        val value = when (step.key) {
            "speech_pace" -> {
                val lower = cleaned.lowercase()
                when {
                    "slow" in lower -> "slow"
                    "fast" in lower -> "fast"
                    else -> "normal"
                }
            }
            "accessibility_needs" -> {
                val lower = cleaned.lowercase()
                when {
                    "visual" in lower || "blind" in lower -> "visual"
                    "motor" in lower -> "motor"
                    "none" in lower || "no" in lower -> "none"
                    else -> cleaned
                }
            }
            else -> cleaned
        }

        collectedValues[step.key] = value
        memoryStore.setProfileValue(step.key, value)
        currentStepIndex++

        if (isComplete()) {
            memoryStore.setProfileValue("onboarding_complete", "true")
            val name = collectedValues["name"] ?: "friend"
            val agentName = collectedValues["agent_name"] ?: "Anvaya"
            return "All set, $name! I'm $agentName. Hold the power button anytime and I'll pop up, wherever you are."
        }

        return getCurrentQuestion()
    }

    fun getAgentName(): String = collectedValues["agent_name"] ?: "anvaya"
}
