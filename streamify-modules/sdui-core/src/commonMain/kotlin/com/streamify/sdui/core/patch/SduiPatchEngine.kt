/**
 * Patch application engine: validate-then-apply over the validator's shared structural
 * implementation, producing a new immutable document per accepted patch document.
 */
package com.streamify.sdui.core.patch

import com.streamify.sdui.contract.SduiPatch
import com.streamify.sdui.contract.SduiPatchDocument
import com.streamify.sdui.contract.SduiScreenDocument
import com.streamify.sdui.contract.ShellConfig
import com.streamify.sdui.core.validate.SduiValidationError
import com.streamify.sdui.core.validate.SduiValidator

/**
 * Validates and applies [SduiPatchDocument]s against a base screen document.
 *
 * Single source of truth: the structural application lives in [SduiValidator.applyPatches]
 * and is shared with [SduiValidator.validatePatch], so "validated" and "applied" can never
 * diverge. [apply] validates first — [SduiPatchOutcome.Rejected] carries every
 * [SduiValidationError] — and only then applies.
 *
 * [SduiPatchOutcome.Applied.applied] includes UpdateState entries, which perform no
 * structural change here: callers route them through the runtime store's applyUpdates
 * (SduiRuntime.applyPatch does exactly that); this engine only rewrites section structure.
 *
 * Revision semantics: the resulting document keeps the base document's revision — the server
 * bumps the revision in the next full bundle, which is also why consecutive patches chain
 * against the same revision until a fresh bundle arrives. A patch whose baseRevision
 * mismatches the base document is rejected (PATCH_REVISION_MISMATCH) and the caller refetches.
 */
class SduiPatchEngine(private val validator: SduiValidator) {

    /**
     * Outcome of one patch application.
     */
    sealed interface SduiPatchOutcome {
        /**
         * The patch document was valid and applied.
         *
         * @property document the NEW immutable post-patch document (base revision kept).
         * @property applied every patch of the document in order, INCLUDING UpdateState
         * entries (store-routed by the caller; no structural change here).
         */
        data class Applied(
            val document: SduiScreenDocument,
            val applied: List<SduiPatch>,
        ) : SduiPatchOutcome

        /** The patch document was invalid; every violation is listed in [errors]. */
        data class Rejected(val errors: List<SduiValidationError>) : SduiPatchOutcome
    }

    /**
     * Validates [patchDocument] against [base] under [shell], then applies it. Pure — no IO,
     * no suspension; safe to call from any context.
     */
    fun apply(
        base: SduiScreenDocument,
        patchDocument: SduiPatchDocument,
        shell: ShellConfig,
    ): SduiPatchOutcome {
        val verdict = validator.validatePatch(patchDocument, base, shell)
        if (!verdict.isValid) {
            return SduiPatchOutcome.Rejected(verdict.errors)
        }
        val document = validator.applyPatches(base, patchDocument)
        return SduiPatchOutcome.Applied(document = document, applied = patchDocument.patches)
    }
}
