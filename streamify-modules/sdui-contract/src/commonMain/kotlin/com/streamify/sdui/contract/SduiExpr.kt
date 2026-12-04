/**
 * Closed, typed expression and predicate ASTs for server-driven state access, arithmetic and
 * visibility rules, plus allocation-light structural helpers shared by the validator (core)
 * and the DSL compiler (studio).
 */
package com.streamify.sdui.contract

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Typed expression AST evaluated by the runtime's expression evaluator against the state store.
 * Closed vocabulary: no property access, no function calls — only literals, state refs and
 * the operators below, so evaluation is bounded and side-effect free.
 */
@Serializable
sealed interface SduiExpr {
    /**
     * Boolean literal.
     */
    @Serializable
    @SerialName("bool")
    data class BoolLit(val value: Boolean) : SduiExpr

    /**
     * 64-bit integer literal.
     */
    @Serializable
    @SerialName("int")
    data class IntLit(val value: Long) : SduiExpr

    /**
     * Double-precision floating point literal.
     */
    @Serializable
    @SerialName("double")
    data class DoubleLit(val value: Double) : SduiExpr

    /**
     * String literal.
     */
    @Serializable
    @SerialName("string")
    data class StringLit(val value: String) : SduiExpr

    /**
     * The null literal.
     */
    @Serializable
    @SerialName("null")
    object NullLit : SduiExpr

    /**
     * State store lookup.
     *
     * @property ref dotted state path matching [SduiIds.STATE_REF], e.g. "filters.genre".
     */
    @Serializable
    @SerialName("ref")
    data class StateRef(val ref: String) : SduiExpr

    /**
     * Heterogeneous list literal.
     */
    @Serializable
    @SerialName("list")
    data class ListLit(val items: List<SduiExpr> = emptyList()) : SduiExpr

    /**
     * Unary application.
     */
    @Serializable
    @SerialName("unary")
    data class Unary(val op: SduiUnaryOp, val operand: SduiExpr) : SduiExpr

    /**
     * Binary application.
     */
    @Serializable
    @SerialName("binary")
    data class Binary(val op: SduiBinaryOp, val left: SduiExpr, val right: SduiExpr) : SduiExpr

    /**
     * Ternary conditional: evaluates [condition] as a predicate, then exactly one branch.
     */
    @Serializable
    @SerialName("cond")
    data class Cond(
        val condition: SduiPredicate,
        val thenExpr: SduiExpr,
        val elseExpr: SduiExpr,
    ) : SduiExpr
}

/**
 * Unary operators.
 */
@Serializable
enum class SduiUnaryOp {
    @SerialName("not") NOT,
    @SerialName("neg") NEG,
}

/**
 * Binary operators. [COALESCE] yields the first non-null operand (right when left is null).
 */
@Serializable
enum class SduiBinaryOp {
    @SerialName("and") AND,
    @SerialName("or") OR,
    @SerialName("add") ADD,
    @SerialName("sub") SUB,
    @SerialName("mul") MUL,
    @SerialName("div") DIV,
    @SerialName("mod") MOD,
    @SerialName("min") MIN,
    @SerialName("max") MAX,
    @SerialName("eq") EQ,
    @SerialName("ne") NE,
    @SerialName("lt") LT,
    @SerialName("le") LE,
    @SerialName("gt") GT,
    @SerialName("ge") GE,
    @SerialName("coalesce") COALESCE,
}

/**
 * Boolean predicate AST for visibility gating ([SduiNodeMeta.visibleWhen]), trigger conditions
 * and [SduiExpr.Cond] branches.
 */
@Serializable
sealed interface SduiPredicate {
    /**
     * Logical negation.
     */
    @Serializable
    @SerialName("not")
    data class Not(val inner: SduiPredicate) : SduiPredicate

    /**
     * Conjunction; true when all [predicates] are true (vacuously true when empty).
     */
    @Serializable
    @SerialName("all")
    data class AllOf(val predicates: List<SduiPredicate> = emptyList()) : SduiPredicate

    /**
     * Disjunction; true when any [predicates] is true (vacuously false when empty).
     */
    @Serializable
    @SerialName("any")
    data class AnyOf(val predicates: List<SduiPredicate> = emptyList()) : SduiPredicate

    /**
     * Comparison of two evaluated expressions.
     */
    @Serializable
    @SerialName("cmp")
    data class Compare(
        val left: SduiExpr,
        val op: SduiCompareOp,
        val right: SduiExpr,
    ) : SduiPredicate
}

/**
 * Comparison operators. [IN]/[NOT_IN] require the right operand to evaluate to a list;
 * [STARTS_WITH]/[ENDS_WITH]/[CONTAINS] apply to string operands.
 */
@Serializable
enum class SduiCompareOp {
    @SerialName("eq") EQ,
    @SerialName("ne") NE,
    @SerialName("lt") LT,
    @SerialName("le") LE,
    @SerialName("gt") GT,
    @SerialName("ge") GE,
    @SerialName("in") IN,
    @SerialName("not_in") NOT_IN,
    @SerialName("starts_with") STARTS_WITH,
    @SerialName("ends_with") ENDS_WITH,
    @SerialName("contains") CONTAINS,
}

