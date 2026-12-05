package io.github.mgdx.rouelibre.data.datasets

import io.github.mgdx.rouelibre.core.DataError
import io.github.mgdx.rouelibre.core.Outcome
import io.github.mgdx.rouelibre.core.data.DataManifest
import io.github.mgdx.rouelibre.core.data.DataManifestReader
import io.github.mgdx.rouelibre.core.data.ManifestDataset
import io.github.mgdx.rouelibre.core.data.ManifestFile
import io.github.mgdx.rouelibre.core.network.RedirectScope
import io.github.mgdx.rouelibre.data.network.MAXIMUM_DOCUMENT_BYTES
import io.github.mgdx.rouelibre.data.network.RefusedRedirectException
import io.github.mgdx.rouelibre.data.network.textUpTo
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.MessageDigest
import javax.net.ssl.SSLException
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.coroutineContext

/**
 * What is happening during a download, so the screen can show it.
 *
 * @property fileName the file in progress.
 * @property downloadedBytes what is already on the device, resumption included.
 * @property totalBytes the size announced by the manifest.
 */
data class DownloadProgress(val fileName: String, val downloadedBytes: Long, val totalBytes: Long)

/**
 * Downloads the published datasets (SPEC §4.4).
 *
 * Three requirements govern this file.
 *
 * **Resumption.** A dataset weighs tens of megabytes; a network cut after
 * thirty of them must not force starting over. The partial file is kept and the
 * next request asks for the remainder through a `Range` header.
 *
 * **Verification.** The digest announced by the manifest is recomputed over
 * what was received. A file that does not match is rejected, and the previous
 * installation stays untouched. It says what the file **is**; it says nothing
 * about where it lands — see [fileInside], which answers that other question.
 *
 * **Nothing automatic.** This class is only called on an explicit user action.
 * A periodic check would draw a usage profile, which constraint C3 rules out.
 *
 * @property client the application's shared HTTP client.
 * @property userAgent identifies the application and its version, with no
 *   identifier specific to the user or the device.
 * @property ioDispatcher the execution context: these transfers carry tens of
 *   megabytes.
 */
