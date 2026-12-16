/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sdk.integration.sessionreplay.fidelity

import android.text.TextUtils
import com.google.gson.JsonParseException
import com.google.gson.JsonParser
import org.junit.runner.Result
import org.junit.runner.RunWith
import org.junit.runner.notification.RunNotifier
import org.junit.runners.Suite
import org.junit.runners.model.RunnerBuilder
import java.io.File
import java.text.NumberFormat
import java.util.Locale

/** Runs the four fidelity fixtures and saves an index of the reports. */
@RunWith(SrFidelityFixturesRunner::class)
internal class SrFidelityFixturesSuite

internal class SrFidelityFixturesRunner(testClass: Class<*>, builder: RunnerBuilder) :
    Suite(builder, testClass, fixtures.map { it.testClass }.toTypedArray()) {

    override fun run(notifier: RunNotifier) {
        val directory = reportDirectory()
        val previousReports = directory.listFiles().orEmpty().associate { it.name to it.lastModified() }
        val result = Result()
        val listener = result.createListener()
        notifier.addListener(listener)
        try {
            super.run(notifier)
        } finally {
            notifier.removeListener(listener)
            val reports = directory.listFiles().orEmpty()
                .filter { it.length() > 0 && it.lastModified() != previousReports[it.name] }
                .associateBy { it.name }
            writeIndex(directory, reports, result)
        }
    }
}

private class FidelityFixture(val label: String, val reportName: String, val testClass: Class<*>)

private val fixtures = listOf(
    FidelityFixture("Images", "images", SrFidelityImagesTest::class.java),
    FidelityFixture("Playground", "playground", SrFidelityPlaygroundTest::class.java),
    FidelityFixture("Radio buttons and checkboxes", "radio-checkbox", SrFidelityRadioCheckboxTest::class.java),
    FidelityFixture("Text fields", "text-fields", SrFidelityTextFieldsTest::class.java)
)

private fun writeIndex(directory: File, reports: Map<String, File>, result: Result) {
    val rows = fixtures.map { fixture -> resultRow(fixture, reports, result) }
    val status = when {
        result.failureCount > 0 -> "One or more tests failed"
        rows.any { it.status == ReportStatus.NO_REPORT } -> "Run incomplete"
        rows.any { it.status != ReportStatus.WITHIN_TOLERANCE } -> "Differences to inspect"
        else -> "All fixtures within tolerance"
    }
    val body = rows.joinToString("\n") { it.html }
    File(directory, "index.html").writeText(
        """
        <!doctype html>
        <html lang="en">
        <meta charset="utf-8">
        <meta name="viewport" content="width=device-width, initial-scale=1">
        <title>Session Replay fidelity</title>
        <style>
          html { color-scheme: light dark; }
          body { font: 16px system-ui, sans-serif; margin: 2rem auto; max-width: 60rem; padding: 0 1rem; }
          table { width: 100%; border-collapse: collapse; }
          th, td { text-align: left; padding: .75rem .5rem; border-bottom: 1px solid GrayText; }
        </style>
        <h1>Session Replay fidelity</h1>
        <p><strong>$status</strong></p>
        <table>
          <thead><tr><th>Screen</th><th>Result</th><th>Mismatched blocks</th><th>Reports</th></tr></thead>
          <tbody>
        $body
          </tbody>
        </table>
        </html>
        """.trimIndent() + "\n"
    )
}

private fun resultRow(fixture: FidelityFixture, reports: Map<String, File>, result: Result): ResultRow {
    val metricsFile = reports["${fixture.reportName}.json"]
    val metrics = try {
        metricsFile?.let { JsonParser.parseString(it.readText()).asJsonObject }
    } catch (_: JsonParseException) {
        null
    }
    val mismatchRatio = metrics?.get("mismatchedBlockRatio")?.asDouble
    val unresolvedImages = metrics?.get("unresolvedImages")?.asInt ?: 0
    val failure = result.failures.firstOrNull { it.description.className == fixture.testClass.name }
    val status = when {
        failure != null -> ReportStatus.FAILED
        mismatchRatio == null -> ReportStatus.NO_REPORT
        unresolvedImages > 0 -> ReportStatus.UNRESOLVED_IMAGES
        mismatchRatio > 0.0 -> ReportStatus.DIFFERENCES
        else -> ReportStatus.WITHIN_TOLERANCE
    }
    val percentage = mismatchRatio?.let {
        NumberFormat.getPercentInstance(Locale.US).apply { maximumFractionDigits = 2 }.format(it)
    } ?: "—"
    val links = listOf("Comparison" to "png", "Metrics" to "json", "Wireframes" to "wireframes.json")
        .mapNotNull { (label, suffix) ->
            reports["${fixture.reportName}.$suffix"]?.let { """<a href="${it.name}">$label</a>""" }
        }.joinToString(" · ").ifEmpty { "—" }
    val failureDetail = failure?.message?.let { "<br>${TextUtils.htmlEncode(it)}" }.orEmpty()
    return ResultRow(
        status,
        "<tr><th scope=\"row\">${fixture.label}</th><td>${status.label}$failureDetail</td>" +
            "<td>$percentage</td><td>$links</td></tr>"
    )
}

private class ResultRow(val status: ReportStatus, val html: String)

private enum class ReportStatus(val label: String) {
    FAILED("Test failed"),
    NO_REPORT("No report"),
    UNRESOLVED_IMAGES("Unresolved images"),
    DIFFERENCES("Differences found"),
    WITHIN_TOLERANCE("Within tolerance")
}
