/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.rum.internal.anr

import com.datadog.android.api.InternalLogger
import com.datadog.android.core.feature.event.ThreadDump
import com.datadog.android.internal.utils.appendIfNotEmpty
import java.io.IOException
import java.io.InputStream
import java.util.Locale

/**
 * Parses the trace attached to a fatal ANR [android.app.ApplicationExitInfo]. Two formats are supported:
 * - ART thread dump: https://cs.android.com/android/platform/superproject/main/+/main:art/runtime/thread_list.cc;l=255;drc=d00d24530a29b684bec9a895c1da491a6390395f
 * - debuggerd native backtrace, which the system writes instead when the Java dump fails, see
 * `dumpJavaTracesTombstoned` in https://cs.android.com/android/platform/superproject/main/+/main:frameworks/base/services/core/java/com/android/server/am/StackTracesDumpHelper.java
 */
internal class AndroidTraceParser(
    private val internalLogger: InternalLogger
) {

    internal fun parse(traceInputStream: InputStream): List<ThreadDump> {
        return try {
            traceInputStream.bufferedReader().useLines { parse(it) }
        } catch (e: IOException) {
            internalLogger.log(
                InternalLogger.Level.ERROR,
                InternalLogger.Target.USER,
                { TRACE_STREAM_READ_FAILURE },
                e
            )
            emptyList()
        }
    }

    @Suppress("CyclomaticComplexMethod")
    private fun parse(lines: Sequence<String>): List<ThreadDump> {
        val threadDumps = mutableListOf<ThreadDump>()
        val currentBlock = ThreadBlock()
        var currentPid: Int? = null
        var isTraceBlank = true

        @Suppress("LoopWithTooManyJumpStatements")
        for (line in lines) {
            // we are leaving thread information block
            if (line.isBlank()) {
                currentBlock.flushInto(threadDumps)
                continue
            }
            isTraceBlank = false
            // process header, shared by the ART and the debuggerd formats
            // (the prefix check avoids allocating a regex matcher for every line of the trace)
            val processHeader = line.takeIf { it.startsWith(PROCESS_HEADER_PREFIX) }
                ?.let { PROCESS_HEADER_REGEX.matchEntire(it) }
            if (processHeader != null) {
                currentBlock.flushInto(threadDumps)
                currentPid = processHeader.groupValues[1].toIntOrNull()
                continue
            }
            // we are entering thread information block (ART format)
            if (line.contains(" prio=") && line.contains(" tid=")) {
                currentBlock.flushInto(threadDumps)
                val threadName = THREAD_NAME_REGEX.matchEntire(line)
                    ?.groupValues
                    ?.elementAtOrNull(1)
                currentBlock.open(
                    name = threadName,
                    state = line.substringAfterLast(' '),
                    isMain = threadName == MAIN_THREAD_NAME
                )
                continue
            }
            // we are entering thread information block (debuggerd native-only format), which
            // the system writes when the Java (ART) dump of the process could not be produced.
            // Threads are named after /proc/<tid>/comm, so the main thread is the one whose
            // tid equals the process id.
            val nativeThreadHeader = line.takeIf { it.startsWith('"') }
                ?.let { NATIVE_THREAD_HEADER_REGEX.matchEntire(it) }
            if (nativeThreadHeader != null) {
                currentBlock.flushInto(threadDumps)
                val tid = nativeThreadHeader.groupValues[2].toIntOrNull()
                currentBlock.open(
                    name = nativeThreadHeader.groupValues[1],
                    state = NATIVE_THREAD_STATE,
                    isMain = tid != null && tid == currentPid
                )
                continue
            }
            if (currentBlock.isOpen && line.trimStart().isStackFrameLine()) {
                // it can be also lines in the stack like:
                // - waiting on <0x0dd89f49> (a okhttp3.internal.concurrent.TaskRunner)
                // - locked <0x0dd89f49> (a okhttp3.internal.concurrent.TaskRunner)
                // we want to skip them for now
                // also we want to skip any non-stack lines in the thread info block
                currentBlock.appendFrame(line)
            }
        }
        // the last thread block may not be followed by a blank line
        currentBlock.flushInto(threadDumps)

        if (threadDumps.isEmpty() && !isTraceBlank) {
            internalLogger.log(
                InternalLogger.Level.ERROR,
                targets = listOf(InternalLogger.Target.MAINTAINER, InternalLogger.Target.TELEMETRY),
                { PARSING_FAILURE_MESSAGE }
            )
        }

        return threadDumps
    }

    private fun String.isStackFrameLine(): Boolean {
        return startsWith("at ") || startsWith("native: ") || NATIVE_FRAME_REGEX.containsMatchIn(this)
    }

    private fun convertThreadState(threadState: String): String {
        // https://cs.android.com/android/platform/superproject/main/+/main:art/runtime/thread_state.h;l=30;drc=37cec725ba134174eadf63b0eb06b964ffc202fd
        // some values are similar to Java's Thread.State, some are not. For the similar ones we
        // need to have a conversion in order to reduce cardinality
        val convertedState = when (threadState) {
            "TimedWaiting" -> "Timed_Waiting"
            else -> threadState
        }
        return convertedState.lowercase(Locale.US)
    }

    private inner class ThreadBlock {
        var isOpen: Boolean = false
            private set
        private var name: String? = null
        private var state: String? = null
        private var isMain: Boolean = false
        private val stack = StringBuilder()

        fun open(name: String?, state: String?, isMain: Boolean) {
            this.isOpen = true
            this.name = name
            this.state = state
            this.isMain = isMain
        }

        fun appendFrame(line: String) {
            stack.appendIfNotEmpty('\n').append(line)
        }

        fun flushInto(threadDumps: MutableList<ThreadDump>) {
            val threadName = name
            if (isOpen && stack.isNotEmpty() && threadName != null) {
                threadDumps += ThreadDump(
                    name = threadName,
                    state = convertThreadState(state.orEmpty()),
                    stack = stack.toString(),
                    crashed = isMain
                )
            }
            stack.clear()
            isOpen = false
        }
    }

    companion object {
        const val TRACE_STREAM_READ_FAILURE = "Failed to read crash trace stream."
        const val PARSING_FAILURE_MESSAGE =
            "Parsing tracing information for the exit reason wasn't successful, no thread dumps were parsed."
        val THREAD_NAME_REGEX = Regex("^\"(.+)\".+\$")

        private const val PROCESS_HEADER_PREFIX = "----- pid "

        // "----- pid 1234 at 2024-01-01 10:00:00.000000000+0000 -----"
        private val PROCESS_HEADER_REGEX = Regex("^----- pid (\\d+) at .+ -----\$")

        // debuggerd native backtrace format, see dump_backtrace_thread in
        // https://cs.android.com/android/platform/superproject/main/+/main:system/core/debuggerd/libdebuggerd/backtrace.cpp
        // "\"RenderThread\" sysTid=1234"
        private val NATIVE_THREAD_HEADER_REGEX = Regex("^\"(.+)\" sysTid=(\\d+)\$")

        // "#00 pc 000000000004cd1c  /apex/com.android.runtime/lib64/bionic/libc.so (syscall+28)"
        private val NATIVE_FRAME_REGEX = Regex("^#\\d+ pc ")

        private const val MAIN_THREAD_NAME = "main"

        // debuggerd native backtraces don't carry the thread state
        private const val NATIVE_THREAD_STATE = "unknown"
    }
}
