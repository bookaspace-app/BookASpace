package app.bookaspace.http

import java.util.UUID
import kotlin.reflect.KProperty1

/**
 * Validation of a request, which is what FluentValidation did in the C# API, with the messages and codes it gives when a rule doesn't say its own, as the web
 * app and the tests read them. Rules are written the way they were there:
 *
 * ```
 * val validator = validator<Request> {
 *     ruleFor(Request::name) { must { it.trim().length in 1..100 }.withMessage("The name has to be between 1 and 100 characters.") }
 *     ruleFor(Request::title) { notEmpty(); maximumLength(100) }
 *     ruleFor(Request::endDateTime) { notNull().whenever { it.startDateTime != null }.withMessage("The end is needed when changing the time.") }
 *     ruleForEach(Request::slots) { ruleFor(Slot::facilityName) { notEmpty() } }       // errors named slots[0].facilityName
 * }
 * ```
 *
 * A failing rule gives `{ "name": "title", "reason": "'title' must not be empty.", "code": "NotEmptyValidator" }`. Every validator of a rule is run
 * (a failure doesn't stop the next), as FluentValidation does by default. Property names are the JSON names (camelCase, which a Kotlin property already is);
 * in the default messages they are written as FluentValidation writes them, in words (`'contact Name'`).
 *
 * The `request` is whatever was bound, and is never null; a request that could not be bound is refused before any rule is run.
 */
class Validator<T> internal constructor(private val rules: List<Rule<T>>) {
    /** The failures, in the order of the rules. [outOfRange] holds enum numbers that the binder could not keep (see `isInEnum`). */
    fun validate(request: T, outOfRange: Map<String, String> = emptyMap()): List<ValidationFailure> {
        val failures = mutableListOf<ValidationFailure>()
        val context = ValidationContext(failures, outOfRange)
        for (rule in rules) rule.run(request, "", context)
        return failures
    }
}

internal class ValidationContext(val failures: MutableList<ValidationFailure>, val outOfRange: Map<String, String>)

internal fun interface Rule<T> {
    fun run(request: T, prefix: String, context: ValidationContext)
}

fun <T> validator(build: ValidatorBuilder<T>.() -> Unit): Validator<T> = Validator(ValidatorBuilder<T>().apply(build).rules)

open class ValidatorBuilder<T> {
    internal val rules = mutableListOf<Rule<T>>()

    /** Rules for a property of the request. */
    fun <V> ruleFor(property: KProperty1<T, V>, build: RuleBuilder<T, V>.() -> Unit) {
        val builder = RuleBuilder<T, V>(property.name) { property.get(it) }
        builder.build()
        rules += Rule { request, prefix, context -> builder.run(request, prefix, context) }
    }

    /** Rules for a value worked out from the request, under a name of its own. */
    fun <V> ruleFor(name: String, select: (T) -> V, build: RuleBuilder<T, V>.() -> Unit) {
        val builder = RuleBuilder<T, V>(name, select)
        builder.build()
        rules += Rule { request, prefix, context -> builder.run(request, prefix, context) }
    }

    /** Rules for each element of a list, whose errors are named `list[0].property`. A list that is null has none. */
    fun <E> ruleForEach(property: KProperty1<T, List<E>?>, build: ValidatorBuilder<E>.() -> Unit) {
        val child = ValidatorBuilder<E>().apply(build).rules
        rules += Rule { request, prefix, context ->
            property.get(request)?.forEachIndexed { index, element ->
                for (rule in child) rule.run(element, "$prefix${property.name}[$index].", context)
            }
        }
    }
}

/** The validators of one property, run in the order they are added. */
class RuleBuilder<T, V> internal constructor(private val name: String, private val select: (T) -> V) {
    private class Check<T, V>(
        val defaultCode: String,
        var code: String,
        var message: (display: String, value: V) -> String,
        val test: (request: T, value: V, context: ValidationContext, name: String) -> Boolean,
    ) {
        var condition: ((T) -> Boolean)? = null
    }

    private val checks = mutableListOf<Check<T, V>>()

