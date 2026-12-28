@file:Suppress("ktlint")

package com.example

import kotlin.Any
import kotlin.Boolean
import kotlin.CharSequence
import kotlin.Comparable
import kotlin.Function2
import kotlin.Function3
import kotlin.Number
import kotlin.String
import kotlin.Suppress
import kotlin.Unit
import kotlin.collections.List
import kotlin.collections.Map
import kotlin.collections.MutableList
import kotlin.collections.Set
import kotlin.collections.emptyList
import kotlin.collections.emptyMap
import kotlin.collections.emptySet

internal class NoOpMethodGenericInterface : MethodGenericInterface {
    override fun <C> inject(
        span: Span,
        carrier: C,
        setter: Function3<C, String, String, Unit>,
    ) {
    }

    override fun <C> inject(
        context: SpanContext,
        carrier: C,
        setter: Function3<C, String, String, Unit>,
    ) {
    }

    override fun <C> extract(carrier: C, getter: Function2<C, Function2<String, String, Boolean>, Unit>): SpanContext? = null

    override fun <T> doSomethingWithNullableReturn(): T? = null

    override fun <T> doSomethingWithListReturn(): List<T> = emptyList()

    override fun <K, V> doSomethingWithMapReturn(): Map<K, V> = emptyMap()

    override fun <T> doSomethingWithSetReturn(): Set<T> = emptySet()

    override fun <T> map(event: T): T = event

    override fun <T : CharSequence> process(input: T): T = input

    override fun <T : Any> processNonNull(input: T): T = input

    override fun <T> sort(items: List<T>): List<T> where T : CharSequence, T : Comparable<T> = emptyList()

    override fun <T> copy(source: MutableList<out T>, target: MutableList<in T>): List<T> = emptyList()

    override fun <T : CharSequence> overloaded(input: T) {
    }

    override fun <T : Number> overloaded(input: T) {
    }

    override fun <T> create(): T? = null

    override fun <K, V> create(): Map<K, V> = emptyMap()
}
