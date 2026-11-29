package io.github.csharphuang2024.bgeargaandroid.data

import android.content.Context

/** 进程级单例：UI、MCP 服务共享同一个知识库实例。 */
object AppGraph {

    @Volatile private var repositoryInstance: KnowledgeRepository? = null

    fun repository(context: Context): KnowledgeRepository =
        repositoryInstance ?: synchronized(this) {
            repositoryInstance ?: KnowledgeRepository(context.applicationContext).also {
                repositoryInstance = it
            }
        }
}
