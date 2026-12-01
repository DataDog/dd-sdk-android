/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.signing.payload

/**
 * The shared fixtures in `fixtures/`. [platformReadFixture] is defined two times: in
 * `src/test` it reads files, and in `src/androidTest` it reads test APK assets.
 */
internal object Fixtures {

    class Case(
        val name: String,
        val description: String,
        val certFiles: List<String>,
        val endpointHostname: String,
        val payloadFile: String,
        val certIdHex: String,
        val signatureB64: String,
        val envelopeB64: String,
        val expectedAccept: Boolean,
        val libddRcError: String?
    ) {
        val certs: List<ByteArray> get() = certFiles.map { read(it) }
        val payload: ByteArray get() = read(payloadFile)
        val envelope: ByteArray get() = base64(envelopeB64)
        override fun toString() = name
    }

    private val vectors: Map<*, *> by lazy { MiniJson.parse(String(read("vectors.json"), Charsets.UTF_8)) as Map<*, *> }

    val verificationTimeMillis: Long by lazy { (vectors["verification_time_unix"] as Number).toLong() * 1000L }

    val trustedRoots: List<ByteArray> by lazy { (vectors["trusted_roots"] as List<*>).map { read(it as String) } }

    val cases: List<Case> by lazy {
        (vectors["cases"] as List<*>).map { c ->
            c as Map<*, *>
            val env = c["envelope"] as Map<*, *>
            Case(
                name = c["name"] as String,
                description = c["description"] as String,
                certFiles = (c["certs"] as List<*>).map { it as String },
                endpointHostname = c["endpoint_hostname"] as String,
                payloadFile = c["payload_file"] as String,
                certIdHex = env["cert_id_hex"] as String,
                signatureB64 = env["signature_b64"] as String,
                envelopeB64 = env["detached_signature_proto_b64"] as String,
                expectedAccept = c["expected"] == "accept",
                libddRcError = c["libdd_rc_error"] as String?
            )
        }
    }

    fun case(name: String): Case = cases.single { it.name == name }

    fun read(path: String): ByteArray = platformReadFixture(path)

    /** A verifier for [case], with the case certificates added. */
    fun verifierFor(case: Case, usePlatformPkix: Boolean = true, timeMillis: Long = verificationTimeMillis) =
        SignedPayloadVerifier(trustedRoots, case.endpointHostname, { timeMillis }, usePlatformPkix).also {
            it.addCertificates(case.certs)
        }

    fun hex(s: String): ByteArray = ByteArray(s.length / 2) { i -> s.substring(2 * i, 2 * i + 2).toInt(16).toByte() }

    /** java.util.Base64 needs API 26, and android.util.Base64 is a stub on the JVM. */
    fun base64(s: String): ByteArray {
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
        val clean = s.trimEnd('=')
        val out = java.io.ByteArrayOutputStream()
        var acc = 0
        var bits = 0
        for (ch in clean) {
            val v = alphabet.indexOf(ch)
            require(v >= 0) { "bad base64" }
            acc = (acc shl 6) or v
            bits += 6
            if (bits >= 8) {
                bits -= 8
                out.write((acc shr bits) and 0xFF)
            }
        }
        return out.toByteArray()
    }

    /** Encodes a `DetachedSignature` the way protobuf does. */
    fun envelope(certId: ByteArray, signature: ByteArray): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        fun varint(v: Int) {
            var x = v
            while (x >= 0x80) {
                out.write((x and 0x7F) or 0x80)
                x = x ushr 7
            }
            out.write(x)
        }
        out.write(0x0A); varint(certId.size); out.write(certId)
        out.write(0x12); varint(signature.size); out.write(signature)
        return out.toByteArray()
    }
}

/** A small JSON parser, enough for `vectors.json`. org.json is a stub on the JVM. */
internal object MiniJson {
    fun parse(text: String): Any? {
        val p = Parser(text)
        val v = p.value()
        p.ws()
        require(p.i == text.length) { "trailing JSON" }
        return v
    }

    private class Parser(val s: String) {
        var i = 0
        fun ws() { while (i < s.length && s[i].isWhitespace()) i++ }
        fun value(): Any? {
            ws()
            return when (s[i]) {
                '{' -> obj()
                '[' -> arr()
                '"' -> str()
                't' -> lit("true", true)
                'f' -> lit("false", false)
                'n' -> lit("null", null)
                else -> num()
            }
        }
        fun lit(word: String, v: Any?): Any? { require(s.startsWith(word, i)); i += word.length; return v }
        fun num(): Number {
            val start = i
            while (i < s.length && (s[i].isDigit() || s[i] in "+-.eE")) i++
            val t = s.substring(start, i)
            return t.toLongOrNull() ?: t.toDouble()
        }
        fun str(): String {
            i++
            val sb = StringBuilder()
            while (s[i] != '"') {
                if (s[i] == '\\') {
                    i++
                    when (s[i]) {
                        'n' -> sb.append('\n'); 't' -> sb.append('\t'); 'r' -> sb.append('\r')
                        'b' -> sb.append('\b'); 'f' -> sb.append('\u000c')
                        'u' -> { sb.append(s.substring(i + 1, i + 5).toInt(16).toChar()); i += 4 }
                        else -> sb.append(s[i])
                    }
                } else {
                    sb.append(s[i])
                }
                i++
            }
            i++
            return sb.toString()
        }
        fun arr(): List<Any?> {
            i++
            val out = ArrayList<Any?>()
            ws()
            if (s[i] == ']') { i++; return out }
            while (true) {
                out.add(value()); ws()
                if (s[i++] == ']') return out
            }
        }
        fun obj(): Map<String, Any?> {
            i++
            val out = LinkedHashMap<String, Any?>()
            ws()
            if (s[i] == '}') { i++; return out }
            while (true) {
                ws(); val k = str(); ws(); require(s[i++] == ':')
                out[k] = value(); ws()
                if (s[i++] == '}') return out
            }
        }
    }
}
