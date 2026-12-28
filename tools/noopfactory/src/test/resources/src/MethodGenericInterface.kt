package com.example

import com.datadog.tools.annotation.NoOpImplementation

interface Span

interface SpanContext

@NoOpImplementation
interface MethodGenericInterface {
    fun <C> inject(
        span: Span,
        carrier: C,
        setter: (carrier: C, key: String, value: String) -> Unit
    )

    fun <C> inject(
        context: SpanContext,
        carrier: C,
        setter: (carrier: C, key: String, value: String) -> Unit
    )

    fun <C> extract(
        carrier: C,
        getter: (carrier: C, classifier: (String, String) -> Boolean) -> Unit
    ): SpanContext?

    fun <T> doSomethingWithNullableReturn(): T?

    fun <T> doSomethingWithListReturn(): List<T>

    fun <K, V> doSomethingWithMapReturn(): Map<K, V>

    fun <T> doSomethingWithSetReturn(): Set<T>

    fun <T> map(event: T): T

    fun <T : CharSequence> process(input: T): T

    fun <T : Any> processNonNull(input: T): T

    fun <T> sort(items: List<T>): List<T> where T : CharSequence, T : Comparable<T>

    fun <T> copy(source: MutableList<out T>, target: MutableList<in T>): List<T>

    fun <T : CharSequence> overloaded(input: T)

    fun <T : Number> overloaded(input: T)

    fun <T> create(): T?

    fun <K, V> create(): Map<K, V>
}
