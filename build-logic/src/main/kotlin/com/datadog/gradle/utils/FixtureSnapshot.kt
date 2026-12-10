/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.gradle.utils

import com.google.gson.JsonParser
import java.io.File
import java.security.MessageDigest

private const val SNAPSHOT_RECORD = "SOURCE.json"

// The fixture sync script ignores these names too.
private val IGNORED_NAMES = setOf(".DS_Store")

/**
 * True when [folder] holds exactly the files that its `SOURCE.json` records, with the recorded SHA-256 of each file.
 * Gradle does not see a file that is added to an output folder, and it does not track files that a task did not
 * write. A fetch task uses this check in `outputs.upToDateWhen`, so it runs again after any such change, and the
 * fixture sync script then rejects or replaces the folder.
 */
@Suppress("TooGenericExceptionCaught", "SwallowedException") // Any read or parse failure means "run the task".
fun fixtureSnapshotMatches(folder: File): Boolean = try {
    val record = JsonParser.parseString(folder.resolve(SNAPSHOT_RECORD).readText()).asJsonObject
    val expected = record.getAsJsonObject("files").entrySet().associate { (path, hash) -> path to hash.asString }
    val actual = folder.walkTopDown()
        .filter { it.isFile && it.name !in IGNORED_NAMES }
        .map { it.relativeTo(folder).invariantSeparatorsPath }
        .filter { it != SNAPSHOT_RECORD }
        .toSet()
    actual == expected.keys && expected.all { (path, hash) -> folder.resolve(path).sha256() == hash }
} catch (e: Exception) {
    false
}

private fun File.sha256(): String = MessageDigest.getInstance("SHA-256").digest(readBytes())
    .joinToString("") { "%02x".format(it) }
