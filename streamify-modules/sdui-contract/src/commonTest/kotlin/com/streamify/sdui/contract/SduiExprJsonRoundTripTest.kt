package com.streamify.sdui.contract

import kotlinx.serialization.builtins.ListSerializer
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals

/**
 * Canonical JSON round-trip tests for all 10 [SduiExpr] leaves and all 4 [SduiPredicate]
 * leaves, pinning their "type" discriminators, operator wire names and nesting behavior.
 */
class SduiExprJsonRoundTripTest {

    private val json = SduiContractJson.json

    /** Encodes, decodes and asserts structural equality; returns the encoded canonical text. */
    private fun roundTripExpr(expr: SduiExpr): String {
        val encoded = json.encodeToString(SduiExpr.serializer(), expr)
        assertEquals(expr, json.decodeFromString(SduiExpr.serializer(), encoded))
        return encoded
    }

    /** Encodes, decodes and asserts structural equality; returns the encoded canonical text. */
    private fun roundTripPredicate(predicate: SduiPredicate): String {
        val encoded = json.encodeToString(SduiPredicate.serializer(), predicate)
        assertEquals(predicate, json.decodeFromString(SduiPredicate.serializer(), encoded))
        return encoded
    }

    @Test
    fun boolLitRoundTrips() {
        val encoded = roundTripExpr(SduiExpr.BoolLit(false))
        assertContains(encoded, "\"type\":\"bool\"")
        assertContains(encoded, "\"value\":false")
    }

    @Test
    fun intLitRoundTrips() {
        val encoded = roundTripExpr(SduiExpr.IntLit(-42L))
        assertContains(encoded, "\"type\":\"int\"")
        assertContains(encoded, "\"value\":-42")
    }

    @Test
    fun doubleLitRoundTrips() {
        val encoded = roundTripExpr(SduiExpr.DoubleLit(0.5))
        assertContains(encoded, "\"type\":\"double\"")
        assertContains(encoded, "\"value\":0.5")
    }

    @Test
    fun stringLitRoundTrips() {
        val encoded = roundTripExpr(SduiExpr.StringLit("filters.genre"))
        assertContains(encoded, "\"type\":\"string\"")
        assertContains(encoded, "\"value\":\"filters.genre\"")
    }

    @Test
    fun nullLitEncodesAsExactlyTypeNull() {
        val encoded = roundTripExpr(SduiExpr.NullLit)
        assertEquals("""{"type":"null"}""", encoded)
    }

    @Test
    fun stateRefRoundTrips() {
        val encoded = roundTripExpr(SduiExpr.StateRef("filters.genre"))
        assertEquals("""{"type":"ref","ref":"filters.genre"}""", encoded)
    }

    @Test
    fun listLitRoundTripsWithMixedItems() {
        val encoded = roundTripExpr(
            SduiExpr.ListLit(
                listOf(
                    SduiExpr.IntLit(1),
                    SduiExpr.StringLit("a"),
                    SduiExpr.ListLit(listOf(SduiExpr.BoolLit(true))),
                ),
            ),
        )
        assertContains(encoded, "\"type\":\"list\"")
        assertContains(encoded, "\"items\":[")
        assertContains(encoded, "{\"type\":\"list\",\"items\":[{\"type\":\"bool\",\"value\":true}]}")
    }

    @Test
    fun emptyListLitOmitsItemsKey() {
        val encoded = roundTripExpr(SduiExpr.ListLit())
        assertEquals("""{"type":"list"}""", encoded)
    }

    @Test
    fun unaryRoundTripsWithNestedStateRef() {
        val encoded = roundTripExpr(SduiExpr.Unary(op = SduiUnaryOp.NOT, operand = SduiExpr.StateRef("flags.on")))
        assertContains(encoded, "\"type\":\"unary\"")
        assertContains(encoded, "\"op\":\"not\"")
        assertContains(encoded, "\"operand\":{\"type\":\"ref\",\"ref\":\"flags.on\"}")
    }

    @Test
    fun binaryRoundTripsWithNestedUnaryOfStateRef() {
        val encoded = roundTripExpr(
            SduiExpr.Binary(
                op = SduiBinaryOp.ADD,
                left = SduiExpr.Unary(op = SduiUnaryOp.NEG, operand = SduiExpr.StateRef("score.raw")),
                right = SduiExpr.Binary(
                    op = SduiBinaryOp.MUL,
                    left = SduiExpr.IntLit(2),
                    right = SduiExpr.DoubleLit(0.5),
                ),
            ),
        )
        assertContains(encoded, "\"type\":\"binary\"")
        assertContains(encoded, "\"op\":\"add\"")
        assertContains(encoded, "\"left\":{\"type\":\"unary\",\"op\":\"neg\"")
        assertContains(encoded, "\"op\":\"mul\"")
    }