    private fun add(code: String, message: (String, V) -> String, test: (T, V, ValidationContext, String) -> Boolean): RuleBuilder<T, V> {
        checks += Check(code, code, message, test)
        return this
    }

    /** Not null, not empty, and for text not only white space. Zero and a Guid of zeros are empty, as in FluentValidation. */
    fun notEmpty(): RuleBuilder<T, V> = add("NotEmptyValidator", { d, _ -> "'$d' must not be empty." }) { _, v, _, _ -> !isEmpty(v) }

    fun notNull(): RuleBuilder<T, V> = add("NotNullValidator", { d, _ -> "'$d' must not be empty." }) { _, v, _, _ -> v != null }

    /** A null passes: it has no length. */
    fun maximumLength(max: Int): RuleBuilder<T, V> =
        add("MaximumLengthValidator", { d, v -> "The length of '$d' must be $max characters or fewer. You entered ${lengthOf(v)} characters." }) { _, v, _, _ ->
            v == null || lengthOf(v) <= max
        }

    fun minimumLength(min: Int): RuleBuilder<T, V> =
        add("MinimumLengthValidator", { d, v -> "The length of '$d' must be at least $min characters. You entered ${lengthOf(v)} characters." }) { _, v, _, _ ->
            v == null || lengthOf(v) >= min
        }

    fun length(min: Int, max: Int): RuleBuilder<T, V> =
        add("LengthValidator", { d, v -> "'$d' must be between $min and $max characters. You entered ${lengthOf(v)} characters." }) { _, v, _, _ ->
            v == null || lengthOf(v) in min..max
        }

    /** The whole of the text is matched, as FluentValidation's `Matches` does with an anchored pattern. A null passes. */
    fun matches(pattern: String): RuleBuilder<T, V> = matches(Regex(pattern))

    fun matches(regex: Regex): RuleBuilder<T, V> =
        add("RegularExpressionValidator", { d, _ -> "'$d' is not in the correct format." }) { _, v, _, _ -> v == null || regex.containsMatchIn(v.toString()) }

    /** A condition on the value. FluentValidation's `Must`: the message, unless one is given, is "The specified condition was not met for 'name'." */
    fun must(predicate: (V) -> Boolean): RuleBuilder<T, V> =
        add("PredicateValidator", { d, _ -> "The specified condition was not met for '$d'." }) { _, v, _, _ -> predicate(v) }

    /** A condition on the value and the request it is in. */
    fun must(predicate: (T, V) -> Boolean): RuleBuilder<T, V> =
        add("PredicateValidator", { d, _ -> "The specified condition was not met for '$d'." }) { r, v, _, _ -> predicate(r, v) }

    fun inclusiveBetween(from: Int, to: Int): RuleBuilder<T, V> =
        add("InclusiveBetweenValidator", { d, v -> "'$d' must be between $from and $to. You entered $v." }) { _, v, _, _ ->
            (v as? Number)?.toLong()?.let { it in from..to } ?: false
        }

    fun exclusiveBetween(from: Int, to: Int): RuleBuilder<T, V> =
        add("ExclusiveBetweenValidator", { d, v -> "'$d' must be between $from and $to (exclusive). You entered $v." }) { _, v, _, _ ->
            (v as? Number)?.toLong()?.let { it > from && it < to } ?: false
        }

    fun greaterThan(than: Int): RuleBuilder<T, V> =
        add("GreaterThanValidator", { d, _ -> "'$d' must be greater than '$than'." }) { _, v, _, _ -> (v as? Number)?.toLong()?.let { it > than } ?: false }

    fun greaterThanOrEqualTo(than: Int): RuleBuilder<T, V> =
        add("GreaterThanOrEqualValidator", { d, _ -> "'$d' must be greater than or equal to '$than'." }) { _, v, _, _ -> (v as? Number)?.toLong()?.let { it >= than } ?: false }

    fun lessThan(than: Int): RuleBuilder<T, V> =
        add("LessThanValidator", { d, _ -> "'$d' must be less than '$than'." }) { _, v, _, _ -> (v as? Number)?.toLong()?.let { it < than } ?: false }

