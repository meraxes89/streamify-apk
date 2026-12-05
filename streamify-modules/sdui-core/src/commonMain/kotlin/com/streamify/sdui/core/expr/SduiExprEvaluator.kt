/**
 * Closed-vocabulary expression/predicate evaluation against the runtime state store, with
 * soft-failure semantics: everything degrades to [SduiValue.Null] (or `false` for predicates)
 * except the depth guard, which is the only throw (defense in depth — the validator rejects
 * over-deep trees first).
 */
package com.streamify.sdui.core.expr

import com.streamify.sdui.contract.SduiBinaryOp
import com.streamify.sdui.contract.SduiCompareOp
import com.streamify.sdui.contract.SduiExpr
import com.streamify.sdui.contract.SduiLimits
import com.streamify.sdui.contract.SduiPredicate
import com.streamify.sdui.contract.SduiUnaryOp

/**
 * Read access to state for evaluation, implemented by the runtime store (snapshot reads) and by
 * item-scope maps when evaluating a [com.streamify.sdui.contract.LocalDataBoundList] item
 * template. Implementations return [SduiValue.Null] for missing refs.
 */
interface SduiEvalScope {
    /** Reads one state ref; [SduiValue.Null] when the ref is not present. */
    fun read(ref: String): SduiValue
}

/**
 * Stateless, reusable evaluator for [SduiExpr] and [SduiPredicate] trees. Safe to share across
 * screens; holds no state.
 *
 * Evaluation semantics (soft failure):
 * - Literals map to their values; [SduiExpr.StateRef] reads the scope ([SduiValue.Null] when
 *   missing).
 * - `NOT` inverts a [SduiValue.Bool]; `NEG` negates [SduiValue.IntNum]/[SduiValue.DoubleNum];
 *   any other operand degrades to [SduiValue.Null].
 * - `AND`/`OR` accept Bool operands only and short-circuit; a non-Bool operand degrades the
 *   whole expression to [SduiValue.Null].
 * - `ADD`: Long+Long -> Long, any Double involvement -> Double; otherwise [SduiValue.Str] on the
 *   left concatenates its right operand via [SduiValue.displayString] (Str+Str is plain concat);
 *   any other shape degrades to [SduiValue.Null].
 * - `SUB`/`MUL`/`MIN`/`MAX`: numeric promotion as for ADD, else [SduiValue.Null].
 * - `DIV`: Long/Long truncates toward zero; a zero divisor (0 or 0.0) yields [SduiValue.Null]
 *   instead of Infinity; `MOD` follows Kotlin rem semantics (sign of the dividend), zero divisor
 *   likewise yields [SduiValue.Null].
 * - `EQ`/`NE`: deep value equality — numeric cross-type ([SduiValue.IntNum] vs
 *   [SduiValue.DoubleNum]) compares numerically, so `IntNum(1) == DoubleNum(1.0)` is true;
 *   bool/string/null/list compare structurally; unrelated kinds are unequal.
 * - `LT`/`LE`/`GT`/`GE`: numeric promotion or lexicographic strings; mixed or missing types
 *   degrade to [SduiValue.Null].
 * - `COALESCE`: left when non-null, else right.
 * - [SduiExpr.ListLit] evaluates to [SduiValue.Lst] of evaluated items.
 * - [SduiExpr.Cond] evaluates its predicate first, then exactly one branch.
 *
 * Predicate semantics (visibility gates fail closed — any inability to evaluate is `false`):
 * - `Not` inverts; `AllOf` is vacuously true and short-circuits on the first false;
 *   `AnyOf` is vacuously false and short-circuits on the first true.
 * - `Compare`: `EQ`/`NE` use the deep equality above (a Null operand is unequal to a non-null
 *   operand, so EQ is false / NE true; Null vs Null is equal). `LT`..`GE` need two numbers or
 *   two strings — a Null or mixed operand is conservatively false. `IN` requires the right
 *   operand to be a [SduiValue.Lst] containing the left (deep equality); `NOT_IN` is `!IN`
 *   (vacuously true when the right operand is not a list). `STARTS_WITH`/`ENDS_WITH`/
 *   `CONTAINS` require two [SduiValue.Str] operands, else false.
 */
class SduiExprEvaluator {

