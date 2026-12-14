package com.assistivechess.core.engine

import com.assistivechess.core.chess.Fen
import com.assistivechess.core.chess.FenResult
import com.assistivechess.core.chess.Move
import com.assistivechess.core.chess.Position
import java.io.BufferedWriter
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Pure parsing helpers for UCI output, kept separate so they can be unit tested. */
object UciParser {
    data class Info(val depth: Int?, val multiPv: Int, val cp: Int?, val mate: Int?, val pv: List<String>)

    fun parseInfo(line: String): Info? {
        val t = line.trim().split(Regex("\\s+"))
        if (t.isEmpty() || t[0] != "info") return null
        var depth: Int? = null; var multi = 1; var cp: Int? = null; var mate: Int? = null
        var pv: List<String> = emptyList()
        var i = 1
        while (i < t.size) {
            when (t[i]) {
                "depth" -> { depth = t.getOrNull(i + 1)?.toIntOrNull(); i += 2 }
                "multipv" -> { multi = t.getOrNull(i + 1)?.toIntOrNull() ?: 1; i += 2 }
                "score" -> {
                    when (t.getOrNull(i + 1)) {
                        "cp" -> cp = t.getOrNull(i + 2)?.toIntOrNull()
                        "mate" -> mate = t.getOrNull(i + 2)?.toIntOrNull()
                    }
                    i += 3
                }
                "pv" -> { pv = t.subList(i + 1, t.size); i = t.size }
                else -> i++
            }
        }
        if (cp == null && mate == null) return null
        return Info(depth, multi, cp, mate, pv)
    }

    /** Returns the move text after "bestmove", or "" for "(none)", or null if not a bestmove line. */
    fun parseBestMove(line: String): String? {
        val t = line.trim().split(Regex("\\s+"))
        if (t.isEmpty() || t[0] != "bestmove") return null
        val m = t.getOrNull(1) ?: return ""
        return if (m == "(none)") "" else m
    }

    /** Converts UCI strings to moves, stopping at the first illegal one. */
    fun legalLine(start: Position, uci: List<String>): List<Move> {
        val out = ArrayList<Move>()
        var pos = start
        for (s in uci) {
            val m = Move.parseUci(s) ?: break
            if (!pos.isLegal(m)) break
            out.add(m)
            pos = pos.applyUnchecked(m)
        }
        return out
    }
}

/**
 * Talks to a UCI engine (Stockfish) over stdin/stdout.
 * On Android the binary is shipped as lib/arm64-v8a/libstockfish.so so it is
 * extracted to the app's native library dir, which is allowed to execute.
 */
class UciEngine(command: List<String>, private val startupTimeoutMs: Long = 8000) : ChessEngine {
    override var name: String = "UCI engine"
        private set

    private val process: Process = ProcessBuilder(command).redirectErrorStream(true).start()
    private val writer: BufferedWriter = process.outputStream.bufferedWriter()
    private val lines = LinkedBlockingQueue<String>()

    init {
        thread(isDaemon = true, name = "uci-reader") {
            try {
                process.inputStream.bufferedReader().forEachLine { lines.put(it) }
            } catch (_: Exception) {
            } finally {
                lines.put(EOF)
            }
        }
        send("uci")
        waitFor(startupTimeoutMs) { line ->
            if (line.startsWith("id name ")) name = line.removePrefix("id name ").trim()
            line == "uciok"
        } ?: run { close(); throw IllegalStateException("Engine did not answer 'uci'") }
        send("setoption name Threads value 2")
        send("setoption name Hash value 32")
        ensureReady()
    }

    @Synchronized
    override fun analyze(position: Position, limits: SearchLimits): EngineResult {
        // Defence in depth: only a canonical FEN that passes strict validation reaches the engine.
        val fen = position.toFen()
        val checked = Fen.validate(fen)
        require(checked is FenResult.Valid) { "Refusing to send invalid FEN to engine: $fen" }

        Evaluation.terminal(position)?.let { return EngineResult(null, it, emptyList(), 0) }

        ensureReady()
        send("position fen $fen")
        send("go depth ${limits.depth.coerceIn(1, 40)} movetime ${limits.moveTimeMs.coerceIn(50, 30_000)}")

        var last: UciParser.Info? = null
        var best: String? = null
        val deadline = System.currentTimeMillis() + limits.moveTimeMs + 5000
        var stopSent = false
        while (best == null) {
            val remaining = deadline - System.currentTimeMillis()
            if (remaining <= 0) {
                if (stopSent) throw IllegalStateException("Engine did not return a move")
                send("stop"); stopSent = true
                continue
            }
            val line = lines.poll(remaining, TimeUnit.MILLISECONDS) ?: continue
            if (line == EOF) throw IllegalStateException("Engine process ended")
            UciParser.parseInfo(line)?.let { if (it.multiPv == 1) last = it }
            best = UciParser.parseBestMove(line)
        }

        val pv = UciParser.legalLine(position, last?.pv ?: emptyList())
        val bestMove = Move.parseUci(best!!)?.takeIf { position.isLegal(it) } ?: pv.firstOrNull()
        val eval = Evaluation.fromSideToMove(position.sideToMove, last?.cp, last?.mate)
        return EngineResult(bestMove, eval, pv, last?.depth ?: 0)
    }

    private fun ensureReady() {
        send("isready")
        waitFor(startupTimeoutMs) { it == "readyok" } ?: throw IllegalStateException("Engine not ready")
    }

    private fun waitFor(timeoutMs: Long, match: (String) -> Boolean): String? {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (true) {
            val remaining = deadline - System.currentTimeMillis()
            if (remaining <= 0) return null
            val line = lines.poll(remaining, TimeUnit.MILLISECONDS) ?: return null
            if (line == EOF) return null
            if (match(line)) return line
        }
    }

    private fun send(cmd: String) {
        require(cmd.none { it == '\n' || it == '\r' || it.code < 0x20 }) { "Control characters are not allowed in UCI commands" }
        writer.write(cmd)
        writer.newLine()
        writer.flush()
    }

    override fun close() {
        try { send("quit") } catch (_: Exception) {}
        try { process.waitFor(500, TimeUnit.MILLISECONDS) } catch (_: Exception) {}
        process.destroy()
    }

    private companion object {
        const val EOF = "\u0000EOF"
    }
}
