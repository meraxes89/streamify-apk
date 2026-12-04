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
fun SduiExpr.depth(): Int = maxTreeDepth(this)

/**
 * Structural depth of this predicate tree, with the same semantics as [SduiExpr.depth]:
 * [SduiPredicate.Not] is 1 + inner, [SduiPredicate.AllOf]/[SduiPredicate.AnyOf] are
 * 1 + deepest child (1 when empty), [SduiPredicate.Compare] is 1 + deepest operand.
 * [SduiLimits.MAX_EXPR_DEPTH] applies to both expressions and predicates.
 */
fun SduiPredicate.depth(): Int = maxTreeDepth(this)

/**
 * All state refs reachable from this expression, including refs nested inside [SduiExpr.Cond]
 * predicates. Empty for closed expressions.
 */
fun SduiExpr.collectRefs(): Set<String> {
    val refs = LinkedHashSet<String>()
    collectRefsIterative(this, refs)
    return refs
}

/**
 * All state refs reachable from this predicate, including refs inside comparison operands.
 */
fun SduiPredicate.collectRefs(): Set<String> {
    val refs = LinkedHashSet<String>()
    collectRefsIterative(this, refs)
    return refs
}

private fun maxTreeDepth(root: Any): Int {
    val nodes = ArrayList<Any>()
    val depths = ArrayList<Int>()
    nodes.add(root)
    depths.add(1)
    var maxDepth = 1
    while (nodes.isNotEmpty()) {
        val last = nodes.lastIndex
        val node = nodes.removeAt(last)
        val depth = depths.removeAt(last)
        if (depth > maxDepth) maxDepth = depth
        val nextDepth = depth + 1
        when (node) {
            is SduiExpr.ListLit -> {
                for (index in node.items.indices) {
                    nodes.add(node.items[index])
                    depths.add(nextDepth)
                }
            }

            is SduiExpr.Unary -> {
                nodes.add(node.operand)
                depths.add(nextDepth)
            }

            is SduiExpr.Binary -> {
                nodes.add(node.left)
                depths.add(nextDepth)
                nodes.add(node.right)
                depths.add(nextDepth)
            }

            is SduiExpr.Cond -> {
                nodes.add(node.condition)
                depths.add(nextDepth)
                nodes.add(node.thenExpr)
                depths.add(nextDepth)
                nodes.add(node.elseExpr)
                depths.add(nextDepth)
            }

            is SduiPredicate.Not -> {
                nodes.add(node.inner)
                depths.add(nextDepth)
            }

            is SduiPredicate.AllOf -> {
                for (index in node.predicates.indices) {
                    nodes.add(node.predicates[index])
                    depths.add(nextDepth)
                }
            }

            is SduiPredicate.AnyOf -> {
                for (index in node.predicates.indices) {
                    nodes.add(node.predicates[index])
                    depths.add(nextDepth)
                }
            }

            is SduiPredicate.Compare -> {
                nodes.add(node.left)
                depths.add(nextDepth)
                nodes.add(node.right)
                depths.add(nextDepth)
            }
        }
    }
    return maxDepth
}

private fun collectRefsIterative(root: Any, refs: MutableSet<String>) {
    val stack = ArrayList<Any>()
    stack.add(root)
    while (stack.isNotEmpty()) {
        when (val node = stack.removeAt(stack.lastIndex)) {
            is SduiExpr.StateRef -> refs.add(node.ref)
            is SduiExpr.ListLit -> {
                for (index in node.items.indices) stack.add(node.items[index])
            }

            is SduiExpr.Unary -> stack.add(node.operand)
            is SduiExpr.Binary -> {
                stack.add(node.left)
                stack.add(node.right)
            }

            is SduiExpr.Cond -> {
                stack.add(node.condition)
                stack.add(node.thenExpr)
                stack.add(node.elseExpr)
            }

            is SduiPredicate.Not -> stack.add(node.inner)
            is SduiPredicate.AllOf -> {
                for (index in node.predicates.indices) stack.add(node.predicates[index])
            }

            is SduiPredicate.AnyOf -> {
                for (index in node.predicates.indices) stack.add(node.predicates[index])
            }

            is SduiPredicate.Compare -> {
                stack.add(node.left)
                stack.add(node.right)
            }
        }
    }
}
