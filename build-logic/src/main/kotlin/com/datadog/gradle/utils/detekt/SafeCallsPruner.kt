/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.gradle.utils.detekt

/**
 * Prunes stale entries from the detekt `UnsafeThirdPartyFunctionCall` allow-list YAML files.
 *
 * Entries are lines of the shape `- "signature:exceptions"` (throwing list) or `- "signature"`
 * (safe lists). The entry key is the part before the first `:`, matching the rule's own
 * `split(':').first()` parsing. A "region" is a flat (non-nested) `# region NAME` /
 * `# endregion` pair; regions emptied by pruning are removed.
 */
object SafeCallsPruner {

    private val entryLineRegex = Regex("""\s*-\s*"(.+)"(?:\s*#.*)?""")

    data class PruneResult(
        val updatedContent: String,
        val removedEntries: List<String>
    )

    fun pruneYamlContent(content: String, matchedKeys: Set<String>): PruneResult {
        val keptLines = mutableListOf<String>()
        val removedEntries = mutableListOf<String>()

        // Kotlin `lines()` keeps a trailing empty string for a trailing newline; drop it so
        // repeated pruning does not grow the file by one blank line each pass.
        val lines = content.split('\n').dropLastWhile { it.isEmpty() }

        lines.forEach { line ->
            val entry = entryLineRegex.matchEntire(line)?.groupValues?.get(1)
            if (entry == null) {
                keptLines.add(line)
            } else if (entry.substringBefore(':') in matchedKeys) {
                keptLines.add(line)
            } else {
                removedEntries.add(entry)
            }
        }

        return PruneResult(
            updatedContent = collapseEmptyRegions(keptLines).joinToString("\n") + "\n",
            removedEntries = removedEntries
        )
    }

    private fun collapseEmptyRegions(lines: List<String>): List<String> {
        val result = mutableListOf<String>()
        var index = 0
        while (index < lines.size) {
            val line = lines[index]
            val trimmed = line.trim()
            if (trimmed.startsWith("# region")) {
                // Regions in the detekt config files are flat (never nested).
                var cursor = index + 1
                while (cursor < lines.size &&
                    lines[cursor].trim() != "# endregion" &&
                    !lines[cursor].trim().startsWith("# region")
                ) {
                    cursor++
                }
                if (cursor < lines.size && lines[cursor].trim() == "# endregion") {
                    val body = lines.subList(index + 1, cursor)
                    if (body.any { it.isNotBlank() }) {
                        result.add(line)
                        result.addAll(body)
                        result.add(lines[cursor])
                    }
                    index = cursor + 1
                    continue
                }
            }
            result.add(line)
            index++
        }
        return result
    }
}
