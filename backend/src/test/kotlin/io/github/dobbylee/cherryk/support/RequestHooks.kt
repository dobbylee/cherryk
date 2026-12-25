package io.github.dobbylee.cherryk.support

import io.github.dobbylee.cherryk.application.correction.CorrectionMistake
import io.github.dobbylee.cherryk.application.correction.CorrectionPersistence
import io.github.dobbylee.cherryk.application.correction.CorrectionPersistenceInput
import io.github.dobbylee.cherryk.application.correction.CorrectionProvider
import io.github.dobbylee.cherryk.application.correction.CorrectionResult
import io.github.dobbylee.cherryk.application.correction.TransactionalCorrectionPersistence
import io.github.dobbylee.cherryk.application.ocr.OcrProvider
import io.github.dobbylee.cherryk.application.ocr.OcrResult
import io.github.dobbylee.cherryk.domain.correction.MistakeSeverity
import io.github.dobbylee.cherryk.domain.grammar.DetailTag
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Primary
import java.util.concurrent.atomic.AtomicInteger

/** Runs test code at fixed points of a correction or OCR request, on the thread of that request. */
class RequestHooks {
    val providerCalls = AtomicInteger()

    @Volatile
    var duringProviderCall: () -> Unit = {}

    @Volatile
    var afterCorrectionIsStored: () -> Unit = {}

    fun reset() {
        providerCalls.set(0)
        duringProviderCall = {}
        afterCorrectionIsStored = {}
    }

    internal fun providerCalled() {
        providerCalls.incrementAndGet()
        duringProviderCall()
    }

    companion object {
        const val ORIGINAL_TEXT = "저는 비밀 학교에 공부했어요."
        const val CORRECTED_TEXT = "저는 비밀 학교에서 공부했어요."
        const val EXTRACTED_TEXT = "사진 속 비밀 문장입니다."
    }
}

@TestConfiguration(proxyBeanMethods = false)
class RequestHooksConfiguration {
    @Bean
    fun requestHooks() = RequestHooks()

    @Bean
    @Primary
    fun hookedCorrectionProvider(hooks: RequestHooks) =
        CorrectionProvider {
            hooks.providerCalled()
            CorrectionResult(
                correctedText = RequestHooks.CORRECTED_TEXT,
                explanationEn = "Use 에서 for the place where an action happens.",
                mistakes =
                    listOf(
                        CorrectionMistake(
                            detailTag = DetailTag.PARTICLE_LOCATION,
                            errorPattern = null,
                            originalPart = "학교에",
                            correctedPart = "학교에서",
                            explanationEn = "The action happens at school.",
                            severity = MistakeSeverity.MINOR,
                        ),
                    ),
            )
        }

    @Bean
    @Primary
    fun hookedOcrProvider(hooks: RequestHooks) =
        OcrProvider {
            hooks.providerCalled()
            OcrResult(extractedText = RequestHooks.EXTRACTED_TEXT)
        }

    @Bean
    @Primary
    fun hookedCorrectionPersistence(
        persistence: TransactionalCorrectionPersistence,
        hooks: RequestHooks,
    ) = object : CorrectionPersistence {
        override fun persist(input: CorrectionPersistenceInput) =
            persistence.persist(input).also { hooks.afterCorrectionIsStored() }
    }
}
