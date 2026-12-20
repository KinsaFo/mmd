package com.example.mmd.engine

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.Charset
import java.util.zip.ZipInputStream
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Android's file picker can't give us sibling texture files next to a single .pmx, so models are imported
 * (a whole folder or a .zip) into app-private storage first. Returns the .pmx inside the copy.
 */
@Singleton
class ModelImporter @Inject constructor(@ApplicationContext private val ctx: Context) {

    class ImportException(msg: String) : Exception(msg)

    fun importTree(treeUri: Uri): File {
        val root = DocumentFile.fromTreeUri(ctx, treeUri) ?: throw ImportException("Cannot open folder")
        val dest = newDir(root.name ?: "model")
        copyDoc(root, dest)
        return findPmx(dest)
    }

    fun importZip(uri: Uri): File {
        val dest = newDir("zip")
        val canonicalDest = dest.canonicalPath + File.separator
        val input = ctx.contentResolver.openInputStream(uri) ?: throw ImportException("Cannot open file")
        ZipInputStream(input.buffered(), Charset.forName("Shift_JIS")).use { zip ->
            while (true) {
                val e = zip.nextEntry ?: break
                val out = File(dest, e.name.replace('\\', '/'))
                if (!out.canonicalPath.startsWith(canonicalDest)) continue   // zip-slip guard
                if (e.isDirectory) out.mkdirs() else {
                    out.parentFile?.mkdirs()
                    FileOutputStream(out).use { zip.copyTo(it) }
                }
            }
        }
        return findPmx(dest)
    }

    private fun copyDoc(doc: DocumentFile, dest: File) {
        for (child in doc.listFiles()) {
            val name = (child.name ?: continue).replace('/', '_')
            val target = File(dest, name)
            if (child.isDirectory) { target.mkdirs(); copyDoc(child, target) }
            else ctx.contentResolver.openInputStream(child.uri)?.use { i -> FileOutputStream(target).use { i.copyTo(it) } }
        }
    }

    private fun newDir(label: String): File =
        File(ctx.filesDir, "models/${System.currentTimeMillis()}").also { it.mkdirs() }

    private fun findPmx(dir: File): File {
        val files = dir.walkTopDown().filter { it.isFile }.toList()
        files.filter { it.extension.equals("pmx", true) }.maxByOrNull { it.length() }?.let { return it }
        files.filter { it.extension.equals("pmd", true) }.maxByOrNull { it.length() }?.let { return it }
        throw ImportException("No .pmx or .pmd file found")
    }
}
