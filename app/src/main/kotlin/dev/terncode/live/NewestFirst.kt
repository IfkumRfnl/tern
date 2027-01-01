package dev.terncode.live

import java.io.File

/**
 * For the caches, which give up their oldest files. Each date is read once: other threads touch, rename and delete the files
 * meanwhile, and a sort that reads the dates as it goes throws when they change under it.
 */
internal fun newestFirst(files: Sequence<File>): List<File> = files.map { it to it.lastModified() }.sortedByDescending { it.second }.map { it.first }.toList()
