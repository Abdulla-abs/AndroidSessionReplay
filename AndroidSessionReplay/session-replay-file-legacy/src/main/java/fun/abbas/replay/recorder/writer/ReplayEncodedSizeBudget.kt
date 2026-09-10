package `fun`.abbas.replay.recorder.writer

import `fun`.abbas.replay.recorder.internal.safeAdd
import `fun`.abbas.replay.recorder.writer.model.ReplayDocument
import `fun`.abbas.replay.recorder.writer.model.ReplayEvent
import `fun`.abbas.replay.recorder.writer.model.ReplayFrame
import `fun`.abbas.replay.recorder.writer.model.ReplayHeader
import `fun`.abbas.replay.recorder.writer.model.ReplayResource
import java.util.concurrent.atomic.AtomicLong

sealed interface BudgetAppendResult {
    data class Accepted(val estimatedDocumentBytes: Long) : BudgetAppendResult

    data class WouldExceed(
        val currentBytes: Long,
        val candidateBytes: Long,
        val maxFileBytes: Long,
    ) : BudgetAppendResult
}

/**
 * Writer-thread-only UTF-8 size budget using the same serializers as the final file.
 * Estimates stay equal to a full [ReplayDocument] encode when appends use the same items.
 */
class ReplayEncodedSizeBudget(
    header: ReplayHeader,
    private val maxFileBytes: Long,
    private val finalizationHeadroomBytes: Long,
) {
    private var estimatedBytes: Long
    private var frameCount = 0
    private var eventCount = 0
    private var resourceCount = 0
    private val estimatedDocumentBytesAtomic = AtomicLong(0L)

    init {
        val empty = ReplayDocument(
            format = ReplayWriterValidator.FORMAT,
            version = ReplayWriterValidator.VERSION,
            header = header,
            frames = emptyList(),
            events = emptyList(),
            resources = emptyList(),
        )
        estimatedBytes = utf8ByteSize(ReplayJson.format.encodeToString(ReplayDocument.serializer(), empty))
        estimatedDocumentBytesAtomic.set(estimatedBytes)
    }

    val estimatedDocumentBytes: Long get() = estimatedDocumentBytesAtomic.get()

    fun tryAppendFrame(
        frame: ReplayFrame,
        reserveHeadroom: Boolean = true,
    ): BudgetAppendResult {
        val elementBytes = utf8ByteSize(
            ReplayJson.format.encodeToString(ReplayFrame.serializer(), frame),
        )
        val comma = if (frameCount > 0) 1L else 0L
        return tryAccept(elementBytes, comma, reserveHeadroom) {
            frameCount += 1
        }
    }

    fun tryAppendEvent(
        event: ReplayEvent,
        reserveHeadroom: Boolean = true,
    ): BudgetAppendResult {
        val elementBytes = utf8ByteSize(
            ReplayJson.format.encodeToString(ReplayEvent.serializer(), event),
        )
        val comma = if (eventCount > 0) 1L else 0L
        return tryAccept(elementBytes, comma, reserveHeadroom) {
            eventCount += 1
        }
    }

    fun tryAppendResource(
        resource: ReplayResource,
        reserveHeadroom: Boolean = true,
    ): BudgetAppendResult {
        val elementBytes = utf8ByteSize(
            ReplayJson.format.encodeToString(ReplayResource.serializer(), resource),
        )
        val comma = if (resourceCount > 0) 1L else 0L
        return tryAccept(elementBytes, comma, reserveHeadroom) {
            resourceCount += 1
        }
    }

    fun reset(header: ReplayHeader) {
        frameCount = 0
        eventCount = 0
        resourceCount = 0
        val empty = ReplayDocument(
            format = ReplayWriterValidator.FORMAT,
            version = ReplayWriterValidator.VERSION,
            header = header,
            frames = emptyList(),
            events = emptyList(),
            resources = emptyList(),
        )
        estimatedBytes = utf8ByteSize(ReplayJson.format.encodeToString(ReplayDocument.serializer(), empty))
        estimatedDocumentBytesAtomic.set(estimatedBytes)
    }

    private inline fun tryAccept(
        elementBytes: Long,
        commaBytes: Long,
        reserveHeadroom: Boolean,
        onAccept: () -> Unit,
    ): BudgetAppendResult {
        val candidateDelta = safeAdd(elementBytes, commaBytes)
            ?: return BudgetAppendResult.WouldExceed(
                currentBytes = estimatedBytes,
                candidateBytes = Long.MAX_VALUE,
                maxFileBytes = maxFileBytes,
            )
        val projected = safeAdd(estimatedBytes, candidateDelta)
            ?: return BudgetAppendResult.WouldExceed(
                currentBytes = estimatedBytes,
                candidateBytes = candidateDelta,
                maxFileBytes = maxFileBytes,
            )
        val withHeadroom = if (reserveHeadroom) {
            safeAdd(projected, finalizationHeadroomBytes)
                ?: return BudgetAppendResult.WouldExceed(
                    currentBytes = estimatedBytes,
                    candidateBytes = candidateDelta,
                    maxFileBytes = maxFileBytes,
                )
        } else {
            projected
        }
        if (withHeadroom > maxFileBytes) {
            return BudgetAppendResult.WouldExceed(
                currentBytes = estimatedBytes,
                candidateBytes = candidateDelta,
                maxFileBytes = maxFileBytes,
            )
        }
        estimatedBytes = projected
        estimatedDocumentBytesAtomic.set(estimatedBytes)
        onAccept()
        return BudgetAppendResult.Accepted(estimatedBytes)
    }

    companion object {
        fun utf8ByteSize(text: String): Long = text.toByteArray(Charsets.UTF_8).size.toLong()
    }
}
