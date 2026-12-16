package app.locus.storage

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.webkit.MimeTypeMap
import java.io.InputStream
import java.io.OutputStream

data class Root(val label: String, val treeUri: Uri, val writable: Boolean)

data class Node(
    val path: AgentPath,
    val treeUri: Uri,
    val docId: String,
    val name: String,
    val mime: String,
    val size: Long,
    val lastModified: Long,
    val flags: Int,
) {
    val isDir get() = mime == Document.MIME_TYPE_DIR
    val uri: Uri get() = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
    val canRename get() = flags and Document.FLAG_SUPPORTS_RENAME != 0
    val canDelete get() = flags and Document.FLAG_SUPPORTS_DELETE != 0
    val canMove get() = flags and Document.FLAG_SUPPORTS_MOVE != 0
}

open class FsException(message: String) : Exception(message)

/**
 * File access restricted to folder trees the user granted through the system picker (Storage Access Framework).
 * Every agent path is resolved by walking from a granted root, so nothing outside those trees is reachable.
 */
class SafFs(private val context: Context) {
    private val cr: ContentResolver get() = context.contentResolver

    fun roots(): List<Root> {
        val perms = cr.persistedUriPermissions.filter { it.isReadPermission && DocumentsContract.isTreeUri(it.uri) }
        val used = HashMap<String, Int>()
        return perms.sortedBy { it.persistedTime }.map { p ->
            val base = labelFor(p.uri)
            val n = used.merge(base, 1, Int::plus)!!
            Root(if (n == 1) base else "$base ($n)", p.uri, p.isWritePermission)
        }
    }

