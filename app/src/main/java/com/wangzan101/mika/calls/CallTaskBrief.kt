package com.wangzan101.mika.calls

import com.wangzan101.mika.R
import com.wangzan101.mika.i18n.tr
import kotlinx.serialization.Serializable
import java.util.Collections

/** The owner's objective for a single outgoing call. It does not record a business outcome. */
@Serializable
data class CallTaskBrief(
    val goal: String,
    val questions: List<String> = emptyList(),
    val context: String = "",
    val constraints: String = "",
) {
    /** Validate before dialing and detach the pending call from any mutable form inputs. */
    fun validatedSnapshot(): CallTaskBrief {
        val normalizedGoal = goal.trim()
        val normalizedContext = context.trim()
        val normalizedConstraints = constraints.trim()
        require(normalizedGoal.length in 1..MAX_GOAL_CHARS) { tr(R.string.calls_more_task_goal_range, MAX_GOAL_CHARS) }
        require(questions.size <= MAX_QUESTIONS) { tr(R.string.calls_more_task_questions_max, MAX_QUESTIONS) }
        val normalizedQuestions = questions.map(String::trim)
        require(normalizedQuestions.all { it.length in 1..MAX_QUESTION_CHARS }) {
            tr(R.string.calls_more_task_question_range, MAX_QUESTION_CHARS)
        }
        require(normalizedContext.length <= MAX_CONTEXT_CHARS) { tr(R.string.calls_more_task_context_max, MAX_CONTEXT_CHARS) }
        require(normalizedConstraints.length <= MAX_CONSTRAINT_CHARS) {
            tr(R.string.calls_more_task_constraints_max, MAX_CONSTRAINT_CHARS)
        }
        return CallTaskBrief(normalizedGoal, Collections.unmodifiableList(normalizedQuestions),
            normalizedContext, normalizedConstraints)
    }

    override fun toString(): String = "CallTaskBrief(questions=${questions.size})"

    companion object {
        const val MAX_GOAL_CHARS = 400
        const val MAX_QUESTIONS = 8
        const val MAX_QUESTION_CHARS = 200
        const val MAX_CONTEXT_CHARS = 1_000
        const val MAX_CONSTRAINT_CHARS = 600
    }
}
