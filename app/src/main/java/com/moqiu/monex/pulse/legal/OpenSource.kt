package com.moqiu.monex.pulse.legal

import android.content.Context

data class OpenSourceProject(
    val name: String,
    val authors: String,
    val version: String,
    val url: String,
    val license: String,
    val usage: String,
    val licenseFiles: List<String>,
    val coordinates: List<String>,
    val copyright: String,
)

object OpenSource {
    private const val PATH = "opensource"
    fun projects(context: Context): List<OpenSourceProject> =
        read(context, "projects.tsv").lineSequence().filter { it.isNotBlank() }.map { line ->
            val parts = line.split('\t')
            OpenSourceProject(
                parts[0], parts[1], parts[2], parts[3], parts[4], parts[5],
                parts[6].split('|'), parts[7].split('|'), parts[8],
            )
        }.toList()

    fun read(context: Context, file: String): String =
        context.assets.open("$PATH/$file").bufferedReader().use { it.readText() }
}
