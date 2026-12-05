/**
 * The sdui-studio CLI entry point: validate, diff, sign, keygen, schema.
 *
 * Hand-rolled argument parsing (no CLI library), java.io file I/O, and the pinned exit-code
 * contract: 0 success, 1 validation/diff failure, 2 usage or I/O error.
 */
package com.streamify.sdui.studio

import com.streamify.sdui.contract.SduiContractJson
import com.streamify.sdui.contract.ShellConfig
import com.streamify.sdui.studio.canonical.CanonicalJson
import com.streamify.sdui.studio.diff.SchemaDiff
import com.streamify.sdui.studio.diff.SduiSchemaCatalog
import com.streamify.sdui.studio.sign.Ed25519Keys
import com.streamify.sdui.studio.sign.EnvelopeSigner
import com.streamify.sdui.studio.sign.HexCodec
import com.streamify.sdui.studio.validate.ValidatorRunner
import java.io.File
import java.io.IOException
import java.io.PrintStream
import kotlin.system.exitProcess

fun main(args: Array<String>) {
    exitProcess(Main.run(args, System.out, System.err))
}

object Main {

    /** Dispatches [args]; returns the process exit code. Streams are injected for testability. */
    fun run(args: Array<String>, out: PrintStream, err: PrintStream): Int {
        if (args.isEmpty()) {
            err.println(USAGE)
            return EXIT_USAGE
        }
        return when (args[0]) {
            "validate" -> validate(args.drop(1).toTypedArray(), out, err)
            "diff" -> diff(args.drop(1).toTypedArray(), out, err)
            "sign" -> sign(args.drop(1).toTypedArray(), out, err)
            "keygen" -> keygen(args.drop(1).toTypedArray(), out, err)
            "schema" -> schema(args.drop(1).toTypedArray(), out, err)
            "help", "--help", "-h" -> {
                out.print(USAGE)
                EXIT_OK
            }
            else -> {
                err.println("unknown command '${args[0]}'")
                err.println(USAGE)
                EXIT_USAGE
            }
        }
    }

    // ------------------------------------------------------------------ validate

    private fun validate(args: Array<String>, out: PrintStream, err: PrintStream): Int {
        var bundlePath: String? = null
        var shellPath: String? = null
        var index = 0
        while (index < args.size) {
            when (args[index]) {
                "--shell" -> {
                    if (index + 1 >= args.size) {
                        err.println("--shell requires a path")
                        err.println(USAGE)
                        return EXIT_USAGE
                    }
                    shellPath = args[++index]
                }
                else -> {
                    if (args[index].startsWith("--")) {
                        err.println("unknown flag '${args[index]}' for validate")
                        err.println(USAGE)
                        return EXIT_USAGE
                    }
                    if (bundlePath != null) {
                        err.println("unexpected argument '${args[index]}' for validate")
                        err.println(USAGE)
                        return EXIT_USAGE
                    }
                    bundlePath = args[index]
                }
            }
            index++
        }
        if (bundlePath == null) {
            err.println("validate requires <bundle.json>")
            err.println(USAGE)
            return EXIT_USAGE
        }

        val payload = readFile(bundlePath, err) ?: return EXIT_USAGE
        val shell = if (shellPath == null) {
            ShellConfig()
        } else {
            val shellText = readFile(shellPath, err) ?: return EXIT_USAGE
            try {
                SduiContractJson.json.decodeFromString(ShellConfig.serializer(), shellText)
            } catch (e: Exception) {
                err.println(
                    "warning: shell config '$shellPath' does not decode " +
                        "(${e.message ?: e.javaClass.simpleName}); using defaults",
                )
                ShellConfig()
            }
        }

        val runner = ValidatorRunner()
        val outcome = runner.run(payload, shell)
        out.println(runner.render(outcome))
        return runner.exitCode(outcome)
    }

    // ------------------------------------------------------------------ diff

    private fun diff(args: Array<String>, out: PrintStream, err: PrintStream): Int {
        if (args.size != 2 || args.any { it.startsWith("--") }) {
            err.println("diff requires exactly <old.json> <new.json>")
            err.println(USAGE)
            return EXIT_USAGE
        }
        val oldJson = readFile(args[0], err) ?: return EXIT_USAGE
        val newJson = readFile(args[1], err) ?: return EXIT_USAGE
        val report = SchemaDiff.diff(oldJson, newJson)
        out.println(report.summary())
        for (finding in report.findings) {
            out.println("${finding.severity} ${finding.code}: ${finding.message}")
        }
        return if (report.hasBreaking) EXIT_FAILURE else EXIT_OK
    }

    // ------------------------------------------------------------------ sign