    fun grant(treeUri: Uri) {
        cr.takePersistableUriPermission(treeUri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
    }

    fun revoke(treeUri: Uri) {
        runCatching { cr.releasePersistableUriPermission(treeUri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }
    }

    private fun labelFor(tree: Uri): String {
        val id = DocumentsContract.getTreeDocumentId(tree)
        val tail = id.substringAfter(':', id).trimEnd('/').substringAfterLast('/')
        return AgentPath.validName(tail).getOrNull() ?: AgentPath.validName(id.substringBefore(':')).getOrNull() ?: "Folder"
    }

    fun root(label: String): Root = roots().let { rs -> rs.firstOrNull { it.label == label } ?: rs.firstOrNull { it.label.equals(label, ignoreCase = true) } }
        ?: throw FsException("'/$label' is not an authorized folder. Authorized: ${roots().joinToString { "/" + it.label }.ifEmpty { "none" }}")

    fun rootNode(r: Root): Node {
        val docId = DocumentsContract.getTreeDocumentId(r.treeUri)
        return query(r.treeUri, DocumentsContract.buildDocumentUriUsingTree(r.treeUri, docId), AgentPath.of(r.label)).firstOrNull()
            ?.copy(name = r.label)
            ?: throw FsException("Folder /${r.label} is no longer accessible. Re-authorize it in Permissions.")
    }

    fun resolve(path: AgentPath): Node? {
        var node = rootNode(root(path.root))
        for (seg in path.segments.drop(1)) {
            node = children(node).firstOrNull { it.name == seg }
                ?: children(node).firstOrNull { it.name.equals(seg, ignoreCase = true) }
                ?: return null
        }
        return node
    }

    fun require(path: AgentPath): Node = resolve(path) ?: throw FsException("Not found: $path")

    fun children(dir: Node): List<Node> {
        if (!dir.isDir) throw FsException("${dir.path} is not a folder.")
        return query(dir.treeUri, DocumentsContract.buildChildDocumentsUriUsingTree(dir.treeUri, dir.docId), dir.path, isChildren = true)
    }

    /** Depth-first walk with hard limits so a huge tree cannot stall the device. */
    fun walk(start: Node, maxDepth: Int = 8, limit: Int = 5000, includeHidden: Boolean = false, visit: (Node) -> Boolean) {
        var count = 0
        fun rec(n: Node, depth: Int): Boolean {
            for (c in runCatching { children(n) }.getOrDefault(emptyList())) {
                if (!includeHidden && c.name.startsWith(".")) continue
                if (++count > limit) return false
                if (!visit(c)) return false
                if (c.isDir && depth < maxDepth && !rec(c, depth + 1)) return false
            }
            return true
        }
        rec(start, 1)
    }

    fun open(node: Node): InputStream = cr.openInputStream(node.uri) ?: throw FsException("Cannot open ${node.path}")

    fun openWrite(node: Node, truncate: Boolean = true): OutputStream =
        cr.openOutputStream(node.uri, if (truncate) "wt" else "wa") ?: throw FsException("Cannot write ${node.path}")

    fun createFile(dir: Node, name: String, mime: String? = null): Node {
        val clean = AgentPath.validName(name).getOrElse { throw FsException(it.message!!) }
        if (children(dir).any { it.name.equals(clean, ignoreCase = true) }) throw FsException("${dir.path.child(clean)} already exists.")
        val m = mime ?: mimeFor(clean)
        // Some providers append their own extension when the mime is known; pass the base name in that case.
        val uri = DocumentsContract.createDocument(cr, docUri(dir), m, clean) ?: throw FsException("Could not create $clean in ${dir.path}")
        return nodeFor(dir, uri)
    }

    fun createDir(dir: Node, name: String): Node {
        val clean = AgentPath.validName(name).getOrElse { throw FsException(it.message!!) }
        children(dir).firstOrNull { it.name.equals(clean, ignoreCase = true) }?.let {
            if (it.isDir) return it else throw FsException("A file named $clean already exists in ${dir.path}.")
        }
        val uri = DocumentsContract.createDocument(cr, docUri(dir), Document.MIME_TYPE_DIR, clean) ?: throw FsException("Could not create folder $clean")
        return nodeFor(dir, uri)
    }

    fun ensureDirs(path: AgentPath): Node {
        var node = rootNode(root(path.root))
        for (seg in path.segments.drop(1)) node = createDir(node, seg)
        return node
    }

    fun rename(node: Node, newName: String): Node {
        val clean = AgentPath.validName(newName).getOrElse { throw FsException(it.message!!) }
        val parent = resolve(node.path.parent ?: throw FsException("Cannot rename a root folder.")) ?: throw FsException("Parent missing")
        if (children(parent).any { it.name.equals(clean, ignoreCase = true) && it.docId != node.docId }) throw FsException("${parent.path.child(clean)} already exists.")
        val uri = DocumentsContract.renameDocument(cr, node.uri, clean) ?: node.uri
        return nodeFor(parent, uri)
    }

    /** True if [inner] is [outer] or lies inside it, also across overlapping granted roots. */
    fun contains(outer: Node, inner: Node): Boolean {
        if (outer.docId == inner.docId && outer.uri.authority == inner.uri.authority) return true
        if (inner.path.toString().startsWith(outer.path.toString() + "/")) return true
        return outer.isDir && runCatching { DocumentsContract.isChildDocument(cr, outer.uri, inner.uri) }.getOrDefault(false)
    }

    /** Number of entries the provider reports, including names this app cannot address. */
    private fun rawChildCount(dir: Node): Int =
        cr.query(DocumentsContract.buildChildDocumentsUriUsingTree(dir.treeUri, dir.docId), arrayOf(Document.COLUMN_DOCUMENT_ID), null, null, null)?.use { it.count } ?: -1

    /** Move within the same tree; falls back to copy + delete when the provider does not support move. */
    fun move(node: Node, destDir: Node, isActive: () -> Boolean = { true }): Node {
        if (contains(node, destDir)) throw FsException("Cannot move a folder into itself.")
        if (node.path.root != destDir.path.root && node.treeUri != destDir.treeUri) return copyThenDelete(node, destDir, isActive)
        if (children(destDir).any { it.name.equals(node.name, ignoreCase = true) }) throw FsException("${destDir.path.child(node.name)} already exists.")
        val parent = resolve(node.path.parent ?: throw FsException("Cannot move a root folder.")) ?: throw FsException("Parent missing")
        if (node.canMove) {
            val moved = runCatching { DocumentsContract.moveDocument(cr, node.uri, docUri(parent), docUri(destDir)) }.getOrNull()
            if (moved != null) return nodeFor(destDir, moved)
        }
        return copyThenDelete(node, destDir, isActive)
    }

    private fun copyThenDelete(node: Node, destDir: Node, isActive: () -> Boolean): Node {
        val copy = copy(node, destDir, node.name, isActive)
        // Delete the source only after the copy is verified to have the same size.
        if (!copy.isDir && copy.size >= 0 && node.size >= 0 && copy.size != node.size) throw FsException("Copy verification failed for ${node.path}; source kept.")
        deletePermanently(node)
        return copy
    }

    fun copy(node: Node, destDir: Node, name: String, isActive: () -> Boolean = { true }): Node {
        if (contains(node, destDir)) throw FsException("Cannot copy a folder into itself.")
        return copyRec(node, destDir, name, isActive, 0)
    }

    private fun copyRec(node: Node, destDir: Node, name: String, isActive: () -> Boolean, depth: Int): Node {
        if (!isActive()) throw FsException("Cancelled.")
        if (node.isDir) {
            if (depth > 32) throw FsException("Folder nesting too deep to copy safely.")
            // Snapshot children first, and refuse if some entries cannot be addressed (they would be silently lost).
            val kids = children(node)
            if (rawChildCount(node).let { it >= 0 && it != kids.size })
                throw FsException("${node.path} contains items with names this app cannot handle; not copied.")
            val d = createDir(destDir, name)
            kids.forEach { copyRec(it, d, it.name, isActive, depth + 1) }
            return d
        }
        val out = createFile(destDir, name, node.mime.takeIf { it.isNotBlank() })
        try {
            open(node).use { i ->
                openWrite(out).use { o ->
                    val buf = ByteArray(256 * 1024)
                    while (true) {
                        if (!isActive()) throw FsException("Cancelled.")
                        val r = i.read(buf); if (r < 0) break
                        o.write(buf, 0, r)
                    }
                }
            }
        } catch (e: Exception) {
            runCatching { DocumentsContract.deleteDocument(cr, out.uri) }
            throw if (e is FsException) e else FsException("Copy failed: ${e.message}")
        }
        return resolve(out.path) ?: out
    }

    fun deletePermanently(node: Node) {
        if (node.path.isRoot) throw FsException("Refusing to delete an authorized root folder.")
        if (!DocumentsContract.deleteDocument(cr, node.uri)) throw FsException("Could not delete ${node.path}")
    }

    private fun docUri(n: Node) = DocumentsContract.buildDocumentUriUsingTree(n.treeUri, n.docId)

    private fun nodeFor(parent: Node, uri: Uri): Node {
        val docId = DocumentsContract.getDocumentId(uri)
        val q = query(parent.treeUri, DocumentsContract.buildDocumentUriUsingTree(parent.treeUri, docId), parent.path, isChildren = true)
        return q.firstOrNull() ?: throw FsException("Created item vanished.")
    }

    private fun query(tree: Uri, uri: Uri, base: AgentPath, isChildren: Boolean = false): List<Node> {
        val cols = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED, Document.COLUMN_FLAGS)
        val out = ArrayList<Node>()
        try {
            cr.query(uri, cols, null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    val name = c.getString(1) ?: continue
                    // Names that cannot be addressed safely are skipped rather than mangled.
                    val path = if (isChildren) runCatching { base.child(name) }.getOrNull() ?: continue else base
                    out += Node(path, tree, c.getString(0), name, c.getString(2) ?: "application/octet-stream",
                        if (c.isNull(3)) -1 else c.getLong(3), if (c.isNull(4)) 0 else c.getLong(4), c.getInt(5))
                }
            }
        } catch (e: SecurityException) {
            throw FsException("Access to ${base} was revoked. Re-authorize the folder in Permissions.")
        }
        return out
    }

    companion object {
        fun mimeFor(name: String): String {
            val ext = name.substringAfterLast('.', "").lowercase()
            return when (ext) {
                "md" -> "text/markdown"
                "" -> "application/octet-stream"
                else -> MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
            }
        }
    }
}
