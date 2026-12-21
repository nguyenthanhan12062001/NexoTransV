package com.nexo.transvideo.feature.dubbing.impl

import com.nexo.transvideo.feature.dubbing.api.ProjectEditSnapshot

/**
 * Bounded Undo/Redo stack storing immutable [ProjectEditSnapshot] instances.
 * Pushing a new edit clears the redo stack and evicts the oldest entry past [maxDepth].
 */
internal class EditUndoStack(
    private val maxDepth: Int = 50,
) {
    private val undoDeque = ArrayDeque<ProjectEditSnapshot>()
    private val redoDeque = ArrayDeque<ProjectEditSnapshot>()

    val canUndo: Boolean get() = undoDeque.isNotEmpty()
    val canRedo: Boolean get() = redoDeque.isNotEmpty()
    val undoSize: Int get() = undoDeque.size
    val redoSize: Int get() = redoDeque.size

    fun pushBeforeEdit(snapshot: ProjectEditSnapshot) {
        undoDeque.addLast(snapshot)
        while (undoDeque.size > maxDepth) {
            undoDeque.removeFirst()
        }
        redoDeque.clear()
    }

    fun popUndo(current: ProjectEditSnapshot): ProjectEditSnapshot? {
        if (undoDeque.isEmpty()) return null
        val prev = undoDeque.removeLast()
        redoDeque.addLast(current)
        while (redoDeque.size > maxDepth) {
            redoDeque.removeFirst()
        }
        return prev
    }

    fun popRedo(current: ProjectEditSnapshot): ProjectEditSnapshot? {
        if (redoDeque.isEmpty()) return null
        val next = redoDeque.removeLast()
        undoDeque.addLast(current)
        while (undoDeque.size > maxDepth) {
            undoDeque.removeFirst()
        }
        return next
    }

    fun discardLastUndo(): ProjectEditSnapshot? {
        if (undoDeque.isEmpty()) return null
        return undoDeque.removeLast()
    }

    fun clear() {
        undoDeque.clear()
        redoDeque.clear()
    }
}
