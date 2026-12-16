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

// The fixture sync script ignores these files too.
private val IGNORED_NAMES = setOf(".DS_Store")
private const val IGNORED_SUFFIX = ".meta"

/**
 * [fixtureSnapshotMatches], and the `SOURCE.json` of [folder] records the commit and the path that [manifest] pins
 * for the source [sourceName]. So a snapshot of another pin, for example from another branch, makes the task run
 * again, also when its files match its own record. A folder that holds no files gives true, as for the other check.
 */
@Suppress("TooGenericExceptionCaught", "SwallowedException") // Any read or parse failure means "run the task".
fun fixtureSnapshotMatches(folder: File, manifest: File, sourceName: String): Boolean {
    if (!fixtureSnapshotMatches(folder)) return false
    val recordFile = folder.resolve(SNAPSHOT_RECORD)
    if (!recordFile.exists()) return true
    return try {
        val record = JsonParser.parseString(recordFile.readText()).asJsonObject
        val source = JsonParser.parseString(manifest.readText()).asJsonObject.getAsJsonArray("sources")
            .map { it.asJsonObject }
            .single { it["name"].asString == sourceName }
        record["commit"].asString == source["commit"].asString &&
            record.getAsJsonObject("source")["path"].asString == source["path"].asString
    } catch (e: Exception) {
        false
    }
}

/**
 * True when [folder] holds exactly the files that its `SOURCE.json` records, with the recorded SHA-256 of each file.
 * Gradle does not see a file that is added to an output folder, and it does not track files that a task did not
 * write. A fetch task uses this check in `outputs.upToDateWhen`, so it runs again after any such change, and the
 * fixture sync script then rejects or replaces the folder.
 *
 * Also true when [folder] is absent or holds no files, for example on a clean checkout. A false result would make
 * Gradle skip the build cache, so Gradle's own output tracking decides in that case. A folder that holds files but
 * no `SOURCE.json` gives false: a cache restore clears the folder first and would delete those files.
 */
@Suppress("TooGenericExceptionCaught", "SwallowedException") // Any read or parse failure means "run the task".
fun fixtureSnapshotMatches(folder: File): Boolean {
    val recordFile = folder.resolve(SNAPSHOT_RECORD)
    if (!recordFile.exists()) return folder.walkTopDown().none { it.isFile }
    return try {
        val record = JsonParser.parseString(recordFile.readText()).asJsonObject
        val expected = record.getAsJsonObject("files").entrySet().associate { (path, hash) -> path to hash.asString }
        val actual = folder.walkTopDown()
            .filter { it.isFile && it.name !in IGNORED_NAMES && !it.hasIgnoredSuffix() }
            .map { it.relativeTo(folder).invariantSeparatorsPath }
            .filter { it != SNAPSHOT_RECORD }
            .toSet()
        actual == expected.keys && expected.all { (path, hash) -> folder.resolve(path).sha256() == hash }
    } catch (e: Exception) {
        false
    }
}

// As Python `Path.suffix`: a name that starts with its only dot has no suffix.
private fun File.hasIgnoredSuffix(): Boolean = name.endsWith(IGNORED_SUFFIX) && name.lastIndexOf('.') > 0

private fun File.sha256(): String = MessageDigest.getInstance("SHA-256").digest(readBytes())
    .joinToString("") { "%02x".format(it) }