/**
 * Structural depth of this expression tree; [SduiLimits.MAX_EXPR_DEPTH] bounds both this and
 * [SduiPredicate.depth]. Leaves ([SduiExpr.BoolLit], [SduiExpr.IntLit], [SduiExpr.DoubleLit],
 * [SduiExpr.StringLit], [SduiExpr.NullLit], [SduiExpr.StateRef]) are depth 1; [SduiExpr.Unary]
 * and [SduiExpr.Binary] are 1 + deepest child; [SduiExpr.Cond] is 1 + deepest of its predicate
 * and both branches; [SduiExpr.ListLit] is 1 + deepest item (1 when empty).
 */
fun SduiExpr.depth(): Int = when (this) {
    is SduiExpr.BoolLit,
    is SduiExpr.IntLit,
    is SduiExpr.DoubleLit,
    is SduiExpr.StringLit,
    is SduiExpr.NullLit,
    is SduiExpr.StateRef,
    -> 1

    is SduiExpr.ListLit -> {
        var deepestChild = 0
        for (index in items.indices) {
            val childDepth = items[index].depth()
            if (childDepth > deepestChild) deepestChild = childDepth
        }
        deepestChild + 1
    }

    is SduiExpr.Unary -> operand.depth() + 1
    is SduiExpr.Binary -> maxOf(left.depth(), right.depth()) + 1
    is SduiExpr.Cond -> maxOf(condition.depth(), thenExpr.depth(), elseExpr.depth()) + 1
}

/**
 * Structural depth of this predicate tree, with the same semantics as [SduiExpr.depth]:
 * [SduiPredicate.Not] is 1 + inner, [SduiPredicate.AllOf]/[SduiPredicate.AnyOf] are
 * 1 + deepest child (1 when empty), [SduiPredicate.Compare] is 1 + deepest operand.
 * [SduiLimits.MAX_EXPR_DEPTH] applies to both expressions and predicates.
 */
fun SduiPredicate.depth(): Int = when (this) {
    is SduiPredicate.Not -> inner.depth() + 1
    is SduiPredicate.AllOf -> predicateListDepth(predicates)
    is SduiPredicate.AnyOf -> predicateListDepth(predicates)
    is SduiPredicate.Compare -> maxOf(left.depth(), right.depth()) + 1
}

/**
 * All state refs reachable from this expression, including refs nested inside [SduiExpr.Cond]
 * predicates. Empty for closed expressions.
 */
fun SduiExpr.collectRefs(): Set<String> {
    val refs = LinkedHashSet<String>()
    collectRefsInto(refs)
    return refs
}

/**
 * All state refs reachable from this predicate, including refs inside comparison operands.
 */
fun SduiPredicate.collectRefs(): Set<String> {
    val refs = LinkedHashSet<String>()
    collectRefsInto(refs)
    return refs
}

/**
 * Depth of a predicate list: 1 + deepest child, or 1 when the list is empty.
 */
private fun predicateListDepth(predicates: List<SduiPredicate>): Int {
    var deepestChild = 0
    for (index in predicates.indices) {
        val childDepth = predicates[index].depth()
        if (childDepth > deepestChild) deepestChild = childDepth
    }
    return deepestChild + 1
}

/**
 * Recursive accumulator for [SduiExpr.collectRefs]; walks the tree without intermediate
 * collections (indices-based loops, single shared set).
 */
private fun SduiExpr.collectRefsInto(refs: MutableSet<String>) {
    when (this) {
        is SduiExpr.StateRef -> refs.add(ref)
        is SduiExpr.ListLit -> for (index in items.indices) items[index].collectRefsInto(refs)
        is SduiExpr.Unary -> operand.collectRefsInto(refs)
        is SduiExpr.Binary -> {
            left.collectRefsInto(refs)
            right.collectRefsInto(refs)
        }

        is SduiExpr.Cond -> {
            condition.collectRefsInto(refs)
            thenExpr.collectRefsInto(refs)
            elseExpr.collectRefsInto(refs)
        }

        is SduiExpr.BoolLit,
        is SduiExpr.IntLit,
        is SduiExpr.DoubleLit,
        is SduiExpr.StringLit,
        is SduiExpr.NullLit,
        -> Unit
    }
}

/**
 * Recursive accumulator for [SduiPredicate.collectRefs].
 */
private fun SduiPredicate.collectRefsInto(refs: MutableSet<String>) {
    when (this) {
        is SduiPredicate.Not -> inner.collectRefsInto(refs)
        is SduiPredicate.AllOf -> for (index in predicates.indices) predicates[index].collectRefsInto(refs)
        is SduiPredicate.AnyOf -> for (index in predicates.indices) predicates[index].collectRefsInto(refs)
        is SduiPredicate.Compare -> {
            left.collectRefsInto(refs)
            right.collectRefsInto(refs)
        }
    }
}
