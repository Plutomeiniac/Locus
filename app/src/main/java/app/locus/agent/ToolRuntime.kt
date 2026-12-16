package app.locus.agent

import app.locus.data.LocusDb
import app.locus.data.OperationEntity
import app.locus.storage.AgentPath
import app.locus.storage.FsException
import app.locus.storage.Node
import app.locus.storage.SafFs
import app.locus.storage.TextExtractor
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class PlannedChange(val kind: String, val from: String, val to: String = "")

/**
 * What a tool call will do, computed before anything runs. Destructive plans are shown to the user
 * (with every change listed) and only executed after explicit approval.
 */
class Plan(
    val summary: String,
    val risk: Risk,
    val changes: List<PlannedChange> = emptyList(),
    val run: suspend () -> String,
)

/** Minimal LLM access for tools that need the model (e.g. summarization). */
fun interface Llm {
    suspend fun complete(prompt: String, maxTokens: Int): String
}

interface Tool {
    val spec: ToolSpec
    suspend fun plan(a: Args, ctx: ToolContext): Plan
}

class ToolContext(
    val fs: SafFs,
    val db: LocusDb,
    private val extractor: TextExtractor?,
    val llm: Llm,
    val taskId: Long?,
) {
    /** Set once untrusted file content has entered the conversation; see [AgentLoop]. */
    var tainted = false

    /** Set once local file names/contents, attachments or memories entered the conversation; network calls then need approval. */
    var localDataRead = false

    /** Appended after "<|im_start|>assistant\n" in tool-internal prompts (disables thinking when supported). */
    var assistantPrefill: String = ChatFormat.THINK_OFF

    val text: TextExtractor get() = extractor ?: throw IllegalStateException("No text extractor in this context")

    fun path(s: String): AgentPath = AgentPath.parse(s).getOrElse { throw FsException(it.message ?: "Invalid path") }
    fun node(s: String): Node = fs.require(path(s))

    /** Cancellation probe for blocking file work (copy loops) running inside a tool. */
    suspend fun alive(): () -> Boolean { val j = kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job]; return { j?.isActive != false } }
    fun dir(s: String): Node = node(s).also { if (!it.isDir) throw FsException("$s is not a folder.") }

    suspend fun record(kind: String, source: String, target: String, detail: String = "", undoable: Boolean = true) {
        db.ops().insert(OperationEntity(taskId = taskId, kind = kind, source = source, target = target, detail = detail, undoable = undoable))
    }

    /** Recoverable delete: move into a hidden per-root trash folder instead of erasing. */
    suspend fun trash(n: Node): Node {
        if (n.path.isRoot) throw FsException("Refusing to delete an authorized root folder.")
        if (n.path.segments.getOrNull(1) == TRASH) throw FsException("Item is already in the trash.")
        val trashDir = fs.ensureDirs(AgentPath.of(n.path.root, TRASH))
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        // A unique folder per item: no rename step that could fail and leave an unrecorded, hidden file.
        val slot = fs.createDir(trashDir, "$stamp-${java.util.UUID.randomUUID().toString().take(8)}")
        val moved = fs.move(n, slot, alive())
        record("TRASH", n.path.toString(), moved.path.toString())
        return moved
    }

    companion object {
        const val TRASH = ".locus-trash"
    }
}

/** Reverses a recorded operation. Only touches paths stored in the log, never model output. */
object Undo {
    suspend fun undo(op: OperationEntity, fs: SafFs, db: LocusDb) {
        if (op.undone) throw FsException("Already undone.")
        if (!op.undoable) throw FsException("This operation cannot be undone.")
        fun p(s: String) = AgentPath.parse(s).getOrThrow()
        val ctx = ToolContext(fs, db, null, { _, _ -> "" }, op.taskId)
        when (op.kind) {
            "CREATE", "COPY", "REPORT" -> {
                val n = fs.resolve(p(op.target)) ?: throw FsException("${op.target} no longer exists.")
                if (op.kind == "CREATE" && n.isDir && fs.children(n).isNotEmpty())
                    throw FsException("${op.target} is not empty. Undo the later changes first.")
                ctx.trash(n)
            }
            "MOVE" -> {
                val n = fs.resolve(p(op.target)) ?: throw FsException("${op.target} no longer exists.")
                val back = fs.move(n, fs.require(p(op.source).parent!!))
                if (back.name != p(op.source).name) fs.rename(back, p(op.source).name)
            }
            "RENAME" -> fs.rename(fs.resolve(p(op.target)) ?: throw FsException("${op.target} no longer exists."), p(op.source).name)
            "TRASH" -> {
                val n = fs.resolve(p(op.target)) ?: throw FsException("Trashed item ${op.target} is gone.")
                val dest = fs.resolve(p(op.source).parent!!) ?: fs.ensureDirs(p(op.source).parent!!)
                val back = fs.move(n, dest)
                if (back.name != p(op.source).name) fs.rename(back, p(op.source).name)
            }
            "OVERWRITE" -> {
                val backup = fs.resolve(p(op.detail)) ?: throw FsException("Backup ${op.detail} is gone.")
                fs.resolve(p(op.target))?.let { ctx.trash(it) }
                val back = fs.move(backup, fs.require(p(op.target).parent!!))
                if (back.name != p(op.target).name) fs.rename(back, p(op.target).name)
            }
            else -> throw FsException("Unknown operation ${op.kind}.")
        }
        db.ops().markUndone(op.id)
    }

}

internal fun fmtSize(b: Long): String = when {
    b < 0 -> "?"
    b < 1024 -> "$b B"
    b < 1024 * 1024 -> "%.1f KB".format(b / 1024.0)
    b < 1024L * 1024 * 1024 -> "%.1f MB".format(b / 1048576.0)
    else -> "%.2f GB".format(b / 1073741824.0)
}

internal fun fmtDate(t: Long): String = if (t <= 0) "?" else SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(t))
