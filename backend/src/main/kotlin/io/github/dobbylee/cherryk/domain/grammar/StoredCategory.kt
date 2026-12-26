package io.github.dobbylee.cherryk.domain.grammar

/**
 * SQL for the category of a row of [alias] with `category_code` and `tag`. Rows from an image
 * that did not know categories have none, so [categoryOf] decides here as everywhere else.
 */
fun storedCategorySql(alias: String): String =
    GrammarTag.entries.joinToString(
        separator = " ",
        prefix = "COALESCE($alias.category_code, CASE $alias.tag ",
        postfix = " END)",
    ) { "WHEN '${it.databaseValue}' THEN '${categoryOf(null, it).databaseValue}'" }
