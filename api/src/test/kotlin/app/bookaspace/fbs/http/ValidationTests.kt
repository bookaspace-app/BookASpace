package app.bookaspace.fbs.http

import kotlin.test.Test
import kotlin.test.assertEquals

/** The messages and codes FluentValidation gave. */
class ValidationTests {
    private class Sample(
        var name: String = "",
        var nickname: String? = null,
        var count: Int = 0,
        var tags: List<Tag> = emptyList(),
    )

    private class Tag(var label: String = "")

    private val validator = validator<Sample> {
        ruleFor(Sample::name) { notEmpty().maximumLength(5) }
        ruleFor(Sample::nickname) { matches("^[a-z]+$").whenever { it.nickname != null } }
        ruleFor(Sample::count) { inclusiveBetween(1, 3) }
        ruleForEach(Sample::tags) { ruleFor(Tag::label) { notEmpty() } }
    }

    private fun check(sample: Sample) = validator.validate(sample).map { it.toString() }

    @Test
    fun `A request that is fine has no failures`() = assertEquals(emptyList(), check(Sample("abc", "xy", 2, listOf(Tag("a")))))

    @Test
    fun `Messages are those of FluentValidation, with the property named as it is in the JSON (camelCase split into words)`() {
        val failures = validator.validate(Sample("", "A", 9, emptyList()))
        assertEquals(
            listOf(
                "name: 'name' must not be empty. (NotEmptyValidator)",
                "nickname: 'nickname' is not in the correct format. (RegularExpressionValidator)",
                "count: 'count' must be between 1 and 3. You entered 9. (InclusiveBetweenValidator)",
            ),
            failures.map { it.toString() },
        )
    }

    @Test
    fun `Too long is told how long it was`() {
        assertEquals(
            listOf("name: The length of 'name' must be 5 characters or fewer. You entered 6 characters. (MaximumLengthValidator)"),
            validator.validate(Sample("abcdef", null, 1)).map { it.toString() },
        )
    }

    @Test
    fun `Items of a list are named by their place`() {
        assertEquals(
            listOf("tags[1].label: 'label' must not be empty. (NotEmptyValidator)"),
            check(Sample("abc", null, 1, listOf(Tag("a"), Tag("")))),
        )
    }
}
