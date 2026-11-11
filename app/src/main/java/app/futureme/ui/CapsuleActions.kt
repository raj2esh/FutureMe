package app.futureme.ui

import app.futureme.AppContainer
import app.futureme.domain.CapsuleKind
import app.futureme.domain.LetterContent
import app.futureme.domain.Templates
import kotlinx.coroutines.flow.first

object CapsuleActions {
    /** Starts a letter. Reuses an untouched blank draft instead of piling up empty ones. */
    suspend fun startDraft(c: AppContainer, kind: CapsuleKind = CapsuleKind.GENERAL): String {
        if (kind == CapsuleKind.GENERAL) {
            c.capsules.observeSummaries().first().firstOrNull { it.isBlankDraft && it.kind == CapsuleKind.GENERAL }?.let { return it.id }
        }
        val t = Templates.forKind(kind)
        return c.capsules.createDraft(kind, t.title, LetterContent(body = t.body))
    }
}