    @Test
    fun condRoundTripsWithComparePredicate() {
        val encoded = roundTripExpr(
            SduiExpr.Cond(
                condition = SduiPredicate.Compare(
                    left = SduiExpr.StateRef("filters.mode"),
                    op = SduiCompareOp.IN,
                    right = SduiExpr.ListLit(listOf(SduiExpr.StringLit("a"), SduiExpr.StringLit("b"))),
                ),
                thenExpr = SduiExpr.StringLit("in"),
                elseExpr = SduiExpr.NullLit,
            ),
        )
        assertContains(encoded, "\"type\":\"cond\"")
        assertContains(encoded, "\"condition\":{\"type\":\"cmp\"")
        assertContains(encoded, "\"op\":\"in\"")
        assertContains(encoded, "\"thenExpr\":{\"type\":\"string\"")
        assertContains(encoded, "\"elseExpr\":{\"type\":\"null\"}")
    }

    @Test
    fun notPredicateRoundTrips() {
        val encoded = roundTripPredicate(
            SduiPredicate.Not(
                SduiPredicate.Compare(
                    left = SduiExpr.StateRef("playlist.name"),
                    op = SduiCompareOp.STARTS_WITH,
                    right = SduiExpr.StringLit("The "),
                ),
            ),
        )
        assertContains(encoded, "\"type\":\"not\"")
        assertContains(encoded, "\"inner\":{\"type\":\"cmp\"")
        assertContains(encoded, "\"op\":\"starts_with\"")
    }

    @Test
    fun allOfPredicateRoundTripsWithMultipleChildren() {
        val encoded = roundTripPredicate(
            SduiPredicate.AllOf(
                listOf(
                    SduiPredicate.Compare(
                        left = SduiExpr.StateRef("a"),
                        op = SduiCompareOp.EQ,
                        right = SduiExpr.IntLit(1),
                    ),
                    SduiPredicate.Not(
                        SduiPredicate.AnyOf(
                            listOf(
                                SduiPredicate.Compare(
                                    left = SduiExpr.StateRef("b"),
                                    op = SduiCompareOp.GT,
                                    right = SduiExpr.IntLit(2),
                                ),
                                SduiPredicate.Compare(
                                    left = SduiExpr.StateRef("c"),
                                    op = SduiCompareOp.LT,
                                    right = SduiExpr.IntLit(3),
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )
        assertContains(encoded, "\"type\":\"all\"")
        assertContains(encoded, "\"predicates\":[")
        assertContains(encoded, "\"type\":\"any\"")
    }

    @Test
    fun anyOfPredicateRoundTripsWithMultipleChildren() {
        val encoded = roundTripPredicate(
            SduiPredicate.AnyOf(
                listOf(
                    SduiPredicate.AllOf(
                        listOf(
                            SduiPredicate.Compare(
                                left = SduiExpr.StateRef("a"),
                                op = SduiCompareOp.CONTAINS,
                                right = SduiExpr.StringLit("x"),
                            ),
                            SduiPredicate.Compare(
                                left = SduiExpr.StateRef("b"),
                                op = SduiCompareOp.ENDS_WITH,
                                right = SduiExpr.StringLit("y"),
                            ),
                        ),
                    ),
                    SduiPredicate.Compare(
                        left = SduiExpr.StateRef("d"),
                        op = SduiCompareOp.NOT_IN,
                        right = SduiExpr.ListLit(listOf(SduiExpr.StringLit("e"))),
                    ),
                ),
            ),
        )
        assertContains(encoded, "\"type\":\"any\"")
        assertContains(encoded, "\"op\":\"not_in\"")
        assertContains(encoded, "\"op\":\"contains\"")
    }

    @Test
    fun comparePredicateRoundTripsWithExpressionOperands() {
        val encoded = roundTripPredicate(
            SduiPredicate.Compare(
                left = SduiExpr.Binary(
                    op = SduiBinaryOp.ADD,
                    left = SduiExpr.StateRef("score.total"),
                    right = SduiExpr.IntLit(1),
                ),
                op = SduiCompareOp.GE,
                right = SduiExpr.StateRef("score.target"),
            ),
        )
        assertContains(encoded, "\"type\":\"cmp\"")
        assertContains(encoded, "\"op\":\"ge\"")
        assertContains(encoded, "\"left\":{\"type\":\"binary\"")
    }

    @Test
    fun emptyAllOfAndAnyOfOmitPredicatesKey() {
        assertEquals("""{"type":"all"}""", roundTripPredicate(SduiPredicate.AllOf()))
        assertEquals("""{"type":"any"}""", roundTripPredicate(SduiPredicate.AnyOf()))
    }

    @Test
    fun mixedExpressionListsRoundTripThroughListSerializer() {
        val exprs = listOf(
            SduiExpr.BoolLit(true),
            SduiExpr.StateRef("a.b"),
            SduiExpr.Binary(op = SduiBinaryOp.COALESCE, left = SduiExpr.NullLit, right = SduiExpr.IntLit(7)),
        )
        val listSerializer = ListSerializer(SduiExpr.serializer())
        val encoded = json.encodeToString(listSerializer, exprs)
        val decoded = json.decodeFromString(listSerializer, encoded)
        assertEquals(exprs, decoded)
        assertContains(encoded, "\"op\":\"coalesce\"")
    }
}
