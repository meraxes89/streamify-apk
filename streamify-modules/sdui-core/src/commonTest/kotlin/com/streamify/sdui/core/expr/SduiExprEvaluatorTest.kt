/**
 * Tests for [SduiExprEvaluator]: literals, state refs, every unary/binary operator with its
 * promotion and soft-failure (Null) semantics, predicate evaluation with fail-closed
 * comparisons and short-circuiting, the recursion depth guard, and the [SduiValue] JSON
 * coercion/display-string helpers.
 */
package com.streamify.sdui.core.expr

import com.streamify.sdui.contract.SduiBinaryOp
import com.streamify.sdui.contract.SduiCompareOp
import com.streamify.sdui.contract.SduiExpr
import com.streamify.sdui.contract.SduiLimits
import com.streamify.sdui.contract.SduiPredicate
import com.streamify.sdui.contract.SduiUnaryOp
import com.streamify.sdui.core.fakes.MapScope
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class SduiExprEvaluatorTest {

    private val evaluator = SduiExprEvaluator()

    // ------------------------------------------------------------- literals and refs

    @Test
    fun `literals evaluate to their own values`() {
        assertEquals(SduiValue.Bool(true), evaluator.evaluate(SduiExpr.BoolLit(true), MapScope()))
        assertEquals(SduiValue.IntNum(5), evaluator.evaluate(SduiExpr.IntLit(5), MapScope()))
        assertEquals(SduiValue.DoubleNum(2.5), evaluator.evaluate(SduiExpr.DoubleLit(2.5), MapScope()))
        assertEquals(SduiValue.Str("x"), evaluator.evaluate(SduiExpr.StringLit("x"), MapScope()))
        assertEquals(SduiValue.Null, evaluator.evaluate(SduiExpr.NullLit, MapScope()))
    }

    @Test
    fun `state refs read the scope verbatim and missing refs are Null`() {
        val scope = MapScope(
            mapOf(
                "playing" to SduiValue.Bool(true),
                // deep refs are looked up as one verbatim key, not resolved segment by segment
                "filters.genre" to SduiValue.Str("jazz"),
            ),
        )
        assertEquals(SduiValue.Bool(true), evaluator.evaluate(SduiExpr.StateRef("playing"), scope))
        assertEquals(SduiValue.Str("jazz"), evaluator.evaluate(SduiExpr.StateRef("filters.genre"), scope))
        assertEquals(SduiValue.Null, evaluator.evaluate(SduiExpr.StateRef("missing"), scope))
        assertEquals(SduiValue.Null, evaluator.evaluate(SduiExpr.StateRef("filters.missing"), scope))
    }

    // ------------------------------------------------------------- unary operators

    @Test
    fun `NOT inverts bools and degrades other kinds to Null`() {
        assertEquals(SduiValue.Bool(false), eval(un(SduiUnaryOp.NOT, boolLit(true))))
        assertEquals(SduiValue.Bool(true), eval(un(SduiUnaryOp.NOT, boolLit(false))))
        assertEquals(SduiValue.Null, eval(un(SduiUnaryOp.NOT, intLit(1))))
        assertEquals(SduiValue.Null, eval(un(SduiUnaryOp.NOT, stateRef("missing"))))
    }

    @Test
    fun `NEG negates numbers and degrades other kinds to Null`() {
        assertEquals(SduiValue.IntNum(-7), eval(un(SduiUnaryOp.NEG, intLit(7))))
        assertEquals(SduiValue.DoubleNum(-2.5), eval(un(SduiUnaryOp.NEG, doubleLit(2.5))))
        assertEquals(SduiValue.Null, eval(un(SduiUnaryOp.NEG, stringLit("7"))))
        assertEquals(SduiValue.Null, eval(un(SduiUnaryOp.NEG, boolLit(true))))
    }

    // ------------------------------------------------------------- AND / OR

    @Test
    fun `AND enforces bool operands and short-circuits on false`() {
        val shortCircuit = MapScope(mapOf("a" to SduiValue.Bool(false)))
        assertEquals(SduiValue.Bool(false), eval(bin(SduiBinaryOp.AND, stateRef("a"), stateRef("b")), shortCircuit))
        assertNull(shortCircuit.reads["b"], "a false left operand must skip the right operand")

        assertEquals(SduiValue.Bool(true), eval(bin(SduiBinaryOp.AND, boolLit(true), boolLit(true))))

        // a non-bool left operand degrades to Null without evaluating the right side
        val badLeft = MapScope()
        assertEquals(SduiValue.Null, eval(bin(SduiBinaryOp.AND, intLit(1), stateRef("never")), badLeft))
        assertNull(badLeft.reads["never"])

        // a non-bool or Null right operand degrades to Null after evaluation
        assertEquals(SduiValue.Null, eval(bin(SduiBinaryOp.AND, boolLit(true), intLit(1))))
        assertEquals(SduiValue.Null, eval(bin(SduiBinaryOp.AND, stateRef("missing"), boolLit(true))))
    }

    @Test
    fun `OR short-circuits on true and enforces bool operands`() {
        val shortCircuit = MapScope(mapOf("a" to SduiValue.Bool(true)))
        assertEquals(SduiValue.Bool(true), eval(bin(SduiBinaryOp.OR, stateRef("a"), stateRef("b")), shortCircuit))
        assertNull(shortCircuit.reads["b"], "a true left operand must skip the right operand")

        assertEquals(SduiValue.Bool(false), eval(bin(SduiBinaryOp.OR, boolLit(false), boolLit(false))))
        assertEquals(SduiValue.Null, eval(bin(SduiBinaryOp.OR, stringLit("x"), boolLit(true))))
        assertEquals(SduiValue.Null, eval(bin(SduiBinaryOp.OR, boolLit(false), stateRef("missing"))))
    }

    // ------------------------------------------------------------- arithmetic

    @Test
    fun `ADD promotes long pairs to long and everything else to double`() {
        assertEquals(SduiValue.IntNum(5), eval(bin(SduiBinaryOp.ADD, intLit(2), intLit(3))))
        assertEquals(SduiValue.DoubleNum(5.0), eval(bin(SduiBinaryOp.ADD, intLit(2), doubleLit(3.0))))
        assertEquals(SduiValue.DoubleNum(5.0), eval(bin(SduiBinaryOp.ADD, doubleLit(2.0), intLit(3))))
        assertEquals(SduiValue.DoubleNum(4.0), eval(bin(SduiBinaryOp.ADD, doubleLit(2.5), doubleLit(1.5))))
    }

    @Test
    fun `ADD concatenates onto a left string operand`() {
        assertEquals(SduiValue.Str("ab"), eval(bin(SduiBinaryOp.ADD, stringLit("a"), stringLit("b"))))
        assertEquals(SduiValue.Str("n=5"), eval(bin(SduiBinaryOp.ADD, stringLit("n="), intLit(5))))
        assertEquals(SduiValue.Str("v2.5"), eval(bin(SduiBinaryOp.ADD, stringLit("v"), doubleLit(2.5))))
        assertEquals(SduiValue.Str("vtrue"), eval(bin(SduiBinaryOp.ADD, stringLit("v"), boolLit(true))))
        // a Null right operand renders as the empty string
        assertEquals(SduiValue.Str("v"), eval(bin(SduiBinaryOp.ADD, stringLit("v"), stateRef("missing"))))
        // list operands render with their display string
        assertEquals(SduiValue.Str("row 1, 2"), eval(bin(SduiBinaryOp.ADD, stringLit("row "), listLit(intLit(1), intLit(2)))))
    }

    @Test
    fun `ADD degrades bool and right-string mixes to Null`() {
        assertEquals(SduiValue.Null, eval(bin(SduiBinaryOp.ADD, boolLit(true), intLit(1))))
        assertEquals(SduiValue.Null, eval(bin(SduiBinaryOp.ADD, intLit(1), stringLit("x"))))
        assertEquals(SduiValue.Null, eval(bin(SduiBinaryOp.ADD, stateRef("missing"), intLit(1))))
    }

    @Test
    fun `SUB and MUL promote like ADD and reject non-numbers`() {
        assertEquals(SduiValue.IntNum(3), eval(bin(SduiBinaryOp.SUB, intLit(5), intLit(2))))
        assertEquals(SduiValue.DoubleNum(2.5), eval(bin(SduiBinaryOp.SUB, intLit(5), doubleLit(2.5))))
        assertEquals(SduiValue.IntNum(12), eval(bin(SduiBinaryOp.MUL, intLit(3), intLit(4))))
        assertEquals(SduiValue.DoubleNum(5.0), eval(bin(SduiBinaryOp.MUL, doubleLit(2.5), intLit(2))))
        assertEquals(SduiValue.Null, eval(bin(SduiBinaryOp.SUB, stringLit("a"), stringLit("b"))))
        assertEquals(SduiValue.Null, eval(bin(SduiBinaryOp.MUL, intLit(1), boolLit(true))))
    }

    @Test
    fun `DIV truncates long pairs toward zero and widens to double`() {
        assertEquals(SduiValue.IntNum(3), eval(bin(SduiBinaryOp.DIV, intLit(7), intLit(2))))
        assertEquals(SduiValue.IntNum(-3), eval(bin(SduiBinaryOp.DIV, un(SduiUnaryOp.NEG, intLit(7)), intLit(2))))
        assertEquals(SduiValue.DoubleNum(3.5), eval(bin(SduiBinaryOp.DIV, doubleLit(7.0), intLit(2))))
        assertEquals(SduiValue.DoubleNum(3.5), eval(bin(SduiBinaryOp.DIV, intLit(7), doubleLit(2.0))))
    }

    @Test
    fun `DIV by zero degrades to Null for both numeric kinds`() {
        assertEquals(SduiValue.Null, eval(bin(SduiBinaryOp.DIV, intLit(7), intLit(0))))
        assertEquals(SduiValue.Null, eval(bin(SduiBinaryOp.DIV, doubleLit(7.0), doubleLit(0.0))))
        assertEquals(SduiValue.Null, eval(bin(SduiBinaryOp.DIV, intLit(7), doubleLit(0.0))))
    }

    @Test
    fun `MOD follows Kotlin rem semantics and guards zero divisors`() {
        assertEquals(SduiValue.IntNum(1), eval(bin(SduiBinaryOp.MOD, intLit(7), intLit(3))))
        // rem keeps the sign of the dividend
        assertEquals(SduiValue.IntNum(-1), eval(bin(SduiBinaryOp.MOD, un(SduiUnaryOp.NEG, intLit(7)), intLit(3))))
        assertEquals(SduiValue.DoubleNum(1.5), eval(bin(SduiBinaryOp.MOD, doubleLit(7.5), intLit(2))))
        assertEquals(SduiValue.Null, eval(bin(SduiBinaryOp.MOD, intLit(7), intLit(0))))
        assertEquals(SduiValue.Null, eval(bin(SduiBinaryOp.MOD, doubleLit(7.5), doubleLit(0.0))))
    }

    @Test
    fun `MIN and MAX promote numerically and reject non-numbers`() {
        assertEquals(SduiValue.IntNum(3), eval(bin(SduiBinaryOp.MIN, intLit(3), intLit(5))))
        assertEquals(SduiValue.IntNum(5), eval(bin(SduiBinaryOp.MAX, intLit(3), intLit(5))))
        assertEquals(SduiValue.DoubleNum(2.5), eval(bin(SduiBinaryOp.MIN, doubleLit(2.5), intLit(3))))
        assertEquals(SduiValue.DoubleNum(3.0), eval(bin(SduiBinaryOp.MAX, doubleLit(2.5), intLit(3))))
        assertEquals(SduiValue.Null, eval(bin(SduiBinaryOp.MAX, stringLit("a"), stringLit("b"))))
    }

    // ------------------------------------------------------------- equality and ordering

    @Test
    fun `EQ and NE compare int and double operands numerically`() {
        assertEquals(SduiValue.Bool(true), eval(bin(SduiBinaryOp.EQ, intLit(1), doubleLit(1.0))))
        assertEquals(SduiValue.Bool(false), eval(bin(SduiBinaryOp.NE, intLit(1), doubleLit(1.0))))
        assertEquals(SduiValue.Bool(true), eval(bin(SduiBinaryOp.NE, intLit(2), doubleLit(2.5))))
        assertEquals(SduiValue.Bool(false), eval(bin(SduiBinaryOp.EQ, intLit(2), doubleLit(2.5))))
    }

    @Test
    fun `EQ and NE compare strings, bools and lists structurally`() {
        assertEquals(SduiValue.Bool(true), eval(bin(SduiBinaryOp.EQ, stringLit("jazz"), stringLit("jazz"))))
        assertEquals(SduiValue.Bool(true), eval(bin(SduiBinaryOp.EQ, boolLit(true), boolLit(true))))
        // deep list equality, element-wise, with numeric cross-type comparison
        val left = listLit(intLit(1), listLit(intLit(2), stringLit("x")))
        val right = listLit(doubleLit(1.0), listLit(intLit(2), stringLit("x")))
        assertEquals(SduiValue.Bool(true), eval(bin(SduiBinaryOp.EQ, left, right)))
        assertEquals(SduiValue.Bool(false), eval(bin(SduiBinaryOp.EQ, left, listLit(intLit(1)))))
        // unrelated kinds are simply unequal, never Null
        assertEquals(SduiValue.Bool(false), eval(bin(SduiBinaryOp.EQ, boolLit(true), intLit(1))))
        assertEquals(SduiValue.Bool(true), eval(bin(SduiBinaryOp.NE, boolLit(true), intLit(1))))
    }

    @Test
    fun `EQ and NE treat null as a value`() {
        assertEquals(SduiValue.Bool(true), eval(bin(SduiBinaryOp.EQ, SduiExpr.NullLit, SduiExpr.NullLit)))
        assertEquals(SduiValue.Bool(false), eval(bin(SduiBinaryOp.NE, SduiExpr.NullLit, SduiExpr.NullLit)))
        assertEquals(SduiValue.Bool(false), eval(bin(SduiBinaryOp.EQ, SduiExpr.NullLit, intLit(1))))
        assertEquals(SduiValue.Bool(true), eval(bin(SduiBinaryOp.NE, SduiExpr.NullLit, intLit(1))))
        // a missing state ref evaluates to Null and compares as such
        assertEquals(SduiValue.Bool(true), eval(bin(SduiBinaryOp.EQ, stateRef("missing"), SduiExpr.NullLit)))
    }

    @Test
    fun `LT through GE promote numerics and compare strings lexicographically`() {
        assertEquals(SduiValue.Bool(true), eval(bin(SduiBinaryOp.LT, intLit(2), intLit(3))))
        assertEquals(SduiValue.Bool(true), eval(bin(SduiBinaryOp.LE, intLit(3), intLit(3))))
        assertEquals(SduiValue.Bool(true), eval(bin(SduiBinaryOp.GT, doubleLit(2.5), intLit(2))))
        assertEquals(SduiValue.Bool(false), eval(bin(SduiBinaryOp.GE, intLit(2), doubleLit(2.5))))
        assertEquals(SduiValue.Bool(true), eval(bin(SduiBinaryOp.LT, stringLit("abc"), stringLit("abd"))))
        assertEquals(SduiValue.Bool(false), eval(bin(SduiBinaryOp.GE, stringLit("abc"), stringLit("abd"))))
    }

    @Test
    fun `ordering comparisons degrade mixed kinds to Null as expressions and to false as predicates`() {
        assertEquals(SduiValue.Null, eval(bin(SduiBinaryOp.LT, stringLit("a"), intLit(1))))
        assertEquals(SduiValue.Null, eval(bin(SduiBinaryOp.GT, SduiExpr.NullLit, intLit(1))))
        assertEquals(SduiValue.Null, eval(bin(SduiBinaryOp.LE, listLit(intLit(1)), listLit(intLit(2)))))
        // as predicates the same operands fail closed: false, never Null
        assertFalse(evaluator.evaluate(cmp(stringLit("a"), SduiCompareOp.LT, intLit(1)), MapScope()))
        assertFalse(evaluator.evaluate(cmp(SduiExpr.NullLit, SduiCompareOp.GE, intLit(1)), MapScope()))
    }

    @Test
    fun `COALESCE keeps the left non-null value or falls back right`() {
        assertEquals(SduiValue.IntNum(1), eval(bin(SduiBinaryOp.COALESCE, intLit(1), intLit(2))))
        assertEquals(SduiValue.Str("fallback"), eval(bin(SduiBinaryOp.COALESCE, stateRef("missing"), stringLit("fallback"))))
        assertEquals(SduiValue.Null, eval(bin(SduiBinaryOp.COALESCE, SduiExpr.NullLit, SduiExpr.NullLit)))
    }

    // ------------------------------------------------------------- lists and conditionals

    @Test
    fun `list literals evaluate item-wise`() {
        assertEquals(
            SduiValue.Lst(listOf(SduiValue.IntNum(1), SduiValue.Str("a"), SduiValue.Null)),
            eval(listLit(intLit(1), stringLit("a"), stateRef("missing"))),
        )
        assertEquals(SduiValue.Lst(emptyList()), eval(SduiExpr.ListLit()))
    }

    @Test
    fun `Cond evaluates the predicate then exactly one branch`() {
        val cond = SduiExpr.Cond(
            condition = cmp(stateRef("flag"), SduiCompareOp.EQ, boolLit(true)),
            thenExpr = stateRef("then_value"),
            elseExpr = stateRef("else_value"),
        )
        val taken = MapScope(
            mapOf(
                "flag" to SduiValue.Bool(true),
                "then_value" to SduiValue.Str("T"),
                "else_value" to SduiValue.Str("E"),
            ),
        )
        assertEquals(SduiValue.Str("T"), evaluator.evaluate(cond, taken))
        assertNull(taken.reads["else_value"], "the untaken branch must never be read")

        val notTaken = MapScope(
            mapOf(
                "flag" to SduiValue.Bool(false),
                "then_value" to SduiValue.Str("T"),
                "else_value" to SduiValue.Str("E"),
            ),
        )
        assertEquals(SduiValue.Str("E"), evaluator.evaluate(cond, notTaken))
        assertNull(notTaken.reads["then_value"], "the untaken branch must never be read")
    }

    // ------------------------------------------------------------- predicates

    @Test
    fun `AllOf is vacuously true and short-circuits on the first false`() {
        assertTrue(evaluator.evaluate(SduiPredicate.AllOf(), MapScope()))
        assertTrue(
            evaluator.evaluate(
                SduiPredicate.AllOf(listOf(cmp(intLit(1), SduiCompareOp.EQ, intLit(1)), cmp(intLit(2), SduiCompareOp.LT, intLit(3)))),
                MapScope(),
            ),
        )

        val scope = MapScope()
        val allOf = SduiPredicate.AllOf(
            listOf(
                cmp(boolLit(false), SduiCompareOp.EQ, boolLit(true)),
                cmp(stateRef("never"), SduiCompareOp.EQ, boolLit(true)),
            ),
        )
        assertFalse(evaluator.evaluate(allOf, scope))
        assertNull(scope.reads["never"], "AllOf must stop at the first false child")
    }

    @Test
    fun `AnyOf is vacuously false and short-circuits on the first true`() {
        assertFalse(evaluator.evaluate(SduiPredicate.AnyOf(), MapScope()))

        val scope = MapScope()
        val anyOf = SduiPredicate.AnyOf(
            listOf(
                cmp(boolLit(true), SduiCompareOp.EQ, boolLit(true)),
                cmp(stateRef("never"), SduiCompareOp.EQ, boolLit(true)),
            ),
        )
        assertTrue(evaluator.evaluate(anyOf, scope))
        assertNull(scope.reads["never"], "AnyOf must stop at the first true child")
    }

    @Test
    fun `Not inverts its inner predicate`() {
        assertTrue(evaluator.evaluate(SduiPredicate.Not(cmp(boolLit(true), SduiCompareOp.EQ, boolLit(false))), MapScope()))
        assertFalse(evaluator.evaluate(SduiPredicate.Not(cmp(boolLit(true), SduiCompareOp.EQ, boolLit(true))), MapScope()))
    }

    @Test
    fun `Compare EQ and NE treat null as a value`() {
        assertTrue(evaluator.evaluate(cmp(SduiExpr.NullLit, SduiCompareOp.EQ, SduiExpr.NullLit), MapScope()))
        assertFalse(evaluator.evaluate(cmp(SduiExpr.NullLit, SduiCompareOp.NE, SduiExpr.NullLit), MapScope()))
        assertFalse(evaluator.evaluate(cmp(SduiExpr.NullLit, SduiCompareOp.EQ, intLit(1)), MapScope()))
        assertTrue(evaluator.evaluate(cmp(SduiExpr.NullLit, SduiCompareOp.NE, intLit(1)), MapScope()))
    }

    @Test
    fun `IN and NOT_IN require a list right operand`() {
        val genres = listLit(stringLit("pop"), stringLit("rock"))
        assertTrue(evaluator.evaluate(cmp(stringLit("rock"), SduiCompareOp.IN, genres), MapScope()))
        assertFalse(evaluator.evaluate(cmp(stringLit("jazz"), SduiCompareOp.IN, genres), MapScope()))
        // membership uses deep equality, so ints match doubles
        assertTrue(evaluator.evaluate(cmp(intLit(2), SduiCompareOp.IN, listLit(doubleLit(2.0), intLit(3))), MapScope()))

        assertTrue(evaluator.evaluate(cmp(stringLit("jazz"), SduiCompareOp.NOT_IN, genres), MapScope()))
        assertTrue(evaluator.evaluate(cmp(stringLit("jazz"), SduiCompareOp.NOT_IN, listLit(stringLit("pop"))), MapScope()))

        // a non-list right operand makes IN false and NOT_IN vacuously true
        assertFalse(evaluator.evaluate(cmp(intLit(1), SduiCompareOp.IN, intLit(1)), MapScope()))
        assertTrue(evaluator.evaluate(cmp(intLit(1), SduiCompareOp.NOT_IN, intLit(1)), MapScope()))
    }

    @Test
    fun `STARTS_WITH, ENDS_WITH and CONTAINS require two strings`() {
        assertTrue(evaluator.evaluate(cmp(stringLit("playlist_id"), SduiCompareOp.STARTS_WITH, stringLit("playlist")), MapScope()))
        assertTrue(evaluator.evaluate(cmp(stringLit("playlist_id"), SduiCompareOp.ENDS_WITH, stringLit("_id")), MapScope()))
        assertTrue(evaluator.evaluate(cmp(stringLit("playlist_id"), SduiCompareOp.CONTAINS, stringLit("list")), MapScope()))
        assertFalse(evaluator.evaluate(cmp(stringLit("playlist"), SduiCompareOp.CONTAINS, stringLit("list_")), MapScope()))

        // any non-string operand is conservatively false
        assertFalse(evaluator.evaluate(cmp(intLit(1), SduiCompareOp.STARTS_WITH, stringLit("1")), MapScope()))
        assertFalse(evaluator.evaluate(cmp(stringLit("1"), SduiCompareOp.ENDS_WITH, intLit(1)), MapScope()))
        assertFalse(evaluator.evaluate(cmp(stateRef("missing"), SduiCompareOp.CONTAINS, stringLit("x")), MapScope()))
    }

    // ------------------------------------------------------------- depth guard

    @Test
    fun `the depth guard throws beyond MAX_EXPR_DEPTH`() {
        assertFailsWith<IllegalStateException> { evaluator.evaluate(nestedBinary(SduiLimits.MAX_EXPR_DEPTH + 1), MapScope()) }
        assertFailsWith<IllegalStateException> { evaluator.evaluate(nestedNot(SduiLimits.MAX_EXPR_DEPTH + 1), MapScope()) }
    }

    @Test
    fun `operator nesting one level past the structural budget still evaluates`() {
        // Pinned offset: the guard counts EVALUATION levels, which run one below structural
        // depth, so a structurally depth-6 tree (already illegal for the validator, whose limit
        // is MAX_EXPR_DEPTH = 5) evaluates instead of throwing. Defense in depth, not parity.
        assertEquals(SduiValue.IntNum(11), evaluator.evaluate(nestedBinary(SduiLimits.MAX_EXPR_DEPTH), MapScope()))
    }

    // ------------------------------------------------------------- SduiValue helpers

    @Test
    fun `of coerces JSON elements into values`() {
        assertEquals(SduiValue.Bool(true), SduiValue.of(JsonPrimitive(true)))
        assertEquals(SduiValue.IntNum(1), SduiValue.of(JsonPrimitive(1)))
        assertEquals(SduiValue.DoubleNum(1.5), SduiValue.of(JsonPrimitive(1.5)))
        assertEquals(SduiValue.Str("x"), SduiValue.of(JsonPrimitive("x")))
        assertEquals(SduiValue.Str("true"), SduiValue.of(JsonPrimitive("true")), "string primitives never parse as bools")
        assertEquals(SduiValue.Null, SduiValue.of(JsonNull))
        assertEquals(
            SduiValue.Lst(listOf(SduiValue.IntNum(1), SduiValue.Str("a"))),
            SduiValue.of(JsonArray(listOf(JsonPrimitive(1), JsonPrimitive("a")))),
        )
        // objects are not supported in expression values and coerce to Null
        assertEquals(SduiValue.Null, SduiValue.of(JsonObject(mapOf("a" to JsonPrimitive(1)))))
    }

    @Test
    fun `toJsonElement round-trips every value kind`() {
        val values = listOf(
            SduiValue.Null,
            SduiValue.Bool(true),
            SduiValue.IntNum(42),
            SduiValue.DoubleNum(2.5),
            SduiValue.Str("text"),
            SduiValue.Lst(listOf(SduiValue.IntNum(1), SduiValue.Lst(listOf(SduiValue.Str("a"))))),
        )
        for (value in values) {
            assertEquals(value, SduiValue.of(value.toJsonElement()))
        }
    }

    @Test
    fun `displayString formats values for interpolation`() {
        assertEquals("5", SduiValue.IntNum(5).displayString())
        assertEquals("2.5", SduiValue.DoubleNum(2.5).displayString())
        // integral doubles drop the trailing ".0" (normalizes JVM "3.0" vs JS "3")
        assertEquals("3", SduiValue.DoubleNum(3.0).displayString())
        assertEquals("10", SduiValue.DoubleNum(10.0).displayString())
        assertEquals("verbatim", SduiValue.Str("verbatim").displayString())
        assertEquals("", SduiValue.Null.displayString())
        assertEquals("true", SduiValue.Bool(true).displayString())
        assertEquals("false", SduiValue.Bool(false).displayString())
        assertEquals("1, a, true", SduiValue.Lst(listOf(SduiValue.IntNum(1), SduiValue.Str("a"), SduiValue.Bool(true))).displayString())
    }

    // ------------------------------------------------------------- helpers

    private fun eval(expr: SduiExpr, scope: SduiEvalScope = MapScope()): SduiValue = evaluator.evaluate(expr, scope)

    private fun boolLit(value: Boolean) = SduiExpr.BoolLit(value)

    private fun intLit(value: Long) = SduiExpr.IntLit(value)

    private fun doubleLit(value: Double) = SduiExpr.DoubleLit(value)

    private fun stringLit(value: String) = SduiExpr.StringLit(value)

    private fun stateRef(ref: String) = SduiExpr.StateRef(ref)

    private fun listLit(vararg items: SduiExpr) = SduiExpr.ListLit(items.toList())

    private fun un(op: SduiUnaryOp, operand: SduiExpr) = SduiExpr.Unary(op, operand)

    private fun bin(op: SduiBinaryOp, left: SduiExpr, right: SduiExpr) = SduiExpr.Binary(op, left, right)

    private fun cmp(left: SduiExpr, op: SduiCompareOp, right: SduiExpr) = SduiPredicate.Compare(left, op, right)

    /** Left-nested ADD chain [levels] operator levels deep (structural depth [levels] + 1). */
    private fun nestedBinary(levels: Int): SduiExpr {
        var expr: SduiExpr = SduiExpr.IntLit(1)
        repeat(levels) { expr = SduiExpr.Binary(SduiBinaryOp.ADD, expr, SduiExpr.IntLit(2)) }
        return expr
    }

    /** NOT chain [levels] operator levels deep around a trivial comparison. */
    private fun nestedNot(levels: Int): SduiPredicate {
        var predicate: SduiPredicate = SduiPredicate.Compare(SduiExpr.BoolLit(true), SduiCompareOp.EQ, SduiExpr.BoolLit(true))
        repeat(levels) { predicate = SduiPredicate.Not(predicate) }
        return predicate
    }
}