class DatasetDownloader(
    private val client: OkHttpClient,
    private val userAgent: String,
    private val ioDispatcher: CoroutineDispatcher,
) {

    /**
     * Fetches and reads the release manifest.
     *
     * @param url the manifest's address, either the city configuration's or the
     *   one the user chose.
     */
    suspend fun fetchManifest(url: String): Outcome<DataManifest> = withContext(ioDispatcher) {
        when (val body = get(url)) {
            is Outcome.Failure -> body
            is Outcome.Success -> DataManifestReader.read(body.value)
        }
    }

    private fun get(url: String): Outcome<String> = try {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", userAgent)
            .tag(RedirectScope::class.java, RedirectScope.PUBLICATION)
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                Outcome.Failure(DataError.ServerRefused(response.code))
            } else {
                // The same rule as the transfer below: an error raised while
                // the body comes down is the connection going away, and it is
                // the only thing here that can be. A manifest that will not
                // parse fails after this point, in the reader, and keeps its
                // own answer.
                val document = try {
                    response.body.textUpTo()
                } catch (error: InterruptedIOException) {
                    // An expiry, which already has its own answer.
                    throw error
                } catch (error: IOException) {
                    throw ConnectionLost(error)
                }
                if (document == null) {
                    Outcome.Failure(
                        DataError.MalformedResponse(
                            "manifest larger than $MAXIMUM_DOCUMENT_BYTES bytes",
                        ),
                    )
                } else {
                    Outcome.Success(document)
                }
            }
        }
    } catch (_: ConnectionLost) {
        // The connection died while the manifest was coming down. Nothing is
        // wrong with what the host publishes, so saying the manifest is
        // unreadable sends the reader after a fault nobody made: there is only
        // a network to wait for, and a check to make again.
        Outcome.Failure(DataError.Offline)
    } catch (error: SocketTimeoutException) {
        Outcome.Failure(DataError.Timeout)
    } catch (_: UnknownHostException) {
        Outcome.Failure(DataError.Offline)
    } catch (error: SSLException) {
        // The manifest host could not prove who it is: nothing came down, and
        // announcing an unreadable manifest would send the reader looking for a
        // fault in a file we never received.
        Outcome.Failure(DataError.UntrustedServer(error.message ?: "TLS handshake refused"))
    } catch (error: RefusedRedirectException) {
        Outcome.Failure(DataError.UntrustedServer(error.message ?: "redirect refused"))
    } catch (error: IOException) {
        Outcome.Failure(DataError.MalformedResponse(error.message ?: "unreadable manifest"))
    } catch (error: IllegalArgumentException) {
        // An unusable URL, typed into the settings.
        Outcome.Failure(DataError.MalformedResponse(error.message ?: "invalid address"))
    }

    /**
     * Downloads a dataset's files into a working directory.
     *
     * Nothing is installed here: the files received and verified are left to
     * the caller, who puts them in place. SPEC §4.4 requires writing beside,
     * validating, then replacing — an interrupted update must never leave the
     * application unusable.
     *
     * Every other partial file in [workDirectory] — one that begins none of
     * the files of [dataset] — is deleted before the first request.
     *
     * @param dataset the set to fetch.
     * @param workDirectory where to drop the files received.
     * @param onProgress called as the transfer goes, on the calling thread.
     * @return the files received and verified, or the reason for the failure.
     */
    suspend fun download(
        dataset: ManifestDataset,
        workDirectory: File,
        onProgress: (DownloadProgress) -> Unit = {},
    ): Outcome<List<File>> = withContext(ioDispatcher) {
        workDirectory.mkdirs()
        discardForeignPartials(dataset, workDirectory)
        val received = mutableListOf<File>()
        for (file in dataset.files) {
            coroutineContext.ensureActive()
            when (val outcome = downloadFile(file, workDirectory, coroutineContext, onProgress)) {
                is Outcome.Failure -> return@withContext outcome
                is Outcome.Success -> received.add(outcome.value)
            }
        }
        Outcome.Success(received)
    }

    /**
     * Deletes the partial files in [workDirectory] that begin none of the
     * files of [dataset].
     *
     * The working directory is one per kind of set, shared by every city:
     * `tiles.mbtiles` and `addresses.sqlite` are the names of every city's
     * files, and a routing tile such as `E0_N45.rd5` is shared by every city
     * of its square. A partial named after the file alone was resumed for
     * whichever city came next — the beginning of Paris's map completed with
     * the end of Châtellerault's, refused by the digest at the end of the
     * transfer. A partial is therefore named after the digest of the file it
     * begins (see [partialNameOf]), and any other one is the leftover of
     * another city's or another release's transfer, which nothing will ever
     * resume.
     */
    private fun discardForeignPartials(dataset: ManifestDataset, workDirectory: File) {
        val expected = dataset.files.mapTo(HashSet(), ::partialNameOf)
        workDirectory.listFiles().orEmpty()
            .filter { it.isFile && it.name.endsWith(PARTIAL_SUFFIX) && it.name !in expected }
            .forEach { it.delete() }
    }

    /**
     * The name of the partial file that begins [file], and only it.
     *
     * The digest alone, not the published name beside it: a name the manifest
     * may make up to 255 bytes long would leave no room for 64 more characters,
     * and the directory, one per kind, already says what the file is.
     */
    private fun partialNameOf(file: ManifestFile): String =
        "${file.sha256.lowercase()}$PARTIAL_SUFFIX"

    private fun downloadFile(
        file: ManifestFile,
        workDirectory: File,
        context: CoroutineContext,
        onProgress: (DownloadProgress) -> Unit,
    ): Outcome<File> {
        val complete = fileInside(workDirectory, file.name)
            ?: return Outcome.Failure(
                DataError.MalformedResponse("unusable file name: ${file.name}"),
            )
        // Beside the complete file, so in the same directory: the name has
        // already been checked to stay inside it, and the digest the partial
        // is named after is hexadecimal.
        val partial = File(complete.parentFile, partialNameOf(file))
        val alreadyReceived = if (partial.isFile) partial.length() else 0L

        // A partial file larger than what is announced is not a resumable one:
        // it is the leftover of another download.
        if (alreadyReceived > file.sizeBytes) {
            partial.delete()
        }

        // A partial file already at the announced size has nothing left to
        // ask for: the process died between its last byte and its renaming.
        // Asked for `bytes=<size>-`, the host answers 416 and keeps answering
        // it, so the file is judged by its digest here, without a request —
        // put in place if it is the one announced, thrown away and fetched
        // again from its first byte otherwise.
        if (partial.isFile && alreadyReceived == file.sizeBytes) {
            if (sha256Of(partial).equals(file.sha256, ignoreCase = true)) {
                return putInPlace(file, partial, complete)
            }
            partial.delete()
        }

        var outcome = fetchInto(file, partial, context, onProgress)
        if (alreadyReceived in 1 until file.sizeBytes && outcome.isRangeRefused()) {
            // The host could not satisfy the resumption — the file it holds
            // is no longer the one the partial began. [fetchInto] has already
            // thrown the partial away; starting again from the first byte is
            // what the next press would do, done now.
            outcome = fetchInto(file, partial, context, onProgress)
        }
        if (outcome is Outcome.Failure) return outcome

        // Unconditional: the reader refuses a manifest that announces a file
        // without a digest, so there is no case here where the comparison could
        // be skipped. It used to be conditioned on the digest being present,
        // which left it to whoever wrote the manifest to decide whether it took
        // place.
        val digest = sha256Of(partial)
        if (!digest.equals(file.sha256, ignoreCase = true)) {
            // The file received is not the one announced: keeping it for a
            // resumption would only repeat the mistake.
            partial.delete()
            return Outcome.Failure(
                DataError.MalformedResponse(
                    "unexpected digest for ${file.name}: $digest",
                ),
            )
        }

        return putInPlace(file, partial, complete)
    }

    /** Renames the verified [partial] into [complete]. */
    private fun putInPlace(file: ManifestFile, partial: File, complete: File): Outcome<File> {
        complete.delete()
        if (!partial.renameTo(complete)) {
            return Outcome.Failure(
                DataError.LocalStorageFailure("cannot put ${file.name} into place"),
            )
        }
        return Outcome.Success(complete)
    }

    private fun Outcome<Unit>.isRangeRefused(): Boolean =
        this is Outcome.Failure && error == DataError.ServerRefused(HTTP_RANGE_NOT_SATISFIABLE)

    /**
     * Receives the file, resuming where a previous transfer stopped.
     *
     * A server that ignores the `Range` header answers 200 with the whole file;
     * we must then start from scratch rather than append the beginning to what
     * we already had — which would produce a corrupted file that only the
     * digest would catch.
     *
     * @param context the caller's, watched at every buffer so that a transfer
     *   nobody wants any more stops here rather than at the end of a gigabyte.
     */
    private fun fetchInto(
        file: ManifestFile,
        partial: File,
        context: CoroutineContext,
        onProgress: (DownloadProgress) -> Unit,
    ): Outcome<Unit> = try {
        val alreadyReceived = if (partial.isFile) partial.length() else 0L
        val request = Request.Builder()
            .url(file.url)
            .header("User-Agent", userAgent)
            .tag(RedirectScope::class.java, RedirectScope.PUBLICATION)
            .apply { if (alreadyReceived > 0) header("Range", "bytes=$alreadyReceived-") }
            .build()

        client.newCall(request).execute().use { response ->
            when {
                response.code == HTTP_PARTIAL_CONTENT -> Unit
                response.isSuccessful -> partial.delete()
                response.code == HTTP_RANGE_NOT_SATISFIABLE -> {
                    // What the partial file asks for is beyond what the host
                    // holds. Kept, it would ask for the same range at every
                    // press and be refused at every press, for good.
                    partial.delete()
                    return Outcome.Failure(DataError.ServerRefused(response.code))
                }
                else -> return Outcome.Failure(DataError.ServerRefused(response.code))
            }
            val resuming = response.code == HTTP_PARTIAL_CONTENT
            var written = if (resuming) alreadyReceived else 0L

            // Checked before the first byte is read: a host whose headers
            // already announce more than the manifest does is refused without a
            // byte written. Headers are only a promise, though, and the loop
            // below holds the bound whatever they said.
            val refusal = headerRefusal(response, file, written)
            if (refusal != null) {
                partial.delete()
                return Outcome.Failure(DataError.MalformedResponse(refusal))
            }

            var overflowed = false
            response.body.byteStream().use { source ->
                java.io.FileOutputStream(partial, resuming).use { sink ->
                    val buffer = ByteArray(COPY_BUFFER_BYTES)
                    while (true) {
                        // A read blocks, so cancellation cannot reach the loop
                        // by itself: without this the transfer would run to its
                        // end whatever the caller decided. A Wi-Fi lost for a
                        // mobile plan is exactly that decision (SPEC §4.4), and
                        // what has arrived stays in the partial file for the
                        // resumption to pick up.
                        context.ensureActive()
                        val read = try {
                            source.read(buffer)
                        } catch (error: InterruptedIOException) {
                            // An expiry, which already has its own answer.
                            throw error
                        } catch (error: IOException) {
                            // Reading the socket is the only step of this
                            // transfer that can fail because the network went
                            // away, and the only one where the failure says
                            // nothing about the file itself. Writing to the
                            // device, opening the response, reading the status
                            // line all fail for their own reasons and keep
                            // their own answers.
                            throw ConnectionLost(error)
                        }
                        if (read < 0) break
                        // The digest is only compared once the stream ends,
                        // and a stream need never end: without this bound, a
                        // compromised host could fill the device's storage
                        // before anything judged what it sent. Nothing beyond
                        // the size the manifest announced is ever written.
                        if (written + read > file.sizeBytes) {
                            overflowed = true
                            break
                        }
                        sink.write(buffer, 0, read)
                        written += read
                        onProgress(DownloadProgress(file.name, written, file.sizeBytes))
                    }
                }
            }
            if (overflowed) {
                // Deleted once the sink is closed. Not kept for a resumption: a
                // file longer than announced is not the one announced, and
                // resuming it would only ask the same host for more of it.
                partial.delete()
                return Outcome.Failure(
                    DataError.MalformedResponse(
                        "${file.name} is larger than the ${file.sizeBytes} bytes announced",
                    ),
                )
            }
        }
        Outcome.Success(Unit)
    } catch (_: ConnectionLost) {
        // The connection died under the transfer. What sits in the partial file
        // is not a corrupted file, it is an unfinished one, and it is exactly
        // what the next attempt resumes from. Announced as unreadable — which
        // is what a truncated body's `unexpected end of stream` used to
        // produce — it sent the reader looking for a fault at the host's end
        // while their Wi-Fi had simply dropped.
        Outcome.Failure(DataError.Offline)
    } catch (_: InterruptedIOException) {
        // A deliberate interruption or an expiry: the partial file stays, which
        // is precisely what will allow resuming.
        Outcome.Failure(DataError.Timeout)
    } catch (_: UnknownHostException) {
        Outcome.Failure(DataError.Offline)
    } catch (error: SSLException) {
        // The partial file stays, like any other interruption: the transfer can
        // resume once the host is trustworthy again.
        Outcome.Failure(DataError.UntrustedServer(error.message ?: "TLS handshake refused"))
    } catch (error: RefusedRedirectException) {
        Outcome.Failure(DataError.UntrustedServer(error.message ?: "redirect refused"))
    } catch (error: IOException) {
        Outcome.Failure(DataError.MalformedResponse(error.message ?: "transfer interrupted"))
    } catch (error: IllegalArgumentException) {
        // The client refuses an address whose scheme is not http or https, and
        // this address comes from a downloaded manifest. The reader rejects such
        // a manifest whole, so nothing should reach here; but an exception
        // escaping this coroutine closes the application, and no address in a
        // document produced elsewhere is worth that.
        Outcome.Failure(DataError.MalformedResponse(error.message ?: "invalid address"))
    }

    /**
     * Why the headers of [response] already rule out the file announced, or
     * `null` if nothing in them does.
     *
     * Both headers are optional — a chunked body has no `Content-Length` — and
     * an absent one is no refusal: the copy loop holds the bound on its own.
     * What is refused is a header that is present and contradicts the manifest.
     *
     * @param alreadyKept the bytes already in place, which the body continues.
     */
    private fun headerRefusal(response: Response, file: ManifestFile, alreadyKept: Long): String? {
        val remaining = file.sizeBytes - alreadyKept
        val length = response.body.contentLength()
        if (length > remaining) {
            return "${file.name} announced as $length bytes where $remaining remain"
        }
        if (response.code != HTTP_PARTIAL_CONTENT) return null
        val range = response.header("Content-Range") ?: return null
        // `bytes first-last/total`, with a total the server may leave as `*`.
        // A range starting elsewhere than where the partial file stops would be
        // appended at the wrong offset; one ending past the announced size, or
        // a total other than it, is another file.
        val match = CONTENT_RANGE.matchEntire(range.trim())
        val first = match?.groupValues?.get(1)?.toLongOrNull()
        val last = match?.groupValues?.get(2)?.toLongOrNull()
        val total = match?.groupValues?.get(3)
        val consistent = first == alreadyKept &&
            last != null &&
            last < file.sizeBytes &&
            (total == "*" || total?.toLongOrNull() == file.sizeBytes)
        return if (consistent) null else "${file.name} sent as range \"$range\""
    }

    /**
     * The file [name] designates inside [directory], or `null` if it would land
     * anywhere else.
     *
     * [ManifestFile] already refuses a name that is not a plain file name, and
     * that refusal is the real barrier: a manifest naming such a file is
     * rejected whole, before a single request goes out. This second check states
     * the same guarantee where it actually has to hold — **nothing is written
     * outside the working directory** — so that it survives a caller that one
     * day hands over a name from somewhere else.
     *
     * The comparison is on canonical paths: only the file system knows what a
     * path resolves to, symbolic links included.
     */
    private fun fileInside(directory: File, name: String): File? {
        val target = File(directory, name)
        return try {
            val root = directory.canonicalPath + File.separator
            target.takeIf { it.canonicalPath.startsWith(root) }
        } catch (_: IOException) {
            null
        }
    }

    private fun sha256Of(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { stream ->
            val buffer = ByteArray(COPY_BUFFER_BYTES)
            while (true) {
                val read = stream.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /**
     * The connection went away while the bytes were coming down.
     *
     * It exists to carry that one fact out of the read, because the type
     * of the underlying error does not tell it: a socket closed halfway through
     * a body surfaces as `ProtocolException: unexpected end of stream`, the
     * same family as a response whose shape makes no sense. What separates the
     * two here is **where** the error was raised, not what it is.
     */
    private class ConnectionLost(cause: IOException) : IOException(cause)

    private companion object {
        /**
         * Suffix of a download in progress.
         *
         * It names a file in the cache directory, never anything the user
         * reads: it follows the code into English rather than staying with the
         * interface.
         */
        const val PARTIAL_SUFFIX = ".partial"
        const val COPY_BUFFER_BYTES = 1 shl 16
        const val HTTP_PARTIAL_CONTENT = 206
        const val HTTP_RANGE_NOT_SATISFIABLE = 416

        /** A `Content-Range` header, its first, last and total captured. */
        val CONTENT_RANGE = Regex("""bytes (\d+)-(\d+)/(\d+|\*)""")
    }
}