    /**
     * Evaluates [expr] against [scope]. [depth] is the running recursion level; throws
     * [IllegalStateException] only when it exceeds [SduiLimits.MAX_EXPR_DEPTH].
     */
    fun evaluate(expr: SduiExpr, scope: SduiEvalScope, depth: Int = 0): SduiValue {
        if (depth > SduiLimits.MAX_EXPR_DEPTH) {
            throw IllegalStateException("expression depth exceeds ${SduiLimits.MAX_EXPR_DEPTH} (depth=$depth)")
        }
        return when (expr) {
            is SduiExpr.BoolLit -> SduiValue.Bool(expr.value)
            is SduiExpr.IntLit -> SduiValue.IntNum(expr.value)
            is SduiExpr.DoubleLit -> SduiValue.DoubleNum(expr.value)
            is SduiExpr.StringLit -> SduiValue.Str(expr.value)
            is SduiExpr.NullLit -> SduiValue.Null
            is SduiExpr.StateRef -> scope.read(expr.ref)
            is SduiExpr.ListLit -> SduiValue.Lst(expr.items.map { evaluate(it, scope, depth + 1) })
            is SduiExpr.Unary -> evalUnary(expr, scope, depth)
            is SduiExpr.Binary -> evalBinary(expr, scope, depth)
            is SduiExpr.Cond ->
                if (evaluate(expr.condition, scope, depth + 1)) {
                    evaluate(expr.thenExpr, scope, depth + 1)
                } else {
                    evaluate(expr.elseExpr, scope, depth + 1)
                }
        }
    }

    /**
     * Evaluates [predicate] against [scope]. [depth] is the running recursion level; throws
     * [IllegalStateException] only when it exceeds [SduiLimits.MAX_EXPR_DEPTH].
     */
    fun evaluate(predicate: SduiPredicate, scope: SduiEvalScope, depth: Int = 0): Boolean {
        if (depth > SduiLimits.MAX_EXPR_DEPTH) {
            throw IllegalStateException("predicate depth exceeds ${SduiLimits.MAX_EXPR_DEPTH} (depth=$depth)")
        }
        return when (predicate) {
            is SduiPredicate.Not -> !evaluate(predicate.inner, scope, depth + 1)
            is SduiPredicate.AllOf -> {
                var result = true
                for (index in predicate.predicates.indices) {
                    if (!evaluate(predicate.predicates[index], scope, depth + 1)) {
                        result = false
                        break
                    }
                }
                result
            }
            is SduiPredicate.AnyOf -> {
                var result = false
                for (index in predicate.predicates.indices) {
                    if (evaluate(predicate.predicates[index], scope, depth + 1)) {
                        result = true
                        break
                    }
                }
                result
            }
            is SduiPredicate.Compare -> {
                val left = evaluate(predicate.left, scope, depth + 1)
                val right = evaluate(predicate.right, scope, depth + 1)
                compareValues(left, right, predicate.op)
            }
        }
    }

    // ------------------------------------------------------------------ private helpers

    private fun evalUnary(expr: SduiExpr.Unary, scope: SduiEvalScope, depth: Int): SduiValue {
        val operand = evaluate(expr.operand, scope, depth + 1)
        return when (expr.op) {
            SduiUnaryOp.NOT ->
                if (operand is SduiValue.Bool) SduiValue.Bool(!operand.b) else SduiValue.Null
            SduiUnaryOp.NEG -> when (operand) {
                is SduiValue.IntNum -> SduiValue.IntNum(-operand.v)
                is SduiValue.DoubleNum -> SduiValue.DoubleNum(-operand.v)
                else -> SduiValue.Null
            }
        }
    }

