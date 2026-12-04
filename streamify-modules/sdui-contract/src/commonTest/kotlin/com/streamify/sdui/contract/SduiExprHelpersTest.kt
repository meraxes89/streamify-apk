package com.streamify.sdui.contract

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Structural tests for the allocation-light expression helpers: [SduiExpr.depth],
 * [SduiPredicate.depth], [SduiExpr.collectRefs] and [SduiPredicate.collectRefs], including
 * the exact semantics of the [SduiLimits.MAX_EXPR_DEPTH] boundary.
 */
class SduiExprHelpersTest {

    @Test
    fun everyLeafExpressionHasDepthOne() {
        assertEquals(1, SduiExpr.BoolLit(true).depth())
        assertEquals(1, SduiExpr.IntLit(Long.MAX_VALUE).depth())
        assertEquals(1, SduiExpr.DoubleLit(0.5).depth())
        assertEquals(1, SduiExpr.StringLit("s").depth())
        assertEquals(1, SduiExpr.NullLit.depth())
        assertEquals(1, SduiExpr.StateRef("filters.genre").depth())
    }

    @Test
    fun unaryAndBinaryAddOneLevelOverTheirOperands() {
        assertEquals(2, SduiExpr.Unary(SduiUnaryOp.NEG, SduiExpr.IntLit(1)).depth())
        assertEquals(2, SduiExpr.Binary(SduiBinaryOp.ADD, SduiExpr.IntLit(1), SduiExpr.IntLit(2)).depth())
        assertEquals(3, SduiExpr.Binary(SduiBinaryOp.ADD, SduiExpr.Unary(SduiUnaryOp.NEG, SduiExpr.IntLit(1)), SduiExpr.IntLit(2)).depth())
    }

    @Test
    fun leftNestedBinaryChainsGrowOneDepthPerLevel() {
        // b2 = (ref + 1); b3 = (b2 + 1); ... each wrapper adds exactly one level.
        var chain: SduiExpr = SduiExpr.StateRef("a")
        var expectedDepth = 1
        repeat(5) {
            chain = SduiExpr.Binary(SduiBinaryOp.ADD, chain, SduiExpr.IntLit(1))
            expectedDepth += 1
            assertEquals(expectedDepth, chain.depth())
        }
        assertEquals(6, chain.depth())
    }

    @Test
    fun condDepthIncludesPredicateDepth() {
        val shallowPredicate = SduiPredicate.Compare(
            left = SduiExpr.IntLit(1),
            op = SduiCompareOp.EQ,
            right = SduiExpr.IntLit(1),
        )
        // predicate depth 2, both branches depth 1 -> cond depth 3
        assertEquals(2, shallowPredicate.depth())
        assertEquals(3, SduiExpr.Cond(shallowPredicate, SduiExpr.IntLit(1), SduiExpr.IntLit(2)).depth())

        val deepPredicate = SduiPredicate.Compare(
            left = SduiExpr.Binary(SduiBinaryOp.ADD, SduiExpr.StateRef("a"), SduiExpr.StateRef("b")),
            op = SduiCompareOp.EQ,
            right = SduiExpr.IntLit(0),
        )
        // predicate depth 3, thenExpr 1, elseExpr 2 -> cond depth 4
        assertEquals(3, deepPredicate.depth())
        assertEquals(4, SduiExpr.Cond(deepPredicate, SduiExpr.IntLit(1), SduiExpr.Unary(SduiUnaryOp.NEG, SduiExpr.IntLit(1))).depth())
    }

    @Test
    fun listLitDepthIsOnePlusDeepestItem() {
        assertEquals(1, SduiExpr.ListLit().depth())
        assertEquals(2, SduiExpr.ListLit(listOf(SduiExpr.IntLit(1))).depth())
        assertEquals(3, SduiExpr.ListLit(listOf(SduiExpr.Binary(SduiBinaryOp.ADD, SduiExpr.IntLit(1), SduiExpr.IntLit(2)))).depth())
        assertEquals(4, SduiExpr.ListLit(listOf(SduiExpr.ListLit(listOf(SduiExpr.Binary(SduiBinaryOp.ADD, SduiExpr.StateRef("a"), SduiExpr.IntLit(1)))))).depth())
    }

    @Test
    fun predicateDepthsFollowTheSameRules() {
        assertEquals(2, SduiPredicate.Compare(SduiExpr.StateRef("a"), SduiCompareOp.EQ, SduiExpr.IntLit(1)).depth())
        assertEquals(2, SduiPredicate.Not(SduiPredicate.AllOf()).depth())
        assertEquals(3, SduiPredicate.AllOf(listOf(SduiPredicate.Compare(SduiExpr.IntLit(1), SduiCompareOp.EQ, SduiExpr.IntLit(1)))).depth())
        assertEquals(4, SduiPredicate.AnyOf(listOf(SduiPredicate.Not(SduiPredicate.Compare(SduiExpr.IntLit(1), SduiCompareOp.EQ, SduiExpr.IntLit(1))))).depth())
        // Nested predicate lists: deepest child is the Not(...) of depth 4, so the outer AllOf is 5.
        assertEquals(
            5,
            SduiPredicate.AllOf(
                listOf(
                    SduiPredicate.AllOf(),
                    SduiPredicate.Not(SduiPredicate.AnyOf(listOf(SduiPredicate.Not(SduiPredicate.AllOf())))),
                ),
            ).depth(),
        )
    }