    private fun sign(args: Array<String>, out: PrintStream, err: PrintStream): Int {
        var payloadPath: String? = null
        var seedHex: String? = null
        var keyId: String? = null
        var expiresInMs: Long? = null
        var index = 0
        while (index < args.size) {
            when (args[index]) {
                "--key" -> {
                    if (index + 1 >= args.size) {
                        err.println("--key requires a seed hex value")
                        err.println(USAGE)
                        return EXIT_USAGE
                    }
                    seedHex = args[++index]
                }
                "--key-id" -> {
                    if (index + 1 >= args.size) {
                        err.println("--key-id requires a value")
                        err.println(USAGE)
                        return EXIT_USAGE
                    }
                    keyId = args[++index]
                }
                "--expires-in-ms" -> {
                    if (index + 1 >= args.size) {
                        err.println("--expires-in-ms requires an integer")
                        err.println(USAGE)
                        return EXIT_USAGE
                    }
                    expiresInMs = args[++index].toLongOrNull()
                    if (expiresInMs == null || expiresInMs <= 0L) {
                        err.println("--expires-in-ms requires a positive integer")
                        err.println(USAGE)
                        return EXIT_USAGE
                    }
                }
                else -> {
                    if (args[index].startsWith("--")) {
                        err.println("unknown flag '${args[index]}' for sign")
                        err.println(USAGE)
                        return EXIT_USAGE
                    }
                    if (payloadPath != null) {
                        err.println("unexpected argument '${args[index]}' for sign")
                        err.println(USAGE)
                        return EXIT_USAGE
                    }
                    payloadPath = args[index]
                }
            }
            index++
        }
        if (payloadPath == null || seedHex == null || keyId.isNullOrBlank()) {
            err.println("sign requires <payload.json> --key <seedHex> --key-id <non-blank-id>")
            err.println(USAGE)
            return EXIT_USAGE
        }
        if ('|' in keyId || '\n' in keyId || '\r' in keyId) {
            err.println("--key-id must not contain '|', '\\n', or '\\r'")
            return EXIT_USAGE
        }

        val payload = readFile(payloadPath, err) ?: return EXIT_USAGE
        val seed = try {
            HexCodec.decode(seedHex)
        } catch (e: IllegalArgumentException) {
            err.println("--key is not valid hex: ${e.message}")
            return EXIT_USAGE
        }
        if (seed.size != 32) {
            err.println("--key must be a 32-byte Ed25519 seed (64 hex chars), got ${seed.size} bytes")
            return EXIT_USAGE
        }

        val nowMs = System.currentTimeMillis()
        val expiresAtMs = if (expiresInMs != null) {
            if (expiresInMs > Long.MAX_VALUE - nowMs) {
                err.println("--expires-in-ms overflows timestamp")
                return EXIT_USAGE
            }
            nowMs + expiresInMs
        } else {
            null
        }
        val signer = EnvelopeSigner(keyId, seed) { nowMs }
        val envelope = signer.sign(payload, expiresAtMs = expiresAtMs)
        out.println(CanonicalJson.encodeEnvelope(envelope))
        return EXIT_OK
    }

    // ------------------------------------------------------------------ keygen / schema

    private fun keygen(args: Array<String>, out: PrintStream, err: PrintStream): Int {
        if (args.isNotEmpty()) {
            err.println("unexpected argument '${args[0]}' for keygen")
            err.println(USAGE)
            return EXIT_USAGE
        }
        val keyPair = Ed25519Keys.generate()
        out.println("keyId:     ${keyPair.keyId}")
        out.println("publicHex: ${keyPair.publicHex}")
        out.println("seedHex:   ${keyPair.seedHex}")
        return EXIT_OK
    }

    private fun schema(args: Array<String>, out: PrintStream, err: PrintStream): Int {
        if (args.isNotEmpty()) {
            err.println("unexpected argument '${args[0]}' for schema")
            err.println(USAGE)
            return EXIT_USAGE
        }
        for ((name, values) in SduiSchemaCatalog.sections()) {
            out.println("$name (${values.size}): ${values.joinToString(", ")}")
        }
        return EXIT_OK
    }

    // ------------------------------------------------------------------ helpers

    private fun readFile(path: String, err: PrintStream): String? = try {
        File(path).readText(Charsets.UTF_8)
    } catch (e: IOException) {
        err.println("error: cannot read '$path': ${e.message}")
        null
    }

    private const val EXIT_OK: Int = 0
    private const val EXIT_FAILURE: Int = 1
    private const val EXIT_USAGE: Int = 2

    private val USAGE: String = """
        sdui-studio — Streamify SDUI bundle toolchain (author, validate, diff, sign)

        Usage:
          sdui-studio validate <bundle.json> [--shell <shell.json>]
              Decode and validate a screen bundle. --shell supplies the ShellConfig policy;
              a shell file that fails to decode falls back to defaults.
          sdui-studio diff <old.json> <new.json>
              Backwards-compatibility diff of two bundles (schemaVersion N-1 -> N).
          sdui-studio sign <payload.json> --key <seedHex> --key-id <id> [--expires-in-ms <n>]
              Sign the payload file verbatim into a canonical SignedEnvelope.
          sdui-studio keygen
              Generate an Ed25519 key pair: keyId, publicHex, seedHex.
          sdui-studio schema
              Print the full wire discriminator and token inventory.
          sdui-studio help
              Show this help.

        Exit codes: 0 success, 1 validation/diff failure, 2 usage or I/O error.
    """.trimIndent() + "\n"
}
