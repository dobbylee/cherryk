package io.github.dobbylee.cherryk.infrastructure.provider.openai

import io.github.dobbylee.cherryk.application.quiz.QuizDraftProviderInput
import io.github.dobbylee.cherryk.domain.grammar.DetailTag
import io.github.dobbylee.cherryk.domain.grammar.ErrorPattern
import io.github.dobbylee.cherryk.domain.grammar.GrammarTag

/** Construction rules for the requested classification of a grammar quiz. */
internal fun grammarDraftInstructions(input: QuizDraftProviderInput): List<String> =
    listOfNotNull(
        input.detailTag?.let { detailTag ->
            "detailTag is the exact learning target and takes precedence over the broader tag. " +
                detailTagRule(detailTag)
        },
        input.errorPattern?.let(::errorPatternRule),
        when (input.tag) {
            GrammarTag.HONORIFIC ->
                if (input.detailTag == null) "$DISTINCT_HONORIFIC_RULE $VARIED_HONORIFIC_RULE" else DISTINCT_HONORIFIC_RULE
            GrammarTag.SPACING -> SPACING_RULE
            else -> null
        },
    )

private fun detailTagRule(detailTag: DetailTag): String =
    when (detailTag) {
        DetailTag.PARTICLE_SUBJECT ->
            "Test the subject particles 이/가 or honorific 께서. The context must rule out the topic particles 은/는."
        DetailTag.PARTICLE_TOPIC ->
            "Test the topic particles 은/는 through topic or contrast. The context must rule out the subject particles 이/가."
        DetailTag.PARTICLE_OBJECT ->
            "Test the object particles 을/를 with a verb that needs a direct object."
        DetailTag.PARTICLE_LOCATION ->
            "Test the particles for place, direction, or recipient: 에, 에서, (으)로, 에게, 한테, 께."
        DetailTag.PARTICLE_OTHER ->
            "Test a particle that marks neither subject, topic, object, nor location, such as " +
                "도, 만, 의, 와/과, 하고, 부터, or 까지. Do not make 은/는 the correctAnswer."
        DetailTag.ENDING_TENSE ->
            "Test tense or intention endings such as 았/었, 겠, or (으)ㄹ 것이다. " +
                "A time expression must make only one tense valid."
        DetailTag.ENDING_CONNECTIVE ->
            "Test the ending that connects clauses or an auxiliary verb, such as -고, -아서/어서, -(으)니까, or -지만. " +
                "The relation between the clauses must make only one ending valid."
        DetailTag.ENDING_FINAL ->
            "Test the sentence-final ending that matches the sentence type: statement, question, request, or suggestion. " +
                "Keep one speech level in every answer."
        DetailTag.ENDING_ADNOMINAL ->
            "Test the ending that modifies a following noun: -는, -(으)ㄴ, or -(으)ㄹ."
        DetailTag.CONJUGATION_FORM ->
            "Test how a stem joins its ending, including irregular, passive, and causative forms. " +
                "Every distractor must be a wrongly built form of the same word with the same ending."
        DetailTag.WORD_MEANING ->
            "Test the content word whose meaning fits the sentence. Distractors must be the same part of speech."
        DetailTag.WORD_COLLOCATION ->
            "Test the word that Korean speakers use together with another word in the sentence. " +
                "Distractors must have a similar meaning but not combine with that word."
        DetailTag.SPELLING ->
            "Test the standard spelling of one word. Every distractor must be a misspelling of the correctAnswer, " +
                "not a different word, and must not differ from it only in spacing."
        DetailTag.SPACING ->
            "Test where the words of one sentence are separated."
        DetailTag.WORD_ORDER ->
            "Test word order, including the position of 안 and 못. Every answer must be a complete sentence that " +
                "contains the same words, and only correctAnswer may have an acceptable order."
        DetailTag.HONORIFIC_SUBJECT ->
            "Test honorifics that raise the person in the sentence: -(으)시-, 께서, or honorific vocabulary such as " +
                "드시다. Do not test the speech level toward the listener."
        DetailTag.SPEECH_LEVEL ->
            "Test a consistent speech level toward the listener: 해요체, 합쇼체, or 해체. sentenceKo must show the level " +
                "to match, and the answers must differ only in speech level."
        DetailTag.NATURALNESS ->
            "Test the natural expression among grammatical ones. Every answer must be a grammatical complete sentence, " +
                "and only correctAnswer may sound natural in the situation."
    }

private fun errorPatternRule(errorPattern: ErrorPattern): String =
    "errorPattern is the learner error to practice. If this rule conflicts with the detailTag rule, " +
        "follow the detailTag rule. " +
        when (errorPattern) {
            ErrorPattern.OMISSION ->
                "Learners leave the required form out, so sentenceKo must mark its place with ( ) and " +
                    "correctAnswer must supply it."
            ErrorPattern.ADDITION ->
                "Learners add an unnecessary form, so at least one distractor must contain one."
            ErrorPattern.SUBSTITUTION ->
                "Learners use a different valid form, so at least one distractor must be a real form that is wrong here."
            ErrorPattern.MISFORMATION ->
                "Learners choose the right item but build it wrongly, so at least one distractor must be a wrong form " +
                    "of the correctAnswer."
        }

private const val DISTINCT_HONORIFIC_RULE =
    "For honorific quizzes, use a distinct correctAnswer for every question in this response; " +
        "a different sentence with the same correctAnswer is not a different target."

private const val VARIED_HONORIFIC_RULE =
    "Vary the learning target across honorific particles, complete predicates, and honorific vocabulary."

private const val SPACING_RULE =
    "For spacing quizzes, sentenceKo must be intentionally incorrectly spaced. correctAnswer and every " +
        "distractor must contain exactly the same non-whitespace characters as sentenceKo and may differ " +
        "only in whitespace; correctAnswer must not equal sentenceKo."