    private fun evalBinary(expr: SduiExpr.Binary, scope: SduiEvalScope, depth: Int): SduiValue {
        return when (expr.op) {
            SduiBinaryOp.AND -> {
                val left = evaluate(expr.left, scope, depth + 1)
                val leftBool = left as? SduiValue.Bool ?: return SduiValue.Null
                if (!leftBool.b) return SduiValue.Bool(false)
                val right = evaluate(expr.right, scope, depth + 1)
                if (right is SduiValue.Bool) SduiValue.Bool(right.b) else SduiValue.Null
            }
            SduiBinaryOp.OR -> {
                val left = evaluate(expr.left, scope, depth + 1)
                val leftBool = left as? SduiValue.Bool ?: return SduiValue.Null
                if (leftBool.b) return SduiValue.Bool(true)
                val right = evaluate(expr.right, scope, depth + 1)
                if (right is SduiValue.Bool) SduiValue.Bool(right.b) else SduiValue.Null
            }
            SduiBinaryOp.COALESCE -> {
                val left = evaluate(expr.left, scope, depth + 1)
                if (left == SduiValue.Null) evaluate(expr.right, scope, depth + 1) else left
            }
            SduiBinaryOp.EQ, SduiBinaryOp.NE -> {
                val left = evaluate(expr.left, scope, depth + 1)
                val right = evaluate(expr.right, scope, depth + 1)
                SduiValue.Bool(if (expr.op == SduiBinaryOp.EQ) valueEquals(left, right) else !valueEquals(left, right))
            }
            SduiBinaryOp.LT, SduiBinaryOp.LE, SduiBinaryOp.GT, SduiBinaryOp.GE -> {
                val left = evaluate(expr.left, scope, depth + 1)
                val right = evaluate(expr.right, scope, depth + 1)
                val cmp = valueCompare(left, right) ?: return SduiValue.Null
                SduiValue.Bool(
                    when (expr.op) {
                        SduiBinaryOp.LT -> cmp < 0
                        SduiBinaryOp.LE -> cmp <= 0
                        SduiBinaryOp.GT -> cmp > 0
                        SduiBinaryOp.GE -> cmp >= 0
                        else -> false
                    },
                )
            }
            SduiBinaryOp.ADD, SduiBinaryOp.SUB, SduiBinaryOp.MUL,
            SduiBinaryOp.DIV, SduiBinaryOp.MOD, SduiBinaryOp.MIN, SduiBinaryOp.MAX,
            -> {
                val left = evaluate(expr.left, scope, depth + 1)
                val right = evaluate(expr.right, scope, depth + 1)
                arith(expr.op, left, right)
            }
        }
    }

    /** Numeric pair promotion: Long/Long stays integral; any Double involvement widens. */
    private fun arith(op: SduiBinaryOp, left: SduiValue, right: SduiValue): SduiValue {
        val longPair: Pair<Long, Long>? =
            if (left is SduiValue.IntNum && right is SduiValue.IntNum) left.v to right.v else null
        val leftDouble = asDouble(left)
        val rightDouble = asDouble(right)
        return when (op) {
            SduiBinaryOp.ADD -> when {
                longPair != null -> SduiValue.IntNum(longPair.first + longPair.second)
                leftDouble != null && rightDouble != null -> SduiValue.DoubleNum(leftDouble + rightDouble)
                left is SduiValue.Str -> SduiValue.Str(left.s + right.displayString())
                else -> SduiValue.Null
            }
            SduiBinaryOp.SUB -> when {
                longPair != null -> SduiValue.IntNum(longPair.first - longPair.second)
                leftDouble != null && rightDouble != null -> SduiValue.DoubleNum(leftDouble - rightDouble)
                else -> SduiValue.Null
            }
            SduiBinaryOp.MUL -> when {
                longPair != null -> SduiValue.IntNum(longPair.first * longPair.second)
                leftDouble != null && rightDouble != null -> SduiValue.DoubleNum(leftDouble * rightDouble)
                else -> SduiValue.Null
            }
            SduiBinaryOp.DIV -> when {
                longPair != null ->
                    if (longPair.second == 0L) SduiValue.Null else SduiValue.IntNum(longPair.first / longPair.second)
                leftDouble != null && rightDouble != null ->
                    if (rightDouble == 0.0) SduiValue.Null else SduiValue.DoubleNum(leftDouble / rightDouble)
                else -> SduiValue.Null
            }
            SduiBinaryOp.MOD -> when {
                longPair != null ->
                    if (longPair.second == 0L) SduiValue.Null else SduiValue.IntNum(longPair.first % longPair.second)
                leftDouble != null && rightDouble != null ->
                    if (rightDouble == 0.0) SduiValue.Null else SduiValue.DoubleNum(leftDouble % rightDouble)
                else -> SduiValue.Null
            }
            SduiBinaryOp.MIN -> when {
                longPair != null -> SduiValue.IntNum(minOf(longPair.first, longPair.second))
                leftDouble != null && rightDouble != null -> SduiValue.DoubleNum(minOf(leftDouble, rightDouble))
                else -> SduiValue.Null
            }
            SduiBinaryOp.MAX -> when {
                longPair != null -> SduiValue.IntNum(maxOf(longPair.first, longPair.second))
                leftDouble != null && rightDouble != null -> SduiValue.DoubleNum(maxOf(leftDouble, rightDouble))
                else -> SduiValue.Null
            }
            else -> SduiValue.Null
        }
    }

