@file:Suppress("ktlint")

package com.example

import kotlin.Any
import kotlin.Function1
import kotlin.Suppress
import kotlin.Unit
import kotlin.collections.List
import kotlin.collections.emptyList

internal class NoOpClassAndMethodGenericInterface<T : Any> : ClassAndMethodGenericInterface<T> {
    override fun <R> transform(input: T, mapper: Function1<T, R>): R? = null

    override fun <U : T> acceptSubtype(item: U): U = item

    override fun <R> mapToList(input: T): List<R> = emptyList()

    override fun identity(input: T): T = input

    override fun <B> overrideGeneric(input: B): B = input

    override fun <C> parentGeneric(carrier: C, callback: Function1<C, Unit>) {
    }
}
