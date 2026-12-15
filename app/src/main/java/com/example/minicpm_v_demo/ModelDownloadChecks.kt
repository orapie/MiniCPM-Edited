package com.example.minicpm_v_demo

import java.io.BufferedInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.cert.CertPathValidatorException
import java.security.cert.CertificateException
import javax.net.ssl.SSLPeerUnverifiedException

/** Validate the response before opening (and potentially truncating) the staging file. */
internal object ModelDownloadChecks {
    class UnexpectedContent : IOException("Expected a GGUF model response")

    fun isCertificateFailure(error: Throwable): Boolean =
        generateSequence(error) { it.cause }.any {
            it is CertificateException || it is CertPathValidatorException || it is SSLPeerUnverifiedException
        }

    private fun hasGgufHeader(input: InputStream): Boolean =
        input.read() == 'G'.code && input.read() == 'G'.code &&
            input.read() == 'U'.code && input.read() == 'F'.code

    fun resumeOffset(partial: File): Long {
        val size = partial.length()
        return if (size >= 4 && partial.inputStream().use(::hasGgufHeader)) size else 0L
    }

    fun checkResponse(input: BufferedInputStream, offset: Long, contentType: String?) {
        when (contentType?.substringBefore(';')?.trim()?.lowercase()) {
            "text/html", "application/xhtml+xml" -> throw UnexpectedContent()
        }
        // A 206 tail starts in the middle of the weights, not at the GGUF header.
        if (offset > 0) return
        input.mark(4)
        if (!hasGgufHeader(input)) throw UnexpectedContent()
        input.reset()
    }
}