    private fun asDouble(value: SduiValue): Double? = when (value) {
        is SduiValue.IntNum -> value.v.toDouble()
        is SduiValue.DoubleNum -> value.v
        else -> null
    }

    /** Deep value equality; numeric cross-type compares numerically, exact for integral values. */
    private fun valueEquals(a: SduiValue, b: SduiValue): Boolean = when {
        a == SduiValue.Null && b == SduiValue.Null -> true
        a is SduiValue.Bool && b is SduiValue.Bool -> a.b == b.b
        a is SduiValue.Str && b is SduiValue.Str -> a.s == b.s
        a is SduiValue.Lst && b is SduiValue.Lst ->
            a.items.size == b.items.size && a.items.indices.all { index ->
                valueEquals(a.items[index], b.items[index])
            }
        a is SduiValue.IntNum && b is SduiValue.IntNum -> a.v == b.v
        a is SduiValue.IntNum && b is SduiValue.DoubleNum -> longEqualsDouble(a.v, b.v)
        a is SduiValue.DoubleNum && b is SduiValue.IntNum -> longEqualsDouble(b.v, a.v)
        a is SduiValue.DoubleNum && b is SduiValue.DoubleNum -> a.v == b.v
        else -> false
    }

    /**
     * Exact integer-vs-double equality: the double must convert back to the same integral value
     * (guards 2^53+ precision loss on huge longs).
     */
    private fun longEqualsDouble(l: Long, d: Double): Boolean {
        if (d.isNaN() || d.isInfinite()) return false
        val asLong = d.toLong()
        return asLong == l && d == asLong.toDouble()
    }

    /**
     * Three-way comparison for LT..GE: numeric promotion (Longs exact, mixed widened to Double)
     * or lexicographic strings; any other shape (Null, bool, list, mixed kinds) returns null.
     */
    private fun valueCompare(a: SduiValue, b: SduiValue): Int? {
        if (a is SduiValue.IntNum && b is SduiValue.IntNum) return a.v.compareTo(b.v)
        if (a is SduiValue.Str && b is SduiValue.Str) return a.s.compareTo(b.s)
        val da = asDouble(a)
        val db = asDouble(b)
        if (da != null && db != null) return da.compareTo(db)
        return null
    }

    /** Comparison of two evaluated operands by [op]; conservative false on any mismatch. */
    private fun compareValues(left: SduiValue, right: SduiValue, op: SduiCompareOp): Boolean = when (op) {
        SduiCompareOp.EQ -> valueEquals(left, right)
        SduiCompareOp.NE -> !valueEquals(left, right)
        SduiCompareOp.LT, SduiCompareOp.LE, SduiCompareOp.GT, SduiCompareOp.GE -> {
            val cmp = valueCompare(left, right) ?: return false
            when (op) {
                SduiCompareOp.LT -> cmp < 0
                SduiCompareOp.LE -> cmp <= 0
                SduiCompareOp.GT -> cmp > 0
                SduiCompareOp.GE -> cmp >= 0
            }
        }
        SduiCompareOp.IN -> right is SduiValue.Lst && right.items.any { valueEquals(it, left) }
        SduiCompareOp.NOT_IN -> !(right is SduiValue.Lst && right.items.any { valueEquals(it, left) })
        SduiCompareOp.STARTS_WITH ->
            left is SduiValue.Str && right is SduiValue.Str && left.s.startsWith(right.s)
        SduiCompareOp.ENDS_WITH ->
            left is SduiValue.Str && right is SduiValue.Str && left.s.endsWith(right.s)
        SduiCompareOp.CONTAINS ->
            left is SduiValue.Str && right is SduiValue.Str && left.s.contains(right.s)
    }
}