    @Test
    fun expressionsOfDepthExactlyMaxExprDepthAreTheLastLegalDepth() {
        var maxDepthExpr: SduiExpr = SduiExpr.StateRef("a")
        repeat(SduiLimits.MAX_EXPR_DEPTH - 1) {
            maxDepthExpr = SduiExpr.Binary(SduiBinaryOp.ADD, maxDepthExpr, SduiExpr.IntLit(1))
        }
        assertEquals(SduiLimits.MAX_EXPR_DEPTH, maxDepthExpr.depth())
        assertTrue(maxDepthExpr.depth() <= SduiLimits.MAX_EXPR_DEPTH)

        val overMaxExpr = SduiExpr.Binary(SduiBinaryOp.ADD, maxDepthExpr, SduiExpr.IntLit(1))
        assertEquals(SduiLimits.MAX_EXPR_DEPTH + 1, overMaxExpr.depth())
        assertFalse(overMaxExpr.depth() <= SduiLimits.MAX_EXPR_DEPTH)
    }

    @Test
    fun predicatesOfDepthExactlyMaxExprDepthAreTheLastLegalDepth() {
        var maxDepthPredicate: SduiPredicate =
            SduiPredicate.Compare(SduiExpr.StateRef("a"), SduiCompareOp.EQ, SduiExpr.IntLit(1))
        repeat(SduiLimits.MAX_EXPR_DEPTH - 2) {
            maxDepthPredicate = SduiPredicate.Not(maxDepthPredicate)
        }
        assertEquals(SduiLimits.MAX_EXPR_DEPTH, maxDepthPredicate.depth())
        assertTrue(maxDepthPredicate.depth() <= SduiLimits.MAX_EXPR_DEPTH)

        val overMaxPredicate = SduiPredicate.Not(maxDepthPredicate)
        assertEquals(SduiLimits.MAX_EXPR_DEPTH + 1, overMaxPredicate.depth())
        assertFalse(overMaxPredicate.depth() <= SduiLimits.MAX_EXPR_DEPTH)
    }

    @Test
    fun collectRefsIsEmptyForClosedExpressions() {
        assertEquals(emptySet(), SduiExpr.IntLit(1).collectRefs())
        assertEquals(emptySet(), SduiExpr.NullLit.collectRefs())
        assertEquals(
            emptySet(),
            SduiExpr.Binary(SduiBinaryOp.ADD, SduiExpr.IntLit(1), SduiExpr.StringLit("a")).collectRefs(),
        )
        assertEquals(
            emptySet(),
            SduiExpr.ListLit(listOf(SduiExpr.BoolLit(true), SduiExpr.ListLit())).collectRefs(),
        )
    }

    @Test
    fun collectRefsGathersAndDedupesNestedRefs() {
        val expr = SduiExpr.Binary(
            op = SduiBinaryOp.ADD,
            left = SduiExpr.StateRef("a.b"),
            right = SduiExpr.Unary(SduiUnaryOp.NEG, SduiExpr.StateRef("a.b")),
        )
        assertEquals(setOf("a.b"), expr.collectRefs())

        val twoRefs = SduiExpr.Binary(
            op = SduiBinaryOp.ADD,
            left = SduiExpr.StateRef("score.raw"),
            right = SduiExpr.Binary(SduiBinaryOp.MUL, SduiExpr.StateRef("score.modifier"), SduiExpr.IntLit(2)),
        )
        assertEquals(setOf("score.raw", "score.modifier"), twoRefs.collectRefs())
    }

    @Test
    fun collectRefsIncludesRefsInsideCondPredicates() {
        val expr = SduiExpr.Cond(
            condition = SduiPredicate.Compare(
                left = SduiExpr.StateRef("flags.on"),
                op = SduiCompareOp.EQ,
                right = SduiExpr.StateRef("flags.mode"),
            ),
            thenExpr = SduiExpr.StateRef("then.branch"),
            elseExpr = SduiExpr.ListLit(listOf(SduiExpr.StateRef("else.branch"), SduiExpr.StateRef("flags.on"))),
        )
        assertEquals(setOf("flags.on", "flags.mode", "then.branch", "else.branch"), expr.collectRefs())
    }

    @Test
    fun predicateCollectRefsWalksComparisonOperandsAndNesting() {
        val predicate = SduiPredicate.Not(
            SduiPredicate.AnyOf(
                listOf(
                    SduiPredicate.Compare(SduiExpr.StateRef("p.a"), SduiCompareOp.EQ, SduiExpr.IntLit(0)),
                    SduiPredicate.AllOf(
                        listOf(
                            SduiPredicate.Compare(SduiExpr.StateRef("p.b"), SduiCompareOp.GT, SduiExpr.IntLit(1)),
                            SduiPredicate.Compare(SduiExpr.StateRef("p.c"), SduiCompareOp.ENDS_WITH, SduiExpr.StringLit("x")),
                        ),
                    ),
                ),
            ),
        )
        assertEquals(setOf("p.a", "p.b", "p.c"), predicate.collectRefs())
    }

    @Test
    fun predicateCollectRefsIsEmptyForClosedPredicates() {
        assertEquals(
            emptySet(),
            SduiPredicate.Not(SduiPredicate.AllOf()).collectRefs(),
        )
        assertEquals(
            emptySet(),
            SduiPredicate.Compare(SduiExpr.IntLit(1), SduiCompareOp.EQ, SduiExpr.StringLit("1")).collectRefs(),
        )
    }

    @Test
    fun deepExpressionAndPredicateTreesDoNotOverflowStack() {
        var expr: SduiExpr = SduiExpr.StateRef("deep.ref")
        repeat(5_000) {
            expr = SduiExpr.Unary(SduiUnaryOp.NEG, expr)
        }
        assertEquals(5_001, expr.depth())
        assertEquals(setOf("deep.ref"), expr.collectRefs())
    }
}
