package com.example

import com.datadog.tools.annotation.NoOpImplementation

interface ParentMethodGenericInterface {
    fun <C> parentGeneric(carrier: C, callback: (C) -> Unit)

    fun <A> overrideGeneric(input: A): A
}

@NoOpImplementation
interface ClassAndMethodGenericInterface<T : Any> : ParentMethodGenericInterface {
    fun <R> transform(input: T, mapper: (T) -> R): R?

    fun <U : T> acceptSubtype(item: U): U

    fun <R> mapToList(input: T): List<R>

    fun identity(input: T): T

    override fun <B> overrideGeneric(input: B): B
}