    fun lessThanOrEqualTo(than: Int): RuleBuilder<T, V> =
        add("LessThanOrEqualValidator", { d, _ -> "'$d' must be less than or equal to '$than'." }) { _, v, _, _ -> (v as? Number)?.toLong()?.let { it <= than } ?: false }

    fun equalTo(other: Any?): RuleBuilder<T, V> = add("EqualValidator", { d, _ -> "'$d' must be equal to '$other'." }) { _, v, _, _ -> v == other }

    /**
     * That the number a request had for an enum is one of its members: FluentValidation's `IsInEnum`. A Kotlin enum can't hold a number that isn't one of its members,
     * so the binder keeps the number aside and the property has its default, and this is what reports it: `'role' has a range of values which does not include '9'.`
     */
    fun isInEnum(): RuleBuilder<T, V> =
        add("EnumValidator", { d, _ -> "'$d' has a range of values which does not include ''." }) { _, _, context, name ->
            if (context.outOfRange.containsKey(name)) false else true
        }

    /** The message of the validator just added, in place of its default. */
    fun withMessage(message: String): RuleBuilder<T, V> {
        checks.last().message = { _, _ -> message }
        return this
    }

    /** The code of the validator just added, in place of its default (the name of the FluentValidation validator). */
    fun withErrorCode(code: String): RuleBuilder<T, V> {
        checks.last().code = code
        return this
    }

    /** Only when this is true of the request. As `When` in FluentValidation, it applies to every validator added so far to this rule. */
    fun whenever(condition: (T) -> Boolean): RuleBuilder<T, V> {
        checks.forEach { it.condition = condition }
        return this
    }

    /** Only when this is not true of the request. */
    fun unless(condition: (T) -> Boolean): RuleBuilder<T, V> = whenever { !condition(it) }

    internal fun run(request: T, prefix: String, context: ValidationContext) {
        val value = select(request)
        val property = prefix + name
        val display = display(name)
        for (check in checks) {
            if (check.condition?.invoke(request) == false) continue
            if (!check.test(request, value, context, property)) {
                val message =
                    if (check.defaultCode == "EnumValidator" && check.message(display, value).endsWith("''.")) {
                        "'$display' has a range of values which does not include '${context.outOfRange[property]}'."
                    } else {
                        check.message(display, value)
                    }
                context.failures += ValidationFailure(property, message, check.code)
            }
        }
    }

    private fun isEmpty(v: Any?): Boolean =
        when (v) {
            null -> true
            is String -> v.isBlank()
            is Collection<*> -> v.isEmpty()
            is Map<*, *> -> v.isEmpty()
            is Array<*> -> v.isEmpty()
            is UUID -> v.mostSignificantBits == 0L && v.leastSignificantBits == 0L
            is Int -> v == 0
            is Long -> v == 0L
            is Short -> v.toInt() == 0
            is Double -> v == 0.0
            is Boolean -> !v
            else -> false
        }

    private fun lengthOf(v: Any?): Int = v?.toString()?.length ?: 0

    companion object {
        /** A property name as FluentValidation writes it in a message, in words: `contactName` is `contact Name`. */
        fun display(name: String): String {
            val out = StringBuilder(name.length + 4)
            for (i in name.indices) {
                val c = name[i]
                if (c.isUpperCase()) {
                    if ((i > 1 && !name[i - 1].isUpperCase()) || (i != 0 && i != name.length - 1 && name[i - 1].isUpperCase() && !name[i + 1].isUpperCase())) out.append(' ')
                }
                out.append(c)
            }
            return out.toString()
        }
    }
}

/** Checks every request of class [R] that is received with [validator], so that what is wrong is answered with problem details (400) before the endpoint runs. */
inline fun <reified R : Any> io.ktor.server.plugins.requestvalidation.RequestValidationConfig.validateWith(validator: Validator<R>) {
    validate<R> { request ->
        val failures = validator.validate(request)
        if (failures.isEmpty()) io.ktor.server.plugins.requestvalidation.ValidationResult.Valid
        else io.ktor.server.plugins.requestvalidation.ValidationResult.Invalid(failures.map { it.encode() })
    }
}
